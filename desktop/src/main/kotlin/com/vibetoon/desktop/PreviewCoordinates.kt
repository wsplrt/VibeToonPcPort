package com.vibetoon.desktop

import kotlin.math.min

/** Mirrors the identity-camera 95% fit used by Renderer::viewTransform. */
internal fun previewLayerPoint(x: Float, y: Float, componentW: Int, componentH: Int,
                               frameW: Int, frameH: Int, layerW: Int, layerH: Int): Pair<Float, Float>? {
    if (componentW <= 0 || componentH <= 0 || frameW <= 0 || frameH <= 0 || layerW <= 0 || layerH <= 0 ||
        !x.isFinite() || !y.isFinite()) return null
    // Intermediate Float multiplication can overflow even for finite input.
    val fit = 0.95 * min(frameW.toDouble() / layerW, frameH.toDouble() / layerH)
    val ox = (frameW - layerW * fit) * .5
    val oy = (frameH - layerH * fit) * .5
    val px = ((x.toDouble() * frameW / componentW - ox) / fit).toFloat()
    val py = ((y.toDouble() * frameH / componentH - oy) / fit).toFloat()
    return if (px.isFinite() && py.isFinite()) px to py else null
}
