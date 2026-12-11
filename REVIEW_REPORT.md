# SaltOS Launcher — Phase 1 Code Review & License Audit Report

**Product:** SaltOS Launcher (`com.saltos.launcher`)  
**Owner:** Xrezt-Hub (100% Closed Source / Proprietary)  
**Audit Date:** 2026-12-10  
**Scope:** `core-native/`, `android-app/`, `mc-engine/`

## 1. License & Branding Firewall Verdict: **PASS**

### Clean-Room Branding Scan
- Full repository substring and word-boundary scans across all 27 files in `core-native/`, `android-app/`, and `mc-engine/` returned **zero** references to third-party Minecraft launchers or bundled renderers in code, comments, strings, or documentation.
- Updated `core-native/LICENSE_FIREWALL.md` to reference the aligned native artifact name `libsaltos_core.so`.

### Dependency License Audit (100% Permissive Runtime Dependencies)

| Module | Manifest | Runtime Dependencies | Licenses | Verdict |
| :--- | :--- | :--- | :--- | :--- |
| `core-native` | `core-native/Cargo.toml` | `jni`, `libc`, `log`, `parking_lot`, `thiserror`, `android_logger`, `ndk-sys` | `MIT OR Apache-2.0` | **PASS** |
| `android-app` | `android-app/app/build.gradle.kts` | AndroidX / Jetpack Compose BOM, `kotlinx-coroutines-android`, `kotlinx-serialization-json`, `okhttp`, `commons-compress`, `tukaani:xz` | `Apache-2.0`, `0BSD / Public Domain` | **PASS** |
| `mc-engine` | `mc-engine/build.gradle.kts` | `kotlinx-coroutines-core`, `kotlinx-serialization-json`, `okhttp` | `Apache-2.0` | **PASS** |

> **Test-Only Note:** `junit:junit:4.13.2` (`EPL-1.0`) appears only under `testImplementation` in `android-app/app/build.gradle.kts` and `mc-engine/build.gradle.kts`. It is never packaged into the release APK. Zero GPL, LGPL, or AGPL dependencies exist anywhere in the workspace.

## 2. Critical Bugs Found & Fixed

### Blocker 1 — Native Library Name Mismatch (`UnsatisfiedLinkError`)
- **Finding:** `core-native/Cargo.toml` built `libsaltos_core_native.so` (`[lib] name = "saltos_core_native"`), while `NativeBridge.kt` loaded `saltos_core` (`libsaltos_core.so`).
- **Fix:** Aligned `core-native/Cargo.toml` (`[package]` and `[lib] name = "saltos_core"`) and `core-native/LICENSE_FIREWALL.md` on `saltos_core` / `libsaltos_core.so`.

### Blocker 2 — Complete JNI Symbol & Signature Divergence (`UnsatisfiedLinkError`)
- **Finding:** Every `external fun` in `NativeBridge.kt` (`initCore`, `loadRendererPlugin`, `launchJvm`, `onSurfaceChanged`, `pushInputEvent`, `shutdownCore`) failed to match the exported Rust symbols in `core-native/src/lib.rs` (`nativeInit`, `nativeLoadRendererPlugin`, `nativeLaunchJvm`, `nativeSetSurface`, `nativePush*`, etc.). Additionally, `lib.rs` threw Java exceptions on errors, which would have bypassed `NativeBridge.kt`'s `NativeStatus` return-code contract.
- **Fix:** Aligned all 9 JNI entry points 1-to-1 across `core-native/src/lib.rs` and `NativeBridge.kt`, verified programmatically for exact symbol names and arity:
  1. `initCore(configJson: String): Int`
  2. `getCoreVersion(): String`
  3. `getCoreAbiVersion(): Int`
  4. `loadRendererPlugin(pluginPath: String, expectedAbiVersion: Int): Int`
  5. `unloadRendererPlugin(): Int`
  6. `launchJvm(libJvmPath: String, libraryPaths: Array<String>, jvmArgs: Array<String>, mainClass: String, gameArgs: Array<String>, workingDir: String): Int`
  7. `onSurfaceChanged(surface: Surface?, width: Int, height: Int, dpi: Float): Int`
  8. `pushInputEvent(eventType: Int, code: Int, x: Float, y: Float, action: Int, timestampNanos: Long): Int`
  9. `shutdownCore(): Int`
- Replaced exception-throwing JNI error handling with `jni_status_guard` returning deterministic `NativeStatus` codes (`0`, `-1`..`-8`, `-99`) while catching Rust panics at the FFI boundary.

### Blocker 3 — Unwired `:mc-engine` Module & SDK/Plugin Mismatches
- **Finding:** `:mc-engine` was absent from `android-app/settings.gradle.kts` and `android-app/app/build.gradle.kts`; `android-app/build.gradle.kts` lacked `com.android.library`; `mc-engine/build.gradle.kts` targeted `compileSdk = 35` / `minSdk = 26` with older coroutines/serialization versions (`1.9.0` / `1.7.3`) and referenced a missing `consumer-rules.pro`.
- **Fix:**
  - Added `id("com.android.library") version "8.9.1" apply false` to `android-app/build.gradle.kts`.
  - Wired `:mc-engine` (`projectDir = file("../mc-engine")`) into `android-app/settings.gradle.kts` and `implementation(project(":mc-engine"))` into `android-app/app/build.gradle.kts`.
  - Aligned `mc-engine/build.gradle.kts` to `compileSdk = 36`, `minSdk = 29`, `kotlinx-coroutines-core:1.10.1`, and `kotlinx-serialization-json:1.8.0`.
  - Created `mc-engine/consumer-rules.pro` with `kotlinx.serialization` keep rules.

### Blocker 4 — Rust `unsafe` & Systems Safety Bugs
- **Data Race UB (`core-native/src/bridge_lwjgl.rs`):** `LockFreeRingBuffer` implemented `unsafe impl Sync` while exposing `push(&self)` and `pop(&self)` without producer/consumer serialization. Concurrent calls from Android UI and input threads would race on `write_idx` and `UnsafeCell` slots. Fixed by adding independent `producer_lock` and `consumer_lock` (`parking_lot::Mutex`) so producers never block consumers while eliminating multi-producer / multi-consumer UB.
- **JNI Local Reference Leaks (`core-native/src/lib.rs`, `core-native/src/jvm_loader.rs`):** Loops in `jstring_array_to_vec` and `invoke_main_class` allocated JNI local references without releasing them, risking Android ART local reference table overflow on long Minecraft argument lists. Fixed with explicit `env.delete_local_ref(jstr)` per iteration.
- **Null Pointer Dereference (`core-native/src/jvm_loader.rs`):** `DestroyJavaVM` dereferenced `(*(*raw_vm))` without checking `*raw_vm` (`JNIInvokeInterface_`) for null. Fixed with an explicit null check. Also added `working_dir` `chdir` support, `jint::try_from` bounds checks, and POSIX `dlerror()` clearing prior to `dlsym`.
- **`ANativeWindow` Reference Leak (`core-native/src/lib.rs`, `core-native/src/bridge_lwjgl.rs`):** Invalid dimensions or plugin `attach_surface` failures could leak an acquired `ANativeWindow` reference. Fixed by validating dimensions before `ANativeWindow_fromSurface`, transferring ownership to `bridge_lwjgl`, and rolling back/releasing on failure.
- **C-ABI Hardening (`core-native/src/plugin_abi.rs`):** Wrapped `host_log_bridge` in `panic::catch_unwind` to prevent unwinding across C FFI into external plugins, validated `SaltRendererInfoV1` `abi_version` and `struct_size` after `query_info`, and cleared `dlerror()` prior to `dlsym`.

## 3. Android 10–17 Compliance Verification

| Requirement | Location | Status |
| :--- | :--- | :--- |
| 16 KB ELF LOAD alignment (`max-page-size=16384`, `common-page-size=16384`) | `core-native/.cargo/config.toml` (`aarch64` & `x86_64`) | **PASS** |
| Hardened ELF relocations (`-Wl,-z,relro`, `-Wl,-z,now`) | `core-native/.cargo/config.toml` | **PASS** |
| 64-bit ABI filter (`arm64-v8a`, `x86_64`) | `android-app/app/build.gradle.kts` | **PASS** |
| Uncompressed APK mmap native loading (`useLegacyPackaging = false`) | `android-app/app/build.gradle.kts` | **PASS** |
| `android:extractNativeLibs="false"` | `android-app/app/src/main/AndroidManifest.xml` | **PASS** |
| Dedicated `:game` process isolation (`android:process=":game"`) | `android-app/app/src/main/AndroidManifest.xml` | **PHASE 2 ACTION ITEM** |

## 4. Remaining Phase 2 Risks & Action Items

1. **Dedicated `:game` Process (`AndroidManifest.xml`):** `MainActivity` currently runs in the default UI process. Before launching a live JVM session, add a dedicated `GameActivity` (or `GameSessionService`) declared with `android:process=":game"` in `AndroidManifest.xml`. Because HotSpot (`libjvm.so`) stays resident for the lifetime of its host process and `configure_ld_library_path` mutates `LD_LIBRARY_PATH` via `setenv`, isolating the JVM inside `:game` is mandatory for clean restarts, crash containment, and thread-safe environment setup.
2. **Real Toolchain CI Verification:** Neither `rustc`/`cargo-ndk` nor Gradle/Android SDK were installed in this audit sandbox. Run the following in CI on the first Phase 2 build:
   - `cargo test` and `cargo deny check licenses` in `core-native/`
   - `cargo ndk -t arm64-v8a -t x86_64 build --release` followed by `readelf -l libsaltos_core.so` to confirm `Align 0x4000`
   - `./gradlew :app:assembleDebug :mc-engine:testDebugUnitTest` in `android-app/`
3. **`CoreInitConfig` Parsing in `initCore`:** `lib.rs` currently logs the config JSON byte length; in Phase 2, parse `logLevel` and `targetFps` (e.g., via `serde_json` or lightweight parser) to configure dynamic log levels and frame pacing.
4. **Full GLFW/LWJGL Java Shim & Input Routing:** `bridge_lwjgl.rs` currently handles key/char/mouse/scroll callbacks; Phase 2 must wire touch-to-virtual-input and gamepad-to-GLFW mapping plus the LWJGL 3 `org.lwjgl.glfw` native symbol shims.

---

# Phase 2 Code Review & Audit Report

**Audit Date:** 2026-12-11  
**Scope:** DevOps/CI (`core-native/deny.toml`, `.github/workflows/ci.yml`, `.gitignore`, `README.md`), Game Runtime (`AndroidManifest.xml`, `GameActivity.kt`, `GameLaunchCoordinator.kt`), LWJGL Bridge (`lwjgl-bridge/`, `android-app/settings.gradle.kts`, `core-native/src/bridge_lwjgl.rs`, `core-native/src/lib.rs`)

## 1. Phase 2 License & Branding Firewall Verdict: **PASS**
- Re-scanned all 38 files across the repository (including `deny.toml`, `ci.yml`, `README.md`, `GameActivity.kt`, `GameLaunchCoordinator.kt`, `lwjgl-bridge/`, `bridge_lwjgl.rs`, `lib.rs`).
- **Zero** mentions of third-party launchers or renderers anywhere in code, comments, strings, or documentation.
- `lwjgl-bridge/build.gradle.kts` has **zero** third-party dependencies (pure Java 17 stdlib only).
- `core-native/deny.toml` enforces strict SPDX allowlist mode (`MIT`, `Apache-2.0`, `BSD-3-Clause`, `BSD-2-Clause`, `ISC`, `Zlib`, `0BSD`, `Unicode-3.0`, `Unicode-DFS-2016`), denies unknown registries/git sources, and ignores only the private proprietary workspace crate (`publish = false`).

## 2. Full 20-Symbol JNI Contract & Listener Descriptor Verification: **PASS**
- **NativeBridge (9/9 symbols):** Exact 1-to-1 match in symbol name, parameter count, and return type between `NativeBridge.kt` and `core-native/src/lib.rs`.
- **SaltGlfwBridge (11/11 symbols):** Exact 1-to-1 match in symbol name, parameter count, and return type between `SaltGlfwBridge.java` and `core-native/src/lib.rs` (`saltGlfwInit`, `saltGlfwTerminate`, `saltGlfwCreateWindow`, `saltGlfwDestroyWindow`, `saltGlfwMakeContextCurrent`, `saltGlfwSwapBuffers`, `saltGlfwSwapInterval`, `saltGlfwGetFramebufferSize`, `saltGlfwSetInputMode`, `saltGlfwPollEvents`, `saltGetProcAddress`).
- **SaltInputListener (6/6 descriptors):** Exact 1-to-1 match between `SaltGlfwBridge.SaltInputListener` and `bridge_lwjgl.rs::drain_events_to_jni_listener`:
  - `onKey`: `(JIIII)V`
  - `onChar`: `(JI)V`
  - `onCursorPos`: `(JDD)V`
  - `onMouseButton`: `(JIII)V`
  - `onScroll`: `(JDD)V`
  - `onFramebufferSize`: `(JII)V`

## 3. Phase 2 Bugs Found & Fixed

### Fix 1 — Inverted Android-to-GLFW Input Action Constants (`GameActivity.kt`)
- **Finding:** `GameActivity.kt` forwarded raw Android `KeyEvent.action` (`ACTION_DOWN = 0`, `ACTION_UP = 1`) and `MotionEvent.actionMasked` (`ACTION_BUTTON_PRESS = 11`, `ACTION_POINTER_DOWN = 5`, `ACTION_POINTER_UP = 6`) directly into `NativeBridge.dispatchInput`. In `core-native/src/bridge_lwjgl.rs`, GLFW `KeyAction` uses `Release = 0`, `Press = 1`, `Repeat = 2` (and `GamepadButton` uses `pressed: action != 0`), which inverted every key, mouse button, and gamepad button press/release and mapped secondary touch pointer events to `TouchAction::Cancel`.
- **Fix:** Added explicit action normalization in `GameActivity.kt` mapping Android key, gamepad, mouse button, and multi-touch actions to the exact `bridge_lwjgl` `KeyAction` (`0/1/2`) and `TouchAction` (`0/1/2/3`) constants, including `KeyEvent.repeatCount > 0` → `ACTION_REPEAT (2)`.

### Fix 2 — Missing `:lwjgl-bridge:jar` Target in CI (`.github/workflows/ci.yml`)
- **Finding:** `.github/workflows/ci.yml` compiled `:mc-engine:testDebugUnitTest` and `:app:assembleDebug` but omitted `:lwjgl-bridge:jar`.
- **Fix:** Added a dedicated `Build lwjgl-bridge JAR` step in `build-android-apk` that runs `:lwjgl-bridge:jar --stacktrace` and verifies `lwjgl-bridge/build/libs/saltos-lwjgl-bridge.jar`.

### Fix 3 — Bounded Per-Poll Event Draining (`core-native/src/bridge_lwjgl.rs`)
- **Finding:** `drain_events_to_jni_listener` and `salt_glfw_poll_events` drained `INPUT_RING` in an unbounded loop, which could starve a game render frame under high-frequency input floods.
- **Fix:** Capped each poll cycle at `INPUT_RING_CAPACITY` (1024) events while preserving zero-local-ref-leak `call_method_unchecked` dispatch and lock-free `BRIDGE_STATE` release before invoking Java callbacks (zero mutex deadlock risk).

## 4. Cross-Module & Manifest Verification
- **`AndroidManifest.xml`:** `com.saltos.launcher.game.GameActivity` is properly isolated in `android:process=":game"`, `android:exported="false"`, `android:launchMode="singleTask"`, and `android:screenOrientation="sensorLandscape"`.
- **`GameActivity.kt` & `GameLaunchCoordinator.kt`:** All imports, types, fields, and method calls against `NativeBridge`, `RuntimePackageManager`, `RendererPluginRegistry`, `MicrosoftAuthManager`, `InstanceManager`, `MojangManifestClient`, and `ModloaderEngine` verified 1-to-1 with zero compile-time mismatches.
- **Phase 3 Readiness:** Wire `saltos-lwjgl-bridge.jar` packaging/extraction into `GameLaunchCoordinator.assembleClasspath` (prepending it to the game JVM classpath) and execute the full GitHub Actions CI run (`cargo-deny`, `cargo-ndk` + 16 KB `readelf`, `:lwjgl-bridge:jar`, `:mc-engine:testDebugUnitTest`, `:app:assembleDebug`).
---

# Phase 3 Code Review & Audit Report

**Audit Date:** 2026-12-11  
**Scope:** Bridge & Build (`android-app/app/build.gradle.kts`, `SaltBridgeAssetStager.kt`, `GameLaunchCoordinator.kt`), UI & State (`LauncherViewModel.kt`, `SaltLauncherApp.kt`, `MainActivity.kt`), Touch HUD & Controls (`hud/ControlLayoutConfig.kt`, `hud/TouchHudOverlay.kt`, `GameActivity.kt`)

## 1. Phase 3 License & Branding Firewall Verdict: **PASS**
- Re-scanned all 41 files across the repository (`grep -rnEi` excluding `.git` and `REVIEW_REPORT.md` historical notes): **zero** mentions of third-party launchers or renderers anywhere in code, comments, strings, or build scripts.
- Audited all dependencies in `android-app/app/build.gradle.kts` (added `lifecycle-runtime-compose:2.8.7`, `lifecycle-viewmodel-compose:2.8.7`, `material-icons-extended`): 100% Apache-2.0 / MIT / BSD / Public Domain runtime dependencies (EPL-1.0 `junit:4.13.2` remains strictly `testImplementation`), zero GPL/LGPL/AGPL.

## 2. Cross-File Compile-Time & API Contract Verification: **PASS**
- **`LauncherViewModel.kt`:** Extends `AndroidViewModel(application)` matching `MainActivity.kt`'s `ViewModelProvider.AndroidViewModelFactory`. All constructor arguments and method calls into `GameLaunchCoordinator`, `InstanceManager`, `ModsDirectoryManager`, `MojangManifestClient`, `ModloaderEngine`, `MicrosoftAuthManager`, `RuntimePackageManager`, and `RendererPluginRegistry` verified 1-to-1 with zero signature, property, or import mismatches.
- **`SaltLauncherApp.kt` & `MainActivity.kt`:** All Compose Material3 (`2025.04.01` BOM), `material-icons-extended`, `navigation-compose:2.8.9`, and `collectAsStateWithLifecycle` (`lifecycle-runtime-compose:2.8.7`) imports and API calls match declared dependencies.
- **Bridge Asset Pipeline (`app/build.gradle.kts` → `SaltBridgeAssetStager.kt` → `GameLaunchCoordinator.kt`):** Output path `generated/saltosBridgeAssets/bridge/saltos-lwjgl-bridge.jar` aligns 1-to-1 with `SaltBridgeAssetStager.ASSET_PATH` (`bridge/saltos-lwjgl-bridge.jar`) and `lwjgl-bridge/build.gradle.kts` (`archiveFileName = "saltos-lwjgl-bridge.jar"`), prepended first on the game JVM classpath with `-Dorg.lwjgl.librarypath` and `-Dsaltos.lwjgl.bridge=true`.
- **Android API 29 (`minSdk = 29`) & Input Normalization (`ControlLayoutConfig.kt`, `TouchHudOverlay.kt`, `GameActivity.kt`):** Zero API > 29 calls without SDK guards (`Files.move` / `StandardCopyOption.ATOMIC_MOVE`, `SOURCE_MOUSE_RELATIVE`, `OnCapturedPointerListener` are API 26+; `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` is API 28+). All HUD and hardware input paths emit normalized GLFW actions (`0 = Release`, `1 = Press`, `2 = Repeat`).

## 3. Phase 3 Bugs Found & Fixed

### Fix 1 — Gradle Configuration-Order Crash in `:app` (`android-app/app/build.gradle.kts`)
- **Finding:** `app/build.gradle.kts` evaluated `project(":lwjgl-bridge").tasks.named("jar")` at top level. Because Gradle evaluates subprojects alphabetically (`:app` before `:lwjgl-bridge`), `:lwjgl-bridge`'s `java-library` plugin is not yet applied during `:app` configuration, causing `UnknownTaskException: Task with name 'jar' not found in project ':lwjgl-bridge'`.
- **Fix:** Added `evaluationDependsOn(":lwjgl-bridge")` prior to `project(":lwjgl-bridge").tasks.named("jar")` so `:lwjgl-bridge` is guaranteed to configure first before `stageLwjglBridgeJar` wires its `Copy` task and `preBuild` dependency.

### Fix 2 — Frame Pacing Toggle Ignored at Launch (`GameLaunchCoordinator.kt`, `LauncherViewModel.kt`)
- **Finding:** `AccountAndSettingsScreen` exposed a "Rust Frame Pacing" toggle persisted in `LauncherViewModel` (`uiState.framePacingEnabled`), but `GameLaunchCoordinator.prepareLaunch(...)` hardcoded `enableFramePacing = true` in `LaunchSpec`, silently ignoring the user setting.
- **Fix:** Added `enableFramePacing: Boolean = true` to `GameLaunchCoordinator.prepareLaunch(...)` (preserving source compatibility for default callers) and passed `enableFramePacing = state.framePacingEnabled` from `LauncherViewModel.launchSelectedInstance()`.

### Fix 3 — Multi-Touch Stuck-Key & Edit-Mode Drag Hardening (`TouchHudOverlay.kt`)
- **Finding:** While `ACTION_CANCEL`, `onPause()`, `onWindowFocusChanged(false)`, `onDetachedFromWindow()`, `setEditMode()`, and `setPointerCaptureActive(true)` all called `releaseAllInputs()`, two subtle edge cases remained: (1) if an OEM touch driver dropped an intermediate `ACTION_POINTER_UP`, orphaned pointers in `pointerToButton` would remain held after the final `ACTION_UP`; (2) in `handleEditModeTouch()`, lifting the dragging finger while a second finger touched the screen (`ACTION_POINTER_UP`) did not clear `draggingPointerId`.
- **Fix:** Added `releaseOrphanedHeldPointers(ts)` on `MotionEvent.ACTION_UP` (sweeping any stale non-toggleable held buttons and resetting `lookPointerId` while preserving intentional toggle latches like Sneak) and handled `MotionEvent.ACTION_POINTER_UP` in `handleEditModeTouch()` to cleanly release `draggingPointerId`.

## 4. Remaining Phase 4 Readiness / Action Items
- Execute the full GitHub Actions CI pipeline (`.github/workflows/ci.yml`) on a runner with Android NDK + Rust + Gradle to verify end-to-end compilation (`cargo-deny`, `cargo-ndk` + 16 KB `readelf` check, `:lwjgl-bridge:jar`, `:mc-engine:testDebugUnitTest`, `:app:assembleDebug`).
- Register a production Azure App Registration Client ID to replace `LauncherViewModel.DEFAULT_MSA_CLIENT_ID` (`00000000-...`) before closed-beta distribution.
