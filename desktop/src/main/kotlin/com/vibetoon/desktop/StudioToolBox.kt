package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.ButtonDefaults
import androidx.compose.material.Text
import androidx.compose.material.TextField
import androidx.compose.material.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette
import kotlin.math.cos
import kotlin.math.sin

private val HUE_STOPS: List<Color> = listOf(
    Color(0xFFFF0000), Color(0xFFFFFF00), Color(0xFF00FF00), Color(0xFF00FFFF),
    Color(0xFF0000FF), Color(0xFFFF00FF), Color(0xFFFF0000),
)

/** Vector glyph for each studio tool — no raster icon dependency at runtime. */
@Composable
private fun ToolGlyph(tool: StudioTool, tint: Color) {
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.6.dp.toPx()
        when (tool) {
            StudioTool.BRUSH -> {
                drawLine(tint, Offset(w * 0.18f, h * 0.82f), Offset(w * 0.46f, h * 0.54f), stroke)
                val p = Path().apply {
                    moveTo(w * 0.44f, h * 0.56f)
                    lineTo(w * 0.62f, h * 0.18f)
                    lineTo(w * 0.82f, h * 0.36f)
                    lineTo(w * 0.54f, h * 0.66f)
                    close()
                }
                drawPath(p, tint)
            }
            StudioTool.MARKER -> {
                val p = Path().apply {
                    moveTo(w * 0.22f, h * 0.92f)
                    lineTo(w * 0.30f, h * 0.58f)
                    lineTo(w * 0.74f, h * 0.10f)
                    lineTo(w * 0.90f, h * 0.26f)
                    lineTo(w * 0.44f, h * 0.70f)
                    close()
                }
                drawPath(p, tint)
            }
            StudioTool.ERASER -> {
                val p = Path().apply {
                    moveTo(w * 0.16f, h * 0.68f)
                    lineTo(w * 0.52f, h * 0.20f)
                    lineTo(w * 0.86f, h * 0.46f)
                    lineTo(w * 0.50f, h * 0.92f)
                    close()
                }
                drawPath(p, tint, style = Stroke(stroke))
                drawLine(tint, Offset(w * 0.14f, h * 0.94f), Offset(w * 0.86f, h * 0.94f), stroke)
            }
            StudioTool.EYEDROPPER -> {
                drawLine(tint, Offset(w * 0.18f, h * 0.86f), Offset(w * 0.62f, h * 0.38f), stroke)
                drawCircle(tint, radius = w * 0.16f, center = Offset(w * 0.72f, h * 0.26f), style = Stroke(stroke))
            }
            StudioTool.HAND -> {
                drawLine(tint, Offset(w * 0.30f, h * 0.86f), Offset(w * 0.30f, h * 0.40f), stroke)
                drawLine(tint, Offset(w * 0.48f, h * 0.86f), Offset(w * 0.48f, h * 0.26f), stroke)
                drawLine(tint, Offset(w * 0.66f, h * 0.86f), Offset(w * 0.66f, h * 0.34f), stroke)
                drawLine(tint, Offset(w * 0.84f, h * 0.72f), Offset(w * 0.84f, h * 0.48f), stroke)
                drawLine(tint, Offset(w * 0.20f, h * 0.72f), Offset(w * 0.20f, h * 0.52f), stroke)
                drawLine(tint, Offset(w * 0.20f, h * 0.72f), Offset(w * 0.86f, h * 0.86f), stroke)
            }
            StudioTool.ZOOM -> {
                drawCircle(tint, radius = w * 0.28f, center = Offset(w * 0.44f, h * 0.44f), style = Stroke(stroke))
                drawLine(tint, Offset(w * 0.64f, h * 0.64f), Offset(w * 0.88f, h * 0.88f), stroke)
                drawLine(tint, Offset(w * 0.30f, h * 0.44f), Offset(w * 0.58f, h * 0.44f), stroke)
                drawLine(tint, Offset(w * 0.44f, h * 0.30f), Offset(w * 0.44f, h * 0.58f), stroke)
            }
        }
    }
}

@Composable
private fun ToolButton(tool: StudioTool, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val background = when {
        selected -> StudioPalette.Accent
        else -> StudioPalette.PanelRaised
    }
    val tint = when {
        !enabled -> StudioPalette.TextDisabled
        selected -> StudioPalette.TextOnAccent
        else -> StudioPalette.Text
    }
    Box(
        Modifier.size(46.dp).clip(RoundedCornerShape(3.dp)).background(background)
            .border(1.dp, if (selected) StudioPalette.AccentHover else StudioPalette.Border, RoundedCornerShape(3.dp))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        ToolGlyph(tool, tint)
    }
}

/** Drag bookkeeping for the picker: the mode is locked for the whole gesture. */
private class ColorPickerDrag {
    var mode: ColorDragMode? = null
}

/**
 * HSV ring + SV square advanced colour selector. The ring edits only hue and the square edits only
 * saturation/value, always on top of the newest colour state (the gesture handler never captures a
 * stale colour, so choosing a hue and then dragging in the square keeps that hue). The mode is
 * locked at drag start, so dragging past the square edge clamps instead of jumping to a hue edit.
 */
@Composable
private fun AdvancedColorSelector(
    color: StudioColor,
    enabled: Boolean,
    onColor: (StudioColor) -> Unit,
) {
    // Read through a state holder: pointerInput is not restarted on colour changes (that would
    // cancel an in-flight drag), so lambdas must not capture the colour value itself.
    val current by rememberUpdatedState(color)
    val hueColor = remember(color.hue) { StudioColor(color.hue, 1f, 1f).toAwtColor().let { Color(it.red, it.green, it.blue) } }
    val drag = remember { ColorPickerDrag() }
    Canvas(
        Modifier.size(156.dp).pointerInput(enabled) {
            if (!enabled) return@pointerInput
            fun apply(x: Float, y: Float) {
                val width = size.width.toFloat()
                val height = size.height.toFloat()
                val mode = drag.mode ?: colorDragModeFor(x, y, width, height).also { drag.mode = it }
                if (mode == ColorDragMode.HUE) {
                    onColor(current.copy(hue = hueForPoint(x, y, width, height)))
                } else {
                    val (saturation, value) = saturationValueForPoint(x, y, width, height)
                    onColor(current.copy(saturation = saturation, value = value))
                }
            }
            detectDragGestures(
                onDragStart = { offset ->
                    drag.mode = null
                    apply(offset.x, offset.y)
                },
                onDrag = { change, _ ->
                    change.consume()
                    apply(change.position.x, change.position.y)
                },
                onDragEnd = { drag.mode = null },
                onDragCancel = { drag.mode = null },
            )
        },
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val radius = minOf(size.width, size.height) / 2f
        val center = Offset(cx, cy)
        val ringWidth = radius * 0.15f
        drawCircle(
            brush = Brush.sweepGradient(HUE_STOPS, center),
            radius = radius - ringWidth / 2f,
            center = center,
            style = Stroke(ringWidth),
        )
        val half = radius * SV_SQUARE_FRACTION
        val topLeft = Offset(cx - half, cy - half)
        val squareSize = Size(half * 2f, half * 2f)
        drawRect(
            brush = Brush.horizontalGradient(listOf(Color.White, hueColor), startX = cx - half, endX = cx + half),
            topLeft = topLeft,
            size = squareSize,
        )
        drawRect(
            brush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = cy - half, endY = cy + half),
            topLeft = topLeft,
            size = squareSize,
        )
        drawRect(Color(0xFF101010), topLeft = topLeft, size = squareSize, style = Stroke(1f))
        val hueRad = Math.toRadians(color.hue.toDouble())
        val markerRadius = radius - ringWidth / 2f
        drawCircle(
            Color.White,
            radius = ringWidth * 0.55f,
            center = Offset(cx + cos(hueRad).toFloat() * markerRadius, cy + sin(hueRad).toFloat() * markerRadius),
            style = Stroke(2f),
        )
        drawCircle(
            Color(0xFF101010),
            radius = 4f,
            center = Offset(cx - half + color.saturation * half * 2f, cy - half + (1f - color.value) * half * 2f),
            style = Stroke(2f),
        )
    }
}

/** Left dock: multi-column tool grid, palette, advanced colour selector, brush settings. */
@Composable
internal fun StudioToolBox(
    tool: StudioTool,
    enabled: Boolean,
    color: StudioColor,
    recentColors: List<Int>,
    brushDiameter: Float,
    opacity: Float,
    alphaLock: Boolean,
    stabilizer: Boolean,
    smoothing: Float,
    onTool: (StudioTool) -> Unit,
    onColor: (StudioColor) -> Unit,
    onBrushDiameter: (Float) -> Unit,
    onOpacity: (Float) -> Unit,
    onAlphaLock: (Boolean) -> Unit,
    onStabilizer: (Boolean) -> Unit,
    onSmoothing: (Float) -> Unit,
    onTextFocus: (Boolean) -> Unit = {},
) {
    var hex by remember { mutableStateOf(color.toHex()) }
    var hexFocused by remember { mutableStateOf(false) }
    // Sync the field with swatches, the wheel and the eyedropper, but never rewrite the text the
    // user is currently typing into.
    LaunchedEffect(color, hexFocused) { if (!hexFocused) hex = color.toHex() }
    Column(Modifier.width(238.dp).fillMaxSize().background(StudioPalette.Panel)) {
        StudioDockHeader("Tools")
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in StudioTool.entries.chunked(3)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (entry in row) ToolButton(entry, entry == tool, enabled) { onTool(entry) }
                }
            }
        }
        StudioHairline()
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp),
        ) {
            Text("PALETTE", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                for (row in StudioColor.DEFAULT_SWATCHES.chunked(10)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        for ((_, argb) in row) {
                            val selected = (argb and 0xFFFFFF) == (color.argbInt and 0xFFFFFF)
                            StudioSwatch(argb or (0xFF shl 24), selected, 17) {
                                onColor(StudioColor.fromArgb(argb, color.hue))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("ADVANCED COLOR SELECTOR", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.height(6.dp))
            AdvancedColorSelector(color, enabled, onColor)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(30.dp).clip(RoundedCornerShape(3.dp))
                        .background(Color(color.argbInt)).border(1.dp, StudioPalette.Border, RoundedCornerShape(3.dp)),
                )
                Spacer(Modifier.width(8.dp))
                TextField(
                    value = hex,
                    onValueChange = { input ->
                        hex = input.uppercase().take(7)
                        // Grey input keeps the hue that is currently selected on the ring.
                        StudioColor.parseHex(hex)?.let { parsed -> onColor(parsed.withHueFallback(color.hue)) }
                    },
                    singleLine = true,
                    enabled = enabled,
                    textStyle = TextStyle(fontSize = 12.sp, color = StudioPalette.Text),
                    modifier = Modifier.width(96.dp).height(38.dp).onFocusChanged {
                        hexFocused = it.isFocused
                        onTextFocus(it.isFocused)
                    },
                    colors = TextFieldDefaults.textFieldColors(
                        textColor = StudioPalette.Text,
                        backgroundColor = StudioPalette.Sunken,
                        cursorColor = StudioPalette.AccentCel,
                        focusedIndicatorColor = StudioPalette.Accent,
                        unfocusedIndicatorColor = StudioPalette.BorderSoft,
                    ),
                )
                Spacer(Modifier.width(8.dp))
                StudioCaption(rgbLabel(color))
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StudioCaption("Recent")
                Spacer(Modifier.width(6.dp))
                for (argb in recentColors.take(8)) {
                    StudioSwatch(argb, false, 15) { onColor(StudioColor.fromArgb(argb, color.hue)) }
                    Spacer(Modifier.width(3.dp))
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("BRUSH SETTINGS", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.height(4.dp))
            StudioSliderBar(
                "Size",
                "${brushDiameter.toInt()} px",
                (brushDiameter - MIN_BRUSH_DIAMETER) / (MAX_BRUSH_DIAMETER - MIN_BRUSH_DIAMETER),
                enabled,
                { onBrushDiameter(MIN_BRUSH_DIAMETER + it * (MAX_BRUSH_DIAMETER - MIN_BRUSH_DIAMETER)) },
            )
            StudioSliderBar(
                "Opacity",
                "${(opacity * 100f).toInt()}%",
                opacity,
                enabled,
                { onOpacity(it) },
            )
            StudioSliderBar(
                "Smoothing",
                "${(smoothing * 100f).toInt()}%",
                smoothing,
                enabled,
                { onSmoothing(it) },
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StudioChip("Alpha lock", alphaLock, enabled) { onAlphaLock(!alphaLock) }
                Spacer(Modifier.width(6.dp))
                StudioChip("Stabilizer", stabilizer, enabled) { onStabilizer(!stabilizer) }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = { onBrushDiameter((brushDiameter * 0.8f).coerceAtLeast(MIN_BRUSH_DIAMETER)) },
                    enabled = enabled,
                    colors = ButtonDefaults.buttonColors(backgroundColor = StudioPalette.PanelRaised),
                ) { Text("–", fontSize = 12.sp) }
                Button(
                    onClick = { onBrushDiameter((brushDiameter * 1.25f).coerceAtMost(MAX_BRUSH_DIAMETER)) },
                    enabled = enabled,
                    colors = ButtonDefaults.buttonColors(backgroundColor = StudioPalette.PanelRaised),
                ) { Text("+", fontSize = 12.sp) }
            }
        }
    }
}
