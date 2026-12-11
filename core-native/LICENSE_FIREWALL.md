# SaltOS Launcher — Closed-Source License Firewall Policy

**Product:** SaltOS Launcher (`com.saltos.launcher`)  
**Owner:** Xrezt-Hub  
**Source Model:** 100% Closed Source / Proprietary  
**Scope:** `core-native` (Rust / JNI / C-ABI) and all Android build artifacts

---

## 1. Zero-Violation Licensing Mandate

SaltOS Launcher is proprietary software owned exclusively by **Xrezt-Hub**. Every line of code, dependency, and build artifact shipped in `com.saltos.launcher` must maintain a strict clean-room legal boundary:

1. **Permissive Dependencies Only:** All statically or dynamically linked Rust crates must be licensed under an approved permissive license.
2. **Zero Copyleft Contamination:** No GPL, LGPL, AGPL, or viral copyleft code may be linked, vendored, copied, or bundled into the APK or native `.so` libraries.
3. **Clean-Room Authorship:** All native bridge code (JVM loading, LWJGL/GLFW Android bridge, EGL lifecycle, input handling) is authored from scratch for SaltOS Launcher. Never copy code from, adapt patches from, or reference third-party open-source Minecraft launchers anywhere in code, comments, commit messages, or documentation.
4. **No Bundled External Renderers or Runtimes:** External graphics renderers and Java runtimes must **never** be packaged inside the SaltOS Launcher APK.
   - **Java Runtimes:** Downloaded at runtime into app storage and loaded in-process via `dlopen` + `JNI_CreateJavaVM` (`src/jvm_loader.rs`) for Android 10–17 SELinux compliance.
   - **External Renderers:** Loaded strictly at runtime across the versioned C-ABI boundary (`SaltRendererPluginV1`, `SALT_RENDERER_ABI_VERSION = 1` in `src/plugin_abi.rs`).

---

## 2. SPDX License Allowlist & Denylist

### Approved (Allowlist)
- `MIT`
- `Apache-2.0`
- `Apache-2.0 WITH LLVM-exception`
- `BSD-2-Clause`
- `BSD-3-Clause`
- `ISC`
- `Zlib`
- `Unicode-3.0` (only when required by Rust std/unicode support crates)

### Prohibited (Hard Denylist — Automatic Build Failure)
- `GPL-2.0-only`, `GPL-2.0-or-later`, `GPL-3.0-only`, `GPL-3.0-or-later`
- `LGPL-2.0-only`, `LGPL-2.1-only`, `LGPL-2.1-or-later`, `LGPL-3.0-only`, `LGPL-3.0-or-later`
- `AGPL-3.0-only`, `AGPL-3.0-or-later`
- `CC-BY-SA-*`
- `UNLICENSED` / missing SPDX metadata

> **Weak Copyleft Gate (`MPL-2.0`, `CDDL-1.0`, `EPL-2.0`):** Blocked by default. Requires explicit written sign-off from Xrezt-Hub legal/leadership before any exception is granted.

---

## 3. Approved `core-native` Dependency Inventory

| Crate | Version | SPDX License | Purpose |
| :--- | :--- | :--- | :--- |
| `jni` | `0.21` | `MIT OR Apache-2.0` | Safe Rust JNI bindings for `NativeBridge` and `JNIEnv` |
| `libc` | `0.2` | `MIT OR Apache-2.0` | POSIX `dlopen`/`dlsym`/`dlclose`, `setenv`, C FFI types |
| `log` | `0.4` | `MIT OR Apache-2.0` | Zero-overhead logging facade |
| `parking_lot` | `0.12` | `MIT OR Apache-2.0` | Fast non-poisoning synchronization primitives |
| `thiserror` | `2.0` | `MIT OR Apache-2.0` | Structured error definitions |
| `android_logger` | `0.14` | `MIT OR Apache-2.0` | Android Logcat sink (Android target only) |
| `ndk-sys` | `0.6` | `MIT OR Apache-2.0` | Raw Android NDK `ANativeWindow` FFI bindings (Android target only) |

All transitive dependencies must likewise satisfy Section 2.

---

## 4. Automated CI Enforcement (`cargo-deny`)

Every pull request touching `core-native/Cargo.toml` or `Cargo.lock` must pass `cargo deny check licenses` using the following policy baseline:

```toml
[licenses]
version = 2
allow = [
    "MIT",
    "Apache-2.0",
    "Apache-2.0 WITH LLVM-exception",
    "BSD-2-Clause",
    "BSD-3-Clause",
    "ISC",
    "Zlib",
    "Unicode-3.0",
]
confidence-threshold = 0.9
```

---

## 5. Pre-Merge Compliance Checklist

- [ ] Every new direct and transitive crate in `Cargo.lock` is on the Section 2 allowlist.
- [ ] `cargo deny check licenses` passes with zero warnings or exceptions.
- [ ] No third-party launcher names, identifiers, or copied source fragments appear in code, comments, or docs.
- [ ] No third-party renderer binaries, shaders, or JDK archives are committed or bundled in the APK.
- [ ] External renderer integration uses only `SaltRendererPluginV1` (`SALT_RENDERER_ABI_VERSION = 1`).
- [ ] Android `.so` artifacts are verified for **16 KB ELF page alignment** (`readelf -l libsaltos_core.so` shows `Align 0x4000`).
