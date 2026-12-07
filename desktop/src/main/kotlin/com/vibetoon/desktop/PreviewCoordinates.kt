package com.vibetoon.desktop

import kotlin.math.min

/** Mirrors the identity-camera 95% fit used by Renderer::viewTransform. */
internal fun previewLayerPoint(x: Float, y: Float, componentW: Int, componentH: Int,
                               frameW: Int, frameH: Int, layerW: Int, layerH: Int): Pair<Float, Float>? =
    previewCanvasLayerPoint(x, y, componentW, componentH, frameW, frameH, layerW, layerH, 0, 0)

/** Maps component coordinates to layer-local pixels for a layer positioned at (layerX, layerY) on a (canvasW x canvasH) canvas. */
internal fun previewCanvasLayerPoint(
    x: Float, y: Float, componentW: Int, componentH: Int,
    frameW: Int, frameH: Int, canvasW: Int, canvasH: Int,
    layerX: Int, layerY: Int,
): Pair<Float, Float>? {
    if (componentW <= 0 || componentH <= 0 || frameW <= 0 || frameH <= 0 || canvasW <= 0 || canvasH <= 0 ||
        !x.isFinite() || !y.isFinite()) return null
    // Intermediate Float multiplication can overflow even for finite input.
    val fit = 0.95 * min(frameW.toDouble() / canvasW, frameH.toDouble() / canvasH)
    val ox = (frameW - canvasW * fit) * .5
    val oy = (frameH - canvasH * fit) * .5
    val px = (((x.toDouble() * frameW / componentW - ox) / fit) - layerX.toDouble()).toFloat()
    val py = (((y.toDouble() * frameH / componentH - oy) / fit) - layerY.toDouble()).toFloat()
    return if (px.isFinite() && py.isFinite()) px to py else null
}
