# SaltOS Launcher

> **PROPRIETARY & CONFIDENTIAL** — Copyright © 2026 **Xrezt-Hub**. All rights reserved.
> This repository (`Xrezt-Hub/SaltOS-Launcher`, application ID `com.saltos.launcher`) is 100% closed-source proprietary software. Unauthorized copying, distribution, or modification is strictly prohibited.

SaltOS Launcher is a clean-room Android launcher engineered for **Android 10–17 (API 29–36+)** on 64-bit ABIs (`arm64-v8a`, `x86_64`), built with a Kotlin/Jetpack Compose UI, a standalone Kotlin engine library, and a Rust native core (`libsaltos_core.so`) enforcing **16 KB ELF page alignment** and strict C-ABI plugin isolation.

---

## Architecture Overview

```mermaid
flowchart TB
    UI[":app (Kotlin + Jetpack Compose UI)"] --> Engine[":mc-engine (Kotlin Protocol, Manifest & Runtime Engine)"]
    UI --> Bridge["NativeBridge (JNI)"]
    Bridge --> Core["core-native (Rust — libsaltos_core.so)"]
    Core -. "dlopen + JNI_CreateJavaVM (Runtime Storage)" .-> JVM["In-Process Java Runtime"]
    Core -. "SaltRendererPluginV1 C-ABI (v1)" .-> Renderer["External Renderer Plugin"]
```

- **In-Process JVM Loading:** Java runtimes are never bundled in the APK; they are downloaded to app-private storage at runtime and loaded in-process via `dlopen` and `JNI_CreateJavaVM` for Android 10–17 SELinux compliance.
- **Renderer Plugin Isolation:** Graphics backends are never vendored into the repository or APK. External renderers integrate strictly at runtime across the versioned `SaltRendererPluginV1` C-ABI boundary.
- **16 KB Page-Size Compliance:** Native `.so` libraries are linked with `-Wl,-z,max-page-size=16384` and `-Wl,-z,common-page-size=16384` and packaged uncompressed (`useLegacyPackaging = false`).

---

## Module Layout

| Path | Role |
| :--- | :--- |
| `android-app/` | Root Gradle build (`AGP 8.9.1`, Kotlin `2.1.20`, JDK 17) and `:app` Compose launcher module (`com.saltos.launcher`). |
| `mc-engine/` | Android library module (`com.saltos.mcengine`) containing launcher core logic, manifest/runtime management, and unit tests. |
| `core-native/` | Proprietary Rust crate (`saltos_core`) compiled to `libsaltos_core.so` (`cdylib`) and `rlib`, plus `deny.toml` and `LICENSE_FIREWALL.md`. |
| `.github/workflows/ci.yml` | Automated CI pipeline enforcing `cargo-deny`, 16 KB ELF verification, unit tests, and debug APK assembly. |

---

## Local Build Commands

### Prerequisites
- **Rust** `1.79+` (`rustup target add aarch64-linux-android x86_64-linux-android`)
- **cargo-ndk** and **cargo-deny**
- **Android NDK r27+** (`ANDROID_NDK_HOME` configured)
- **JDK 17** and **Gradle 8.11.1+**

### 1. Run License Firewall Audit
```bash
cd core-native
cargo deny check licenses advisories bans
```

### 2. Build Native Rust Core (`libsaltos_core.so`)
```bash
cd core-native
cargo ndk \
  -t arm64-v8a \
  -t x86_64 \
  -p 29 \
  -o ../android-app/app/src/main/jniLibs \
  build --release
```

### 3. Run Unit Tests & Assemble Debug APK
```bash
cd android-app
gradle :mc-engine:testDebugUnitTest
gradle :app:assembleDebug
```
*(Use `./gradlew` when the Gradle wrapper is initialized locally.)*

---

## 16 KB ELF Alignment Verification

Every `LOAD` program header in `libsaltos_core.so` must report `Align` = `0x4000` (16 KB) for Android 15–17 compatibility. Verify both ABIs locally before merging:

```bash
for abi in arm64-v8a x86_64; do
  so="android-app/app/src/main/jniLibs/${abi}/libsaltos_core.so"
  echo "=== ${so} ==="
  readelf -lW "${so}" | awk '$1 == "LOAD" { print $0; if ($NF !~ /^0x0*4000$/) exit 1 }'
done
```

CI automatically runs this check on every push to `main` and every pull request and fails the build on any misalignment.

---

## Closed-Source & License Firewall Policy

- **Ownership:** 100% proprietary Xrezt-Hub intellectual property (`publish = false`, `LicenseRef-Xrezt-Hub-Proprietary`).
- **Permissive Dependencies Only:** Enforced automatically via [`core-native/deny.toml`](core-native/deny.toml) and documented in [`core-native/LICENSE_FIREWALL.md`](core-native/LICENSE_FIREWALL.md).
- **Approved SPDX Allowlist:** `MIT`, `Apache-2.0`, `BSD-3-Clause`, `BSD-2-Clause`, `ISC`, `Zlib`, `0BSD`, `Unicode-3.0`, `Unicode-DFS-2016`.
- **Zero Copyleft Tolerance:** All `GPL`, `LGPL`, `AGPL`, `MPL`, `CC-BY-SA`, and unlicensed crates fail CI immediately.
- **Clean-Room Rule:** All native and Kotlin subsystems are authored from scratch; external runtimes and renderers are strictly runtime-loaded and never bundled.
