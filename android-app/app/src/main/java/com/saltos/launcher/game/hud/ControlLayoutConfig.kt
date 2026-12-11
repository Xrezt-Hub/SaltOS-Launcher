// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

package com.saltos.launcher.game.hud

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Normalized GLFW key, mouse button, and action constants matching
 * `core-native` (`bridge_lwjgl::KeyAction` and LWJGL 3 GLFW codes).
 */
object GlfwCodes {
    // Normalized KeyAction / MouseButton action values
    const val ACTION_RELEASE = 0
    const val ACTION_PRESS = 1
    const val ACTION_REPEAT = 2

    // Mouse buttons
    const val MOUSE_BUTTON_LEFT = 0
    const val MOUSE_BUTTON_RIGHT = 1
    const val MOUSE_BUTTON_MIDDLE = 2

    // Movement & core gameplay keys
    const val KEY_SPACE = 32
    const val KEY_W = 87
    const val KEY_A = 65
    const val KEY_S = 83
    const val KEY_D = 68
    const val KEY_E = 69
    const val KEY_T = 84
    const val KEY_LEFT_SHIFT = 340
    const val KEY_LEFT_CONTROL = 341

    // Utility & function keys
    const val KEY_ESCAPE = 256
    const val KEY_F3 = 292
    const val KEY_F5 = 294

    // Hotbar 1..9
    const val KEY_1 = 49
    const val KEY_2 = 50
    const val KEY_3 = 51
    const val KEY_4 = 52
    const val KEY_5 = 53
    const val KEY_6 = 54
    const val KEY_7 = 55
    const val KEY_8 = 56
    const val KEY_9 = 57
}

/**
 * Neon HUD accent colors (standard Android ARGB ints, zero Compose dependency).
 */
object HudAccentColors {
    const val CYAN: Long = 0xFF38BDF8L
    const val INDIGO: Long = 0xFF818CF8L
    const val EMERALD: Long = 0xFF34D399L
    const val AMBER: Long = 0xFFFBBF24L
    const val CORAL: Long = 0xFFF87171L
    const val SLATE_LIGHT: Long = 0xFF94A3B8L
}

/**
 * Action semantics for a virtual HUD control button.
 */
@Serializable
enum class HudActionType {
    /** Dispatches a normalized GLFW key Press(1) / Release(0) event via `InputEventType.KEY`. */
    GLFW_KEY,

    /** Dispatches a normalized GLFW mouse button Press(1) / Release(0) event via `InputEventType.MOUSE_BUTTON`. */
    GLFW_MOUSE_BUTTON,

    /** Enters or exits interactive HUD Edit Mode (drag, resize, opacity, save/reset). */
    TOGGLE_EDIT_MODE,

    /** Hides or shows gameplay HUD controls while keeping this toggle accessible. */
    TOGGLE_HUD_VISIBILITY
}

/**
 * Serializable specification for a single virtual touch button on [TouchHudOverlay].
 *
 * Coordinates [xFraction] and [yFraction] represent the normalized center of the button
 * relative to the overlay's width and height (`0.0..1.0`), ensuring layouts adapt cleanly
 * across aspect ratios and display cutouts.
 */
@Serializable
data class HudButtonSpec(
    val id: String,
    val label: String,
    val actionType: HudActionType,
    val code: Int = 0,
    val xFraction: Float,
    val yFraction: Float,
    val widthDp: Float,
    val heightDp: Float,
    val opacity: Float = 0.72f,
    val toggleable: Boolean = false,
    val accentColorArgb: Long = HudAccentColors.CYAN,
    val cornerRadiusDp: Float = 12f
) {
    fun sanitized(): HudButtonSpec = copy(
        xFraction = xFraction.coerceIn(MIN_FRACTION, MAX_FRACTION),
        yFraction = yFraction.coerceIn(MIN_FRACTION, MAX_FRACTION),
        widthDp = widthDp.coerceIn(MIN_BUTTON_DP, MAX_BUTTON_DP),
        heightDp = heightDp.coerceIn(MIN_BUTTON_DP, MAX_BUTTON_DP),
        opacity = opacity.coerceIn(MIN_OPACITY, MAX_OPACITY),
        cornerRadiusDp = cornerRadiusDp.coerceIn(4f, 48f)
    )

    companion object {
        const val MIN_FRACTION = 0.03f
        const val MAX_FRACTION = 0.97f
        const val MIN_BUTTON_DP = 28f
        const val MAX_BUTTON_DP = 140f
        const val MIN_OPACITY = 0.15f
        const val MAX_OPACITY = 1.0f
    }
}

/**
 * Serializable root model for a customizable SaltOS Neon Touch HUD layout.
 */
@Serializable
data class HudLayout(
    val version: Int = CURRENT_SCHEMA_VERSION,
    val name: String = "Default",
    val globalScale: Float = 1.0f,
    val globalOpacity: Float = 1.0f,
    val lookSensitivity: Float = 1.0f,
    val buttons: List<HudButtonSpec>
) {
    fun sanitized(): HudLayout = copy(
        version = version.coerceAtLeast(1),
        globalScale = globalScale.coerceIn(MIN_SCALE, MAX_SCALE),
        globalOpacity = globalOpacity.coerceIn(MIN_GLOBAL_OPACITY, 1.0f),
        lookSensitivity = lookSensitivity.coerceIn(MIN_SENSITIVITY, MAX_SENSITIVITY),
        buttons = buttons.map { it.sanitized() }
    )

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val MIN_SCALE = 0.55f
        const val MAX_SCALE = 1.60f
        const val MIN_GLOBAL_OPACITY = 0.20f
        const val MIN_SENSITIVITY = 0.20f
        const val MAX_SENSITIVITY = 3.00f
    }
}

/**
 * Ergonomic landscape default layout for Minecraft Java Edition on touchscreens.
 *
 * Layout zones:
 * - Top-left: `ESC`, `F3`, `F5`, `CHAT`
 * - Top-right: `EDIT`, `HUD` (long-press `HUD` also toggles Edit Mode)
 * - Bottom-left: WASD movement cluster with toggleable `SNK` in the center and `SPR` above-left
 * - Bottom-center: Hotbar slots `1`–`9` (`49..57`)
 * - Bottom-right: `ATK` (LMB=0), `USE` (RMB=1), `JUMP` (Space=32), `INV` (`E`=69)
 * - Center-upper canvas: unobstructed relative camera look-pad
 */
fun defaultMinecraftLayout(): HudLayout {
    val buttons = buildList {
        // Top-left utility cluster
        add(
            HudButtonSpec(
                id = "esc",
                label = "ESC",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_ESCAPE,
                xFraction = 0.055f,
                yFraction = 0.085f,
                widthDp = 48f,
                heightDp = 34f,
                opacity = 0.68f,
                accentColorArgb = HudAccentColors.SLATE_LIGHT,
                cornerRadiusDp = 10f
            )
        )
        add(
            HudButtonSpec(
                id = "f3",
                label = "F3",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_F3,
                xFraction = 0.125f,
                yFraction = 0.085f,
                widthDp = 44f,
                heightDp = 34f,
                opacity = 0.65f,
                accentColorArgb = HudAccentColors.SLATE_LIGHT,
                cornerRadiusDp = 10f
            )
        )
        add(
            HudButtonSpec(
                id = "f5",
                label = "F5",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_F5,
                xFraction = 0.190f,
                yFraction = 0.085f,
                widthDp = 44f,
                heightDp = 34f,
                opacity = 0.65f,
                accentColorArgb = HudAccentColors.SLATE_LIGHT,
                cornerRadiusDp = 10f
            )
        )
        add(
            HudButtonSpec(
                id = "chat",
                label = "CHAT",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_T,
                xFraction = 0.265f,
                yFraction = 0.085f,
                widthDp = 54f,
                heightDp = 34f,
                opacity = 0.68f,
                accentColorArgb = HudAccentColors.INDIGO,
                cornerRadiusDp = 10f
            )
        )

        // Top-right HUD meta controls
        add(
            HudButtonSpec(
                id = "edit_mode",
                label = "EDIT",
                actionType = HudActionType.TOGGLE_EDIT_MODE,
                code = 0,
                xFraction = 0.870f,
                yFraction = 0.085f,
                widthDp = 50f,
                heightDp = 34f,
                opacity = 0.68f,
                accentColorArgb = HudAccentColors.AMBER,
                cornerRadiusDp = 10f
            )
        )
        add(
            HudButtonSpec(
                id = "toggle_hud",
                label = "HUD",
                actionType = HudActionType.TOGGLE_HUD_VISIBILITY,
                code = 0,
                xFraction = 0.945f,
                yFraction = 0.085f,
                widthDp = 50f,
                heightDp = 34f,
                opacity = 0.72f,
                accentColorArgb = HudAccentColors.CYAN,
                cornerRadiusDp = 10f
            )
        )

        // Bottom-left movement cluster (WASD + toggleable Sneak + Sprint)
        add(
            HudButtonSpec(
                id = "move_w",
                label = "W",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_W,
                xFraction = 0.135f,
                yFraction = 0.56f,
                widthDp = 54f,
                heightDp = 54f,
                opacity = 0.76f,
                accentColorArgb = HudAccentColors.CYAN,
                cornerRadiusDp = 14f
            )
        )
        add(
            HudButtonSpec(
                id = "move_a",
                label = "A",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_A,
                xFraction = 0.062f,
                yFraction = 0.72f,
                widthDp = 54f,
                heightDp = 54f,
                opacity = 0.76f,
                accentColorArgb = HudAccentColors.CYAN,
                cornerRadiusDp = 14f
            )
        )
        add(
            HudButtonSpec(
                id = "move_s",
                label = "S",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_S,
                xFraction = 0.135f,
                yFraction = 0.88f,
                widthDp = 54f,
                heightDp = 54f,
                opacity = 0.76f,
                accentColorArgb = HudAccentColors.CYAN,
                cornerRadiusDp = 14f
            )
        )
        add(
            HudButtonSpec(
                id = "move_d",
                label = "D",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_D,
                xFraction = 0.208f,
                yFraction = 0.72f,
                widthDp = 54f,
                heightDp = 54f,
                opacity = 0.76f,
                accentColorArgb = HudAccentColors.CYAN,
                cornerRadiusDp = 14f
            )
        )
        add(
            HudButtonSpec(
                id = "sneak",
                label = "SNK",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_LEFT_SHIFT,
                xFraction = 0.135f,
                yFraction = 0.72f,
                widthDp = 46f,
                heightDp = 46f,
                opacity = 0.74f,
                toggleable = true,
                accentColorArgb = HudAccentColors.AMBER,
                cornerRadiusDp = 12f
            )
        )
        add(
            HudButtonSpec(
                id = "sprint",
                label = "SPR",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_LEFT_CONTROL,
                xFraction = 0.062f,
                yFraction = 0.56f,
                widthDp = 48f,
                heightDp = 44f,
                opacity = 0.72f,
                toggleable = false,
                accentColorArgb = HudAccentColors.EMERALD,
                cornerRadiusDp = 12f
            )
        )

        // Bottom-right action cluster (Attack, Use, Jump, Inventory)
        add(
            HudButtonSpec(
                id = "attack",
                label = "ATK",
                actionType = HudActionType.GLFW_MOUSE_BUTTON,
                code = GlfwCodes.MOUSE_BUTTON_LEFT,
                xFraction = 0.815f,
                yFraction = 0.56f,
                widthDp = 62f,
                heightDp = 54f,
                opacity = 0.80f,
                accentColorArgb = HudAccentColors.CORAL,
                cornerRadiusDp = 14f
            )
        )
        add(
            HudButtonSpec(
                id = "use",
                label = "USE",
                actionType = HudActionType.GLFW_MOUSE_BUTTON,
                code = GlfwCodes.MOUSE_BUTTON_RIGHT,
                xFraction = 0.920f,
                yFraction = 0.56f,
                widthDp = 62f,
                heightDp = 54f,
                opacity = 0.80f,
                accentColorArgb = HudAccentColors.EMERALD,
                cornerRadiusDp = 14f
            )
        )
        add(
            HudButtonSpec(
                id = "jump",
                label = "JUMP",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_SPACE,
                xFraction = 0.905f,
                yFraction = 0.79f,
                widthDp = 68f,
                heightDp = 68f,
                opacity = 0.82f,
                accentColorArgb = HudAccentColors.CYAN,
                cornerRadiusDp = 20f
            )
        )
        add(
            HudButtonSpec(
                id = "inventory",
                label = "INV",
                actionType = HudActionType.GLFW_KEY,
                code = GlfwCodes.KEY_E,
                xFraction = 0.790f,
                yFraction = 0.79f,
                widthDp = 52f,
                heightDp = 48f,
                opacity = 0.74f,
                accentColorArgb = HudAccentColors.INDIGO,
                cornerRadiusDp = 12f
            )
        )

        // Bottom-center Hotbar 1..9 (GLFW 49..57)
        val hotbarStartX = 0.30f
        val hotbarStepX = 0.05f
        for (slot in 0 until 9) {
            val number = slot + 1
            add(
                HudButtonSpec(
                    id = "hotbar_$number",
                    label = number.toString(),
                    actionType = HudActionType.GLFW_KEY,
                    code = GlfwCodes.KEY_1 + slot,
                    xFraction = hotbarStartX + slot * hotbarStepX,
                    yFraction = 0.915f,
                    widthDp = 36f,
                    heightDp = 36f,
                    opacity = 0.70f,
                    accentColorArgb = HudAccentColors.INDIGO,
                    cornerRadiusDp = 9f
                )
            )
        }
    }

    return HudLayout(
        version = HudLayout.CURRENT_SCHEMA_VERSION,
        name = "Default",
        globalScale = 1.0f,
        globalOpacity = 1.0f,
        lookSensitivity = 1.0f,
        buttons = buttons
    )
}

/**
 * Atomic JSON repository for persisting [HudLayout] to `filesDir/hud/default_layout.json`.
 */
class HudLayoutRepository(private val filesDir: File) {

    private val hudDir: File
        get() = File(filesDir, HUD_SUBDIR)

    private val layoutFile: File
        get() = File(hudDir, DEFAULT_LAYOUT_FILENAME)

    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /**
     * Loads the saved layout from disk, falling back cleanly to [defaultMinecraftLayout]
     * if no file exists or the persisted JSON is unreadable.
     */
    fun load(): HudLayout {
        val file = layoutFile
        if (!file.isFile) {
            return defaultMinecraftLayout()
        }
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            val decoded = json.decodeFromString<HudLayout>(raw).sanitized()
            if (decoded.buttons.isEmpty()) defaultMinecraftLayout() else decoded
        }.getOrElse {
            defaultMinecraftLayout()
        }
    }

    /**
     * Persists [layout] atomically using a temporary file + fsync + atomic move/replace.
     */
    fun save(layout: HudLayout): Result<Unit> = runCatching {
        val dir = hudDir
        if (!dir.exists() && !dir.mkdirs()) {
            error("Failed to create HUD layout directory: ${dir.absolutePath}")
        }

        val sanitized = layout.sanitized()
        val encoded = json.encodeToString(sanitized)
        val tmpFile = File(dir, "$DEFAULT_LAYOUT_FILENAME.tmp")
        val targetFile = layoutFile

        FileOutputStream(tmpFile).use { fos ->
            fos.write(encoded.toByteArray(Charsets.UTF_8))
            fos.flush()
            fos.fd.sync()
        }

        try {
            Files.move(
                tmpFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: Exception) {
            // Fallback when the underlying filesystem does not support ATOMIC_MOVE.
            Files.move(
                tmpFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    /**
     * Resets the persisted layout to [defaultMinecraftLayout] and returns it.
     */
    fun resetToDefault(): Result<HudLayout> {
        val defaultLayout = defaultMinecraftLayout()
        return save(defaultLayout).map { defaultLayout }
    }

    companion object {
        private const val HUD_SUBDIR = "hud"
        private const val DEFAULT_LAYOUT_FILENAME = "default_layout.json"
    }
}
