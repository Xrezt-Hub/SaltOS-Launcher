/*
 * Copyright (c) 2026 Xrezt-Hub. All rights reserved.
 * Proprietary and Confidential - SaltOS Launcher (com.saltos.launcher).
 * Unauthorized copying, distribution, or modification of this file is strictly prohibited.
 */

package com.saltos.lwjgl;

import java.util.Objects;

/**
 * Immutable snapshot of the active Android surface and framebuffer geometry
 * exposed to the in-process game JVM by the SaltOS LWJGL bridge.
 */
public final class SaltDisplayMetrics {

    /** Android mdpi baseline density (1.0x content scale). */
    public static final float BASELINE_DPI = 160.0f;

    /** Shared empty metrics instance representing an unbound surface. */
    public static final SaltDisplayMetrics EMPTY =
            new SaltDisplayMetrics(0, 0, BASELINE_DPI, 1.0f, 1.0f, 0L);

    private final int width;
    private final int height;
    private final float dpi;
    private final float contentScaleX;
    private final float contentScaleY;
    private final long generation;

    /**
     * Constructs an immutable display metrics snapshot.
     *
     * @param width         framebuffer width in physical pixels (clamped to {@code >= 0})
     * @param height        framebuffer height in physical pixels (clamped to {@code >= 0})
     * @param dpi           display density in dots per inch (defaults to {@link #BASELINE_DPI} if non-finite or {@code <= 0})
     * @param contentScaleX horizontal content scale factor (defaults to {@code dpi / 160f} if non-finite or {@code <= 0})
     * @param contentScaleY vertical content scale factor (defaults to {@code dpi / 160f} if non-finite or {@code <= 0})
     * @param generation    monotonically increasing surface generation counter (clamped to {@code >= 0})
     */
    public SaltDisplayMetrics(
            int width,
            int height,
            float dpi,
            float contentScaleX,
            float contentScaleY,
            long generation) {
        this.width = Math.max(0, width);
        this.height = Math.max(0, height);
        this.dpi = isPositiveFinite(dpi) ? dpi : BASELINE_DPI;
        float defaultScale = this.dpi / BASELINE_DPI;
        this.contentScaleX = isPositiveFinite(contentScaleX) ? contentScaleX : defaultScale;
        this.contentScaleY = isPositiveFinite(contentScaleY) ? contentScaleY : defaultScale;
        this.generation = Math.max(0L, generation);
    }

    /**
     * Creates a {@link SaltDisplayMetrics} instance deriving symmetric content scale from {@code dpi}.
     */
    public static SaltDisplayMetrics of(int width, int height, float dpi) {
        return of(width, height, dpi, 0L);
    }

    /**
     * Creates a {@link SaltDisplayMetrics} instance deriving symmetric content scale from {@code dpi}
     * with an explicit surface generation counter.
     */
    public static SaltDisplayMetrics of(int width, int height, float dpi, long generation) {
        float safeDpi = isPositiveFinite(dpi) ? dpi : BASELINE_DPI;
        float scale = safeDpi / BASELINE_DPI;
        return new SaltDisplayMetrics(width, height, safeDpi, scale, scale, generation);
    }

    /** Returns the framebuffer width in physical pixels. */
    public int getWidth() {
        return width;
    }

    /** Returns the framebuffer height in physical pixels. */
    public int getHeight() {
        return height;
    }

    /** Returns the physical display density in dots per inch. */
    public float getDpi() {
        return dpi;
    }

    /** Returns the horizontal content scale factor. */
    public float getContentScaleX() {
        return contentScaleX;
    }

    /** Returns the vertical content scale factor. */
    public float getContentScaleY() {
        return contentScaleY;
    }

    /** Returns the surface generation counter incremented on surface rebinds or resizes. */
    public long getGeneration() {
        return generation;
    }

    /** Returns {@code true} if both framebuffer dimensions are strictly positive. */
    public boolean hasValidSurface() {
        return width > 0 && height > 0;
    }

    /** Returns {@code width / height}, or {@code 0.0f} when {@code height == 0}. */
    public float getAspectRatio() {
        return height > 0 ? (float) width / (float) height : 0.0f;
    }

    /**
     * Returns a new {@link SaltDisplayMetrics} with updated framebuffer dimensions
     * and an incremented generation counter, or {@code this} if dimensions are unchanged.
     */
    public SaltDisplayMetrics withSize(int newWidth, int newHeight) {
        int safeW = Math.max(0, newWidth);
        int safeH = Math.max(0, newHeight);
        if (safeW == this.width && safeH == this.height) {
            return this;
        }
        return new SaltDisplayMetrics(
                safeW,
                safeH,
                this.dpi,
                this.contentScaleX,
                this.contentScaleY,
                this.generation + 1L);
    }

    private static boolean isPositiveFinite(float value) {
        return Float.isFinite(value) && value > 0.0f;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof SaltDisplayMetrics other)) {
            return false;
        }
        return width == other.width
                && height == other.height
                && Float.compare(dpi, other.dpi) == 0
                && Float.compare(contentScaleX, other.contentScaleX) == 0
                && Float.compare(contentScaleY, other.contentScaleY) == 0
                && generation == other.generation;
    }

    @Override
    public int hashCode() {
        return Objects.hash(width, height, dpi, contentScaleX, contentScaleY, generation);
    }

    @Override
    public String toString() {
        return "SaltDisplayMetrics{"
                + "width=" + width
                + ", height=" + height
                + ", dpi=" + dpi
                + ", contentScaleX=" + contentScaleX
                + ", contentScaleY=" + contentScaleY
                + ", generation=" + generation
                + '}';
    }
}
