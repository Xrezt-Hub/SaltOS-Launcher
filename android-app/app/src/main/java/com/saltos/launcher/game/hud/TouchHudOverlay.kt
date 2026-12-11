// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher.game.hud

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Lightweight, zero-Compose custom [View] rendering the SaltOS Neon Touch HUD over the
 * game [android.view.SurfaceView].
 *
 * Capabilities:
 * - Full multi-touch pointer tracking (WASD + Jump + Attack + Camera Look simultaneously).
 * - Unclaimed touch pointers act as a smooth relative camera look-pad dispatching `MOUSE_MOVE` deltas.
 * - Toggleable controls (e.g. Sneak) latch cleanly on tap.
 * - Built-in interactive Edit Mode (tap `EDIT` or long-press `HUD`) with button drag,
 *   scale/opacity adjustment, atomic save via [HudLayoutRepository], and reset to defaults.
 * - Automatic yielding/hiding when hardware mouse pointer capture is active.
 */
class TouchHudOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /**
     * Normalized GLFW input sink forwarded to `GameActivity` -> `NativeBridge.dispatchInput`.
     */
    interface HudInputListener {
        fun onKeyEvent(glfwKeyCode: Int, action: Int, timestampNanos: Long)
        fun onMouseButtonEvent(glfwButton: Int, action: Int, timestampNanos: Long)
        fun onMouseMoveDelta(dx: Float, dy: Float, timestampNanos: Long)
    }

    private enum class ToolbarAction {
        SCALE_DOWN,
        SCALE_UP,
        OPACITY_DOWN,
        OPACITY_UP,
        RESET,
        SAVE
    }

    private data class ToolbarButton(
        val action: ToolbarAction,
        val label: String,
        val accentArgb: Int,
        val rect: RectF = RectF()
    )

    private var repository: HudLayoutRepository? = null
    private var inputListener: HudInputListener? = null

    private var layout: HudLayout = defaultMinecraftLayout()
    private val buttonRects = HashMap<String, RectF>(32)

    // Runtime state
    private var hudHidden: Boolean = false
    private var editMode: Boolean = false
    private var pointerCaptureActive: Boolean = false

    // Multi-touch gameplay state
    /** Maps active pointerId -> buttonId currently pressed by that pointer. */
    private val pointerToButton = HashMap<Int, String>(8)

    /** Maps buttonId -> count of active pointers currently holding that button. */
    private val buttonHoldCounts = HashMap<String, Int>(16)

    /** Set of toggleable button IDs currently latched in the pressed state. */
    private val toggledButtons = HashSet<String>(8)

    // Relative camera look-pad state
    private var lookPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var lastLookX: Float = 0f
    private var lastLookY: Float = 0f

    // Long-press detection on TOGGLE_HUD_VISIBILITY button to enter Edit Mode
    private val mainHandler = Handler(Looper.getMainLooper())
    private var longPressPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var longPressStartX: Float = 0f
    private var longPressStartY: Float = 0f
    private var longPressTriggered: Boolean = false
    private val longPressRunnable = Runnable {
        if (longPressPointerId != MotionEvent.INVALID_POINTER_ID) {
            longPressTriggered = true
            setEditMode(!editMode)
        }
    }

    // Edit Mode state
    private var selectedButtonId: String? = null
    private var draggingPointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var dragOffsetX: Float = 0f
    private var dragOffsetY: Float = 0f
    private var statusToastText: String? = null
    private val clearToastRunnable = Runnable {
        statusToastText = null
        invalidate()
    }

    private val editToolbarRect = RectF()
    private val editToolbarButtons = listOf(
        ToolbarButton(ToolbarAction.SCALE_DOWN, "SIZE-", Color.parseColor("#38BDF8")),
        ToolbarButton(ToolbarAction.SCALE_UP, "SIZE+", Color.parseColor("#38BDF8")),
        ToolbarButton(ToolbarAction.OPACITY_DOWN, "OPAC-", Color.parseColor("#818CF8")),
        ToolbarButton(ToolbarAction.OPACITY_UP, "OPAC+", Color.parseColor("#818CF8")),
        ToolbarButton(ToolbarAction.RESET, "RESET", Color.parseColor("#F87171")),
        ToolbarButton(ToolbarAction.SAVE, "SAVE", Color.parseColor("#34D399"))
    )

    // Pre-allocated Paints (zero allocations in onDraw)
    private val density = resources.displayMetrics.density
    private val touchSlopPx = 12f * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_PRIMARY
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(34, 56, 189, 248)
        strokeWidth = 1f * density
    }
    private val editBannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(220, 10, 13, 20)
    }
    private val editSubtextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_TEXT_SECONDARY
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
    }
    private val toastBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(225, 17, 22, 34)
    }
    private val toastRect = RectF()

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        setWillNotDraw(false)
    }

    /**
     * Binds the [HudLayoutRepository] and [HudInputListener], immediately loading any saved layout.
     */
    fun bind(repo: HudLayoutRepository, listener: HudInputListener) {
        repository = repo
        inputListener = listener
        layout = repo.load()
        recomputeButtonRects()
        invalidate()
    }

    /**
     * Updates the camera look-pad sensitivity multiplier (`0.2..3.0`).
     */
    fun setLookSensitivity(sensitivity: Float) {
        layout = layout.copy(
            lookSensitivity = sensitivity.coerceIn(
                HudLayout.MIN_SENSITIVITY,
                HudLayout.MAX_SENSITIVITY
            )
        )
    }

    /**
     * Automatically hides and yields the touch HUD & look-pad while hardware mouse pointer
     * capture is active, restoring touch controls as soon as pointer capture ends.
     */
    fun setPointerCaptureActive(active: Boolean) {
        if (pointerCaptureActive == active) return
        pointerCaptureActive = active
        if (active) {
            releaseAllInputs()
            if (editMode) {
                editMode = false
                selectedButtonId = null
                draggingPointerId = MotionEvent.INVALID_POINTER_ID
            }
            visibility = GONE
        } else {
            visibility = VISIBLE
            recomputeButtonRects()
            invalidate()
        }
    }

    /**
     * Toggles interactive Edit Mode, cleanly releasing any active gameplay inputs first.
     */
    fun setEditMode(enabled: Boolean) {
        if (editMode == enabled) return
        releaseAllInputs()
        editMode = enabled
        if (enabled) {
            hudHidden = false
            selectedButtonId = layout.buttons.firstOrNull {
                it.actionType == HudActionType.GLFW_KEY || it.actionType == HudActionType.GLFW_MOUSE_BUTTON
            }?.id
            showStatusToast("EDIT MODE — Drag controls, tap SIZE/OPAC, then SAVE")
        } else {
            selectedButtonId = null
            draggingPointerId = MotionEvent.INVALID_POINTER_ID
        }
        recomputeButtonRects()
        invalidate()
    }

    /**
     * Releases all currently pressed and toggled virtual keys/buttons so no stuck inputs remain.
     */
    fun releaseAllInputs() {
        cancelHudLongPress()
        val now = System.nanoTime()

        // Release all held non-toggleable buttons
        val heldIds = buttonHoldCounts.keys.toList()
        buttonHoldCounts.clear()
        pointerToButton.clear()
        for (id in heldIds) {
            val spec = findButtonById(id) ?: continue
            if (!spec.toggleable) {
                dispatchButtonAction(spec, GlfwCodes.ACTION_RELEASE, now)
            }
        }

        // Release all latched toggleable buttons
        val latchedIds = toggledButtons.toList()
        toggledButtons.clear()
        for (id in latchedIds) {
            val spec = findButtonById(id) ?: continue
            dispatchButtonAction(spec, GlfwCodes.ACTION_RELEASE, now)
        }

        // Reset camera look-pad tracking
        lookPointerId = MotionEvent.INVALID_POINTER_ID
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeButtonRects()
    }

    override fun onDetachedFromWindow() {
        releaseAllInputs()
        mainHandler.removeCallbacks(clearToastRunnable)
        super.onDetachedFromWindow()
    }

    // -------------------------------------------------------------------------
    // Rendering
    // -------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (pointerCaptureActive || width <= 0 || height <= 0) return

        if (editMode) {
            drawEditGrid(canvas)
        }

        for (spec in layout.buttons) {
            if (hudHidden && spec.actionType != HudActionType.TOGGLE_HUD_VISIBILITY) {
                continue
            }
            val rect = buttonRects[spec.id] ?: continue
            drawHudButton(canvas, spec, rect)
        }

        if (editMode) {
            drawEditToolbar(canvas)
        }

        statusToastText?.let { drawStatusToast(canvas, it) }
    }

    private fun drawEditGrid(canvas: Canvas) {
        val stepPx = 40f * density
        var x = stepPx
        while (x < width) {
            canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint)
            x += stepPx
        }
        var y = stepPx
        while (y < height) {
            canvas.drawLine(0f, y, width.toFloat(), y, gridPaint)
            y += stepPx
        }
    }

    private fun drawHudButton(canvas: Canvas, spec: HudButtonSpec, rect: RectF) {
        val isHeld = (buttonHoldCounts[spec.id] ?: 0) > 0
        val isToggled = toggledButtons.contains(spec.id)
        val isSelectedInEdit = editMode && spec.id == selectedButtonId
        val isActive = isHeld || isToggled || (spec.actionType == HudActionType.TOGGLE_EDIT_MODE && editMode)

        val baseOpacity = if (hudHidden && spec.actionType == HudActionType.TOGGLE_HUD_VISIBILITY) {
            0.35f
        } else {
            (spec.opacity * layout.globalOpacity).coerceIn(0.15f, 1.0f)
        }

        val accentInt = spec.accentColorArgb.toInt()
        val radius = spec.cornerRadiusDp * density * layout.globalScale.coerceIn(0.7f, 1.3f)

        // Background fill
        if (isActive) {
            fillPaint.color = withAlpha(accentInt, (baseOpacity * 0.42f * 255f).roundToInt())
        } else {
            fillPaint.color = withAlpha(COLOR_OBSIDIAN, (baseOpacity * 0.72f * 255f).roundToInt())
        }
        canvas.drawRoundRect(rect, radius, radius, fillPaint)

        // Outer neon glow when active or selected in Edit Mode
        if (isActive || isSelectedInEdit) {
            glowPaint.color = withAlpha(
                if (isSelectedInEdit) COLOR_AMBER else accentInt,
                if (isSelectedInEdit) 190 else 130
            )
            canvas.drawRoundRect(rect, radius, radius, glowPaint)
        }

        // Crisp neon border
        borderPaint.color = withAlpha(
            if (isSelectedInEdit) COLOR_AMBER else accentInt,
            ((if (isActive || isSelectedInEdit) 0.98f else 0.70f) * baseOpacity * 255f).roundToInt()
        )
        canvas.drawRoundRect(rect, radius, radius, borderPaint)

        // Label text
        val minDim = minOf(rect.width(), rect.height())
        labelPaint.textSize = (minDim * 0.34f).coerceIn(10f * density, 18f * density)
        labelPaint.color = withAlpha(
            if (isActive) Color.WHITE else COLOR_TEXT_PRIMARY,
            (baseOpacity.coerceAtLeast(0.45f) * 255f).roundToInt()
        )
        val textBaseline = rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) * 0.5f
        canvas.drawText(spec.label, rect.centerX(), textBaseline, labelPaint)

        // Subtle latch indicator dot for toggleable buttons
        if (spec.toggleable) {
            fillPaint.color = if (isToggled) {
                COLOR_EMERALD
            } else {
                withAlpha(COLOR_TEXT_SECONDARY, (baseOpacity * 140f).roundToInt())
            }
            val dotRadius = 2.8f * density
            canvas.drawCircle(
                rect.right - 7f * density,
                rect.top + 7f * density,
                dotRadius,
                fillPaint
            )
        }
    }

    private fun drawEditToolbar(canvas: Canvas) {
        val barWidth = (width * 0.62f).coerceIn(320f * density, 560f * density)
        val barHeight = 56f * density
        val left = (width - barWidth) * 0.5f
        val top = 12f * density
        editToolbarRect.set(left, top, left + barWidth, top + barHeight)

        val corner = 14f * density
        canvas.drawRoundRect(editToolbarRect, corner, corner, editBannerPaint)
        borderPaint.color = withAlpha(COLOR_CYAN, 180)
        canvas.drawRoundRect(editToolbarRect, corner, corner, borderPaint)

        val padX = 8f * density
        val gap = 6f * density
        val btnTop = editToolbarRect.top + 8f * density
        val btnBottom = editToolbarRect.top + 36f * density
        val usableW = editToolbarRect.width() - padX * 2 - gap * (editToolbarButtons.size - 1)
        val btnW = usableW / editToolbarButtons.size

        for (i in editToolbarButtons.indices) {
            val btn = editToolbarButtons[i]
            val bx = editToolbarRect.left + padX + i * (btnW + gap)
            btn.rect.set(bx, btnTop, bx + btnW, btnBottom)

            fillPaint.color = withAlpha(btn.accentArgb, 52)
            canvas.drawRoundRect(btn.rect, 8f * density, 8f * density, fillPaint)
            borderPaint.color = withAlpha(btn.accentArgb, 210)
            canvas.drawRoundRect(btn.rect, 8f * density, 8f * density, borderPaint)

            labelPaint.textSize = 11f * density
            labelPaint.color = COLOR_TEXT_PRIMARY
            val baseline = btn.rect.centerY() - (labelPaint.descent() + labelPaint.ascent()) * 0.5f
            canvas.drawText(btn.label, btn.rect.centerX(), baseline, labelPaint)
        }

        val selected = selectedButtonId?.let { findButtonById(it) }
        val infoText = if (selected != null) {
            "${selected.label}  x=${(selected.xFraction * 100).roundToInt()}%  y=${(selected.yFraction * 100).roundToInt()}%  " +
                "size=${selected.widthDp.roundToInt()}dp  opac=${(selected.opacity * 100).roundToInt()}%"
        } else {
            "Global scale=${(layout.globalScale * 100).roundToInt()}%  opac=${(layout.globalOpacity * 100).roundToInt()}%"
        }
        canvas.drawText(infoText, editToolbarRect.centerX(), editToolbarRect.bottom - 5f * density, editSubtextPaint)
    }

    private fun drawStatusToast(canvas: Canvas, message: String) {
        val textW = editSubtextPaint.measureText(message)
        val padH = 14f * density
        val padV = 7f * density
        val cx = width * 0.5f
        val cy = if (editMode) editToolbarRect.bottom + 22f * density else 32f * density
        toastRect.set(
            cx - textW * 0.5f - padH,
            cy - 10f * density - padV,
            cx + textW * 0.5f + padH,
            cy + 6f * density + padV
        )
        canvas.drawRoundRect(toastRect, 10f * density, 10f * density, toastBgPaint)
        borderPaint.color = withAlpha(COLOR_CYAN, 140)
        canvas.drawRoundRect(toastRect, 10f * density, 10f * density, borderPaint)
        val baseline = toastRect.centerY() - (editSubtextPaint.descent() + editSubtextPaint.ascent()) * 0.5f
        canvas.drawText(message, toastRect.centerX(), baseline, editSubtextPaint)
    }

    // -------------------------------------------------------------------------
    // Multi-Touch Input & Edit Mode Gestures
    // -------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Yield immediately to hardware mouse events so SurfaceView can capture pointer seamlessly.
        if (pointerCaptureActive || isHardwareMouseEvent(event)) {
            return false
        }

        return if (editMode) {
            handleEditModeTouch(event)
        } else {
            handleGameplayTouch(event)
        }
    }

    private fun handleGameplayTouch(event: MotionEvent): Boolean {
        val ts = eventTimestampNanos(event.eventTime)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val pointerId = event.getPointerId(index)
                val x = event.getX(index)
                val y = event.getY(index)

                val hit = hitTestButton(x, y)
                if (hit != null) {
                    onButtonPointerDown(pointerId, hit, x, y, ts)
                } else if (lookPointerId == MotionEvent.INVALID_POINTER_ID) {
                    lookPointerId = pointerId
                    lastLookX = x
                    lastLookY = y
                }
                invalidate()
            }

            MotionEvent.ACTION_MOVE -> {
                // Cancel long-press if finger drifted beyond slop
                if (longPressPointerId != MotionEvent.INVALID_POINTER_ID) {
                    val lpIdx = event.findPointerIndex(longPressPointerId)
                    if (lpIdx >= 0) {
                        val dist = hypot(
                            event.getX(lpIdx) - longPressStartX,
                            event.getY(lpIdx) - longPressStartY
                        )
                        if (dist > touchSlopPx) {
                            cancelHudLongPress()
                        }
                    }
                }

                // Process smooth relative camera look-pad deltas
                if (lookPointerId != MotionEvent.INVALID_POINTER_ID) {
                    val lookIdx = event.findPointerIndex(lookPointerId)
                    if (lookIdx >= 0) {
                        val nx = event.getX(lookIdx)
                        val ny = event.getY(lookIdx)
                        val rawDx = nx - lastLookX
                        val rawDy = ny - lastLookY
                        if (abs(rawDx) > 0.01f || abs(rawDy) > 0.01f) {
                            val sens = layout.lookSensitivity * BASE_LOOK_SENSITIVITY
                            inputListener?.onMouseMoveDelta(rawDx * sens, rawDy * sens, ts)
                            lastLookX = nx
                            lastLookY = ny
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_POINTER_UP -> {
                val index = event.actionIndex
                val pointerId = event.getPointerId(index)
                onGameplayPointerUp(pointerId, ts)
                // ACTION_UP is strictly the final finger leaving the screen; sweep any
                // orphaned non-toggleable pointers to guarantee zero stuck keys on OEM quirks.
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    releaseOrphanedHeldPointers(ts)
                }
                invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                releaseAllInputs()
            }
        }
        return true
    }

    private fun onButtonPointerDown(
        pointerId: Int,
        spec: HudButtonSpec,
        x: Float,
        y: Float,
        ts: Long
    ) {
        pointerToButton[pointerId] = spec.id

        when (spec.actionType) {
            HudActionType.TOGGLE_HUD_VISIBILITY -> {
                // Schedule long-press -> Edit Mode; short tap will toggle visibility on UP.
                longPressPointerId = pointerId
                longPressStartX = x
                longPressStartY = y
                longPressTriggered = false
                mainHandler.removeCallbacks(longPressRunnable)
                mainHandler.postDelayed(longPressRunnable, LONG_PRESS_EDIT_MS)
            }

            HudActionType.TOGGLE_EDIT_MODE -> {
                // Handled cleanly on pointer UP so Edit Mode doesn't inherit the initiating tap.
            }

            HudActionType.GLFW_KEY,
            HudActionType.GLFW_MOUSE_BUTTON -> {
                if (spec.toggleable) {
                    val nowActive = if (toggledButtons.contains(spec.id)) {
                        toggledButtons.remove(spec.id)
                        false
                    } else {
                        toggledButtons.add(spec.id)
                        true
                    }
                    dispatchButtonAction(
                        spec,
                        if (nowActive) GlfwCodes.ACTION_PRESS else GlfwCodes.ACTION_RELEASE,
                        ts
                    )
                } else {
                    val prevCount = buttonHoldCounts[spec.id] ?: 0
                    buttonHoldCounts[spec.id] = prevCount + 1
                    if (prevCount == 0) {
                        dispatchButtonAction(spec, GlfwCodes.ACTION_PRESS, ts)
                    }
                }
            }
        }
    }

    private fun onGameplayPointerUp(pointerId: Int, ts: Long) {
        if (pointerId == lookPointerId) {
            lookPointerId = MotionEvent.INVALID_POINTER_ID
            return
        }

        val buttonId = pointerToButton.remove(pointerId) ?: return
        val spec = findButtonById(buttonId) ?: return

        when (spec.actionType) {
            HudActionType.TOGGLE_HUD_VISIBILITY -> {
                val wasLongPress = (pointerId == longPressPointerId && longPressTriggered)
                if (pointerId == longPressPointerId) {
                    cancelHudLongPress()
                }
                if (!wasLongPress) {
                    hudHidden = !hudHidden
                    if (hudHidden) {
                        releaseAllInputs()
                    }
                }
            }

            HudActionType.TOGGLE_EDIT_MODE -> {
                setEditMode(true)
            }

            HudActionType.GLFW_KEY,
            HudActionType.GLFW_MOUSE_BUTTON -> {
                if (!spec.toggleable) {
                    val nextCount = ((buttonHoldCounts[spec.id] ?: 1) - 1).coerceAtLeast(0)
                    if (nextCount == 0) {
                        buttonHoldCounts.remove(spec.id)
                        dispatchButtonAction(spec, GlfwCodes.ACTION_RELEASE, ts)
                    } else {
                        buttonHoldCounts[spec.id] = nextCount
                    }
                }
            }
        }
    }

    private fun handleEditModeTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x
                val y = event.y

                // Check edit toolbar buttons first
                for (tb in editToolbarButtons) {
                    if (tb.rect.contains(x, y)) {
                        handleToolbarAction(tb.action)
                        invalidate()
                        return true
                    }
                }

                // Check HUD buttons for selection + drag
                val hit = hitTestButton(x, y)
                if (hit != null) {
                    selectedButtonId = hit.id
                    draggingPointerId = event.getPointerId(0)
                    val rect = buttonRects[hit.id]
                    if (rect != null) {
                        dragOffsetX = x - rect.centerX()
                        dragOffsetY = y - rect.centerY()
                    } else {
                        dragOffsetX = 0f
                        dragOffsetY = 0f
                    }
                } else {
                    selectedButtonId = null
                    draggingPointerId = MotionEvent.INVALID_POINTER_ID
                }
                invalidate()
            }

            MotionEvent.ACTION_MOVE -> {
                if (draggingPointerId != MotionEvent.INVALID_POINTER_ID && width > 0 && height > 0) {
                    val idx = event.findPointerIndex(draggingPointerId)
                    val targetId = selectedButtonId
                    if (idx >= 0 && targetId != null) {
                        val centerX = event.getX(idx) - dragOffsetX
                        val centerY = event.getY(idx) - dragOffsetY
                        val newXFrac = (centerX / width.toFloat())
                            .coerceIn(HudButtonSpec.MIN_FRACTION, HudButtonSpec.MAX_FRACTION)
                        val newYFrac = (centerY / height.toFloat())
                            .coerceIn(HudButtonSpec.MIN_FRACTION, HudButtonSpec.MAX_FRACTION)
                        updateButtonSpec(targetId) {
                            it.copy(xFraction = newXFrac, yFraction = newYFrac)
                        }
                        recomputeButtonRects()
                        invalidate()
                    }
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == draggingPointerId) {
                    draggingPointerId = MotionEvent.INVALID_POINTER_ID
                    invalidate()
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                draggingPointerId = MotionEvent.INVALID_POINTER_ID
                invalidate()
            }
        }
        return true
    }

    private fun handleToolbarAction(action: ToolbarAction) {
        val selectedId = selectedButtonId
        when (action) {
            ToolbarAction.SCALE_DOWN -> {
                if (selectedId != null) {
                    updateButtonSpec(selectedId) {
                        it.copy(
                            widthDp = (it.widthDp * 0.9f).coerceAtLeast(HudButtonSpec.MIN_BUTTON_DP),
                            heightDp = (it.heightDp * 0.9f).coerceAtLeast(HudButtonSpec.MIN_BUTTON_DP)
                        )
                    }
                } else {
                    layout = layout.copy(
                        globalScale = (layout.globalScale - 0.1f)
                            .coerceIn(HudLayout.MIN_SCALE, HudLayout.MAX_SCALE)
                    )
                }
                recomputeButtonRects()
            }

            ToolbarAction.SCALE_UP -> {
                if (selectedId != null) {
                    updateButtonSpec(selectedId) {
                        it.copy(
                            widthDp = (it.widthDp * 1.1f).coerceAtMost(HudButtonSpec.MAX_BUTTON_DP),
                            heightDp = (it.heightDp * 1.1f).coerceAtMost(HudButtonSpec.MAX_BUTTON_DP)
                        )
                    }
                } else {
                    layout = layout.copy(
                        globalScale = (layout.globalScale + 0.1f)
                            .coerceIn(HudLayout.MIN_SCALE, HudLayout.MAX_SCALE)
                    )
                }
                recomputeButtonRects()
            }

            ToolbarAction.OPACITY_DOWN -> {
                if (selectedId != null) {
                    updateButtonSpec(selectedId) {
                        it.copy(opacity = (it.opacity - 0.1f).coerceAtLeast(HudButtonSpec.MIN_OPACITY))
                    }
                } else {
                    layout = layout.copy(
                        globalOpacity = (layout.globalOpacity - 0.1f)
                            .coerceIn(HudLayout.MIN_GLOBAL_OPACITY, 1.0f)
                    )
                }
            }

            ToolbarAction.OPACITY_UP -> {
                if (selectedId != null) {
                    updateButtonSpec(selectedId) {
                        it.copy(opacity = (it.opacity + 0.1f).coerceAtMost(HudButtonSpec.MAX_OPACITY))
                    }
                } else {
                    layout = layout.copy(
                        globalOpacity = (layout.globalOpacity + 0.1f)
                            .coerceIn(HudLayout.MIN_GLOBAL_OPACITY, 1.0f)
                    )
                }
            }

            ToolbarAction.RESET -> {
                val resetResult = repository?.resetToDefault()
                layout = resetResult?.getOrElse { defaultMinecraftLayout() } ?: defaultMinecraftLayout()
                recomputeButtonRects()
                showStatusToast("Layout reset to default")
            }

            ToolbarAction.SAVE -> {
                val result = repository?.save(layout)
                if (result != null && result.isFailure) {
                    Log.e(TAG, "Failed to persist HUD layout", result.exceptionOrNull())
                    showStatusToast("Save failed — check storage")
                } else {
                    setEditMode(false)
                    showStatusToast("HUD layout saved")
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun releaseOrphanedHeldPointers(ts: Long) {
        if (lookPointerId != MotionEvent.INVALID_POINTER_ID) {
            lookPointerId = MotionEvent.INVALID_POINTER_ID
        }
        if (pointerToButton.isEmpty() && buttonHoldCounts.isEmpty()) return
        cancelHudLongPress()
        pointerToButton.clear()
        val remainingIds = buttonHoldCounts.keys.toList()
        buttonHoldCounts.clear()
        for (id in remainingIds) {
            val spec = findButtonById(id) ?: continue
            if (!spec.toggleable) {
                dispatchButtonAction(spec, GlfwCodes.ACTION_RELEASE, ts)
            }
        }
    }

    private fun dispatchButtonAction(spec: HudButtonSpec, action: Int, timestampNanos: Long) {
        val listener = inputListener ?: return
        when (spec.actionType) {
            HudActionType.GLFW_KEY -> listener.onKeyEvent(spec.code, action, timestampNanos)
            HudActionType.GLFW_MOUSE_BUTTON -> listener.onMouseButtonEvent(spec.code, action, timestampNanos)
            HudActionType.TOGGLE_EDIT_MODE,
            HudActionType.TOGGLE_HUD_VISIBILITY -> Unit
        }
    }

    private fun recomputeButtonRects() {
        buttonRects.clear()
        if (width <= 0 || height <= 0) return

        val scale = layout.globalScale.coerceIn(HudLayout.MIN_SCALE, HudLayout.MAX_SCALE)
        for (spec in layout.buttons) {
            val wPx = spec.widthDp * density * scale
            val hPx = spec.heightDp * density * scale
            val cx = spec.xFraction * width.toFloat()
            val cy = spec.yFraction * height.toFloat()
            val halfW = wPx * 0.5f
            val halfH = hPx * 0.5f
            buttonRects[spec.id] = RectF(
                (cx - halfW).coerceIn(0f, (width - wPx).coerceAtLeast(0f)),
                (cy - halfH).coerceIn(0f, (height - hPx).coerceAtLeast(0f)),
                (cx + halfW).coerceIn(wPx.coerceAtMost(width.toFloat()), width.toFloat()),
                (cy + halfH).coerceIn(hPx.coerceAtMost(height.toFloat()), height.toFloat())
            )
        }
    }

    private fun hitTestButton(x: Float, y: Float): HudButtonSpec? {
        // Iterate in reverse draw order so top-most buttons win overlaps.
        for (i in layout.buttons.lastIndex downTo 0) {
            val spec = layout.buttons[i]
            if (hudHidden && spec.actionType != HudActionType.TOGGLE_HUD_VISIBILITY) {
                continue
            }
            val rect = buttonRects[spec.id] ?: continue
            if (rect.contains(x, y)) {
                return spec
            }
        }
        return null
    }

    private fun findButtonById(id: String): HudButtonSpec? =
        layout.buttons.firstOrNull { it.id == id }

    private fun updateButtonSpec(id: String, transform: (HudButtonSpec) -> HudButtonSpec) {
        layout = layout.copy(
            buttons = layout.buttons.map { spec ->
                if (spec.id == id) transform(spec).sanitized() else spec
            }
        )
    }

    private fun cancelHudLongPress() {
        longPressPointerId = MotionEvent.INVALID_POINTER_ID
        longPressTriggered = false
        mainHandler.removeCallbacks(longPressRunnable)
    }

    private fun showStatusToast(message: String) {
        statusToastText = message
        mainHandler.removeCallbacks(clearToastRunnable)
        mainHandler.postDelayed(clearToastRunnable, STATUS_TOAST_DURATION_MS)
        invalidate()
    }

    private fun isHardwareMouseEvent(event: MotionEvent): Boolean {
        if ((event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) return true
        if ((event.source and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE) return true
        return event.pointerCount > 0 && event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
    }

    private fun eventTimestampNanos(eventTimeMs: Long): Long =
        if (eventTimeMs > 0L) eventTimeMs * 1_000_000L else System.nanoTime()

    private fun withAlpha(argb: Int, alpha: Int): Int {
        val clamped = alpha.coerceIn(0, 255)
        return (clamped shl 24) or (argb and 0x00FFFFFF)
    }

    companion object {
        private const val TAG = "SaltOS.TouchHudOverlay"
        private const val LONG_PRESS_EDIT_MS = 550L
        private const val STATUS_TOAST_DURATION_MS = 2600L
        private const val BASE_LOOK_SENSITIVITY = 1.0f

        private val COLOR_OBSIDIAN = Color.parseColor("#0A0D14")
        private val COLOR_CYAN = Color.parseColor("#38BDF8")
        private val COLOR_EMERALD = Color.parseColor("#34D399")
        private val COLOR_AMBER = Color.parseColor("#FBBF24")
        private val COLOR_TEXT_PRIMARY = Color.parseColor("#F1F5F9")
        private val COLOR_TEXT_SECONDARY = Color.parseColor("#94A3B8")
    }
}
