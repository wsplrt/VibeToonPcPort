package com.vibetoon.desktop

import kotlin.math.atan2
import kotlin.math.min

/** Fraction of the hue ring's outer radius occupied by its stroke width. */
internal const val HUE_RING_WIDTH_FRACTION = 0.15f

/** Fraction of the hue ring's outer radius occupied by the SV square half-width.
 * The square's corners stay within the ring's inner edge with a visible margin.
 */
internal const val SV_SQUARE_FRACTION = 0.54f

/** Radial clearance between the SV square's corner and the hue ring's inner edge. */
internal const val SV_SQUARE_RING_MARGIN_FRACTION =
    1f - HUE_RING_WIDTH_FRACTION - SV_SQUARE_FRACTION * 1.41421356f

/** Which part of the picker a drag is editing; decided once per drag so it never switches mid-gesture. */
internal enum class ColorDragMode { HUE, SATURATION_VALUE }

/**
 * Pure hit test for the HSV picker: the inner square wins over the ring, including its corners,
 * whose distance from the centre is larger than the ring radius. Testing the ring first made those
 * corners jump to a hue edit (and reset the hue) while the user was painting inside the square.
 */
internal fun colorDragModeFor(x: Float, y: Float, width: Float, height: Float): ColorDragMode {
    val cx = width / 2f
    val cy = height / 2f
    val half = min(width, height) / 2f * SV_SQUARE_FRACTION
    val insideSquare = x >= cx - half && x <= cx + half && y >= cy - half && y <= cy + half
    return if (insideSquare) ColorDragMode.SATURATION_VALUE else ColorDragMode.HUE
}

/** Hue in degrees for a point on the ring; 0° is at 3 o'clock and grows clockwise, matching the drawing. */
internal fun hueForPoint(x: Float, y: Float, width: Float, height: Float): Float {
    val cx = width / 2f
    val cy = height / 2f
    val degrees = Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble())).toFloat()
    return ((degrees % 360f) + 360f) % 360f
}

/** Saturation (X axis, left to right) and value (Y axis, bottom to top) clamped to 0..1. */
internal fun saturationValueForPoint(x: Float, y: Float, width: Float, height: Float): Pair<Float, Float> {
    val cx = width / 2f
    val cy = height / 2f
    val half = min(width, height) / 2f * SV_SQUARE_FRACTION
    val saturation = ((x - (cx - half)) / (half * 2f)).coerceIn(0f, 1f)
    val value = (1f - (y - (cy - half)) / (half * 2f)).coerceIn(0f, 1f)
    return saturation to value
}
