// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

//! Clean-room versioned C-ABI (`SaltRendererPluginV1`) for external Dynamic
//! Extension Plugin renderers.
//!
//! SaltOS Launcher does not bundle third-party open-source renderers. External
//! renderers are loaded strictly at runtime via `dlopen` across this opaque,
//! versioned C-ABI boundary.

use std::ffi::{c_char, c_void, CStr, CString};
use std::mem;
use std::panic;
use std::path::Path;
use std::ptr;

use parking_lot::RwLock;
use thiserror::Error;

/// Current C-ABI major version for external renderer plugins.
pub const SALT_RENDERER_ABI_VERSION: u32 = 1;

/// Required C symbol exported by every compatible renderer plugin `.so`.
///
/// Signature:
/// `int32_t salt_renderer_plugin_init_v1(SaltRendererVTableV1 *out_vtable);`
pub const SALT_RENDERER_ENTRYPOINT_SYMBOL: &str = "salt_renderer_plugin_init_v1";

/// Bitflags describing graphics API and surface capabilities advertised by a plugin.
#[repr(transparent)]
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct RendererCapabilities(pub u64);

impl RendererCapabilities {
    pub const NONE: Self = Self(0);
    pub const GLES_2_0: Self = Self(1 << 0);
    pub const GLES_3_0: Self = Self(1 << 1);
    pub const GLES_3_2: Self = Self(1 << 2);
    pub const DESKTOP_GL_COMPAT: Self = Self(1 << 3);
    pub const DESKTOP_GL_CORE_3_3: Self = Self(1 << 4);
    pub const DESKTOP_GL_CORE_4_5: Self = Self(1 << 5);
    pub const VULKAN_1_1: Self = Self(1 << 6);
    pub const VULKAN_1_3: Self = Self(1 << 7);
    pub const EGL_SURFACE_HOOK: Self = Self(1 << 8);
    pub const SWAP_INTERVAL_CONTROL: Self = Self(1 << 9);
    pub const DEBUG_KHR_CALLBACK: Self = Self(1 << 10);

    #[inline]
    pub const fn bits(self) -> u64 {
        self.0
    }

    #[inline]
    pub const fn contains(self, other: Self) -> bool {
        (self.0 & other.0) == other.0
    }
}

/// Opaque renderer context handle owned by the loaded plugin.
#[repr(C)]
pub struct SaltRendererContext {
    _private: [u8; 0],
}

/// Static plugin metadata populated by `SaltRendererVTableV1::query_info`.
#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct SaltRendererInfoV1 {
    pub abi_version: u32,
    pub struct_size: u32,
    pub name: *const c_char,
    pub vendor: *const c_char,
    pub plugin_version: *const c_char,
    pub max_gl_major: u16,
    pub max_gl_minor: u16,
    pub max_gles_major: u16,
    pub max_gles_minor: u16,
    pub capabilities: u64,
}

impl Default for SaltRendererInfoV1 {
    fn default() -> Self {
        Self {
            abi_version: SALT_RENDERER_ABI_VERSION,
            struct_size: mem::size_of::<Self>() as u32,
            name: ptr::null(),
            vendor: ptr::null(),
            plugin_version: ptr::null(),
            max_gl_major: 0,
            max_gl_minor: 0,
            max_gles_major: 0,
            max_gles_minor: 0,
            capabilities: 0,
        }
    }
}

/// Host callback table passed into the plugin when creating a renderer context.
#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct SaltHostCallbacksV1 {
    pub abi_version: u32,
    pub struct_size: u32,
    pub log_fn: Option<unsafe extern "C" fn(level: i32, message: *const c_char)>,
}

/// Strict opaque C-ABI function table populated by `salt_renderer_plugin_init_v1`.
#[repr(C)]
#[derive(Clone, Copy)]
pub struct SaltRendererVTableV1 {
    pub abi_version: u32,
    pub struct_size: u32,
    pub query_info: Option<unsafe extern "C" fn(out_info: *mut SaltRendererInfoV1) -> i32>,
    pub create_context: Option<
        unsafe extern "C" fn(
            host: *const SaltHostCallbacksV1,
            out_ctx: *mut *mut SaltRendererContext,
        ) -> i32,
    >,
    pub destroy_context: Option<unsafe extern "C" fn(ctx: *mut SaltRendererContext)>,
    pub attach_surface: Option<
        unsafe extern "C" fn(
            ctx: *mut SaltRendererContext,
            native_window: *mut c_void,
            width: u32,
            height: u32,
        ) -> i32,
    >,
    pub resize_surface:
        Option<unsafe extern "C" fn(ctx: *mut SaltRendererContext, width: u32, height: u32) -> i32>,
    pub detach_surface: Option<unsafe extern "C" fn(ctx: *mut SaltRendererContext) -> i32>,
    pub make_current: Option<unsafe extern "C" fn(ctx: *mut SaltRendererContext) -> i32>,
    pub swap_buffers: Option<unsafe extern "C" fn(ctx: *mut SaltRendererContext) -> i32>,
    pub set_swap_interval:
        Option<unsafe extern "C" fn(ctx: *mut SaltRendererContext, interval: i32) -> i32>,
    pub get_proc_address: Option<
        unsafe extern "C" fn(
            ctx: *mut SaltRendererContext,
            proc_name: *const c_char,
        ) -> *const c_void,
    >,
}

impl Default for SaltRendererVTableV1 {
    fn default() -> Self {
        Self {
            abi_version: SALT_RENDERER_ABI_VERSION,
            struct_size: mem::size_of::<Self>() as u32,
            query_info: None,
            create_context: None,
            destroy_context: None,
            attach_surface: None,
            resize_surface: None,
            detach_surface: None,
            make_current: None,
            swap_buffers: None,
            set_swap_interval: None,
            get_proc_address: None,
        }
    }
}

/// Entrypoint function signature exported by compatible renderer plugins.
type PluginInitFnV1 = unsafe extern "C" fn(out_vtable: *mut SaltRendererVTableV1) -> i32;

/// Owned Rust representation of a loaded plugin's metadata and capabilities.
#[derive(Debug, Clone)]
pub struct RendererMetadata {
    pub name: String,
    pub vendor: String,
    pub plugin_version: String,
    pub max_gl_version: (u16, u16),
    pub max_gles_version: (u16, u16),
    pub capabilities: RendererCapabilities,
}

/// Errors produced when loading or invoking an external renderer plugin.
#[derive(Debug, Error)]
pub enum PluginAbiError {
    #[error("plugin path '{0}' is invalid or contains non-UTF-8 characters")]
    InvalidPath(String),

    #[error("failed to dlopen plugin '{path}': {reason}")]
    LibraryOpenFailed { path: String, reason: String },

    #[error("plugin missing required symbol '{symbol}': {reason}")]
    MissingEntrypoint { symbol: &'static str, reason: String },

    #[error("plugin init returned error code {0}")]
    InitFailed(i32),

    #[error("incompatible plugin ABI version: expected {expected}, got {actual}")]
    AbiVersionMismatch { expected: u32, actual: u32 },

    #[error("incompatible vtable size: expected {expected} bytes, got {actual} bytes")]
    StructSizeMismatch { expected: u32, actual: u32 },

    #[error("plugin vtable missing required function '{0}'")]
    MissingRequiredFunction(&'static str),

    #[error("plugin operation '{op}' failed with status code {code}")]
    OperationFailed { op: &'static str, code: i32 },
}

/// Safe Rust wrapper around a dynamically loaded `SaltRendererPluginV1` instance.
pub struct SaltRendererPluginV1 {
    dl_handle: *mut c_void,
    vtable: SaltRendererVTableV1,
    context: *mut SaltRendererContext,
    metadata: RendererMetadata,
}

// SAFETY: The plugin handle and context are guarded behind `RwLock` / single-owner
// access and the plugin contract requires thread-safe context management or
// render-thread-bound calls coordinated by `bridge_lwjgl`.
unsafe impl Send for SaltRendererPluginV1 {}
unsafe impl Sync for SaltRendererPluginV1 {}

impl SaltRendererPluginV1 {
    /// Loads and validates an external renderer plugin `.so` at `path`.
    pub fn load(path: &Path) -> Result<Self, PluginAbiError> {
        let path_str = path
            .to_str()
            .ok_or_else(|| PluginAbiError::InvalidPath(path.display().to_string()))?;
        let c_path = CString::new(path_str)
            .map_err(|_| PluginAbiError::InvalidPath(path_str.to_string()))?;

        // SAFETY: `c_path` is a valid NUL-terminated string. `RTLD_LOCAL` keeps
        // plugin internal symbols isolated from the host process.
        let dl_handle = unsafe { libc::dlopen(c_path.as_ptr(), libc::RTLD_NOW | libc::RTLD_LOCAL) };
        if dl_handle.is_null() {
            return Err(PluginAbiError::LibraryOpenFailed {
                path: path_str.to_string(),
                reason: last_dlerror(),
            });
        }

        let result = Self::initialize_from_handle(dl_handle);
        if result.is_err() {
            // SAFETY: `dl_handle` was successfully opened above and is not stored on error.
            unsafe {
                libc::dlclose(dl_handle);
            }
        }
        result
    }

    fn initialize_from_handle(dl_handle: *mut c_void) -> Result<Self, PluginAbiError> {
        let c_sym = CString::new(SALT_RENDERER_ENTRYPOINT_SYMBOL).expect("static symbol");
        // SAFETY: Clear stale `dlerror` state per POSIX before calling `dlsym`.
        unsafe {
            let _ = libc::dlerror();
        }
        // SAFETY: `dl_handle` is a valid `dlopen` handle.
        let raw_sym = unsafe { libc::dlsym(dl_handle, c_sym.as_ptr()) };
        if raw_sym.is_null() {
            return Err(PluginAbiError::MissingEntrypoint {
                symbol: SALT_RENDERER_ENTRYPOINT_SYMBOL,
                reason: last_dlerror(),
            });
        }

        // SAFETY: Entrypoint adheres to `PluginInitFnV1` per `SaltRendererPluginV1` spec.
        let init_fn: PluginInitFnV1 = unsafe { mem::transmute(raw_sym) };
        let mut vtable = SaltRendererVTableV1::default();

        // SAFETY: `vtable` is properly initialized with expected ABI version and struct size.
        let rc = unsafe { init_fn(&mut vtable) };
        if rc != 0 {
            return Err(PluginAbiError::InitFailed(rc));
        }

        validate_vtable(&vtable)?;

        let metadata = query_plugin_metadata(&vtable)?;
        let host_callbacks = SaltHostCallbacksV1 {
            abi_version: SALT_RENDERER_ABI_VERSION,
            struct_size: mem::size_of::<SaltHostCallbacksV1>() as u32,
            log_fn: Some(host_log_bridge),
        };

        let mut context: *mut SaltRendererContext = ptr::null_mut();
        let create_fn = vtable
            .create_context
            .ok_or(PluginAbiError::MissingRequiredFunction("create_context"))?;

        // SAFETY: `host_callbacks` and `context` pointers are valid for the duration of the call.
        let ctx_rc = unsafe { create_fn(&host_callbacks, &mut context) };
        if ctx_rc != 0 || context.is_null() {
            return Err(PluginAbiError::OperationFailed {
                op: "create_context",
                code: ctx_rc,
            });
        }

        Ok(Self {
            dl_handle,
            vtable,
            context,
            metadata,
        })
    }

    pub fn metadata(&self) -> &RendererMetadata {
        &self.metadata
    }

    pub fn attach_surface(
        &self,
        native_window: *mut c_void,
        width: u32,
        height: u32,
    ) -> Result<(), PluginAbiError> {
        let f = self
            .vtable
            .attach_surface
            .ok_or(PluginAbiError::MissingRequiredFunction("attach_surface"))?;
        // SAFETY: `self.context` is valid; `native_window` is provided by `bridge_lwjgl`.
        let rc = unsafe { f(self.context, native_window, width, height) };
        if rc == 0 {
            Ok(())
        } else {
            Err(PluginAbiError::OperationFailed {
                op: "attach_surface",
                code: rc,
            })
        }
    }

    pub fn resize_surface(&self, width: u32, height: u32) -> Result<(), PluginAbiError> {
        if let Some(f) = self.vtable.resize_surface {
            // SAFETY: `self.context` is valid.
            let rc = unsafe { f(self.context, width, height) };
            if rc != 0 {
                return Err(PluginAbiError::OperationFailed {
                    op: "resize_surface",
                    code: rc,
                });
            }
        }
        Ok(())
    }

    pub fn detach_surface(&self) -> Result<(), PluginAbiError> {
        if let Some(f) = self.vtable.detach_surface {
            // SAFETY: `self.context` is valid.
            let rc = unsafe { f(self.context) };
            if rc != 0 {
                return Err(PluginAbiError::OperationFailed {
                    op: "detach_surface",
                    code: rc,
                });
            }
        }
        Ok(())
    }

    pub fn make_current(&self) -> Result<(), PluginAbiError> {
        let f = self
            .vtable
            .make_current
            .ok_or(PluginAbiError::MissingRequiredFunction("make_current"))?;
        // SAFETY: `self.context` is valid.
        let rc = unsafe { f(self.context) };
        if rc == 0 {
            Ok(())
        } else {
            Err(PluginAbiError::OperationFailed {
                op: "make_current",
                code: rc,
            })
        }
    }

    pub fn swap_buffers(&self) -> Result<(), PluginAbiError> {
        let f = self
            .vtable
            .swap_buffers
            .ok_or(PluginAbiError::MissingRequiredFunction("swap_buffers"))?;
        // SAFETY: `self.context` is valid.
        let rc = unsafe { f(self.context) };
        if rc == 0 {
            Ok(())
        } else {
            Err(PluginAbiError::OperationFailed {
                op: "swap_buffers",
                code: rc,
            })
        }
    }

    pub fn set_swap_interval(&self, interval: i32) -> Result<(), PluginAbiError> {
        if let Some(f) = self.vtable.set_swap_interval {
            // SAFETY: `self.context` is valid.
            let rc = unsafe { f(self.context, interval) };
            if rc != 0 {
                return Err(PluginAbiError::OperationFailed {
                    op: "set_swap_interval",
                    code: rc,
                });
            }
        }
        Ok(())
    }

    pub fn get_proc_address(&self, proc_name: &CStr) -> *const c_void {
        match self.vtable.get_proc_address {
            Some(f) => {
                // SAFETY: `self.context` is valid and `proc_name` is NUL-terminated.
                unsafe { f(self.context, proc_name.as_ptr()) }
            }
            None => ptr::null(),
        }
    }
}

impl Drop for SaltRendererPluginV1 {
    fn drop(&mut self) {
        if !self.context.is_null() {
            if let Some(destroy_fn) = self.vtable.destroy_context {
                // SAFETY: `self.context` was created by `create_context` and not yet destroyed.
                unsafe {
                    destroy_fn(self.context);
                }
            }
            self.context = ptr::null_mut();
        }
        if !self.dl_handle.is_null() {
            // SAFETY: `self.dl_handle` was opened by `dlopen` and all plugin contexts are destroyed.
            unsafe {
                libc::dlclose(self.dl_handle);
            }
            self.dl_handle = ptr::null_mut();
        }
    }
}

fn validate_vtable(vtable: &SaltRendererVTableV1) -> Result<(), PluginAbiError> {
    if vtable.abi_version != SALT_RENDERER_ABI_VERSION {
        return Err(PluginAbiError::AbiVersionMismatch {
            expected: SALT_RENDERER_ABI_VERSION,
            actual: vtable.abi_version,
        });
    }
    let expected_size = mem::size_of::<SaltRendererVTableV1>() as u32;
    if vtable.struct_size != expected_size {
        return Err(PluginAbiError::StructSizeMismatch {
            expected: expected_size,
            actual: vtable.struct_size,
        });
    }
    if vtable.query_info.is_none() {
        return Err(PluginAbiError::MissingRequiredFunction("query_info"));
    }
    if vtable.create_context.is_none() {
        return Err(PluginAbiError::MissingRequiredFunction("create_context"));
    }
    if vtable.destroy_context.is_none() {
        return Err(PluginAbiError::MissingRequiredFunction("destroy_context"));
    }
    if vtable.attach_surface.is_none() {
        return Err(PluginAbiError::MissingRequiredFunction("attach_surface"));
    }
    if vtable.make_current.is_none() {
        return Err(PluginAbiError::MissingRequiredFunction("make_current"));
    }
    if vtable.swap_buffers.is_none() {
        return Err(PluginAbiError::MissingRequiredFunction("swap_buffers"));
    }
    if vtable.get_proc_address.is_none() {
        return Err(PluginAbiError::MissingRequiredFunction("get_proc_address"));
    }
    Ok(())
}

fn query_plugin_metadata(vtable: &SaltRendererVTableV1) -> Result<RendererMetadata, PluginAbiError> {
    let query_fn = vtable
        .query_info
        .ok_or(PluginAbiError::MissingRequiredFunction("query_info"))?;
    let mut info = SaltRendererInfoV1::default();
    // SAFETY: `info` is initialized with the expected ABI version and struct size.
    let rc = unsafe { query_fn(&mut info) };
    if rc != 0 {
        return Err(PluginAbiError::OperationFailed {
            op: "query_info",
            code: rc,
        });
    }
    if info.abi_version != SALT_RENDERER_ABI_VERSION {
        return Err(PluginAbiError::AbiVersionMismatch {
            expected: SALT_RENDERER_ABI_VERSION,
            actual: info.abi_version,
        });
    }
    let expected_info_size = mem::size_of::<SaltRendererInfoV1>() as u32;
    if info.struct_size != expected_info_size {
        return Err(PluginAbiError::StructSizeMismatch {
            expected: expected_info_size,
            actual: info.struct_size,
        });
    }

    Ok(RendererMetadata {
        name: cstr_or_unknown(info.name),
        vendor: cstr_or_unknown(info.vendor),
        plugin_version: cstr_or_unknown(info.plugin_version),
        max_gl_version: (info.max_gl_major, info.max_gl_minor),
        max_gles_version: (info.max_gles_major, info.max_gles_minor),
        capabilities: RendererCapabilities(info.capabilities),
    })
}

fn cstr_or_unknown(ptr: *const c_char) -> String {
    if ptr.is_null() {
        return "unknown".to_string();
    }
    // SAFETY: Plugin guarantees metadata strings are valid NUL-terminated static strings.
    unsafe { CStr::from_ptr(ptr) }
        .to_string_lossy()
        .into_owned()
}

unsafe extern "C" fn host_log_bridge(level: i32, message: *const c_char) {
    if message.is_null() {
        return;
    }
    // Guard against panics unwinding across the C FFI boundary into the external plugin.
    let _ = panic::catch_unwind(|| {
        // SAFETY: Caller passed a non-null NUL-terminated log string.
        let msg = unsafe { CStr::from_ptr(message) }.to_string_lossy();
        match level {
            0 => log::error!("[RendererPlugin] {msg}"),
            1 => log::warn!("[RendererPlugin] {msg}"),
            2 => log::info!("[RendererPlugin] {msg}"),
            _ => log::debug!("[RendererPlugin] {msg}"),
        }
    });
}

fn last_dlerror() -> String {
    // SAFETY: `dlerror` returns NULL or a NUL-terminated error string.
    let err_ptr = unsafe { libc::dlerror() };
    if err_ptr.is_null() {
        return "unknown dynamic linker error".to_string();
    }
    // SAFETY: Non-null NUL-terminated string per POSIX.
    unsafe { CStr::from_ptr(err_ptr) }
        .to_string_lossy()
        .into_owned()
}

/// Global active renderer plugin slot accessed by `NativeBridge` and `bridge_lwjgl`.
static ACTIVE_PLUGIN: RwLock<Option<SaltRendererPluginV1>> = RwLock::new(None);

/// Loads and activates a renderer plugin, replacing any previously loaded plugin.
pub fn load_active_renderer(path: &Path) -> Result<RendererMetadata, PluginAbiError> {
    let plugin = SaltRendererPluginV1::load(path)?;
    let meta = plugin.metadata().clone();
    let mut guard = ACTIVE_PLUGIN.write();
    *guard = Some(plugin);
    Ok(meta)
}

/// Unloads the currently active renderer plugin, if present.
pub fn unload_active_renderer() {
    let mut guard = ACTIVE_PLUGIN.write();
    *guard = None;
}

/// Executes a closure with read access to the currently active renderer plugin.
pub fn with_active_renderer<R>(f: impl FnOnce(&SaltRendererPluginV1) -> R) -> Option<R> {
    let guard = ACTIVE_PLUGIN.read();
    guard.as_ref().map(f)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_mismatched_abi_version() {
        let mut vt = SaltRendererVTableV1::default();
        vt.abi_version = 99;
        assert!(matches!(
            validate_vtable(&vt),
            Err(PluginAbiError::AbiVersionMismatch {
                expected: 1,
                actual: 99
            })
        ));
    }

    #[test]
    fn capability_flags_compose_correctly() {
        let caps = RendererCapabilities(
            RendererCapabilities::GLES_3_2.bits()
                | RendererCapabilities::VULKAN_1_3.bits()
                | RendererCapabilities::EGL_SURFACE_HOOK.bits(),
        );
        assert!(caps.contains(RendererCapabilities::GLES_3_2));
        assert!(caps.contains(RendererCapabilities::VULKAN_1_3));
        assert!(!caps.contains(RendererCapabilities::DESKTOP_GL_CORE_4_5));
    }
}
