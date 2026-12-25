package com.vibetoon.desktop

/**
 * Studio tool set. Painting tools map onto the native stroke pipeline; the remaining tools are
 * mouse/pen interactions handled on the desktop canvas (colour pick, pan, zoom).
 */
internal enum class StudioTool(val label: String, val strokeTool: StrokeTool?) {
    BRUSH("Brush", StrokeTool.BRUSH),
    MARKER("Marker", StrokeTool.MARKER),
    SMUDGE("Smudge", StrokeTool.SMUDGE),
    ERASER("Eraser", StrokeTool.ERASER),
    EYEDROPPER("Eyedropper", null),
    HAND("Pan", null),
    ZOOM("Zoom", null);

    val isPainting: Boolean get() = strokeTool != null

    companion object {
        fun fromLetter(letter: Char): StudioTool? = when (letter.lowercaseChar()) {
            'b' -> BRUSH
            'm' -> MARKER
            's' -> SMUDGE
            'e' -> ERASER
            'i' -> EYEDROPPER
            'h' -> HAND
            'z' -> ZOOM
            else -> null
        }
    }
}

/** Brush size is expressed as a diameter in layer pixels; the stroke pipeline takes a radius. */
internal const val MIN_BRUSH_DIAMETER = 1f
internal const val MAX_BRUSH_DIAMETER = 600f

internal fun brushRadiusForDiameter(diameter: Float): Float =
    (diameter.coerceIn(MIN_BRUSH_DIAMETER, MAX_BRUSH_DIAMETER) * 0.5f).coerceIn(0.5f, 2048f)

internal fun brushDiameterForRadius(radius: Float): Float =
    (radius * 2f).coerceIn(MIN_BRUSH_DIAMETER, MAX_BRUSH_DIAMETER)

/** Original interactive FPS presets kept for the timeline smoke contract and the export CLI. */
internal val INTERACTIVE_FPS_PRESETS = listOf(2, 5, 10, 20, 25)

/** Zoom limits shared by the View menu, the Zoom tool and the status bar. */
internal const val MIN_ZOOM = 0.05f
internal const val MAX_ZOOM = 32f

internal fun clampZoom(zoom: Float): Float =
    if (!zoom.isFinite()) 1f else zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)

internal fun zoomLabel(zoom: Float): String = "${(clampZoom(zoom) * 100f).toInt()}%"

/** Comma-separated RGB read-out used by the advanced colour selector. */
internal fun rgbLabel(color: StudioColor): String = "${color.red}, ${color.green}, ${color.blue}"
