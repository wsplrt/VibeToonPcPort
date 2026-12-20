package com.vibetoon.desktop

import kotlin.math.ceil

/** Converts logical AWT component extents into bounded D3D viewport pixels. */
internal object DpiViewport {
    const val MAX_SIDE = 8192

    fun physicalPixels(logicalPixels: Int, dpiScale: Double, renderScale: Float = 1.0f): Int {
        if (logicalPixels <= 0) return 0
        val safeDpi = dpiScale.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val safeRender = renderScale.takeIf { it.isFinite() && it > 0.0f } ?: 1.0f
        return ceil(logicalPixels * safeDpi * safeRender).toInt().coerceIn(1, MAX_SIDE)
    }
}
