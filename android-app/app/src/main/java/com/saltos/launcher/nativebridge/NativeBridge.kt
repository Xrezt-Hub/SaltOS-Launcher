// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher.nativebridge

import android.view.Surface
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Clean-room JNI bridge to the Rust `core-native` shared library (`libsaltos_core.so`).
 *
 * All native entry points follow the standard JNI symbol naming convention:
 * `Java_com_saltos_launcher_nativebridge_NativeBridge_<methodName>`
 *
 * Design notes:
 * - Zero JVM or renderer binaries are bundled in the APK.
 * - External renderer plugins are loaded via `dlopen` using a versioned C-ABI (`ABI_VERSION`).
 * - Downloaded JDK runtimes are loaded in-process via `dlopen(libjvm.so)` + `JNI_CreateJavaVM`
 *   to remain compliant with Android 10–17 SELinux execution policies and 16 KB ELF alignment.
 */
object NativeBridge {

    const val NATIVE_LIB_NAME = "saltos_core"
    const val RENDERER_PLUGIN_ABI_VERSION = 1

    private val libraryLoaded = AtomicBoolean(false)
    private val coreInitialized = AtomicBoolean(false)

    @Volatile
    var loadError: Throwable? = null
        private set

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    val isLibraryLoaded: Boolean
        get() = libraryLoaded.get()

    val isCoreInitialized: Boolean
        get() = coreInitialized.get()

    /**
     * Attempts to load `libsaltos_core.so` safely. Idempotent across calls.
     */
    @Synchronized
    fun ensureLoaded(): Result<Unit> {
        if (libraryLoaded.get()) return Result.success(Unit)
        return runCatching {
            System.loadLibrary(NATIVE_LIB_NAME)
            libraryLoaded.set(true)
            loadError = null
        }.onFailure { err ->
            loadError = err
        }
    }

    /**
     * Initializes the Rust core engine with runtime paths, logging verbosity, and device profile.
     */
    fun initialize(config: CoreInitConfig): Result<NativeStatus> {
        ensureLoaded().onFailure { return Result.failure(it) }
        val payload = json.encodeToString(config)
        val rawCode = runCatching { initCore(payload) }.getOrElse { err ->
            loadError = err
            return Result.failure(err)
        }
        val status = NativeStatus.fromCode(rawCode)
        if (status == NativeStatus.OK) {
            coreInitialized.set(true)
            return Result.success(status)
        }
        return Result.failure(NativeBridgeException(status, "initCore failed with $status"))
    }

    /**
     * Returns the native Rust core version string if `libsaltos_core.so` is loaded.
     */
    fun coreVersion(): Result<String> {
        if (!libraryLoaded.get()) {
            return Result.failure(
                NativeBridgeException(NativeStatus.ERR_LIBRARY_NOT_LOADED, "Native core library is not loaded")
            )
        }
        return runCatching { getCoreVersion() }
    }

    /**
     * Returns the C-ABI version reported by the loaded native Rust core.
     */
    fun coreAbiVersion(): Result<Int> {
        if (!libraryLoaded.get()) {
            return Result.failure(
                NativeBridgeException(NativeStatus.ERR_LIBRARY_NOT_LOADED, "Native core library is not loaded")
            )
        }
        return runCatching { getCoreAbiVersion() }
    }

    /**
     * Loads an external renderer extension plugin `.so` from the given canonical path
     * and validates its C-ABI version inside `core-native`.
     */
    fun attachRendererPlugin(
        pluginSoPath: String,
        expectedAbiVersion: Int = RENDERER_PLUGIN_ABI_VERSION
    ): Result<NativeStatus> {
        if (!libraryLoaded.get()) {
            return Result.failure(
                NativeBridgeException(NativeStatus.ERR_LIBRARY_NOT_LOADED, "Native core library is not loaded")
            )
        }
        val rawCode = runCatching { loadRendererPlugin(pluginSoPath, expectedAbiVersion) }
            .getOrElse { return Result.failure(it) }
        val status = NativeStatus.fromCode(rawCode)
        return if (status == NativeStatus.OK) {
            Result.success(status)
        } else {
            Result.failure(NativeBridgeException(status, "loadRendererPlugin failed ($status) for $pluginSoPath"))
        }
    }

    /**
     * Unloads any active external renderer plugin.
     */
    fun detachRendererPlugin(): NativeStatus {
        if (!libraryLoaded.get()) return NativeStatus.ERR_LIBRARY_NOT_LOADED
        return runCatching { NativeStatus.fromCode(unloadRendererPlugin()) }
            .getOrDefault(NativeStatus.ERR_INTERNAL)
    }

    /**
     * Starts the in-process JVM using a runtime-downloaded `libjvm.so` and launches the target main class.
     */
    fun startJvmSession(request: JvmLaunchRequest): Result<NativeStatus> {
        if (!coreInitialized.get()) {
            return Result.failure(
                NativeBridgeException(NativeStatus.ERR_NOT_INITIALIZED, "Native core must be initialized before launchJvm")
            )
        }
        val code = runCatching {
            launchJvm(
                libJvmPath = request.libJvmPath,
                libraryPaths = request.libraryPaths.toTypedArray(),
                jvmArgs = request.jvmArgs.toTypedArray(),
                mainClass = request.mainClass,
                gameArgs = request.gameArgs.toTypedArray(),
                workingDir = request.workingDir
            )
        }.getOrElse { return Result.failure(it) }
        val status = NativeStatus.fromCode(code)
        return if (status == NativeStatus.OK) {
            Result.success(status)
        } else {
            Result.failure(NativeBridgeException(status, "launchJvm failed with $status"))
        }
    }

    /**
     * Notifies the native EGL/surface pipeline when the Android [Surface] is created, resized, or destroyed.
     */
    fun updateSurface(surface: Surface?, width: Int, height: Int, dpi: Float): NativeStatus {
        if (!coreInitialized.get()) return NativeStatus.ERR_NOT_INITIALIZED
        return runCatching { NativeStatus.fromCode(onSurfaceChanged(surface, width, height, dpi)) }
            .getOrDefault(NativeStatus.ERR_SURFACE_ERROR)
    }

    /**
     * Forwards a low-latency input event into the Rust ring buffer for the LWJGL 3 input bridge.
     */
    fun dispatchInput(event: NativeInputEvent): NativeStatus {
        if (!coreInitialized.get()) return NativeStatus.ERR_NOT_INITIALIZED
        return runCatching {
            NativeStatus.fromCode(
                pushInputEvent(
                    eventType = event.type.code,
                    code = event.code,
                    x = event.x,
                    y = event.y,
                    action = event.action,
                    timestampNanos = event.timestampNanos
                )
            )
        }.getOrDefault(NativeStatus.ERR_INTERNAL)
    }

    /**
     * Gracefully tears down active renderer plugins, surfaces, and native worker threads.
     */
    fun shutdown(): NativeStatus {
        if (!libraryLoaded.get()) return NativeStatus.ERR_LIBRARY_NOT_LOADED
        val status = runCatching { NativeStatus.fromCode(shutdownCore()) }
            .getOrDefault(NativeStatus.ERR_INTERNAL)
        if (status == NativeStatus.OK) {
            coreInitialized.set(false)
        }
        return status
    }

    // -------------------------------------------------------------------------
    // Raw JNI External Declarations (1-to-1 with Rust `core-native/src/lib.rs`)
    // -------------------------------------------------------------------------

    @JvmStatic
    external fun initCore(configJson: String): Int

    @JvmStatic
    external fun getCoreVersion(): String

    @JvmStatic
    external fun getCoreAbiVersion(): Int

    @JvmStatic
    external fun loadRendererPlugin(pluginPath: String, expectedAbiVersion: Int): Int

    @JvmStatic
    external fun unloadRendererPlugin(): Int

    @JvmStatic
    external fun launchJvm(
        libJvmPath: String,
        libraryPaths: Array<String>,
        jvmArgs: Array<String>,
        mainClass: String,
        gameArgs: Array<String>,
        workingDir: String
    ): Int

    @JvmStatic
    external fun onSurfaceChanged(surface: Surface?, width: Int, height: Int, dpi: Float): Int

    @JvmStatic
    external fun pushInputEvent(
        eventType: Int,
        code: Int,
        x: Float,
        y: Float,
        action: Int,
        timestampNanos: Long
    ): Int

    @JvmStatic
    external fun shutdownCore(): Int
}

@Serializable
data class CoreInitConfig(
    val appFilesDir: String,
    val cacheDir: String,
    val logLevel: String = "info",
    val enableFramePacing: Boolean = true,
    val targetFps: Int = 60
)

data class JvmLaunchRequest(
    val libJvmPath: String,
    val libraryPaths: List<String> = emptyList(),
    val jvmArgs: List<String>,
    val mainClass: String,
    val gameArgs: List<String>,
    val workingDir: String
)

data class NativeInputEvent(
    val type: InputEventType,
    val code: Int,
    val x: Float = 0f,
    val y: Float = 0f,
    val action: Int = 0,
    val timestampNanos: Long = System.nanoTime()
)

enum class InputEventType(val code: Int) {
    KEY(1),
    TOUCH(2),
    MOUSE_MOVE(3),
    MOUSE_BUTTON(4),
    SCROLL(5),
    GAMEPAD_AXIS(6),
    GAMEPAD_BUTTON(7)
}

enum class NativeStatus(val code: Int) {
    OK(0),
    ERR_INVALID_ARG(-1),
    ERR_NOT_INITIALIZED(-2),
    ERR_PLUGIN_LOAD_FAILED(-3),
    ERR_PLUGIN_ABI_MISMATCH(-4),
    ERR_JVM_LOAD_FAILED(-5),
    ERR_SURFACE_ERROR(-6),
    ERR_LIBRARY_NOT_LOADED(-7),
    ERR_INPUT_QUEUE_FULL(-8),
    ERR_INTERNAL(-99);

    companion object {
        fun fromCode(code: Int): NativeStatus =
            entries.firstOrNull { it.code == code } ?: ERR_INTERNAL
    }
}

class NativeBridgeException(
    val status: NativeStatus,
    override val message: String
) : RuntimeException(message)
