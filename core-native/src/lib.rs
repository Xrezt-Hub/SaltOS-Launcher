// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

//! SaltOS Launcher (`com.saltos.launcher`) — Clean-Room Native Core (`libsaltos_core.so`).
//!
//! This crate provides:
//! - The 1-to-1 Android JNI bridge (`com.saltos.launcher.nativebridge.NativeBridge`),
//! - The in-process game JVM GLFW/EGL JNI bridge (`com.saltos.lwjgl.SaltGlfwBridge`),
//! - The SELinux-compliant in-process JVM loader,
//! - The versioned C-ABI external renderer plugin host (`SaltRendererPluginV1`), and
//! - The LWJGL 3 / GLFW-compatible Android surface, EGL, and bounded input bridge.

#![deny(unsafe_op_in_unsafe_fn)]

pub mod bridge_lwjgl;
pub mod jvm_loader;
pub mod plugin_abi;

use std::ffi::c_void;
use std::panic::{self, AssertUnwindSafe};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};

use jni::objects::{JClass, JIntArray, JObject, JObjectArray, JString};
use jni::sys::{jboolean, jfloat, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::bridge_lwjgl::{self as bridge, InputEvent, KeyAction, TouchAction};
use crate::jvm_loader::{self as jvm, JvmLaunchConfig};
use crate::plugin_abi::{self as plugin, PluginAbiError, SALT_RENDERER_ABI_VERSION};

const CORE_VERSION: &str = env!("CARGO_PKG_VERSION");

/// Status codes mirrored 1-to-1 with `com.saltos.launcher.nativebridge.NativeStatus`.
const STATUS_OK: jint = 0;
const STATUS_ERR_INVALID_ARG: jint = -1;
const STATUS_ERR_NOT_INITIALIZED: jint = -2;
const STATUS_ERR_PLUGIN_LOAD_FAILED: jint = -3;
const STATUS_ERR_PLUGIN_ABI_MISMATCH: jint = -4;
const STATUS_ERR_JVM_LOAD_FAILED: jint = -5;
const STATUS_ERR_SURFACE_ERROR: jint = -6;
const STATUS_ERR_INPUT_QUEUE_FULL: jint = -8;
const STATUS_ERR_INTERNAL: jint = -99;

/// Input event type discriminants mirrored 1-to-1 with `InputEventType`.
const INPUT_TYPE_KEY: jint = 1;
const INPUT_TYPE_TOUCH: jint = 2;
const INPUT_TYPE_MOUSE_MOVE: jint = 3;
const INPUT_TYPE_MOUSE_BUTTON: jint = 4;
const INPUT_TYPE_SCROLL: jint = 5;
const INPUT_TYPE_GAMEPAD_AXIS: jint = 6;
const INPUT_TYPE_GAMEPAD_BUTTON: jint = 7;

static CORE_INITIALIZED: AtomicBool = AtomicBool::new(false);

/// Executes a status-returning JNI handler inside `catch_unwind` so a Rust panic
/// never unwinds across the `extern "system"` FFI boundary into ART.
///
/// Errors are logged via `log::error!` and returned as deterministic `NativeStatus`
/// codes without leaving pending JNI exceptions that would bypass Kotlin status handling.
fn jni_status_guard<'local, F>(env: &mut JNIEnv<'local>, f: F) -> jint
where
    F: FnOnce(&mut JNIEnv<'local>) -> Result<jint, (jint, String)>,
{
    match panic::catch_unwind(AssertUnwindSafe(|| f(env))) {
        Ok(Ok(code)) => code,
        Ok(Err((code, msg))) => {
            log::error!("SaltOS native error ({code}): {msg}");
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
            code
        }
        Err(_) => {
            log::error!("SaltOS native core encountered an unexpected panic");
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
            STATUS_ERR_INTERNAL
        }
    }
}

/// Generic panic-and-exception guard for `com.saltos.lwjgl.SaltGlfwBridge` JNI entry points.
fn jni_bridge_guard<'local, T, F>(env: &mut JNIEnv<'local>, default: T, f: F) -> T
where
    F: FnOnce(&mut JNIEnv<'local>) -> Result<T, String>,
{
    match panic::catch_unwind(AssertUnwindSafe(|| f(env))) {
        Ok(Ok(value)) => value,
        Ok(Err(msg)) => {
            log::error!("SaltOS LWJGL bridge JNI error: {msg}");
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
            default
        }
        Err(_) => {
            log::error!("SaltOS LWJGL bridge encountered an unexpected panic");
            if env.exception_check().unwrap_or(false) {
                let _ = env.exception_clear();
            }
            default
        }
    }
}

fn jstring_to_rust(env: &mut JNIEnv, input: &JString) -> Result<String, (jint, String)> {
    if input.is_null() {
        return Err((
            STATUS_ERR_INVALID_ARG,
            "Unexpected null Java string".to_string(),
        ));
    }
    env.get_string(input)
        .map(|s| s.into())
        .map_err(|e| (STATUS_ERR_INVALID_ARG, format!("Failed to read Java string: {e}")))
}

fn jstring_array_to_vec(
    env: &mut JNIEnv,
    array: &JObjectArray,
) -> Result<Vec<String>, (jint, String)> {
    if array.is_null() {
        return Ok(Vec::new());
    }
    let len = env
        .get_array_length(array)
        .map_err(|e| (STATUS_ERR_INVALID_ARG, format!("Failed to read Java array length: {e}")))?;
    let mut out = Vec::with_capacity(len.max(0) as usize);
    for idx in 0..len {
        let elem = env.get_object_array_element(array, idx).map_err(|e| {
            (
                STATUS_ERR_INVALID_ARG,
                format!("Failed to read Java array element {idx}: {e}"),
            )
        })?;
        let jstr = JString::from(elem);
        let converted = jstring_to_rust(env, &jstr);
        // Release each local reference immediately to avoid ART local ref table overflow.
        let _ = env.delete_local_ref(jstr);
        out.push(converted?);
    }
    Ok(out)
}

/// Initializes native logging and core bridge state.
///
/// Kotlin signature: `external fun initCore(configJson: String): Int`
#[no_mangle]
pub extern "system" fn Java_com_saltos_launcher_nativebridge_NativeBridge_initCore(
    mut env: JNIEnv,
    _class: JClass,
    config_json: JString,
) -> jint {
    jni_status_guard(&mut env, |env| {
        let cfg_str = jstring_to_rust(env, &config_json)?;

        #[cfg(target_os = "android")]
        {
            android_logger::init_once(
                android_logger::Config::default()
                    .with_max_level(log::LevelFilter::Info)
                    .with_tag("SaltOSCore"),
            );
        }

        let _ = bridge::salt_glfw_init();
        CORE_INITIALIZED.store(true, Ordering::Release);

        log::info!(
            "SaltOS Core v{CORE_VERSION} initialized (Renderer ABI v{SALT_RENDERER_ABI_VERSION}, config={} bytes)",
            cfg_str.len()
        );
        Ok(STATUS_OK)
    })
}

/// Returns the SaltOS native core semantic version string.
///
/// Kotlin signature: `external fun getCoreVersion(): String`
#[no_mangle]
pub extern "system" fn Java_com_saltos_launcher_nativebridge_NativeBridge_getCoreVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    match panic::catch_unwind(AssertUnwindSafe(|| {
        env.new_string(CORE_VERSION)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })) {
        Ok(ptr) => ptr,
        Err(_) => std::ptr::null_mut(),
    }
}

/// Returns the supported `SaltRendererPluginV1` C-ABI version constant.
///
/// Kotlin signature: `external fun getCoreAbiVersion(): Int`
#[no_mangle]
pub extern "system" fn Java_com_saltos_launcher_nativebridge_NativeBridge_getCoreAbiVersion(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    SALT_RENDERER_ABI_VERSION as jint
}

/// Dynamically loads an external renderer plugin `.so` implementing `SaltRendererPluginV1`
/// and verifies that `expected_abi_version` matches `SALT_RENDERER_ABI_VERSION`.
///
/// Kotlin signature: `external fun loadRendererPlugin(pluginPath: String, expectedAbiVersion: Int): Int`
#[no_mangle]
pub extern "system" fn Java_com_saltos_launcher_nativebridge_NativeBridge_loadRendererPlugin(
    mut env: JNIEnv,
    _class: JClass,
    plugin_path: JString,
    expected_abi_version: jint,
) -> jint {
    jni_status_guard(&mut env, |env| {
        if expected_abi_version <= 0 || (expected_abi_version as u32) != SALT_RENDERER_ABI_VERSION {
            return Err((
                STATUS_ERR_PLUGIN_ABI_MISMATCH,
                format!(
                    "Requested ABI v{expected_abi_version} does not match core ABI v{SALT_RENDERER_ABI_VERSION}"
                ),
            ));
        }

        let path = PathBuf::from(jstring_to_rust(env, &plugin_path)?);
        let metadata = plugin::load_active_renderer(&path).map_err(|err| {
            let code = match err {
                PluginAbiError::AbiVersionMismatch { .. } => STATUS_ERR_PLUGIN_ABI_MISMATCH,
                PluginAbiError::InvalidPath(_) => STATUS_ERR_INVALID_ARG,
                _ => STATUS_ERR_PLUGIN_LOAD_FAILED,
            };
            (code, err.to_string())
        })?;

        log::info!(
            "Loaded renderer plugin '{}' v{} by {} (caps=0x{:016x})",
            metadata.name,
            metadata.plugin_version,
            metadata.vendor,
            metadata.capabilities.bits()
        );
        Ok(STATUS_OK)
    })
}

/// Unloads the currently active external renderer plugin, if any.
///
/// Kotlin signature: `external fun unloadRendererPlugin(): Int`
#[no_mangle]
pub extern "system" fn Java_com_saltos_launcher_nativebridge_NativeBridge_unloadRendererPlugin(
    mut env: JNIEnv,
    _class: JClass,
) -> jint {
    jni_status_guard(&mut env, |_| {
        plugin::unload_active_renderer();
        Ok(STATUS_OK)
    })
}

/// Launches a runtime-downloaded JVM in-process via `dlopen` + `JNI_CreateJavaVM`.
///
/// Kotlin signature:
/// `external fun launchJvm(libJvmPath: String, libraryPaths: Array<String>, jvmArgs: Array<String>, mainClass: String, gameArgs: Array<String>, workingDir: String): Int`
#[no_mangle]
pub extern "system" fn Java_com_saltos_launcher_nativebridge_NativeBridge_launchJvm(
    mut env: JNIEnv,
    _class: JClass,
    lib_jvm_path: JString,
    library_paths: JObjectArray,
    jvm_args: JObjectArray,
    main_class: JString,
    game_args: JObjectArray,
    working_dir: JString,
) -> jint {
    jni_status_guard(&mut env, |env| {
        if !CORE_INITIALIZED.load(Ordering::Acquire) {
            return Err((
                STATUS_ERR_NOT_INITIALIZED,
                "Native core must be initialized before launchJvm".to_string(),
            ));
        }

        let libjvm_path = PathBuf::from(jstring_to_rust(env, &lib_jvm_path)?);
        let library_search_paths: Vec<PathBuf> = jstring_array_to_vec(env, &library_paths)?
            .into_iter()
            .map(PathBuf::from)
            .collect();
        let jvm_options = jstring_array_to_vec(env, &jvm_args)?;
        let main_class_str = jstring_to_rust(env, &main_class)?;
        let app_args = jstring_array_to_vec(env, &game_args)?;
        let working_dir_str = if working_dir.is_null() {
            String::new()
        } else {
            jstring_to_rust(env, &working_dir)?
        };
        let working_dir_opt = if working_dir_str.is_empty() {
            None
        } else {
            Some(PathBuf::from(working_dir_str))
        };

        bridge_lwjgl::publish_core_api_table_env();

        let config = JvmLaunchConfig {
            libjvm_path,
            library_search_paths,
            jvm_options,
            main_class: main_class_str,
            app_args,
            working_dir: working_dir_opt,
            ignore_unrecognized_options: true,
        };

        jvm::launch_in_process_jvm(&config)
            .map_err(|e| (STATUS_ERR_JVM_LOAD_FAILED, e.to_string()))?;
        Ok(STATUS_OK)
    })
}

/// Binds, resizes, or detaches an Android `android.view.Surface` in the native LWJGL/EGL bridge.
///
/// Passing `surface = null` detaches and releases the active `ANativeWindow`.
///
/// Kotlin signature: `external fun onSurfaceChanged(surface: Surface?, width: Int, height: Int, dpi: Float): Int`
#[no_mangle]
pub extern "system" fn Java_com_saltos_launcher_nativebridge_NativeBridge_onSurfaceChanged(
    mut env: JNIEnv,
    _class: JClass,
    surface: JObject,
    width: jint,
    height: jint,
    dpi: jfloat,
) -> jint {
    jni_status_guard(&mut env, |env| {
        if !CORE_INITIALIZED.load(Ordering::Acquire) {
            return Err((
                STATUS_ERR_NOT_INITIALIZED,
                "Native core must be initialized before onSurfaceChanged".to_string(),
            ));
        }

        if surface.is_null() {
            bridge::detach_native_window();
            return Ok(STATUS_OK);
        }

        // Validate dimensions BEFORE acquiring ANativeWindow to prevent NDK ref leaks.
        let w = u32::try_from(width)
            .ok()
            .filter(|&v| v > 0)
            .ok_or_else(|| (STATUS_ERR_INVALID_ARG, format!("Invalid surface width: {width}")))?;
        let h = u32::try_from(height)
            .ok()
            .filter(|&v| v > 0)
            .ok_or_else(|| (STATUS_ERR_INVALID_ARG, format!("Invalid surface height: {height}")))?;

        #[cfg(target_os = "android")]
        let window_ptr: *mut c_void = {
            // SAFETY: `env.get_raw()` and `surface.as_raw()` are valid JNI pointers
            // for the duration of this call; `ANativeWindow_fromSurface` acquires a
            // native reference owned by `bridge_lwjgl` until `detach_native_window`.
            let raw = unsafe { ndk_sys::ANativeWindow_fromSurface(env.get_raw().cast(), surface.as_raw().cast()) };
            if raw.is_null() {
                return Err((
                    STATUS_ERR_SURFACE_ERROR,
                    "ANativeWindow_fromSurface returned null".to_string(),
                ));
            }
            raw.cast::<c_void>()
        };

        #[cfg(not(target_os = "android"))]
        let window_ptr: *mut c_void = {
            let _ = env;
            surface.as_raw().cast::<c_void>()
        };

        bridge::attach_native_window(window_ptr, w, h, dpi)
            .map_err(|e| (STATUS_ERR_SURFACE_ERROR, e.to_string()))?;
        Ok(STATUS_OK)
    })
}

/// Enqueues a unified input event into the bounded native input ring buffer.
///
/// Kotlin signature:
/// `external fun pushInputEvent(eventType: Int, code: Int, x: Float, y: Float, action: Int, timestampNanos: Long): Int`
#[no_mangle]
pub extern "system" fn Java_com_saltos_launcher_nativebridge_NativeBridge_pushInputEvent(
    _env: JNIEnv,
    _class: JClass,
    event_type: jint,
    code: jint,
    x: jfloat,
    y: jfloat,
    action: jint,
    _timestamp_nanos: jlong,
) -> jint {
    if !CORE_INITIALIZED.load(Ordering::Acquire) {
        return STATUS_ERR_NOT_INITIALIZED;
    }

    let event = match event_type {
        INPUT_TYPE_KEY => InputEvent::Key {
            key_code: code,
            scan_code: 0,
            action: KeyAction::from_raw(action),
            mods: 0,
        },
        INPUT_TYPE_TOUCH => InputEvent::Touch {
            pointer_id: code,
            action: TouchAction::from_raw(action),
            x,
            y,
            pressure: 1.0,
        },
        INPUT_TYPE_MOUSE_MOVE => InputEvent::MouseMove {
            x: x as f64,
            y: y as f64,
            dx: 0.0,
            dy: 0.0,
        },
        INPUT_TYPE_MOUSE_BUTTON => InputEvent::MouseButton {
            button: code,
            action: KeyAction::from_raw(action),
            mods: 0,
        },
        INPUT_TYPE_SCROLL => InputEvent::MouseScroll {
            x_offset: x as f64,
            y_offset: y as f64,
        },
        INPUT_TYPE_GAMEPAD_AXIS => InputEvent::GamepadAxis {
            gamepad_id: action.max(0) as u8,
            axis: code.max(0) as u8,
            value: x,
        },
        INPUT_TYPE_GAMEPAD_BUTTON => InputEvent::GamepadButton {
            gamepad_id: 0,
            button: code.max(0) as u8,
            pressed: action != 0,
        },
        _ => return STATUS_ERR_INVALID_ARG,
    };

    if bridge::push_input_event(event) {
        STATUS_OK
    } else {
        STATUS_ERR_INPUT_QUEUE_FULL
    }
}

/// Gracefully tears down active surfaces, LWJGL bridge state, and external renderer plugins.
///
/// Kotlin signature: `external fun shutdownCore(): Int`
#[no_mangle]
pub extern "system" fn Java_com_saltos_launcher_nativebridge_NativeBridge_shutdownCore(
    mut env: JNIEnv,
    _class: JClass,
) -> jint {
    jni_status_guard(&mut env, |_| {
        bridge::salt_glfw_terminate();
        plugin::unload_active_renderer();
        CORE_INITIALIZED.store(false, Ordering::Release);
        log::info!("SaltOS Core shut down cleanly");
        Ok(STATUS_OK)
    })
}

// ===========================================================================
// Clean-Room Game JVM LWJGL / GLFW JNI Bridge (`com.saltos.lwjgl.SaltGlfwBridge`)
// ===========================================================================

/// Java signature: `public static native boolean saltGlfwInit()`
#[no_mangle]
pub extern "system" fn Java_com_saltos_lwjgl_SaltGlfwBridge_saltGlfwInit(
    mut env: JNIEnv,
    _class: JClass,
) -> jboolean {
    jni_bridge_guard(&mut env, JNI_FALSE, |_| {
        Ok(if bridge::salt_glfw_init() != 0 {
            JNI_TRUE
        } else {
            JNI_FALSE
        })
    })
}

/// Java signature: `public static native void saltGlfwTerminate()`
#[no_mangle]
pub extern "system" fn Java_com_saltos_lwjgl_SaltGlfwBridge_saltGlfwTerminate(
    mut env: JNIEnv,
    _class: JClass,
) {
    jni_bridge_guard(&mut env, (), |_| {
        bridge::salt_glfw_terminate();
        Ok(())
    });
}

/// Java signature: `public static native long saltGlfwCreateWindow(int width, int height, String title)`
#[no_mangle]
pub extern "system" fn Java_com_saltos_lwjgl_SaltGlfwBridge_saltGlfwCreateWindow(
    mut env: JNIEnv,
    _class: JClass,
    width: jint,
    height: jint,
    title: JString,
) -> jlong {
    jni_bridge_guard(&mut env, 0, |env| {
        if !title.is_null() {
            if let Ok(java_title) = env.get_string(&title) {
                let title_str: String = java_title.into();
                log::debug!("saltGlfwCreateWindow({width}x{height}, title='{title_str}')");
            }
        }
        Ok(bridge::salt_glfw_create_window(width, height) as jlong)
    })
}

/// Java signature: `public static native void saltGlfwDestroyWindow(long window)`
#[no_mangle]
pub extern "system" fn Java_com_saltos_lwjgl_SaltGlfwBridge_saltGlfwDestroyWindow(
    mut env: JNIEnv,
    _class: JClass,
    window: jlong,
) {
    jni_bridge_guard(&mut env, (), |_| {
        bridge::salt_glfw_destroy_window(window as usize);
        Ok(())
    });
}

/// Java signature: `public static native boolean saltGlfwMakeContextCurrent(long window)`
#[no_mangle]
pub extern "system" fn Java_com_saltos_lwjgl_SaltGlfwBridge_saltGlfwMakeContextCurrent(
    mut env: JNIEnv,
    _class: JClass,
    window: jlong,
) -> jboolean {
    jni_bridge_guard(&mut env, JNI_FALSE, |_| {
        Ok(if bridge::salt_glfw_make_context_current(window as usize) != 0 {
            JNI_TRUE
        } else {
            JNI_FALSE
        })
    })
}

/// Java signature: `public static native boolean saltGlfwSwapBuffers(long window)`
#[no_mangle]
pub extern "system" fn Java_com_saltos_lwjgl_SaltGlfwBridge_saltGlfwSwapBuffers(
    mut env: JNIEnv,
    _class: JClass,
    window: jlong,
) -> jboolean {
    jni_bridge_guard(&mut env, JNI_FALSE, |_| {
        Ok(if bridge::salt_glfw_swap_buffers(window as usize) != 0 {
            JNI_TRUE
        } else {
            JNI_FALSE
        })
    })
}

/// Java signature: `public static native void saltGlfwSwapInterval(int interval)`
#[no_mangle]
pub extern "system" fn Java_com_saltos_lwjgl_SaltGlfwBridge_saltGlfwSwapInterval(
    mut env: JNIEnv,
    _class: JClass,
    interval: jint,
) {
    jni_bridge_guard(&mut env, (), |_| {
        bridge::salt_glfw_swap_interval(interval);
        Ok(())
    });
}

/// Java signature: `public static native void saltGlfwGetFramebufferSize(long window, int[] outSize)`
#[no_mangle]
pub extern "system" fn Java_com_saltos_lwjgl_SaltGlfwBridge_saltGlfwGetFramebufferSize(
    mut env: JNIEnv,
    _class: JClass,
    _window: jlong,
    out_size: JIntArray,
) {
    jni_bridge_guard(&mut env, (), |env| {
        if out_size.is_null() {
            return Ok(());
        }
        let len = env
            .get_array_length(&out_size)
            .map_err(|e| format!("Failed to read outSize length: {e}"))?;
        if len < 2 {
            return Err(format!("outSize array length {len} is less than 2"));
        }
        let (w, h) = bridge::current_framebuffer_size();
        let dims: [jint; 2] = [
            w.min(i32::MAX as u32) as jint,
            h.min(i32::MAX as u32) as jint,
        ];
        env.set_int_array_region(&out_size, 0, &dims)
            .map_err(|e| format!("Failed to write framebuffer dimensions: {e}"))?;
        Ok(())
    });
}

/// Java signature: `public static native void saltGlfwSetInputMode(long window, int mode, int value)`
#[no_mangle]
pub extern "system" fn Java_com_saltos_lwjgl_SaltGlfwBridge_saltGlfwSetInputMode(
    mut env: JNIEnv,
    _class: JClass,
    window: jlong,
    mode: jint,
    value: jint,
) {
    jni_bridge_guard(&mut env, (), |_| {
        bridge::salt_glfw_set_input_mode(window as usize, mode, value);
        Ok(())
    });
}

/// Java signature: `public static native int saltGlfwPollEvents(long window, SaltInputListener listener)`
#[no_mangle]
pub extern "system" fn Java_com_saltos_lwjgl_SaltGlfwBridge_saltGlfwPollEvents<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    window: jlong,
    listener: JObject<'local>,
) -> jint {
    jni_bridge_guard(&mut env, 0, |env| {
        bridge::drain_events_to_jni_listener(env, window, &listener)
            .map_err(|e| format!("saltGlfwPollEvents dispatch failed: {e}"))
    })
}

/// Java signature: `public static native long saltGetProcAddress(String procName)`
#[no_mangle]
pub extern "system" fn Java_com_saltos_lwjgl_SaltGlfwBridge_saltGetProcAddress(
    mut env: JNIEnv,
    _class: JClass,
    proc_name: JString,
) -> jlong {
    jni_bridge_guard(&mut env, 0, |env| {
        if proc_name.is_null() {
            return Ok(0);
        }
        let name: String = env
            .get_string(&proc_name)
            .map(|s| s.into())
            .map_err(|e| format!("Failed to read procName string: {e}"))?;
        let ptr = bridge::get_proc_address_by_name(&name);
        Ok(ptr as usize as jlong)
    })
}
