// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher.game

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.saltos.launcher.game.hud.HudLayoutRepository
import com.saltos.launcher.game.hud.TouchHudOverlay
import com.saltos.launcher.nativebridge.CoreInitConfig
import com.saltos.launcher.nativebridge.InputEventType
import com.saltos.launcher.nativebridge.JvmLaunchRequest
import com.saltos.launcher.nativebridge.NativeBridge
import com.saltos.launcher.nativebridge.NativeInputEvent
import com.saltos.launcher.nativebridge.NativeStatus
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.system.exitProcess

/**
 * Isolated `:game` process fullscreen activity hosting the native rendering surface,
 * customizable Neon [TouchHudOverlay], and in-process JVM game session for SaltOS Launcher.
 *
 * Lifecycle contract:
 * 1. Parses and validates [LaunchSpec] from the incoming [Intent].
 * 2. Initializes the Rust native core (`NativeBridge.initialize` -> `initCore`).
 * 3. Loads the selected external renderer plugin (`NativeBridge.attachRendererPlugin` -> `loadRendererPlugin`).
 * 4. Binds, resizes, and detaches the Android [SurfaceView] surface (`NativeBridge.updateSurface` -> `onSurfaceChanged`).
 * 5. Launches the runtime-downloaded JDK in-process on a dedicated high-priority thread
 *    (`NativeBridge.startJvmSession` -> `launchJvm`).
 * 6. Forwards keyboard, captured mouse/pointer, multi-touch HUD, and gamepad input events to the
 *    native ring buffer (`NativeBridge.dispatchInput` -> `pushInputEvent`).
 * 7. Tears down the native core (`NativeBridge.shutdown` -> `shutdownCore`) and terminates the
 *    isolated `:game` process cleanly via `exitProcess(0)` in [onDestroy].
 */
class GameActivity : ComponentActivity(), SurfaceHolder.Callback, View.OnCapturedPointerListener {

    private lateinit var surfaceView: SurfaceView
    private lateinit var touchHudOverlay: TouchHudOverlay
    private lateinit var hudLayoutRepository: HudLayoutRepository
    private var launchSpec: LaunchSpec? = null

    private val coreReady = AtomicBoolean(false)
    private val jvmStarted = AtomicBoolean(false)
    private val shuttingDown = AtomicBoolean(false)

    @Volatile
    private var jvmThread: Thread? = null

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val hudInputListener = object : TouchHudOverlay.HudInputListener {
        override fun onKeyEvent(glfwKeyCode: Int, action: Int, timestampNanos: Long) {
            if (!coreReady.get() || shuttingDown.get()) return
            val status = NativeBridge.dispatchInput(
                NativeInputEvent(
                    type = InputEventType.KEY,
                    code = glfwKeyCode,
                    x = 0f,
                    y = 0f,
                    action = action,
                    timestampNanos = timestampNanos
                )
            )
            if (status == NativeStatus.ERR_INPUT_QUEUE_FULL) {
                Log.w(TAG, "Native input queue full; dropped HUD key event $glfwKeyCode")
            }
        }

        override fun onMouseButtonEvent(glfwButton: Int, action: Int, timestampNanos: Long) {
            if (!coreReady.get() || shuttingDown.get()) return
            val status = NativeBridge.dispatchInput(
                NativeInputEvent(
                    type = InputEventType.MOUSE_BUTTON,
                    code = glfwButton,
                    x = 0f,
                    y = 0f,
                    action = action,
                    timestampNanos = timestampNanos
                )
            )
            if (status == NativeStatus.ERR_INPUT_QUEUE_FULL) {
                Log.w(TAG, "Native input queue full; dropped HUD mouse button $glfwButton")
            }
        }

        override fun onMouseMoveDelta(dx: Float, dy: Float, timestampNanos: Long) {
            if (!coreReady.get() || shuttingDown.get()) return
            NativeBridge.dispatchInput(
                NativeInputEvent(
                    type = InputEventType.MOUSE_MOVE,
                    code = 0,
                    x = dx,
                    y = dy,
                    action = MotionEvent.ACTION_MOVE,
                    timestampNanos = timestampNanos
                )
            )
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        configureWindow()

        val spec = parseLaunchSpec(intent)
        if (spec == null) {
            Log.e(TAG, "Missing or invalid LaunchSpec extra; aborting GameActivity.")
            showLaunchErrorScreen(
                stage = "LAUNCH SPEC",
                errorMessage = "Missing or invalid LaunchSpec intent payload.",
                spec = null
            )
            return
        }
        launchSpec = spec

        val initError = initializeNativePipeline(spec)
        if (initError != null) {
            Log.e(TAG, "Native pipeline initialization failed for instance '${spec.instanceId}': $initError")
            showLaunchErrorScreen(
                stage = "NATIVE PIPELINE INIT",
                errorMessage = initError,
                spec = spec
            )
            return
        }

        hudLayoutRepository = HudLayoutRepository(filesDir)

        surfaceView = SurfaceView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isFocusable = true
            isFocusableInTouchMode = true
            keepScreenOn = true
            holder.addCallback(this@GameActivity)
            setOnCapturedPointerListener(this@GameActivity)
            setOnTouchListener { view, event -> handleTouchEvent(view, event) }
        }

        touchHudOverlay = TouchHudOverlay(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            bind(hudLayoutRepository, hudInputListener)
        }

        val rootContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(surfaceView)
            addView(touchHudOverlay)
        }
        setContentView(rootContainer)
        surfaceView.requestFocus()
        applyImmersiveFullscreen()
    }

    override fun onPause() {
        if (::touchHudOverlay.isInitialized) {
            touchHudOverlay.releaseAllInputs()
        }
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
            if (::surfaceView.isInitialized) {
                surfaceView.requestFocus()
                if (::touchHudOverlay.isInitialized) {
                    touchHudOverlay.setPointerCaptureActive(surfaceView.hasPointerCapture())
                }
            }
        } else if (::touchHudOverlay.isInitialized) {
            touchHudOverlay.releaseAllInputs()
        }
    }

    override fun onPointerCaptureChanged(hasCapture: Boolean) {
        super.onPointerCaptureChanged(hasCapture)
        if (::touchHudOverlay.isInitialized) {
            touchHudOverlay.setPointerCaptureActive(hasCapture)
        }
    }

    override fun onDestroy() {
        performCleanShutdown()
        super.onDestroy()
        // Terminate the isolated :game process so no stale HotSpot JVM instance remains resident.
        exitProcess(0)
    }

    // -------------------------------------------------------------------------
    // SurfaceHolder.Callback
    // -------------------------------------------------------------------------

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (!coreReady.get() || shuttingDown.get()) return
        val frame = holder.surfaceFrame
        if (frame.width() > 0 && frame.height() > 0) {
            pushSurfaceState(holder, frame.width(), frame.height())
            startJvmThreadIfNeeded()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (!coreReady.get() || shuttingDown.get()) return
        if (width <= 0 || height <= 0) return

        pushSurfaceState(holder, width, height)
        startJvmThreadIfNeeded()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (!coreReady.get()) return
        val status = NativeBridge.updateSurface(surface = null, width = 0, height = 0, dpi = 0f)
        if (status != NativeStatus.OK && status != NativeStatus.ERR_NOT_INITIALIZED) {
            Log.w(TAG, "Native surface detach returned $status")
        }
    }

    // -------------------------------------------------------------------------
    // Input Routing -> NativeBridge.dispatchInput (pushInputEvent)
    // -------------------------------------------------------------------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Preserve hardware volume keys for system audio control.
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
        ) {
            return super.dispatchKeyEvent(event)
        }

        if (!coreReady.get() || shuttingDown.get()) {
            return super.dispatchKeyEvent(event)
        }

        val isGamepad = isGamepadSource(event.source) || KeyEvent.isGamepadButton(event.keyCode)
        val eventType = if (isGamepad) InputEventType.GAMEPAD_BUTTON else InputEventType.KEY

        val normalizedAction = when {
            event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0 -> ACTION_REPEAT
            event.action == KeyEvent.ACTION_DOWN -> ACTION_PRESS
            else -> ACTION_RELEASE
        }

        val status = NativeBridge.dispatchInput(
            NativeInputEvent(
                type = eventType,
                code = event.keyCode,
                x = 0f,
                y = 0f,
                action = normalizedAction,
                timestampNanos = eventTimestampNanos(event.eventTime)
            )
        )
        if (status == NativeStatus.ERR_INPUT_QUEUE_FULL) {
            Log.w(TAG, "Native input queue full; dropped key event ${event.keyCode}")
        }
        return true
    }

    override fun onCapturedPointer(view: View, event: MotionEvent): Boolean {
        if (!coreReady.get() || shuttingDown.get()) return false

        val ts = eventTimestampNanos(event.eventTime)
        return when (event.actionMasked) {
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_HOVER_MOVE -> {
                NativeBridge.dispatchInput(
                    NativeInputEvent(
                        type = InputEventType.MOUSE_MOVE,
                        code = event.buttonState,
                        x = event.x,
                        y = event.y,
                        action = event.actionMasked,
                        timestampNanos = ts
                    )
                )
                true
            }

            MotionEvent.ACTION_BUTTON_PRESS,
            MotionEvent.ACTION_BUTTON_RELEASE,
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_UP -> {
                val buttonCode = if (event.actionButton != 0) event.actionButton else event.buttonState
                val normalizedAction = when (event.actionMasked) {
                    MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_DOWN -> ACTION_PRESS
                    else -> ACTION_RELEASE
                }
                NativeBridge.dispatchInput(
                    NativeInputEvent(
                        type = InputEventType.MOUSE_BUTTON,
                        code = buttonCode,
                        x = event.x,
                        y = event.y,
                        action = normalizedAction,
                        timestampNanos = ts
                    )
                )
                true
            }

            MotionEvent.ACTION_SCROLL -> {
                NativeBridge.dispatchInput(
                    NativeInputEvent(
                        type = InputEventType.SCROLL,
                        code = 0,
                        x = event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                        y = event.getAxisValue(MotionEvent.AXIS_VSCROLL),
                        action = event.actionMasked,
                        timestampNanos = ts
                    )
                )
                true
            }

            else -> false
        }
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!coreReady.get() || shuttingDown.get()) {
            return super.dispatchGenericMotionEvent(event)
        }

        val source = event.source
        val ts = eventTimestampNanos(event.eventTime)

        if (isJoystickOrGamepadSource(source) && event.actionMasked == MotionEvent.ACTION_MOVE) {
            val device = event.device
            for (axis in GAMEPAD_AXES) {
                val value = getCenteredAxisValue(event, device, axis)
                NativeBridge.dispatchInput(
                    NativeInputEvent(
                        type = InputEventType.GAMEPAD_AXIS,
                        code = axis,
                        x = value,
                        y = 0f,
                        action = MotionEvent.ACTION_MOVE,
                        timestampNanos = ts
                    )
                )
            }
            return true
        }

        if ((source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) {
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_MOVE -> {
                    NativeBridge.dispatchInput(
                        NativeInputEvent(
                            type = InputEventType.MOUSE_MOVE,
                            code = event.buttonState,
                            x = event.x,
                            y = event.y,
                            action = event.actionMasked,
                            timestampNanos = ts
                        )
                    )
                    return true
                }

                MotionEvent.ACTION_SCROLL -> {
                    NativeBridge.dispatchInput(
                        NativeInputEvent(
                            type = InputEventType.SCROLL,
                            code = 0,
                            x = event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                            y = event.getAxisValue(MotionEvent.AXIS_VSCROLL),
                            action = event.actionMasked,
                            timestampNanos = ts
                        )
                    )
                    return true
                }
            }
        }

        return super.dispatchGenericMotionEvent(event)
    }

    private fun handleTouchEvent(view: View, event: MotionEvent): Boolean {
        if (!coreReady.get() || shuttingDown.get()) return false

        val ts = eventTimestampNanos(event.eventTime)

        // If the input originates from a mouse click on the surface, request pointer capture.
        if ((event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) {
            if (!view.hasPointerCapture() && event.actionMasked == MotionEvent.ACTION_DOWN) {
                view.requestFocus()
                view.requestPointerCapture()
            }
            val buttonCode = if (event.actionButton != 0) event.actionButton else event.buttonState
            val inputType = if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                InputEventType.MOUSE_MOVE
            } else {
                InputEventType.MOUSE_BUTTON
            }
            val normalizedAction = when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_BUTTON_PRESS -> ACTION_PRESS
                else -> ACTION_RELEASE
            }
            NativeBridge.dispatchInput(
                NativeInputEvent(
                    type = inputType,
                    code = buttonCode,
                    x = event.x,
                    y = event.y,
                    action = normalizedAction,
                    timestampNanos = ts
                )
            )
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    NativeBridge.dispatchInput(
                        NativeInputEvent(
                            type = InputEventType.TOUCH,
                            code = event.getPointerId(i),
                            x = event.getX(i),
                            y = event.getY(i),
                            action = MotionEvent.ACTION_MOVE,
                            timestampNanos = ts
                        )
                    )
                }
            }

            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP,
            MotionEvent.ACTION_CANCEL -> {
                val index = event.actionIndex
                val normalizedTouchAction = when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> TOUCH_ACTION_DOWN
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> TOUCH_ACTION_UP
                    else -> TOUCH_ACTION_CANCEL
                }
                NativeBridge.dispatchInput(
                    NativeInputEvent(
                        type = InputEventType.TOUCH,
                        code = event.getPointerId(index),
                        x = event.getX(index),
                        y = event.getY(index),
                        action = normalizedTouchAction,
                        timestampNanos = ts
                    )
                )
            }
        }
        return true
    }

    // -------------------------------------------------------------------------
    // Native Core & JVM Bootstrap
    // -------------------------------------------------------------------------

    private fun initializeNativePipeline(spec: LaunchSpec): String? {
        val initResult = NativeBridge.initialize(
            CoreInitConfig(
                appFilesDir = filesDir.absolutePath,
                cacheDir = cacheDir.absolutePath,
                logLevel = spec.logLevel,
                enableFramePacing = spec.enableFramePacing,
                targetFps = spec.targetFps
            )
        )
        if (initResult.isFailure) {
            val err = initResult.exceptionOrNull()
            Log.e(TAG, "NativeBridge.initialize failed", err)
            return "NativeBridge.initialize failed: ${err?.message ?: err?.toString() ?: "unknown error"}"
        }

        val pluginResult = NativeBridge.attachRendererPlugin(
            pluginSoPath = spec.rendererPluginSoPath,
            expectedAbiVersion = spec.rendererPluginAbiVersion
        )
        if (pluginResult.isFailure) {
            val err = pluginResult.exceptionOrNull()
            Log.e(
                TAG,
                "NativeBridge.attachRendererPlugin failed for ${spec.rendererPluginSoPath}",
                err
            )
            NativeBridge.shutdown()
            return "Renderer plugin load failed (${spec.rendererPluginSoPath}): ${err?.message ?: err?.toString() ?: "unknown error"}"
        }

        coreReady.set(true)
        return null
    }

    private fun pushSurfaceState(holder: SurfaceHolder, width: Int, height: Int) {
        val spec = launchSpec ?: return
        val scale = spec.resolutionScaleFactor.coerceIn(0.25f, 2.0f)
        val scaledWidth = (width * scale).toInt().coerceAtLeast(1)
        val scaledHeight = (height * scale).toInt().coerceAtLeast(1)
        val dpi = resources.displayMetrics.densityDpi.toFloat()

        val status = NativeBridge.updateSurface(
            surface = holder.surface,
            width = scaledWidth,
            height = scaledHeight,
            dpi = dpi
        )
        if (status != NativeStatus.OK) {
            Log.e(TAG, "NativeBridge.updateSurface failed with $status (${scaledWidth}x${scaledHeight})")
        }
    }

    private fun startJvmThreadIfNeeded() {
        val spec = launchSpec ?: return
        if (!jvmStarted.compareAndSet(false, true)) return

        val thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            Log.i(TAG, "Starting in-process JVM for instance '${spec.instanceName}' (${spec.mainClass})")

            val request = JvmLaunchRequest(
                libJvmPath = spec.libJvmPath,
                libraryPaths = spec.libraryPaths,
                jvmArgs = spec.jvmArgs,
                mainClass = spec.mainClass,
                gameArgs = spec.gameArgs,
                workingDir = spec.workingDir
            )

            val result = NativeBridge.startJvmSession(request)
            result.fold(
                onSuccess = { status ->
                    Log.i(TAG, "JVM session exited cleanly with status=$status")
                    if (!shuttingDown.get() && !isFinishing) {
                        runOnUiThread { finish() }
                    }
                },
                onFailure = { error ->
                    Log.e(TAG, "JVM session terminated with error", error)
                    if (!shuttingDown.get() && !isFinishing) {
                        val detail = buildString {
                            appendLine(error.message ?: error::class.java.simpleName)
                            error.cause?.let { cause ->
                                appendLine("Cause: ${cause.message ?: cause::class.java.simpleName}")
                            }
                        }.trim()
                        runOnUiThread {
                            showLaunchErrorScreen(
                                stage = "JVM LAUNCH / RUNTIME",
                                errorMessage = detail,
                                spec = spec
                            )
                        }
                    }
                }
            )
        }, JVM_THREAD_NAME).apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = false
        }

        jvmThread = thread
        thread.start()
    }

    private fun performCleanShutdown() {
        if (!shuttingDown.compareAndSet(false, true)) return

        if (::touchHudOverlay.isInitialized) {
            touchHudOverlay.releaseAllInputs()
        }

        if (::surfaceView.isInitialized) {
            if (surfaceView.hasPointerCapture()) {
                surfaceView.releasePointerCapture()
            }
            surfaceView.holder.removeCallback(this)
        }

        if (coreReady.compareAndSet(true, false)) {
            NativeBridge.updateSurface(surface = null, width = 0, height = 0, dpi = 0f)
            val status = NativeBridge.shutdown()
            Log.i(TAG, "NativeBridge.shutdown completed with status=$status")
        }
    }

    // -------------------------------------------------------------------------
    // Window & Input Helpers
    // -------------------------------------------------------------------------

    private fun configureWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun applyImmersiveFullscreen() {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun parseLaunchSpec(intent: Intent?): LaunchSpec? {
        val raw = intent?.getStringExtra(EXTRA_LAUNCH_SPEC_JSON)?.takeIf { it.isNotBlank() }
            ?: return null
        return runCatching {
            json.decodeFromString<LaunchSpec>(raw)
        }.onFailure { err ->
            Log.e(TAG, "Failed to deserialize LaunchSpec", err)
        }.getOrNull()
    }

    private fun isGamepadSource(source: Int): Boolean {
        return (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    private fun isJoystickOrGamepadSource(source: Int): Boolean {
        return (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK ||
            (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
    }

    private fun getCenteredAxisValue(event: MotionEvent, device: InputDevice?, axis: Int): Float {
        val raw = event.getAxisValue(axis)
        val range = device?.getMotionRange(axis, event.source)
        val flat = range?.flat ?: DEFAULT_AXIS_DEADZONE
        return if (abs(raw) > flat) raw else 0f
    }

    private fun eventTimestampNanos(eventTimeMs: Long): Long {
        return if (eventTimeMs > 0L) eventTimeMs * 1_000_000L else System.nanoTime()
    }

    private fun showLaunchErrorScreen(
        stage: String,
        errorMessage: String,
        spec: LaunchSpec?
    ) {
        val diagnosticText = buildString {
            appendLine("[SaltOS Launch Crash Report]")
            appendLine("Stage: $stage")
            if (spec != null) {
                appendLine("Instance: ${spec.instanceName} (MC ${spec.minecraftVersion})")
                appendLine("MainClass: ${spec.mainClass}")
                appendLine("Runtime: ${spec.runtimeId}")
                appendLine("libjvm.so: ${spec.libJvmPath}")
                appendLine("Renderer: ${spec.rendererPluginId} (${spec.rendererPluginSoPath})")
            }
            appendLine()
            appendLine("Error:")
            appendLine(errorMessage)
        }.trim()

        runCatching {
            val logDir = File(filesDir, "logs").apply { mkdirs() }
            File(logDir, "latest-launch-error.txt").writeText(diagnosticText)
        }

        val density = resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val gap = (12 * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0A0A"))
            setPadding(pad, pad * 2, pad, pad)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val title = TextView(this).apply {
            text = "SALTOS // LAUNCH FAILED [$stage]"
            typeface = Typeface.MONOSPACE
            textSize = 15f
            setTextColor(Color.parseColor("#FFFFFF"))
        }

        val logBox = TextView(this).apply {
            text = diagnosticText
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(Color.parseColor("#D4D4D4"))
            setTextIsSelectable(true)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#111111"))
                setStroke((1 * density).toInt().coerceAtLeast(1), Color.parseColor("#525252"))
                cornerRadius = 6 * density
            }
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                topMargin = gap
                bottomMargin = gap
            }
            addView(logBox)
        }

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val copyBtn = Button(this).apply {
            text = "Copy Error Log"
            typeface = Typeface.MONOSPACE
            setTextColor(Color.BLACK)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke((1 * density).toInt().coerceAtLeast(1), Color.parseColor("#737373"))
                cornerRadius = 6 * density
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = gap / 2
            }
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("SaltOS Launch Error", diagnosticText))
                Toast.makeText(this@GameActivity, "Launch error copied", Toast.LENGTH_SHORT).show()
            }
        }

        val closeBtn = Button(this).apply {
            text = "Return to Launcher"
            typeface = Typeface.MONOSPACE
            setTextColor(Color.BLACK)
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke((1 * density).toInt().coerceAtLeast(1), Color.parseColor("#737373"))
                cornerRadius = 6 * density
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = gap / 2
            }
            setOnClickListener { finish() }
        }

        buttonRow.addView(copyBtn)
        buttonRow.addView(closeBtn)

        root.addView(title)
        root.addView(scroll)
        root.addView(buttonRow)
        setContentView(root)
    }

    companion object {
        const val EXTRA_LAUNCH_SPEC_JSON = "com.saltos.launcher.extra.LAUNCH_SPEC_JSON"

        private const val TAG = "SaltOS.GameActivity"
        private const val JVM_THREAD_NAME = "SaltOS-GameJvm"
        private const val DEFAULT_AXIS_DEADZONE = 0.05f

        // GLFW / NativeBridge normalized key & button actions (bridge_lwjgl::KeyAction)
        private const val ACTION_RELEASE = 0
        private const val ACTION_PRESS = 1
        private const val ACTION_REPEAT = 2

        // NativeBridge normalized touch actions (bridge_lwjgl::TouchAction)
        private const val TOUCH_ACTION_DOWN = 0
        private const val TOUCH_ACTION_UP = 1
        private const val TOUCH_ACTION_CANCEL = 3

        private val GAMEPAD_AXES = intArrayOf(
            MotionEvent.AXIS_X,
            MotionEvent.AXIS_Y,
            MotionEvent.AXIS_Z,
            MotionEvent.AXIS_RZ,
            MotionEvent.AXIS_LTRIGGER,
            MotionEvent.AXIS_RTRIGGER,
            MotionEvent.AXIS_HAT_X,
            MotionEvent.AXIS_HAT_Y
        )
    }
}
