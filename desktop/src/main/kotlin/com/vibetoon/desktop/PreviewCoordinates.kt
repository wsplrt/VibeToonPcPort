package com.vibetoon.desktop

import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Mirrors the identity-camera 95% fit used by Renderer::viewTransform. */
internal fun previewLayerPoint(x: Float, y: Float, componentW: Int, componentH: Int,
                               frameW: Int, frameH: Int, layerW: Int, layerH: Int): Pair<Float, Float>? =
    previewCanvasLayerPoint(x, y, componentW, componentH, frameW, frameH, layerW, layerH, 0, 0)

/** Maps component coordinates to layer-local pixels for a layer positioned at (layerX, layerY) on a (canvasW x canvasH) canvas. */
internal fun previewCanvasLayerPoint(
    x: Float, y: Float, componentW: Int, componentH: Int,
    frameW: Int, frameH: Int, canvasW: Int, canvasH: Int,
    layerX: Int, layerY: Int,
): Pair<Float, Float>? = previewCameraLayerPoint(
    x, y, componentW, componentH, frameW, frameH, canvasW, canvasH,
    layerX, layerY, 1f, 0f, 0f, 0f, false, false, 1f, 1f,
)

/** Full camera-aware mapping from Swing component coordinates to layer-local pixels,
 * matching vt::Renderer::viewAffine (95% fit + zoom/pan/rotation/mirror around viewport center)
 * and optional PSD texture scaleFactor when a giant (>4096) document was proportionally downscaled. */
internal fun previewCameraLayerPoint(
    x: Float, y: Float, componentW: Int, componentH: Int,
    frameW: Int, frameH: Int, canvasW: Int, canvasH: Int,
    layerX: Int, layerY: Int,
    zoom: Float, panX: Float, panY: Float, rotDeg: Float, flipX: Boolean, flipY: Boolean,
    layerRenderScaleX: Float = 1f, layerRenderScaleY: Float = 1f,
): Pair<Float, Float>? {
    if (componentW <= 0 || componentH <= 0 || frameW <= 0 || frameH <= 0 || canvasW <= 0 || canvasH <= 0 ||
        !x.isFinite() || !y.isFinite() || !zoom.isFinite() || zoom <= 0f ||
        !panX.isFinite() || !panY.isFinite() || !rotDeg.isFinite() ||
        !layerRenderScaleX.isFinite() || layerRenderScaleX <= 0f ||
        !layerRenderScaleY.isFinite() || layerRenderScaleY <= 0f) return null
    val fit = 0.95 * min(frameW.toDouble() / canvasW, frameH.toDouble() / canvasH)
    if (!fit.isFinite() || fit <= 0.0) return null
    val fx = (frameW - canvasW * fit) * 0.5
    val fy = (frameH - canvasH * fit) * 0.5
    val cx = frameW * 0.5
    val cy = frameH * 0.5
    val th = rotDeg.toDouble() * 0.017453292519943295
    val c = cos(th)
    val s = sin(th)
    val sx = if (flipX) -1.0 else 1.0
    val sy = if (flipY) -1.0 else 1.0
    // Forward viewAffine: screen = k * A * canvas + t, where A = [c*sx, -s*sy; s*sx, c*sy], k = zoom * fit
    val a00 = c * sx
    val a01 = -s * sy
    val a10 = s * sx
    val a11 = c * sy
    val ex = fx - cx
    val ey = fy - cy
    val tx = cx + zoom.toDouble() * (a00 * ex + a01 * ey) + panX.toDouble()
    val ty = cy + zoom.toDouble() * (a10 * ex + a11 * ey) + panY.toDouble()
    val k = zoom.toDouble() * fit
    if (!k.isFinite() || k <= 0.0) return null
    val screenX = x.toDouble() * frameW / componentW - tx
    val screenY = y.toDouble() * frameH / componentH - ty
    // Since R is orthogonal and F = diag(sx, sy) with sx^2=sy^2=1, A^-1 = [c*sx, s*sx; -s*sy, c*sy]
    val invX = (c * sx * screenX + s * sx * screenY) / k
    val invY = (-s * sy * screenX + c * sy * screenY) / k
    val px = ((invX - layerX.toDouble()) / layerRenderScaleX.toDouble()).toFloat()
    val py = ((invY - layerY.toDouble()) / layerRenderScaleY.toDouble()).toFloat()
    return if (px.isFinite() && py.isFinite()) px to py else null
}

/** Computes the screen-space pixel radius of a brush tool on the Swing component. */
internal fun previewScreenBrushRadius(
    brushRadiusLayerPx: Float,
    componentW: Int, componentH: Int,
    frameW: Int, frameH: Int,
    canvasW: Int, canvasH: Int,
    zoom: Float,
    layerRenderScale: Float = 1f,
): Float {
    if (componentW <= 0 || componentH <= 0 || frameW <= 0 || frameH <= 0 || canvasW <= 0 || canvasH <= 0 ||
        !brushRadiusLayerPx.isFinite() || brushRadiusLayerPx <= 0f || !zoom.isFinite() || zoom <= 0f) return 4f
    val fit = 0.95 * min(frameW.toDouble() / canvasW, frameH.toDouble() / canvasH)
    val scaleScreen = fit * zoom.toDouble() * layerRenderScale.toDouble() * (componentW.toDouble() / frameW.toDouble())
    val r = (brushRadiusLayerPx.toDouble() * scaleScreen).toFloat()
    return if (r.isFinite()) r.coerceIn(1.5f, 2048f) else 4f
}
