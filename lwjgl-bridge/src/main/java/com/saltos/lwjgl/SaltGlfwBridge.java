/*
 * Copyright (c) 2026 Xrezt-Hub. All rights reserved.
 * Proprietary and Confidential - SaltOS Launcher (com.saltos.launcher).
 * Unauthorized copying, distribution, or modification of this file is strictly prohibited.
 */

package com.saltos.lwjgl;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Clean-room Java-to-Rust GLFW/EGL bridge for SaltOS Launcher ({@code com.saltos.launcher}).
 *
 * <p>Compiled into {@code saltos-lwjgl-bridge.jar} and prepended onto the in-process game JVM
 * classpath. All native entry points bind directly to {@code libsaltos_core.so} via JNI symbols
 * {@code Java_com_saltos_lwjgl_SaltGlfwBridge_*}.
 */
public final class SaltGlfwBridge {

    /** Native shared library name ({@code libsaltos_core.so}). */
    public static final String NATIVE_LIB_NAME = "saltos_core";

    // GLFW-compatible key / mouse button action constants.
    public static final int GLFW_RELEASE = 0;
    public static final int GLFW_PRESS = 1;
    public static final int GLFW_REPEAT = 2;

    // GLFW-compatible input mode constants for saltGlfwSetInputMode.
    public static final int GLFW_CURSOR = 0x00033001;
    public static final int GLFW_STICKY_KEYS = 0x00033002;
    public static final int GLFW_STICKY_MOUSE_BUTTONS = 0x00033003;
    public static final int GLFW_LOCK_KEY_MODS = 0x00033004;
    public static final int GLFW_RAW_MOUSE_MOTION = 0x00033005;

    // GLFW-compatible cursor mode values.
    public static final int GLFW_CURSOR_NORMAL = 0x00034001;
    public static final int GLFW_CURSOR_HIDDEN = 0x00034002;
    public static final int GLFW_CURSOR_DISABLED = 0x00034003;

    private static final AtomicBoolean NATIVE_LOADED = new AtomicBoolean(false);

    private SaltGlfwBridge() {
        // Static bridge utility class.
    }

    /**
     * Zero-allocation callback interface invoked on the game thread when draining
     * queued native input and framebuffer events via {@link #saltGlfwPollEvents(long, SaltInputListener)}.
     *
     * <p>Every callback uses strictly primitive parameters so event dispatch performs
     * zero heap allocations and leaks zero JNI local references.
     */
    public interface SaltInputListener {

        /**
         * Invoked for keyboard key press, repeat, and release events.
         *
         * @param window   opaque native window handle
         * @param key      GLFW-compatible key code
         * @param scancode platform-specific scan code
         * @param action   {@link #GLFW_RELEASE}, {@link #GLFW_PRESS}, or {@link #GLFW_REPEAT}
         * @param mods     modifier key bitfield
         */
        default void onKey(long window, int key, int scancode, int action, int mods) {
        }

        /**
         * Invoked for Unicode text input codepoints.
         *
         * @param window    opaque native window handle
         * @param codepoint Unicode codepoint
         */
        default void onChar(long window, int codepoint) {
        }

        /**
         * Invoked when pointer / cursor coordinates change.
         *
         * @param window opaque native window handle
         * @param xpos   cursor X position in surface coordinates
         * @param ypos   cursor Y position in surface coordinates
         */
        default void onCursorPos(long window, double xpos, double ypos) {
        }

        /**
         * Invoked for mouse button press and release events.
         *
         * @param window opaque native window handle
         * @param button GLFW-compatible mouse button index
         * @param action {@link #GLFW_RELEASE} or {@link #GLFW_PRESS}
         * @param mods   modifier key bitfield
         */
        default void onMouseButton(long window, int button, int action, int mods) {
        }

        /**
         * Invoked for scroll wheel / trackpad scroll deltas.
         *
         * @param window  opaque native window handle
         * @param xoffset horizontal scroll offset
         * @param yoffset vertical scroll offset
         */
        default void onScroll(long window, double xoffset, double yoffset) {
        }

        /**
         * Invoked when the underlying Android surface framebuffer dimensions change.
         *
         * @param window opaque native window handle
         * @param width  new framebuffer width in physical pixels
         * @param height new framebuffer height in physical pixels
         */
        default void onFramebufferSize(long window, int width, int height) {
        }
    }

    /**
     * Ensures {@code libsaltos_core.so} is loaded into the current JVM.
     * Safe to invoke repeatedly from multiple threads.
     *
     * @throws UnsatisfiedLinkError if the native library cannot be located or loaded
     */
    public static void ensureNativeLoaded() {
        if (NATIVE_LOADED.compareAndSet(false, true)) {
            try {
                System.loadLibrary(NATIVE_LIB_NAME);
            } catch (UnsatisfiedLinkError err) {
                NATIVE_LOADED.set(false);
                throw err;
            }
        }
    }

    /**
     * Marks the native library as already loaded in-process (e.g., when hosted inside
     * the SaltOS Android process where {@code libsaltos_core.so} is already mapped).
     */
    public static void markNativeLoaded() {
        NATIVE_LOADED.set(true);
    }

    /**
     * Returns {@code true} if {@code libsaltos_core.so} has been marked or loaded.
     */
    public static boolean isNativeLoaded() {
        return NATIVE_LOADED.get();
    }

    /**
     * Convenience helper that queries the current framebuffer size into an immutable
     * {@link SaltDisplayMetrics} snapshot using {@link SaltDisplayMetrics#BASELINE_DPI}.
     *
     * @param window opaque native window handle
     * @return immutable framebuffer metrics snapshot
     */
    public static SaltDisplayMetrics queryDisplayMetrics(long window) {
        int[] dims = new int[2];
        saltGlfwGetFramebufferSize(window, dims);
        return SaltDisplayMetrics.of(dims[0], dims[1], SaltDisplayMetrics.BASELINE_DPI);
    }

    // -------------------------------------------------------------------------
    // Native JNI entry points (bound to libsaltos_core.so)
    // -------------------------------------------------------------------------

    /**
     * Initializes the native GLFW/EGL bridge state.
     *
     * @return {@code true} on success
     */
    public static native boolean saltGlfwInit();

    /**
     * Terminates the native GLFW/EGL bridge, detaching surfaces and resetting state.
     */
    public static native void saltGlfwTerminate();

    /**
     * Creates a logical native bridge window bound to the active Android surface.
     *
     * @param width  requested initial width in pixels
     * @param height requested initial height in pixels
     * @param title  optional window title (may be {@code null})
     * @return non-zero opaque window handle on success, or {@code 0L} on failure
     */
    public static native long saltGlfwCreateWindow(int width, int height, String title);

    /**
     * Destroys a previously created logical native bridge window.
     *
     * @param window opaque native window handle
     */
    public static native void saltGlfwDestroyWindow(long window);

    /**
     * Makes the external renderer plugin's EGL/GL context current on the calling thread.
     * Passing {@code 0L} detaches the context from the current thread.
     *
     * @param window opaque native window handle, or {@code 0L} to release current context
     * @return {@code true} if the context transition succeeded
     */
    public static native boolean saltGlfwMakeContextCurrent(long window);

    /**
     * Presents the back buffer via the active external renderer plugin.
     *
     * @param window opaque native window handle
     * @return {@code true} if buffer swap succeeded
     */
    public static native boolean saltGlfwSwapBuffers(long window);

    /**
     * Sets the EGL swap interval (vsync cadence) on the active external renderer plugin.
     *
     * @param interval swap interval ({@code 0} = uncapped, {@code 1} = vsync)
     */
    public static native void saltGlfwSwapInterval(int interval);

    /**
     * Writes the current framebuffer {@code [width, height]} into {@code outSize} (length {@code >= 2}).
     * Zero-allocation when the caller reuses a 2-element array.
     *
     * @param window  opaque native window handle
     * @param outSize destination array receiving {@code outSize[0] = width}, {@code outSize[1] = height}
     */
    public static native void saltGlfwGetFramebufferSize(long window, int[] outSize);

    /**
     * Configures a GLFW-compatible input mode (such as {@link #GLFW_CURSOR} or {@link #GLFW_RAW_MOUSE_MOTION}).
     *
     * @param window opaque native window handle
     * @param mode   input mode constant
     * @param value  mode value
     */
    public static native void saltGlfwSetInputMode(long window, int mode, int value);

    /**
     * Drains all queued events from the native lock-free input ring buffer and dispatches
     * them synchronously to {@code listener} on the calling thread.
     *
     * @param window   opaque native window handle passed through to listener callbacks
     * @param listener zero-allocation callback receiver (may be {@code null} to drain silently)
     * @return number of events drained and dispatched during this call
     */
    public static native int saltGlfwPollEvents(long window, SaltInputListener listener);

    /**
     * Resolves an OpenGL / OpenGL ES / EGL function pointer by symbol name via the active
     * {@code SaltRendererPluginV1} renderer plugin.
     *
     * @param procName NUL-free OpenGL/EGL procedure name (e.g. {@code "glClear"})
     * @return native function pointer address as an unsigned 64-bit integer, or {@code 0L} if unresolved
     */
    public static native long saltGetProcAddress(String procName);
}
