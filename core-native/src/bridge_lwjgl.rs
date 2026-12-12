// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

//! Clean-room LWJGL 3 / GLFW-compatible native Android bridge.
//!
//! Responsibilities:
//! - Manages `ANativeWindow` surface binding and lifecycle reference counting.
//! - Coordinates EGL display / surface / context lifecycle hooks (delegating to
//!   the active `SaltRendererPluginV1` when loaded, with a clean fallback hook).
//! - Provides a thread-safe bounded ring buffer for low-latency touch, keyboard,
//!   mouse, gamepad, and framebuffer resize events between Android UI/input
//!   threads and the game render/input thread without producer-consumer lock
//!   contention.
//! - Drains queued events into either C callbacks or the Java
//!   `com.saltos.lwjgl.SaltGlfwBridge$SaltInputListener` with zero JNI local ref
//!   leaks.

use std::cell::UnsafeCell;
use std::ffi::{c_char, c_void, CStr, CString};
use std::mem::MaybeUninit;
use std::ptr;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};

use jni::objects::{JMethodID, JObject, JValue};
use jni::signature::{Primitive, ReturnType};
use jni::sys::{jint, jlong};
use jni::JNIEnv;
use parking_lot::Mutex;
use thiserror::Error;

use crate::plugin_abi;

/// Capacity of the global input event ring buffer (must be power of two).
pub const INPUT_RING_CAPACITY: usize = 1024;

/// GLFW-compatible input mode constants (mirrored in `SaltGlfwBridge.java`).
pub const GLFW_CURSOR: i32 = 0x0003_3001;
pub const GLFW_STICKY_KEYS: i32 = 0x0003_3002;
pub const GLFW_STICKY_MOUSE_BUTTONS: i32 = 0x0003_3003;
pub const GLFW_LOCK_KEY_MODS: i32 = 0x0003_3004;
pub const GLFW_RAW_MOUSE_MOTION: i32 = 0x0003_3005;

/// GLFW-compatible cursor mode values (mirrored in `SaltGlfwBridge.java`).
pub const GLFW_CURSOR_NORMAL: i32 = 0x0003_4001;
pub const GLFW_CURSOR_HIDDEN: i32 = 0x0003_4002;
pub const GLFW_CURSOR_DISABLED: i32 = 0x0003_4003;

/// Errors returned by the LWJGL/EGL Android bridge.
#[derive(Debug, Error)]
pub enum BridgeError {
    #[error("no ANativeWindow surface is currently attached")]
    NoSurfaceAttached,

    #[error("invalid surface dimensions: {width}x{height}")]
    InvalidDimensions { width: u32, height: u32 },

    #[error("renderer plugin operation failed: {0}")]
    RendererPluginFailed(String),

    #[error("EGL lifecycle transition failed: {0}")]
    EglLifecycleError(String),
}

/// Key and mouse button press states matching GLFW conventions.
#[repr(i32)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum KeyAction {
    Release = 0,
    Press = 1,
    Repeat = 2,
}

impl KeyAction {
    pub fn from_raw(value: i32) -> Self {
        match value {
            1 => Self::Press,
            2 => Self::Repeat,
            _ => Self::Release,
        }
    }
}

/// Android touch pointer action states.
#[repr(i32)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TouchAction {
    Down = 0,
    Up = 1,
    Move = 2,
    Cancel = 3,
}

impl TouchAction {
    pub fn from_raw(value: i32) -> Self {
        match value {
            0 => Self::Down,
            1 => Self::Up,
            2 => Self::Move,
            _ => Self::Cancel,
        }
    }
}

/// Unified input and surface event stored in the input ring buffer.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum InputEvent {
    Key {
        key_code: i32,
        scan_code: i32,
        action: KeyAction,
        mods: u32,
    },
    Char {
        codepoint: u32,
    },
    Touch {
        pointer_id: i32,
        action: TouchAction,
        x: f32,
        y: f32,
        pressure: f32,
    },
    MouseMove {
        x: f64,
        y: f64,
        dx: f64,
        dy: f64,
    },
    MouseButton {
        button: i32,
        action: KeyAction,
        mods: u32,
    },
    MouseScroll {
        x_offset: f64,
        y_offset: f64,
    },
    GamepadButton {
        gamepad_id: u8,
        button: u8,
        pressed: bool,
    },
    GamepadAxis {
        gamepad_id: u8,
        axis: u8,
        value: f32,
    },
    FramebufferResize {
        width: u32,
        height: u32,
    },
}

/// Bounded ring buffer with independent producer and consumer synchronization.
///
/// Producers never block consumers and consumers never block producers (preserving
/// lock-free producer/consumer concurrency via `Acquire`/`Release` atomic indices),
/// while `producer_lock` and `consumer_lock` make `Sync` 100% sound even if multiple
/// Android threads push input events concurrently.
pub struct LockFreeRingBuffer<T: Copy, const N: usize> {
    buffer: [UnsafeCell<MaybeUninit<T>>; N],
    write_idx: AtomicUsize,
    read_idx: AtomicUsize,
    producer_lock: Mutex<()>,
    consumer_lock: Mutex<()>,
    dropped: AtomicU64,
}

// SAFETY: `producer_lock` serializes writers to `write_idx` and uncommitted slots;
// `consumer_lock` serializes readers of `read_idx` and committed slots; `Acquire`/`Release`
// ordering on `write_idx` and `read_idx` guarantees disjoint slot access between the
// active producer and active consumer.
unsafe impl<T: Copy + Send, const N: usize> Send for LockFreeRingBuffer<T, N> {}
unsafe impl<T: Copy + Send, const N: usize> Sync for LockFreeRingBuffer<T, N> {}

impl<T: Copy, const N: usize> LockFreeRingBuffer<T, N> {
    const MASK: usize = N - 1;

    /// Creates an empty ring buffer. `N` must be a power of two greater than 1.
    pub const fn new() -> Self {
        assert!(
            N > 1 && (N & (N - 1)) == 0,
            "ring buffer capacity must be a power of two"
        );
        Self {
            buffer: [const { UnsafeCell::new(MaybeUninit::uninit()) }; N],
            write_idx: AtomicUsize::new(0),
            read_idx: AtomicUsize::new(0),
            producer_lock: Mutex::new(()),
            consumer_lock: Mutex::new(()),
            dropped: AtomicU64::new(0),
        }
    }

    /// Pushes an item without blocking the consumer. Returns `false` if the buffer is full.
    pub fn push(&self, item: T) -> bool {
        let _producer_guard = self.producer_lock.lock();
        let write = self.write_idx.load(Ordering::Relaxed);
        let read = self.read_idx.load(Ordering::Acquire);
        let next_write = write.wrapping_add(1);

        if next_write.wrapping_sub(read) > N {
            self.dropped.fetch_add(1, Ordering::Relaxed);
            return false;
        }

        let slot = write & Self::MASK;
        // SAFETY: Holding `producer_lock` ensures exclusive producer access, and
        // `next_write.wrapping_sub(read) <= N` ensures the consumer is not reading `slot`.
        unsafe {
            (*self.buffer[slot].get()).write(item);
        }
        self.write_idx.store(next_write, Ordering::Release);
        true
    }

    /// Pops the oldest item without blocking producers. Returns `None` if empty.
    pub fn pop(&self) -> Option<T> {
        let _consumer_guard = self.consumer_lock.lock();
        let read = self.read_idx.load(Ordering::Relaxed);
        let write = self.write_idx.load(Ordering::Acquire);

        if read == write {
            return None;
        }

        let slot = read & Self::MASK;
        // SAFETY: Holding `consumer_lock` ensures exclusive consumer access, and
        // `read != write` with `Acquire` guarantees `slot` was initialized by a producer.
        let item = unsafe { (*self.buffer[slot].get()).assume_init_read() };
        self.read_idx
            .store(read.wrapping_add(1), Ordering::Release);
        Some(item)
    }

    /// Returns total number of events dropped due to a full ring buffer.
    pub fn dropped_count(&self) -> u64 {
        self.dropped.load(Ordering::Relaxed)
    }
}

/// Opaque EGL handle aliases (keeps `bridge_lwjgl` free of third-party header dependencies).
pub type EglDisplay = *mut c_void;
pub type EglSurface = *mut c_void;
pub type EglContext = *mut c_void;
pub type EglConfig = *mut c_void;

/// Tracks the EGL display/surface/context lifecycle state.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EglLifecyclePhase {
    Uninitialized,
    DisplayInitialized,
    SurfaceBound,
    ContextCurrent,
}

/// Active EGL state maintained by the bridge when operating without an external plugin
/// or mirroring plugin lifecycle transitions.
#[derive(Debug)]
pub struct EglState {
    pub phase: EglLifecyclePhase,
    pub display: EglDisplay,
    pub surface: EglSurface,
    pub context: EglContext,
    pub config: EglConfig,
    pub swap_interval: i32,
}

// SAFETY: Access to `EglState` is synchronized exclusively by the `BRIDGE_STATE` mutex.
unsafe impl Send for EglState {}

impl Default for EglState {
    fn default() -> Self {
        Self {
            phase: EglLifecyclePhase::Uninitialized,
            display: ptr::null_mut(),
            surface: ptr::null_mut(),
            context: ptr::null_mut(),
            config: ptr::null_mut(),
            swap_interval: 1,
        }
    }
}

/// Holds the active `ANativeWindow` binding, dimensions, and display density.
struct SurfaceBinding {
    native_window: *mut c_void,
    width: u32,
    height: u32,
    dpi: f32,
    generation: u64,
}

// SAFETY: Access to `SurfaceBinding` is synchronized by `BRIDGE_STATE` mutex.
unsafe impl Send for SurfaceBinding {}

impl Default for SurfaceBinding {
    fn default() -> Self {
        Self {
            native_window: ptr::null_mut(),
            width: 0,
            height: 0,
            dpi: 160.0,
            generation: 0,
        }
    }
}

/// Tracks GLFW-compatible window input modes set via `saltGlfwSetInputMode`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct InputModeState {
    pub cursor_mode: i32,
    pub sticky_keys: bool,
    pub sticky_mouse_buttons: bool,
    pub lock_key_mods: bool,
    pub raw_mouse_motion: bool,
}

impl Default for InputModeState {
    fn default() -> Self {
        Self {
            cursor_mode: GLFW_CURSOR_NORMAL,
            sticky_keys: false,
            sticky_mouse_buttons: false,
            lock_key_mods: false,
            raw_mouse_motion: false,
        }
    }
}

/// GLFW-compatible C callback signatures registered by the LWJGL Java layer.
pub type KeyCallbackFn =
    unsafe extern "C" fn(window: usize, key: i32, scancode: i32, action: i32, mods: i32);
pub type CharCallbackFn = unsafe extern "C" fn(window: usize, codepoint: u32);
pub type CursorPosCallbackFn = unsafe extern "C" fn(window: usize, xpos: f64, ypos: f64);
pub type MouseButtonCallbackFn =
    unsafe extern "C" fn(window: usize, button: i32, action: i32, mods: i32);
pub type ScrollCallbackFn = unsafe extern "C" fn(window: usize, xoffset: f64, yoffset: f64);
pub type FramebufferSizeCallbackFn = unsafe extern "C" fn(window: usize, width: i32, height: i32);

#[derive(Default, Clone, Copy)]
struct CallbackTable {
    key_cb: Option<KeyCallbackFn>,
    char_cb: Option<CharCallbackFn>,
    cursor_pos_cb: Option<CursorPosCallbackFn>,
    mouse_button_cb: Option<MouseButtonCallbackFn>,
    scroll_cb: Option<ScrollCallbackFn>,
    framebuffer_size_cb: Option<FramebufferSizeCallbackFn>,
}

struct BridgeState {
    initialized: bool,
    window_handle: usize,
    surface: SurfaceBinding,
    egl: EglState,
    input_modes: InputModeState,
    callbacks: CallbackTable,
}

impl Default for BridgeState {
    fn default() -> Self {
        Self {
            initialized: false,
            window_handle: 0,
            surface: SurfaceBinding::default(),
            egl: EglState::default(),
            input_modes: InputModeState::default(),
            callbacks: CallbackTable::default(),
        }
    }
}

static INPUT_RING: LockFreeRingBuffer<InputEvent, INPUT_RING_CAPACITY> = LockFreeRingBuffer::new();
static BRIDGE_STATE: Mutex<BridgeState> = Mutex::new(BridgeState {
    initialized: false,
    window_handle: 0,
    surface: SurfaceBinding {
        native_window: ptr::null_mut(),
        width: 0,
        height: 0,
        dpi: 160.0,
        generation: 0,
    },
    egl: EglState {
        phase: EglLifecyclePhase::Uninitialized,
        display: ptr::null_mut(),
        surface: ptr::null_mut(),
        context: ptr::null_mut(),
        config: ptr::null_mut(),
        swap_interval: 1,
    },
    input_modes: InputModeState {
        cursor_mode: GLFW_CURSOR_NORMAL,
        sticky_keys: false,
        sticky_mouse_buttons: false,
        lock_key_mods: false,
        raw_mouse_motion: false,
    },
    callbacks: CallbackTable {
        key_cb: None,
        char_cb: None,
        cursor_pos_cb: None,
        mouse_button_cb: None,
        scroll_cb: None,
        framebuffer_size_cb: None,
    },
});

/// Enqueues an input event into the global input ring buffer.
#[inline]
pub fn push_input_event(event: InputEvent) -> bool {
    INPUT_RING.push(event)
}

/// Pops the next input event from the global input ring buffer.
#[inline]
pub fn pop_input_event() -> Option<InputEvent> {
    INPUT_RING.pop()
}

/// Attaches a new `ANativeWindow` pointer and binds it to the active renderer plugin.
///
/// Ownership of `native_window` transfers to `bridge_lwjgl`: if binding fails,
/// `bridge_lwjgl` releases `native_window` on Android so no NDK reference leaks.
pub fn attach_native_window(
    native_window: *mut c_void,
    width: u32,
    height: u32,
    dpi: f32,
) -> Result<(), BridgeError> {
    if native_window.is_null() {
        return Err(BridgeError::NoSurfaceAttached);
    }
    if width == 0 || height == 0 {
        release_raw_window(native_window);
        return Err(BridgeError::InvalidDimensions { width, height });
    }

    {
        let mut state = BRIDGE_STATE.lock();
        release_window_locked(&mut state);

        state.surface.native_window = native_window;
        state.surface.width = width;
        state.surface.height = height;
        state.surface.dpi = if dpi.is_finite() && dpi > 0.0 {
            dpi
        } else {
            160.0
        };
        state.surface.generation = state.surface.generation.wrapping_add(1);
        state.egl.phase = EglLifecyclePhase::SurfaceBound;

        if let Some(res) = plugin_abi::with_active_renderer(|plugin| {
            plugin.attach_surface(native_window, width, height)
        }) {
            if let Err(err) = res {
                release_window_locked(&mut state);
                state.egl.phase = EglLifecyclePhase::DisplayInitialized;
                return Err(BridgeError::RendererPluginFailed(err.to_string()));
            }
            // Ensure the Android UI thread does not hold the EGL context current,
            // so the JVM render thread can claim it without EGL_BAD_ACCESS.
            release_current_thread_egl_context();
        }
    }

    let _ = push_input_event(InputEvent::FramebufferResize { width, height });
    Ok(())
}

/// Updates the active surface dimensions and notifies the active renderer plugin.
pub fn resize_native_window(width: u32, height: u32) -> Result<(), BridgeError> {
    if width == 0 || height == 0 {
        return Err(BridgeError::InvalidDimensions { width, height });
    }

    {
        let mut state = BRIDGE_STATE.lock();
        state.surface.width = width;
        state.surface.height = height;
        state.surface.generation = state.surface.generation.wrapping_add(1);

        if let Some(res) =
            plugin_abi::with_active_renderer(|plugin| plugin.resize_surface(width, height))
        {
            res.map_err(|e| BridgeError::RendererPluginFailed(e.to_string()))?;
        }
    }

    let _ = push_input_event(InputEvent::FramebufferResize { width, height });
    Ok(())
}

/// Detaches the current `ANativeWindow`, notifies the renderer plugin, and releases NDK ref.
pub fn detach_native_window() {
    let mut state = BRIDGE_STATE.lock();
    if let Some(Err(err)) = plugin_abi::with_active_renderer(|plugin| plugin.detach_surface()) {
        log::warn!("Renderer plugin detach_surface returned error: {err}");
    }
    release_window_locked(&mut state);
    state.egl.phase = EglLifecyclePhase::DisplayInitialized;
}


/// Releases any EGL context bound to the calling thread (e.g. Android UI thread after
/// `attach_surface`, or a JVM thread detaching via `salt_glfw_make_context_current(0)`),
/// preventing `EGL_BAD_ACCESS` when the render thread claims the context.
#[cfg(target_os = "android")]
fn release_current_thread_egl_context() {
    type EglGetCurrentDisplayFn = unsafe extern "C" fn() -> *mut c_void;
    type EglMakeCurrentFn =
        unsafe extern "C" fn(*mut c_void, *mut c_void, *mut c_void, *mut c_void) -> u32;

    unsafe {
        let lib_name = CStr::from_bytes_with_nul_unchecked(b"libEGL.so\0");
        let handle = libc::dlopen(lib_name.as_ptr(), libc::RTLD_LAZY);
        if handle.is_null() {
            return;
        }
        let get_dpy_sym = libc::dlsym(
            handle,
            CStr::from_bytes_with_nul_unchecked(b"eglGetCurrentDisplay\0").as_ptr(),
        );
        let make_cur_sym = libc::dlsym(
            handle,
            CStr::from_bytes_with_nul_unchecked(b"eglMakeCurrent\0").as_ptr(),
        );
        if !get_dpy_sym.is_null() && !make_cur_sym.is_null() {
            let get_dpy: EglGetCurrentDisplayFn = std::mem::transmute(get_dpy_sym);
            let make_cur: EglMakeCurrentFn = std::mem::transmute(make_cur_sym);
            let dpy = get_dpy();
            if !dpy.is_null() {
                let _ = make_cur(dpy, ptr::null_mut(), ptr::null_mut(), ptr::null_mut());
            }
        }
    }
}

#[cfg(not(target_os = "android"))]
fn release_current_thread_egl_context() {}

fn release_raw_window(native_window: *mut c_void) {
    if !native_window.is_null() {
        #[cfg(target_os = "android")]
        {
            // SAFETY: `native_window` was acquired via `ANativeWindow_fromSurface`.
            unsafe {
                ndk_sys::ANativeWindow_release(native_window.cast::<ndk_sys::ANativeWindow>());
            }
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = native_window;
        }
    }
}

fn release_window_locked(state: &mut BridgeState) {
    if !state.surface.native_window.is_null() {
        release_raw_window(state.surface.native_window);
        state.surface.native_window = ptr::null_mut();
    }
    state.surface.width = 0;
    state.surface.height = 0;
}

/// Returns the current framebuffer `(width, height)` if a surface is attached.
pub fn current_framebuffer_size() -> (u32, u32) {
    let state = BRIDGE_STATE.lock();
    (state.surface.width, state.surface.height)
}

/// Returns the current surface DPI (defaults to 160.0 when no surface is bound).
pub fn current_surface_dpi() -> f32 {
    let state = BRIDGE_STATE.lock();
    state.surface.dpi
}

/// Returns the current active logical window handle (or `0` if none).
pub fn current_window_handle() -> usize {
    BRIDGE_STATE.lock().window_handle
}

/// Returns the current surface generation counter.
pub fn current_surface_generation() -> u64 {
    BRIDGE_STATE.lock().surface.generation
}

/// Resolves an OpenGL / OpenGL ES / EGL function pointer by UTF-8 name via
/// the active `SaltRendererPluginV1` plugin. Returns null if unresolved or if
/// `name` contains interior NUL bytes.
pub fn get_proc_address_by_name(name: &str) -> *const c_void {
    let Ok(c_name) = CString::new(name) else {
        return ptr::null();
    };
    plugin_abi::with_active_renderer(|plugin| plugin.get_proc_address(c_name.as_c_str()))
        .unwrap_or(ptr::null())
}

/// Drains all queued `InputEvent` items from the lock-free ring buffer and dispatches
/// them synchronously into the Java `com.saltos.lwjgl.SaltGlfwBridge$SaltInputListener`.
///
/// Guarantees zero JNI local reference leaks:
/// - Returns immediately with zero JNI calls if the ring buffer is empty.
/// - Looks up `listener`'s `JClass` at most once per poll cycle and explicitly
///   releases it via `delete_local_ref` before returning.
/// - Invokes callbacks via `call_method_unchecked` with strictly primitive arguments
///   and `void` return type, creating zero per-event local references.
pub fn drain_events_to_jni_listener<'local>(
    env: &mut JNIEnv<'local>,
    window: jlong,
    listener: &JObject<'local>,
) -> Result<jint, jni::errors::Error> {
    if listener.is_null() {
        let mut drained: jint = 0;
        while INPUT_RING.pop().is_some() {
            drained = drained.saturating_add(1);
        }
        return Ok(drained);
    }

    let Some(first_event) = INPUT_RING.pop() else {
        return Ok(0);
    };

    let effective_window: jlong = if window != 0 {
        window
    } else {
        current_window_handle() as jlong
    };

    let listener_class = env.get_object_class(listener)?;
    let mut on_key_id: Option<JMethodID> = None;
    let mut on_char_id: Option<JMethodID> = None;
    let mut on_cursor_pos_id: Option<JMethodID> = None;
    let mut on_mouse_button_id: Option<JMethodID> = None;
    let mut on_scroll_id: Option<JMethodID> = None;
    let mut on_fb_size_id: Option<JMethodID> = None;

    let dispatch_result: Result<jint, jni::errors::Error> = (|| {
        let mut dispatched: jint = 0;
        let mut processed: usize = 0;
        let mut next_event = Some(first_event);

        while let Some(event) = next_event {
            processed += 1;
            match event {
                InputEvent::Key {
                    key_code,
                    scan_code,
                    action,
                    mods,
                } => {
                    let mid = match on_key_id {
                        Some(id) => id,
                        None => {
                            let id = env.get_method_id(&listener_class, "onKey", "(JIIII)V")?;
                            on_key_id = Some(id);
                            id
                        }
                    };
                    let args = [
                        JValue::Long(effective_window).as_jni(),
                        JValue::Int(key_code).as_jni(),
                        JValue::Int(scan_code).as_jni(),
                        JValue::Int(action as i32).as_jni(),
                        JValue::Int(mods as i32).as_jni(),
                    ];
                    // SAFETY: `mid` was resolved on `listener`'s class with signature `(JIIII)V`.
                    unsafe {
                        env.call_method_unchecked(
                            listener,
                            mid,
                            ReturnType::Primitive(Primitive::Void),
                            &args,
                        )?;
                    }
                    dispatched = dispatched.saturating_add(1);
                }
                InputEvent::Char { codepoint } => {
                    let mid = match on_char_id {
                        Some(id) => id,
                        None => {
                            let id = env.get_method_id(&listener_class, "onChar", "(JI)V")?;
                            on_char_id = Some(id);
                            id
                        }
                    };
                    let args = [
                        JValue::Long(effective_window).as_jni(),
                        JValue::Int(codepoint as i32).as_jni(),
                    ];
                    // SAFETY: `mid` was resolved on `listener`'s class with signature `(JI)V`.
                    unsafe {
                        env.call_method_unchecked(
                            listener,
                            mid,
                            ReturnType::Primitive(Primitive::Void),
                            &args,
                        )?;
                    }
                    dispatched = dispatched.saturating_add(1);
                }
                InputEvent::MouseMove { x, y, .. } => {
                    let mid = match on_cursor_pos_id {
                        Some(id) => id,
                        None => {
                            let id =
                                env.get_method_id(&listener_class, "onCursorPos", "(JDD)V")?;
                            on_cursor_pos_id = Some(id);
                            id
                        }
                    };
                    let args = [
                        JValue::Long(effective_window).as_jni(),
                        JValue::Double(x).as_jni(),
                        JValue::Double(y).as_jni(),
                    ];
                    // SAFETY: `mid` was resolved on `listener`'s class with signature `(JDD)V`.
                    unsafe {
                        env.call_method_unchecked(
                            listener,
                            mid,
                            ReturnType::Primitive(Primitive::Void),
                            &args,
                        )?;
                    }
                    dispatched = dispatched.saturating_add(1);
                }
                InputEvent::MouseButton {
                    button,
                    action,
                    mods,
                } => {
                    let mid = match on_mouse_button_id {
                        Some(id) => id,
                        None => {
                            let id =
                                env.get_method_id(&listener_class, "onMouseButton", "(JIII)V")?;
                            on_mouse_button_id = Some(id);
                            id
                        }
                    };
                    let args = [
                        JValue::Long(effective_window).as_jni(),
                        JValue::Int(button).as_jni(),
                        JValue::Int(action as i32).as_jni(),
                        JValue::Int(mods as i32).as_jni(),
                    ];
                    // SAFETY: `mid` was resolved on `listener`'s class with signature `(JIII)V`.
                    unsafe {
                        env.call_method_unchecked(
                            listener,
                            mid,
                            ReturnType::Primitive(Primitive::Void),
                            &args,
                        )?;
                    }
                    dispatched = dispatched.saturating_add(1);
                }
                InputEvent::MouseScroll { x_offset, y_offset } => {
                    let mid = match on_scroll_id {
                        Some(id) => id,
                        None => {
                            let id = env.get_method_id(&listener_class, "onScroll", "(JDD)V")?;
                            on_scroll_id = Some(id);
                            id
                        }
                    };
                    let args = [
                        JValue::Long(effective_window).as_jni(),
                        JValue::Double(x_offset).as_jni(),
                        JValue::Double(y_offset).as_jni(),
                    ];
                    // SAFETY: `mid` was resolved on `listener`'s class with signature `(JDD)V`.
                    unsafe {
                        env.call_method_unchecked(
                            listener,
                            mid,
                            ReturnType::Primitive(Primitive::Void),
                            &args,
                        )?;
                    }
                    dispatched = dispatched.saturating_add(1);
                }
                InputEvent::FramebufferResize { width, height } => {
                    let mid = match on_fb_size_id {
                        Some(id) => id,
                        None => {
                            let id = env.get_method_id(
                                &listener_class,
                                "onFramebufferSize",
                                "(JII)V",
                            )?;
                            on_fb_size_id = Some(id);
                            id
                        }
                    };
                    let args = [
                        JValue::Long(effective_window).as_jni(),
                        JValue::Int(width.min(i32::MAX as u32) as i32).as_jni(),
                        JValue::Int(height.min(i32::MAX as u32) as i32).as_jni(),
                    ];
                    // SAFETY: `mid` was resolved on `listener`'s class with signature `(JII)V`.
                    unsafe {
                        env.call_method_unchecked(
                            listener,
                            mid,
                            ReturnType::Primitive(Primitive::Void),
                            &args,
                        )?;
                    }
                    dispatched = dispatched.saturating_add(1);
                }
                InputEvent::Touch { .. }
                | InputEvent::GamepadButton { .. }
                | InputEvent::GamepadAxis { .. } => {
                    // Touch and gamepad events are consumed by the SaltOS overlay/controller
                    // translator or mapped into virtual cursor/key events upstream.
                }
            }
            if processed >= INPUT_RING_CAPACITY {
                break;
            }
            next_event = INPUT_RING.pop();
        }

        Ok(dispatched)
    })();

    // Always release the single JClass local reference before returning to ART/JVM.
    let _ = env.delete_local_ref(listener_class);
    dispatch_result
}

// ---------------------------------------------------------------------------
// Clean-room LWJGL 3 / GLFW-compatible C-ABI exports
// ---------------------------------------------------------------------------

/// Returns the active `ANativeWindow*` after detaching any bound EGL window surface,
/// allowing Vulkan (`vkCreateAndroidSurfaceKHR`) to connect exclusively without
/// `VK_ERROR_NATIVE_WINDOW_IN_USE_KHR`.
#[no_mangle]
pub extern "C" fn salt_acquire_vulkan_native_window() -> *mut c_void {
    let mut state = BRIDGE_STATE.lock();
    if state.surface.native_window.is_null() {
        return ptr::null_mut();
    }
    if let Some(Err(err)) = plugin_abi::with_active_renderer(|plugin| plugin.detach_surface()) {
        log::warn!("detach_surface before Vulkan surface creation failed: {err}");
    }
    state.egl.phase = EglLifecyclePhase::DisplayInitialized;
    state.surface.native_window
}

#[no_mangle]
pub extern "C" fn salt_glfw_init() -> i32 {
    let mut state = BRIDGE_STATE.lock();
    state.initialized = true;
    if state.egl.phase == EglLifecyclePhase::Uninitialized {
        state.egl.phase = EglLifecyclePhase::DisplayInitialized;
    }
    1
}

#[no_mangle]
pub extern "C" fn salt_glfw_terminate() {
    let mut state = BRIDGE_STATE.lock();
    if let Some(Err(err)) = plugin_abi::with_active_renderer(|plugin| plugin.detach_surface()) {
        log::warn!("Renderer plugin detach_surface during terminate returned error: {err}");
    }
    release_window_locked(&mut state);
    state.egl = EglState::default();
    state.input_modes = InputModeState::default();
    state.callbacks = CallbackTable::default();
    state.window_handle = 0;
    state.initialized = false;
}

#[no_mangle]
pub extern "C" fn salt_glfw_create_window(width: i32, height: i32) -> usize {
    let mut state = BRIDGE_STATE.lock();
    if !state.initialized {
        return 0;
    }
    if state.surface.width == 0 && width > 0 {
        state.surface.width = width as u32;
    }
    if state.surface.height == 0 && height > 0 {
        state.surface.height = height as u32;
    }
    state.window_handle = 1;
    state.window_handle
}

#[no_mangle]
pub extern "C" fn salt_glfw_destroy_window(window: usize) {
    let mut state = BRIDGE_STATE.lock();
    if state.window_handle == window {
        state.window_handle = 0;
    }
}

#[no_mangle]
pub extern "C" fn salt_glfw_make_context_current(window: usize) -> i32 {
    let mut state = BRIDGE_STATE.lock();
    if window == 0 {
        release_current_thread_egl_context();
        state.egl.phase = EglLifecyclePhase::SurfaceBound;
        return 1;
    }
    match plugin_abi::with_active_renderer(|plugin| plugin.make_current()) {
        Some(Ok(())) => {
            state.egl.phase = EglLifecyclePhase::ContextCurrent;
            1
        }
        Some(Err(err)) => {
            eprintln!("[SaltOS EGL] salt_glfw_make_context_current failed: {err}");
            log::error!("salt_glfw_make_context_current failed: {err}");
            0
        }
        None => {
            state.egl.phase = EglLifecyclePhase::ContextCurrent;
            1
        }
    }
}

#[no_mangle]
pub extern "C" fn salt_glfw_swap_buffers(_window: usize) -> i32 {
    match plugin_abi::with_active_renderer(|plugin| plugin.swap_buffers()) {
        Some(Ok(())) => 1,
        Some(Err(err)) => {
            log::error!("salt_glfw_swap_buffers failed: {err}");
            0
        }
        None => 0,
    }
}

#[no_mangle]
pub extern "C" fn salt_glfw_swap_interval(interval: i32) {
    let mut state = BRIDGE_STATE.lock();
    state.egl.swap_interval = interval;
    if let Some(Err(err)) =
        plugin_abi::with_active_renderer(|plugin| plugin.set_swap_interval(interval))
    {
        log::warn!("salt_glfw_swap_interval({interval}) failed: {err}");
    }
}

#[no_mangle]
pub unsafe extern "C" fn salt_glfw_get_framebuffer_size(
    _window: usize,
    out_width: *mut i32,
    out_height: *mut i32,
) {
    let (w, h) = current_framebuffer_size();
    if !out_width.is_null() {
        // SAFETY: Caller provided a valid writable pointer.
        unsafe { *out_width = w.min(i32::MAX as u32) as i32 };
    }
    if !out_height.is_null() {
        // SAFETY: Caller provided a valid writable pointer.
        unsafe { *out_height = h.min(i32::MAX as u32) as i32 };
    }
}

#[no_mangle]
pub extern "C" fn salt_glfw_set_input_mode(_window: usize, mode: i32, value: i32) {
    let mut state = BRIDGE_STATE.lock();
    match mode {
        GLFW_CURSOR => {
            if matches!(
                value,
                GLFW_CURSOR_NORMAL | GLFW_CURSOR_HIDDEN | GLFW_CURSOR_DISABLED
            ) {
                state.input_modes.cursor_mode = value;
            }
        }
        GLFW_STICKY_KEYS => state.input_modes.sticky_keys = value != 0,
        GLFW_STICKY_MOUSE_BUTTONS => state.input_modes.sticky_mouse_buttons = value != 0,
        GLFW_LOCK_KEY_MODS => state.input_modes.lock_key_mods = value != 0,
        GLFW_RAW_MOUSE_MOTION => state.input_modes.raw_mouse_motion = value != 0,
        _ => {
            log::debug!("Ignoring unsupported GLFW input mode 0x{mode:08x} = {value}");
        }
    }
}

#[no_mangle]
pub extern "C" fn salt_glfw_get_input_mode(_window: usize, mode: i32) -> i32 {
    let state = BRIDGE_STATE.lock();
    match mode {
        GLFW_CURSOR => state.input_modes.cursor_mode,
        GLFW_STICKY_KEYS => i32::from(state.input_modes.sticky_keys),
        GLFW_STICKY_MOUSE_BUTTONS => i32::from(state.input_modes.sticky_mouse_buttons),
        GLFW_LOCK_KEY_MODS => i32::from(state.input_modes.lock_key_mods),
        GLFW_RAW_MOUSE_MOTION => i32::from(state.input_modes.raw_mouse_motion),
        _ => 0,
    }
}

#[no_mangle]
pub unsafe extern "C" fn salt_glfw_get_proc_address(proc_name: *const c_char) -> *const c_void {
    if proc_name.is_null() {
        return ptr::null();
    }
    // SAFETY: Caller provided a NUL-terminated OpenGL/EGL procedure name.
    let c_name = unsafe { CStr::from_ptr(proc_name) };
    plugin_abi::with_active_renderer(|plugin| plugin.get_proc_address(c_name))
        .unwrap_or(ptr::null())
}

#[no_mangle]
pub extern "C" fn salt_glfw_set_key_callback(_window: usize, cb: Option<KeyCallbackFn>) {
    BRIDGE_STATE.lock().callbacks.key_cb = cb;
}

#[no_mangle]
pub extern "C" fn salt_glfw_set_char_callback(_window: usize, cb: Option<CharCallbackFn>) {
    BRIDGE_STATE.lock().callbacks.char_cb = cb;
}

#[no_mangle]
pub extern "C" fn salt_glfw_set_cursor_pos_callback(
    _window: usize,
    cb: Option<CursorPosCallbackFn>,
) {
    BRIDGE_STATE.lock().callbacks.cursor_pos_cb = cb;
}

#[no_mangle]
pub extern "C" fn salt_glfw_set_mouse_button_callback(
    _window: usize,
    cb: Option<MouseButtonCallbackFn>,
) {
    BRIDGE_STATE.lock().callbacks.mouse_button_cb = cb;
}

#[no_mangle]
pub extern "C" fn salt_glfw_set_scroll_callback(_window: usize, cb: Option<ScrollCallbackFn>) {
    BRIDGE_STATE.lock().callbacks.scroll_cb = cb;
}

#[no_mangle]
pub extern "C" fn salt_glfw_set_framebuffer_size_callback(
    _window: usize,
    cb: Option<FramebufferSizeCallbackFn>,
) {
    BRIDGE_STATE.lock().callbacks.framebuffer_size_cb = cb;
}

/// Drains all queued input events from the ring buffer and dispatches
/// them to the registered GLFW-compatible C callbacks.
#[no_mangle]
pub extern "C" fn salt_glfw_poll_events() {
    let (window, callbacks) = {
        let state = BRIDGE_STATE.lock();
        (state.window_handle, state.callbacks)
    };

    for _ in 0..INPUT_RING_CAPACITY {
        let Some(event) = INPUT_RING.pop() else {
            break;
        };
        match event {
            InputEvent::Key {
                key_code,
                scan_code,
                action,
                mods,
            } => {
                if let Some(cb) = callbacks.key_cb {
                    // SAFETY: Callback pointer was registered by the JVM/LWJGL bridge.
                    unsafe { cb(window, key_code, scan_code, action as i32, mods as i32) };
                }
            }
            InputEvent::Char { codepoint } => {
                if let Some(cb) = callbacks.char_cb {
                    // SAFETY: Callback pointer was registered by the JVM/LWJGL bridge.
                    unsafe { cb(window, codepoint) };
                }
            }
            InputEvent::MouseMove { x, y, .. } => {
                if let Some(cb) = callbacks.cursor_pos_cb {
                    // SAFETY: Callback pointer was registered by the JVM/LWJGL bridge.
                    unsafe { cb(window, x, y) };
                }
            }
            InputEvent::MouseButton {
                button,
                action,
                mods,
            } => {
                if let Some(cb) = callbacks.mouse_button_cb {
                    // SAFETY: Callback pointer was registered by the JVM/LWJGL bridge.
                    unsafe { cb(window, button, action as i32, mods as i32) };
                }
            }
            InputEvent::MouseScroll { x_offset, y_offset } => {
                if let Some(cb) = callbacks.scroll_cb {
                    // SAFETY: Callback pointer was registered by the JVM/LWJGL bridge.
                    unsafe { cb(window, x_offset, y_offset) };
                }
            }
            InputEvent::FramebufferResize { width, height } => {
                if let Some(cb) = callbacks.framebuffer_size_cb {
                    // SAFETY: Callback pointer was registered by the JVM/LWJGL bridge.
                    unsafe {
                        cb(
                            window,
                            width.min(i32::MAX as u32) as i32,
                            height.min(i32::MAX as u32) as i32,
                        )
                    };
                }
            }
            InputEvent::Touch { .. }
            | InputEvent::GamepadButton { .. }
            | InputEvent::GamepadAxis { .. } => {
                // Touch and gamepad events are consumed by the SaltOS overlay/controller
                // translator or mapped into virtual cursor/key events upstream.
            }
        }
    }
}

/// Magic header (`'SALT'`) for `SaltosCoreApiTable` cross-DSO handoff.
pub const SALTOS_CORE_API_MAGIC: u32 = 0x5341_4C54;
/// ABI version for `SaltosCoreApiTable`.
pub const SALTOS_CORE_API_VERSION: u32 = 1;

/// C-ABI function table published to `SALTOS_CORE_API_PTR` before JVM launch so
/// `libSDL3.so` (loaded by HotSpot in a separate Android linker namespace) can
/// bind directly to `libsaltos_core.so` without relying on `RTLD_DEFAULT`.
#[repr(C)]
pub struct SaltosCoreApiTable {
    pub magic: u32,
    pub version: u32,
    pub init: extern "C" fn() -> i32,
    pub terminate: extern "C" fn(),
    pub create_window: extern "C" fn(i32, i32) -> usize,
    pub destroy_window: extern "C" fn(usize),
    pub make_current: extern "C" fn(usize) -> i32,
    pub swap_buffers: extern "C" fn(usize) -> i32,
    pub swap_interval: extern "C" fn(i32),
    pub get_fb_size: unsafe extern "C" fn(usize, *mut i32, *mut i32),
    pub get_proc: unsafe extern "C" fn(*const c_char) -> *const c_void,
    pub poll_events: extern "C" fn(),
    pub acquire_vk_window: extern "C" fn() -> *mut c_void,
}

static SALTOS_CORE_API_TABLE: SaltosCoreApiTable = SaltosCoreApiTable {
    magic: SALTOS_CORE_API_MAGIC,
    version: SALTOS_CORE_API_VERSION,
    init: salt_glfw_init,
    terminate: salt_glfw_terminate,
    create_window: salt_glfw_create_window,
    destroy_window: salt_glfw_destroy_window,
    make_current: salt_glfw_make_context_current,
    swap_buffers: salt_glfw_swap_buffers,
    swap_interval: salt_glfw_swap_interval,
    get_fb_size: salt_glfw_get_framebuffer_size,
    get_proc: salt_glfw_get_proc_address,
    poll_events: salt_glfw_poll_events,
    acquire_vk_window: salt_acquire_vulkan_native_window,
};

/// Publishes the process-local address of `SALTOS_CORE_API_TABLE` to the
/// `SALTOS_CORE_API_PTR` environment variable prior to `JNI_CreateJavaVM`.
pub fn publish_core_api_table_env() {
    let addr = (&SALTOS_CORE_API_TABLE as *const SaltosCoreApiTable) as usize;
    std::env::set_var("SALTOS_CORE_API_PTR", format!("{addr:x}"));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ring_buffer_preserves_fifo_order_and_wraps() {
        let ring: LockFreeRingBuffer<u32, 4> = LockFreeRingBuffer::new();
        assert!(ring.push(10));
        assert!(ring.push(20));
        assert!(ring.push(30));
        assert!(ring.push(40));
        // Buffer is full; next push must drop cleanly without blocking.
        assert!(!ring.push(50));
        assert_eq!(ring.dropped_count(), 1);

        assert_eq!(ring.pop(), Some(10));
        assert_eq!(ring.pop(), Some(20));
        assert!(ring.push(60));
        assert!(ring.push(70));
        assert_eq!(ring.pop(), Some(30));
        assert_eq!(ring.pop(), Some(40));
        assert_eq!(ring.pop(), Some(60));
        assert_eq!(ring.pop(), Some(70));
        assert_eq!(ring.pop(), None);
    }

    #[test]
    fn input_mode_updates_and_resets_cleanly() {
        assert_eq!(salt_glfw_init(), 1);
        let win = salt_glfw_create_window(1280, 720);
        assert_ne!(win, 0);

        salt_glfw_set_input_mode(win, GLFW_CURSOR, GLFW_CURSOR_DISABLED);
        assert_eq!(salt_glfw_get_input_mode(win, GLFW_CURSOR), GLFW_CURSOR_DISABLED);

        salt_glfw_set_input_mode(win, GLFW_RAW_MOUSE_MOTION, 1);
        assert_eq!(salt_glfw_get_input_mode(win, GLFW_RAW_MOUSE_MOTION), 1);

        salt_glfw_terminate();
        assert_eq!(salt_glfw_get_input_mode(win, GLFW_CURSOR), GLFW_CURSOR_NORMAL);
        assert_eq!(salt_glfw_get_input_mode(win, GLFW_RAW_MOUSE_MOTION), 0);
    }
}
