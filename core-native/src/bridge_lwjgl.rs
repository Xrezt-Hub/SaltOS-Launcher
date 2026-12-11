// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

//! Clean-room LWJGL 3 / GLFW-compatible native Android bridge skeleton.
//!
//! Responsibilities:
//! - Manages `ANativeWindow` surface binding and lifecycle reference counting.
//! - Coordinates EGL display / surface / context lifecycle hooks (delegating to
//!   the active `SaltRendererPluginV1` when loaded, with a clean fallback hook).
//! - Provides a thread-safe bounded ring buffer for low-latency touch, keyboard,
//!   mouse, and gamepad input events between Android UI/input threads and the
//!   game render/input thread without producer-consumer lock contention.

use std::cell::UnsafeCell;
use std::ffi::{c_char, c_void, CStr};
use std::mem::MaybeUninit;
use std::ptr;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};

use parking_lot::Mutex;
use thiserror::Error;

use crate::plugin_abi;

/// Capacity of the global input event ring buffer (must be power of two).
pub const INPUT_RING_CAPACITY: usize = 1024;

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

/// Unified input event stored in the input ring buffer.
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

/// GLFW-compatible C callback signatures registered by the LWJGL Java layer.
pub type KeyCallbackFn =
    unsafe extern "C" fn(window: usize, key: i32, scancode: i32, action: i32, mods: i32);
pub type CharCallbackFn = unsafe extern "C" fn(window: usize, codepoint: u32);
pub type CursorPosCallbackFn = unsafe extern "C" fn(window: usize, xpos: f64, ypos: f64);
pub type MouseButtonCallbackFn =
    unsafe extern "C" fn(window: usize, button: i32, action: i32, mods: i32);
pub type ScrollCallbackFn = unsafe extern "C" fn(window: usize, xoffset: f64, yoffset: f64);

#[derive(Default, Clone, Copy)]
struct CallbackTable {
    key_cb: Option<KeyCallbackFn>,
    char_cb: Option<CharCallbackFn>,
    cursor_pos_cb: Option<CursorPosCallbackFn>,
    mouse_button_cb: Option<MouseButtonCallbackFn>,
    scroll_cb: Option<ScrollCallbackFn>,
}

struct BridgeState {
    initialized: bool,
    window_handle: usize,
    surface: SurfaceBinding,
    egl: EglState,
    callbacks: CallbackTable,
}

impl Default for BridgeState {
    fn default() -> Self {
        Self {
            initialized: false,
            window_handle: 0,
            surface: SurfaceBinding::default(),
            egl: EglState::default(),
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
    callbacks: CallbackTable {
        key_cb: None,
        char_cb: None,
        cursor_pos_cb: None,
        mouse_button_cb: None,
        scroll_cb: None,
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

    if let Some(res) =
        plugin_abi::with_active_renderer(|plugin| plugin.attach_surface(native_window, width, height))
    {
        if let Err(err) = res {
            release_window_locked(&mut state);
            state.egl.phase = EglLifecyclePhase::DisplayInitialized;
            return Err(BridgeError::RendererPluginFailed(err.to_string()));
        }
    }

    Ok(())
}

/// Updates the active surface dimensions and notifies the active renderer plugin.
pub fn resize_native_window(width: u32, height: u32) -> Result<(), BridgeError> {
    if width == 0 || height == 0 {
        return Err(BridgeError::InvalidDimensions { width, height });
    }

    let mut state = BRIDGE_STATE.lock();
    state.surface.width = width;
    state.surface.height = height;

    if let Some(res) = plugin_abi::with_active_renderer(|plugin| plugin.resize_surface(width, height))
    {
        res.map_err(|e| BridgeError::RendererPluginFailed(e.to_string()))?;
    }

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

// ---------------------------------------------------------------------------
// Clean-room LWJGL 3 / GLFW-compatible C-ABI exports
// ---------------------------------------------------------------------------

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
        state.egl.phase = EglLifecyclePhase::SurfaceBound;
        return 1;
    }
    match plugin_abi::with_active_renderer(|plugin| plugin.make_current()) {
        Some(Ok(())) => {
            state.egl.phase = EglLifecyclePhase::ContextCurrent;
            1
        }
        Some(Err(err)) => {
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

/// Drains all queued input events from the ring buffer and dispatches
/// them to the registered GLFW-compatible callbacks.
#[no_mangle]
pub extern "C" fn salt_glfw_poll_events() {
    let (window, callbacks) = {
        let state = BRIDGE_STATE.lock();
        (state.window_handle, state.callbacks)
    };

    while let Some(event) = INPUT_RING.pop() {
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
            InputEvent::Touch { .. }
            | InputEvent::GamepadButton { .. }
            | InputEvent::GamepadAxis { .. } => {
                // Touch and gamepad events are consumed by the SaltOS overlay/controller
                // translator or mapped into virtual cursor/key events upstream.
            }
        }
    }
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
}
