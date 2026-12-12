// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

//! Clean-room in-process JVM loader for Android 10–17 SELinux compliance.
//!
//! Modern Android SELinux policy forbids `execve` on runtime-downloaded
//! binaries stored in app-writable directories (`W^X` enforcement). Instead of
//! spawning a `java` subprocess, SaltOS Launcher loads the runtime-downloaded
//! `libjvm.so` into the current game process via `dlopen` and boots the JVM
//! through `JNI_CreateJavaVM`.

use std::ffi::{c_char, c_void, CStr, CString};
use std::fs::OpenOptions;
use std::io::Write;
#[cfg(unix)]
use std::os::unix::io::AsRawFd;
use std::path::{Path, PathBuf};
use std::ptr;
use std::sync::atomic::{AtomicBool, Ordering};

use jni::objects::{JObject, JString, JValue};
use jni::sys::{jint, JavaVM, JavaVMInitArgs, JavaVMOption, JNIEnv as RawJNIEnv, JNI_OK, JNI_VERSION_1_8};
use jni::JNIEnv;
use parking_lot::Mutex;
use thiserror::Error;

/// Guards process-wide environment variable and working directory mutations.
/// Must only be invoked inside the dedicated `:game` process before JVM threads start.
static ENV_MUTATION_LOCK: Mutex<()> = Mutex::new(());

/// Ensures only one embedded JVM instance is active per process.
static JVM_ACTIVE: AtomicBool = AtomicBool::new(false);

/// C function signature of `JNI_CreateJavaVM` exported by `libjvm.so`.
type CreateJavaVmFn =
    unsafe extern "C" fn(pvm: *mut *mut JavaVM, penv: *mut *mut c_void, args: *mut c_void) -> jint;

/// Errors produced during in-process JVM loading and execution.
#[derive(Debug, Error)]
pub enum JvmLoaderError {
    #[error("invalid path '{path}': {reason}")]
    InvalidPath { path: String, reason: String },

    #[error("argument contains an interior NUL byte")]
    NullByteInArgument,

    #[error("argument count exceeds JNI jint capacity")]
    TooManyArguments,

    #[error("failed to update process environment ({var}): {reason}")]
    EnvironmentSetupFailed { var: &'static str, reason: String },

    #[error("an in-process JVM instance is already active in this process")]
    AlreadyRunning,

    #[error("dlopen failed for '{path}': {reason}")]
    LibraryLoadFailed { path: String, reason: String },

    #[error("dlsym failed for symbol '{symbol}': {reason}")]
    SymbolNotFound { symbol: &'static str, reason: String },

    #[error("JNI_CreateJavaVM failed with JNI error code {0}")]
    VmCreationFailed(i32),

    #[error("failed to attach JNIEnv wrapper: {0}")]
    EnvAttachFailed(String),

    #[error("main class '{class_name}' could not be loaded: {reason}")]
    MainClassNotFound { class_name: String, reason: String },

    #[error("failed to marshal application arguments: {0}")]
    ArgMarshallingFailed(String),

    #[error("main method invocation failed: {0}")]
    MainInvocationFailed(String),

    #[error("uncaught Java exception occurred while executing main class '{0}'")]
    UncaughtJavaException(String),
}

/// Configuration for launching a runtime-downloaded JVM in-process.
#[derive(Debug, Clone)]
pub struct JvmLaunchConfig {
    /// Absolute path to the runtime-downloaded `libjvm.so`.
    pub libjvm_path: PathBuf,
    /// Ordered native library directories added to `LD_LIBRARY_PATH` and `-Djava.library.path`.
    pub library_search_paths: Vec<PathBuf>,
    /// Raw JVM options (e.g., `-Xmx2G`, `-cp ...`, `-D...`).
    pub jvm_options: Vec<String>,
    /// Fully qualified Java main class name (dot or slash notation).
    pub main_class: String,
    /// Arguments passed to `public static void main(String[] args)`.
    pub app_args: Vec<String>,
    /// Optional working directory for the Minecraft instance (`chdir` before JVM boot).
    pub working_dir: Option<PathBuf>,
    /// Whether `JNI_CreateJavaVM` should ignore unrecognized JVM flags.
    pub ignore_unrecognized_options: bool,
}

/// RAII wrapper around a `dlopen` handle.
///
/// Once `JNI_CreateJavaVM` succeeds, `keep_resident` is called so `libjvm.so`
/// is not `dlclose`d (HotSpot registers signal handlers and TLS destructors
/// that are unsafe to unload while the process is alive).
struct LoadedSharedLibrary {
    handle: *mut c_void,
    resident: bool,
}

impl LoadedSharedLibrary {
    fn open(path: &Path) -> Result<Self, JvmLoaderError> {
        let path_str = path.to_str().ok_or_else(|| JvmLoaderError::InvalidPath {
            path: path.display().to_string(),
            reason: "non-UTF-8 path".to_string(),
        })?;
        let c_path = CString::new(path_str).map_err(|_| JvmLoaderError::NullByteInArgument)?;

        // SAFETY: `c_path` is a valid NUL-terminated string. `RTLD_NOW | RTLD_GLOBAL`
        // ensures JNI symbols from `libjvm.so` are visible to subsequently loaded JDK
        // native libraries (`libjava.so`, `libnio.so`, etc.).
        let handle = unsafe { libc::dlopen(c_path.as_ptr(), libc::RTLD_NOW | libc::RTLD_GLOBAL) };
        if handle.is_null() {
            return Err(JvmLoaderError::LibraryLoadFailed {
                path: path_str.to_string(),
                reason: last_dlerror(),
            });
        }
        Ok(Self {
            handle,
            resident: false,
        })
    }

    fn symbol(&self, name: &'static str) -> Result<*mut c_void, JvmLoaderError> {
        let c_name = CString::new(name).map_err(|_| JvmLoaderError::NullByteInArgument)?;
        // SAFETY: Clear any stale `dlerror` state per POSIX before calling `dlsym`.
        unsafe {
            let _ = libc::dlerror();
        }
        // SAFETY: `self.handle` is a valid `dlopen` handle and `c_name` is NUL-terminated.
        let sym = unsafe { libc::dlsym(self.handle, c_name.as_ptr()) };
        if sym.is_null() {
            return Err(JvmLoaderError::SymbolNotFound {
                symbol: name,
                reason: last_dlerror(),
            });
        }
        Ok(sym)
    }

    fn keep_resident(&mut self) {
        self.resident = true;
    }
}

impl Drop for LoadedSharedLibrary {
    fn drop(&mut self) {
        if !self.resident && !self.handle.is_null() {
            // SAFETY: `self.handle` was returned by `dlopen` and has not been closed yet.
            unsafe {
                libc::dlclose(self.handle);
            }
        }
    }
}

fn last_dlerror() -> String {
    // SAFETY: `dlerror` returns either NULL or a NUL-terminated static/TLS C string.
    let err_ptr = unsafe { libc::dlerror() };
    if err_ptr.is_null() {
        return "unknown dynamic linker error".to_string();
    }
    // SAFETY: `err_ptr` is non-null and NUL-terminated per POSIX.
    unsafe { CStr::from_ptr(err_ptr) }
        .to_string_lossy()
        .into_owned()
}

/// Normalizes a Java class name from dot notation (`net.minecraft.client.main.Main`)
/// to JNI internal slash notation (`net/minecraft/client/main/Main`).
pub fn normalize_class_name(class_name: &str) -> String {
    class_name.trim().replace('.', "/")
}

/// Builds a colon-separated path string from `search_paths`, preserving order
/// and skipping empty entries.
pub fn join_library_paths(search_paths: &[PathBuf]) -> String {
    search_paths
        .iter()
        .filter_map(|p| p.to_str())
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(":")
}

/// Prepends `search_paths` to `LD_LIBRARY_PATH` in the current process environment.
pub fn configure_ld_library_path(search_paths: &[PathBuf]) -> Result<(), JvmLoaderError> {
    if search_paths.is_empty() {
        return Ok(());
    }
    let _guard = ENV_MUTATION_LOCK.lock();

    let new_prefix = join_library_paths(search_paths);
    if new_prefix.is_empty() {
        return Ok(());
    }
    let combined = match std::env::var("LD_LIBRARY_PATH") {
        Ok(existing) if !existing.is_empty() => format!("{new_prefix}:{existing}"),
        _ => new_prefix,
    };

    let c_key = CString::new("LD_LIBRARY_PATH").expect("static key has no NUL");
    let c_val = CString::new(combined).map_err(|_| JvmLoaderError::NullByteInArgument)?;

    // SAFETY: Protected by `ENV_MUTATION_LOCK` and invoked before JVM threads are spawned.
    let rc = unsafe { libc::setenv(c_key.as_ptr(), c_val.as_ptr(), 1) };
    if rc != 0 {
        return Err(JvmLoaderError::EnvironmentSetupFailed {
            var: "LD_LIBRARY_PATH",
            reason: format!("setenv failed with code {rc}"),
        });
    }
    Ok(())
}

fn configure_working_dir(working_dir: Option<&Path>) -> Result<(), JvmLoaderError> {
    let Some(dir) = working_dir else {
        return Ok(());
    };
    if dir.as_os_str().is_empty() {
        return Ok(());
    }
    if !dir.is_dir() {
        return Err(JvmLoaderError::InvalidPath {
            path: dir.display().to_string(),
            reason: "working directory does not exist or is not a directory".to_string(),
        });
    }
    let _guard = ENV_MUTATION_LOCK.lock();
    std::env::set_current_dir(dir).map_err(|e| JvmLoaderError::InvalidPath {
        path: dir.display().to_string(),
        reason: format!("chdir failed: {e}"),
    })
}

/// Builds the final list of JVM option strings, injecting `-Djava.library.path=...`
/// when `library_search_paths` is non-empty and the caller has not already supplied one.
pub fn prepare_jvm_options(config: &JvmLaunchConfig) -> Result<Vec<CString>, JvmLoaderError> {
    let mut options = config.jvm_options.clone();

    let has_java_lib_path = options
        .iter()
        .any(|opt| opt.starts_with("-Djava.library.path="));

    if !has_java_lib_path && !config.library_search_paths.is_empty() {
        let joined = join_library_paths(&config.library_search_paths);
        if !joined.is_empty() {
            options.push(format!("-Djava.library.path={joined}"));
        }
    }

    options
        .into_iter()
        .map(|opt| CString::new(opt).map_err(|_| JvmLoaderError::NullByteInArgument))
        .collect()
}

/// Loads `libjvm.so`, creates an in-process JVM via `JNI_CreateJavaVM`, invokes
/// `main(String[] args)` on `config.main_class`, and cleanly destroys the JVM on return.
#[cfg(unix)]
fn redirect_stdio_to_log(working_dir: Option<&Path>, libjvm_path: &Path, main_class: &str) {
    let Some(dir) = working_dir else { return };
    if dir.as_os_str().is_empty() {
        return;
    }
    let log_path = dir.join("saltos-jvm.log");
    if let Ok(mut file) = OpenOptions::new()
        .create(true)
        .write(true)
        .truncate(true)
        .open(&log_path)
    {
        let _ = writeln!(
            file,
            "[SaltOS JVM] libjvm={} | mainClass={}",
            libjvm_path.display(),
            main_class
        );
        let _ = file.flush();
        let fd = file.as_raw_fd();
        unsafe {
            libc::dup2(fd, libc::STDOUT_FILENO);
            libc::dup2(fd, libc::STDERR_FILENO);
        }
    }
}

#[cfg(not(unix))]
fn redirect_stdio_to_log(_working_dir: Option<&Path>, _libjvm_path: &Path, _main_class: &str) {}

pub fn launch_in_process_jvm(config: &JvmLaunchConfig) -> Result<(), JvmLoaderError> {
    if !config.libjvm_path.exists() {
        return Err(JvmLoaderError::InvalidPath {
            path: config.libjvm_path.display().to_string(),
            reason: "libjvm.so does not exist".to_string(),
        });
    }

    if JVM_ACTIVE
        .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
        .is_err()
    {
        return Err(JvmLoaderError::AlreadyRunning);
    }

    struct ActiveGuard;
    impl Drop for ActiveGuard {
        fn drop(&mut self) {
            JVM_ACTIVE.store(false, Ordering::Release);
        }
    }
    let _active_guard = ActiveGuard;

    configure_working_dir(config.working_dir.as_deref())?;
    redirect_stdio_to_log(config.working_dir.as_deref(), &config.libjvm_path, &config.main_class);
    configure_ld_library_path(&config.library_search_paths)?;
    let c_options = prepare_jvm_options(config)?;

    let n_options = jint::try_from(c_options.len()).map_err(|_| JvmLoaderError::TooManyArguments)?;

    let mut libjvm = LoadedSharedLibrary::open(&config.libjvm_path)?;
    let create_vm_sym = libjvm.symbol("JNI_CreateJavaVM")?;

    // SAFETY: `JNI_CreateJavaVM` follows the standard JNI Invocation API signature.
    let create_java_vm: CreateJavaVmFn = unsafe { std::mem::transmute(create_vm_sym) };

    let mut raw_options: Vec<JavaVMOption> = c_options
        .iter()
        .map(|cstr| JavaVMOption {
            optionString: cstr.as_ptr() as *mut c_char,
            extraInfo: ptr::null_mut(),
        })
        .collect();

    let mut init_args = JavaVMInitArgs {
        version: JNI_VERSION_1_8,
        nOptions: n_options,
        options: raw_options.as_mut_ptr(),
        ignoreUnrecognized: if config.ignore_unrecognized_options {
            1
        } else {
            0
        },
    };

    let mut raw_vm: *mut JavaVM = ptr::null_mut();
    let mut raw_env_void: *mut c_void = ptr::null_mut();

    log::info!(
        "Creating in-process JVM from {} with {} option(s)",
        config.libjvm_path.display(),
        raw_options.len()
    );

    // SAFETY: `raw_options` and `c_options` remain alive for the entire duration of
    // `JNI_CreateJavaVM`.
    let rc = unsafe {
        create_java_vm(
            &mut raw_vm,
            &mut raw_env_void,
            (&mut init_args as *mut JavaVMInitArgs).cast::<c_void>(),
        )
    };

    if rc != JNI_OK || raw_vm.is_null() || raw_env_void.is_null() {
        eprintln!("[SaltOS JVM] JNI_CreateJavaVM failed with code {rc}");
        return Err(JvmLoaderError::VmCreationFailed(rc));
    }
    eprintln!("[SaltOS JVM] JNI_CreateJavaVM succeeded; invoking {}", config.main_class);

    // Keep libjvm.so resident for the remainder of the process lifetime.
    libjvm.keep_resident();

    let invoke_result = invoke_main_class(
        raw_env_void.cast::<RawJNIEnv>(),
        &config.main_class,
        &config.app_args,
    );
    match &invoke_result {
        Ok(()) => eprintln!("[SaltOS JVM] main() returned cleanly"),
        Err(err) => eprintln!("[SaltOS JVM] main() failed: {err}"),
    }
    #[cfg(unix)]
    unsafe {
        libc::fflush(ptr::null_mut());
    }

    // Always attempt clean JVM shutdown after main() returns.
    // SAFETY: `raw_vm` is a valid non-null `JavaVM*` created by `JNI_CreateJavaVM` above;
    // we explicitly guard against a null `JNIInvokeInterface_` function table pointer.
    unsafe {
        let invoke_iface = *raw_vm;
        if !invoke_iface.is_null() {
            if let Some(destroy_fn) = (*invoke_iface).DestroyJavaVM {
                let destroy_rc = destroy_fn(raw_vm);
                if destroy_rc != JNI_OK {
                    log::warn!("DestroyJavaVM returned non-zero status: {destroy_rc}");
                }
            }
        }
    }

    invoke_result
}

fn invoke_main_class(
    raw_env: *mut RawJNIEnv,
    main_class_name: &str,
    app_args: &[String],
) -> Result<(), JvmLoaderError> {
    let arg_count = i32::try_from(app_args.len()).map_err(|_| JvmLoaderError::TooManyArguments)?;

    // SAFETY: `raw_env` was initialized by `JNI_CreateJavaVM` on the current thread.
    let mut env = unsafe { JNIEnv::from_raw(raw_env) }
        .map_err(|e| JvmLoaderError::EnvAttachFailed(e.to_string()))?;

    let normalized = normalize_class_name(main_class_name);
    let main_cls = env
        .find_class(&normalized)
        .map_err(|e| JvmLoaderError::MainClassNotFound {
            class_name: normalized.clone(),
            reason: e.to_string(),
        })?;

    let string_cls = env
        .find_class("java/lang/String")
        .map_err(|e| JvmLoaderError::ArgMarshallingFailed(e.to_string()))?;

    let j_args = env
        .new_object_array(arg_count, string_cls, JObject::null())
        .map_err(|e| JvmLoaderError::ArgMarshallingFailed(e.to_string()))?;

    for (idx, arg) in app_args.iter().enumerate() {
        let jstr = env
            .new_string(arg)
            .map_err(|e| JvmLoaderError::ArgMarshallingFailed(e.to_string()))?;
        let set_res = env
            .set_object_array_element(&j_args, idx as i32, &jstr)
            .map_err(|e| JvmLoaderError::ArgMarshallingFailed(e.to_string()));
        // Explicitly release each local reference to prevent ART local ref table overflow.
        let _ = env.delete_local_ref(jstr);
        set_res?;
    }

    let j_args_obj = JObject::from(j_args);
    let call_res = env.call_static_method(
        main_cls,
        "main",
        "([Ljava/lang/String;)V",
        &[JValue::Object(&j_args_obj)],
    );

    if env.exception_check().unwrap_or(false) {
        let detail = if let Ok(throwable) = env.exception_occurred() {
            let _ = env.exception_describe();
            let _ = env.exception_clear();
            let obj = JObject::from(throwable);
            env.call_method(&obj, "toString", "()Ljava/lang/String;", &[])
                .ok()
                .and_then(|v| v.l().ok())
                .and_then(|s| {
                    let jstr = JString::from(s);
                    env.get_string(&jstr).ok().map(|js| js.to_string_lossy().into_owned())
                })
                .unwrap_or_else(|| normalized.clone())
        } else {
            let _ = env.exception_describe();
            let _ = env.exception_clear();
            normalized.clone()
        };
        return Err(JvmLoaderError::UncaughtJavaException(detail));
    }

    call_res
        .map(|_| ())
        .map_err(|e| JvmLoaderError::MainInvocationFailed(e.to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_dot_class_name() {
        assert_eq!(
            normalize_class_name("net.minecraft.client.main.Main"),
            "net/minecraft/client/main/Main"
        );
    }

    #[test]
    fn injects_java_library_path_when_missing() {
        let cfg = JvmLaunchConfig {
            libjvm_path: PathBuf::from("/data/app/libjvm.so"),
            library_search_paths: vec![
                PathBuf::from("/data/user/0/com.saltos.launcher/files/jre/lib"),
                PathBuf::from("/data/user/0/com.saltos.launcher/files/natives"),
            ],
            jvm_options: vec!["-Xmx2G".to_string()],
            main_class: "com.example.Main".to_string(),
            app_args: vec![],
            working_dir: None,
            ignore_unrecognized_options: true,
        };

        let opts = prepare_jvm_options(&cfg).expect("options should marshal");
        assert_eq!(opts.len(), 2);
        assert_eq!(
            opts[1].to_str().unwrap(),
            "-Djava.library.path=/data/user/0/com.saltos.launcher/files/jre/lib:/data/user/0/com.saltos.launcher/files/natives"
        );
    }

    #[test]
    fn rejects_interior_nul_in_option() {
        let cfg = JvmLaunchConfig {
            libjvm_path: PathBuf::from("/data/app/libjvm.so"),
            library_search_paths: vec![],
            jvm_options: vec!["-Dbad=\0value".to_string()],
            main_class: "com.example.Main".to_string(),
            app_args: vec![],
            working_dir: None,
            ignore_unrecognized_options: true,
        };

        assert!(matches!(
            prepare_jvm_options(&cfg),
            Err(JvmLoaderError::NullByteInArgument)
        ));
    }
}
