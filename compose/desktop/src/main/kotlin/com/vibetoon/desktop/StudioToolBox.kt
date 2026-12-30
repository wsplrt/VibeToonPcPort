package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.ButtonDefaults
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val HUE_STOPS: List<Color> = listOf(
    Color(0xFFFF0000), Color(0xFFFFFF00), Color(0xFF00FF00), Color(0xFF00FFFF),
    Color(0xFF0000FF), Color(0xFFFF00FF), Color(0xFFFF0000),
)

/** Largest value each numeric channel family accepts; also the clamp for typed input. */
internal const val RGB_CHANNEL_MAX = 255
internal const val HUE_CHANNEL_MAX = 360
internal const val PERCENT_CHANNEL_MAX = 100

/**
 * Keeps only digits from what the user typed/pasted and caps the length at three characters, so a
 * channel field never receives a stray letter or an overflow past 999.
 */
internal fun filterChannelInput(raw: String): String = raw.filter { it.isDigit() }.take(3)

/** Clamps a typed channel value into its own range. */
internal fun clampChannelValue(value: Int, max: Int): Int = value.coerceIn(0, max)

/** Canonical field text for [value]; an out-of-range number is shown clamped, never raw. */
internal fun channelText(value: Int, max: Int): String = clampChannelValue(value, max).toString()

/** Hue channel read-out. 359.x stays 359 so the field never shows a 360 that would fold to 0°. */
internal fun hueChannelValue(color: StudioColor): Int = color.hue.roundToInt().coerceIn(0, 359)

/** Saturation / value channel read-out in whole percent. */
internal fun percentChannelValue(fraction: Float): Int = (fraction * 100f).roundToInt().coerceIn(0, PERCENT_CHANNEL_MAX)

/**
 * Applies one edited RGB channel on top of the current colour. Going through RGB can turn a colour
 * grey, so the picker hue is kept when that happens (see [StudioColor.withHueFallback]).
 */
internal fun withRgbChannel(color: StudioColor, channel: Int, value: Int, previousHue: Float = color.hue): StudioColor {
    val rgb = color.rgb
    val red = if (channel == 0) clampChannelValue(value, RGB_CHANNEL_MAX) else rgb.first
    val green = if (channel == 1) clampChannelValue(value, RGB_CHANNEL_MAX) else rgb.second
    val blue = if (channel == 2) clampChannelValue(value, RGB_CHANNEL_MAX) else rgb.third
    return StudioColor.fromRgb(red, green, blue).withHueFallback(previousHue)
}

/** Applies one edited HSV channel. Hue is edited directly, so no RGB round trip can bend it. */
internal fun withHsvChannel(color: StudioColor, channel: Int, value: Int): StudioColor = when (channel) {
    0 -> color.copy(hue = clampChannelValue(value, HUE_CHANNEL_MAX).toFloat() % 360f)
    1 -> color.copy(saturation = clampChannelValue(value, PERCENT_CHANNEL_MAX) / 100f)
    else -> color.copy(value = clampChannelValue(value, PERCENT_CHANNEL_MAX) / 100f)
}

/** Compact caption under a tool glyph; the enum label stays the long, descriptive name. */
internal fun toolShortLabel(tool: StudioTool): String = when (tool) {
    StudioTool.BRUSH -> "Brush"
    StudioTool.MARKER -> "Marker"
    StudioTool.SMUDGE -> "Smudge"
    StudioTool.ERASER -> "Eraser"
    StudioTool.EYEDROPPER -> "Pick"
    StudioTool.HAND -> "Pan"
    StudioTool.ZOOM -> "Zoom"
}

/** Размер иконки инструмента в левой панели: 20 dp, как и было у векторных глифов. */
private val TOOL_GLYPH_SIZE = 20.dp

/**
 * Иконка инструмента в левой панели — **тот же реальный ассет**, что и в секторе колеса-пирога
 * ([StudioIcons.assetFor]). Синтетические векторные глифы убраны: они отличались от иконок колеса
 * по толщине штриха и «плыли» при масштабе экрана.
 *
 * Если ассет почему-то не растеризовался, ниже остаётся прежний векторный глиф — панель не должна
 * оставаться с пустой плиткой, но это именно аварийный путь, а не штатный вид.
 */
@Composable
private fun ToolGlyph(tool: StudioTool, tint: Color) {
    val density = LocalDensity.current
    val sizePx = with(density) { TOOL_GLYPH_SIZE.roundToPx() }.coerceAtLeast(8)
    val argb = tint.toArgb()
    val asset = remember(tool) { StudioIcons.assetFor(tool) }
    // Иконка в панели стоит на пару пикселей ниже центра слота (приёмка sprint22): так она
    // встаёт на оптическую линию с подписью. Колесо-пирог рисует тот же ассет без сдвига.
    val glyphDrop = remember(sizePx) { StudioIcons.toolGlyphOffsetPx(sizePx) }
    val bitmap = remember(asset, sizePx, argb, glyphDrop) { StudioIcons.bitmap(asset, sizePx, argb, glyphDrop) }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = Modifier.size(TOOL_GLYPH_SIZE),
        )
        return
    }
    ToolGlyphFallback(tool, tint)
}

/** Аварийный векторный глиф: используется, только если SVG-ассет не загрузился. */
@Composable
private fun ToolGlyphFallback(tool: StudioTool, tint: Color) {
    Canvas(Modifier.size(TOOL_GLYPH_SIZE)) {
        val w = size.width
        val h = size.height
        val stroke = 1.5.dp.toPx()
        when (tool) {
            StudioTool.BRUSH -> {
                // Angled handle plus a filled bristle tip pointing at the lower left.
                drawLine(tint, Offset(w * 0.78f, h * 0.16f), Offset(w * 0.46f, h * 0.52f), stroke)
                val bristles = Path().apply {
                    moveTo(w * 0.50f, h * 0.46f)
                    lineTo(w * 0.62f, h * 0.58f)
                    lineTo(w * 0.20f, h * 0.88f)
                    lineTo(w * 0.14f, h * 0.84f)
                    close()
                }
                drawPath(bristles, tint)
                drawCircle(tint, radius = w * 0.09f, center = Offset(w * 0.84f, h * 0.16f), style = Stroke(stroke))
            }
            StudioTool.MARKER -> {
                // Chisel tip marker: body, tip and a colour band near the tip.
                val body = Path().apply {
                    moveTo(w * 0.78f, h * 0.10f)
                    lineTo(w * 0.92f, h * 0.24f)
                    lineTo(w * 0.44f, h * 0.72f)
                    lineTo(w * 0.30f, h * 0.58f)
                    close()
                }
                drawPath(body, tint)
                drawLine(tint, Offset(w * 0.32f, h * 0.62f), Offset(w * 0.14f, h * 0.90f), stroke * 1.6f)
                drawLine(tint, Offset(w * 0.14f, h * 0.92f), Offset(w * 0.44f, h * 0.92f), stroke)
            }
            StudioTool.SMUDGE -> {
                // Палец/растушёвка: палец с направлением размазывания и «след» за ним.
                val finger = Path().apply {
                    moveTo(w * 0.26f, h * 0.84f)
                    lineTo(w * 0.26f, h * 0.50f)
                    lineTo(w * 0.66f, h * 0.50f)
                    lineTo(w * 0.66f, h * 0.84f)
                    close()
                }
                drawPath(finger, tint, style = Stroke(stroke))
                drawLine(tint, Offset(w * 0.34f, h * 0.50f), Offset(w * 0.34f, h * 0.22f), stroke)
                drawLine(tint, Offset(w * 0.46f, h * 0.50f), Offset(w * 0.46f, h * 0.16f), stroke)
                drawLine(tint, Offset(w * 0.58f, h * 0.50f), Offset(w * 0.58f, h * 0.22f), stroke)
                // Размазанный след: три короткие черты справа.
                drawLine(tint, Offset(w * 0.70f, h * 0.62f), Offset(w * 0.90f, h * 0.58f), stroke)
                drawLine(tint, Offset(w * 0.70f, h * 0.72f), Offset(w * 0.90f, h * 0.70f), stroke)
                drawLine(tint, Offset(w * 0.70f, h * 0.82f), Offset(w * 0.90f, h * 0.82f), stroke)
            }
            StudioTool.ERASER -> {
                // Rounded eraser block split into the rubber and the sleeve.
                val block = Path().apply {
                    moveTo(w * 0.18f, h * 0.62f)
                    lineTo(w * 0.50f, h * 0.20f)
                    lineTo(w * 0.84f, h * 0.44f)
                    lineTo(w * 0.52f, h * 0.86f)
                    close()
                }
                drawPath(block, tint, style = Stroke(stroke))
                drawLine(tint, Offset(w * 0.34f, h * 0.42f), Offset(w * 0.68f, h * 0.66f), stroke)
                drawLine(tint, Offset(w * 0.12f, h * 0.92f), Offset(w * 0.88f, h * 0.92f), stroke)
            }
            StudioTool.EYEDROPPER -> {
                // Pipette: bulb, barrel, slanted tip and a sample drop.
                drawCircle(tint, radius = w * 0.15f, center = Offset(w * 0.74f, h * 0.24f), style = Stroke(stroke))
                drawLine(tint, Offset(w * 0.64f, h * 0.36f), Offset(w * 0.30f, h * 0.74f), stroke)
                drawLine(tint, Offset(w * 0.22f, h * 0.66f), Offset(w * 0.36f, h * 0.82f), stroke * 1.4f)
                val drop = Path().apply {
                    moveTo(w * 0.14f, h * 0.90f)
                    lineTo(w * 0.10f, h * 0.78f)
                    lineTo(w * 0.22f, h * 0.84f)
                    close()
                }
                drawPath(drop, tint)
            }
            StudioTool.HAND -> {
                // Palm with three fingers and a thumb, centred in the glyph box.
                val palm = Path().apply {
                    moveTo(w * 0.30f, h * 0.86f)
                    lineTo(w * 0.30f, h * 0.52f)
                    lineTo(w * 0.70f, h * 0.52f)
                    lineTo(w * 0.70f, h * 0.86f)
                    close()
                }
                drawPath(palm, tint, style = Stroke(stroke))
                drawLine(tint, Offset(w * 0.38f, h * 0.52f), Offset(w * 0.38f, h * 0.22f), stroke)
                drawLine(tint, Offset(w * 0.50f, h * 0.52f), Offset(w * 0.50f, h * 0.14f), stroke)
                drawLine(tint, Offset(w * 0.62f, h * 0.52f), Offset(w * 0.62f, h * 0.22f), stroke)
                drawLine(tint, Offset(w * 0.30f, h * 0.74f), Offset(w * 0.16f, h * 0.62f), stroke)
            }
            StudioTool.ZOOM -> {
                // Magnifier with a plus, the handle touching the lens at 45°.
                drawCircle(tint, radius = w * 0.26f, center = Offset(w * 0.42f, h * 0.42f), style = Stroke(stroke))
                drawLine(tint, Offset(w * 0.61f, h * 0.61f), Offset(w * 0.86f, h * 0.86f), stroke * 1.4f)
                drawLine(tint, Offset(w * 0.30f, h * 0.42f), Offset(w * 0.54f, h * 0.42f), stroke)
                drawLine(tint, Offset(w * 0.42f, h * 0.30f), Offset(w * 0.42f, h * 0.54f), stroke)
            }
        }
    }
}

/** Glyph plus caption; the caption is what makes the icon row self-explanatory without hovering. */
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
    Column(
        Modifier.width(52.dp).height(48.dp).clip(RoundedCornerShape(3.dp)).background(background)
            .border(1.dp, if (selected) StudioPalette.AccentHover else StudioPalette.Border, RoundedCornerShape(3.dp))
            .semantics { this.selected = selected }
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = tool.label, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        ToolGlyph(tool, tint)
        Spacer(Modifier.height(1.dp))
        Text(
            toolShortLabel(tool),
            fontSize = 8.sp,
            color = tint,
            maxLines = 1,
        )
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
        Modifier.widthIn(max = 192.dp).fillMaxWidth().aspectRatio(1f).pointerInput(enabled) {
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
        val ringWidth = radius * HUE_RING_WIDTH_FRACTION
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

/** Unfocused fields display the live model; only the focused field keeps a draft. */
@Composable
private fun ColorTextField(
    id: String,
    label: String,
    canonical: String,
    hue: Float,
    enabled: Boolean,
    onFieldFocus: (String, Boolean) -> Unit,
    filter: (String) -> String,
    onValue: (String, Float) -> Unit,
    modifier: Modifier = Modifier,
    numeric: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(canonical) }
    var hueAtFocus by remember { mutableStateOf(hue) }
    val focusManager = LocalFocusManager.current
    BasicTextField(
        value = if (focused) draft else canonical,
        onValueChange = { raw ->
            val input = filter(raw)
            draft = input
            onValue(input, hueAtFocus)
        },
        singleLine = true,
        enabled = enabled,
        textStyle = TextStyle(
            fontSize = 13.sp,
            textAlign = if (numeric) TextAlign.End else TextAlign.Start,
            color = if (enabled) StudioPalette.Text else StudioPalette.TextDisabled,
        ),
        keyboardOptions = KeyboardOptions(
            keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        cursorBrush = SolidColor(StudioPalette.AccentCel),
        modifier = modifier.onFocusChanged {
            if (it.isFocused != focused) {
                if (it.isFocused) {
                    draft = canonical
                    hueAtFocus = hue
                }
                focused = it.isFocused
                onFieldFocus(id, focused)
            }
        }.semantics { contentDescription = label },
        decorationBox = { inner ->
            val shape = RoundedCornerShape(3.dp)
            Box(
                Modifier.fillMaxSize().background(StudioPalette.Sunken, shape)
                    .border(1.dp, if (focused) StudioPalette.Accent else StudioPalette.BorderSoft, shape)
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.CenterStart,
            ) { inner() }
        },
    )
}

/** "RGB" / "HSV" caption followed by three editable channel cells. */
@Composable
private fun ChannelRow(
    title: String,
    rowId: String,
    labels: List<String>,
    values: List<Int>,
    maxima: List<Int>,
    hue: Float,
    enabled: Boolean,
    onFieldFocus: (String, Boolean) -> Unit,
    onValue: (Int, Int, Float) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = StudioPalette.TextDim,
            modifier = Modifier.width(29.dp),
            maxLines = 1,
        )
        for (index in labels.indices) {
            val maximum = maxima[index]
            val label = labels[index]
            // Скраб по букве канала: тянем «R» вправо/вверх — значение растёт. Так же,
            // как в 3D-редакторах, где любая метка числа тянется мышью.
            Text(
                label,
                fontSize = 11.sp,
                color = StudioPalette.TextDim,
                maxLines = 1,
                modifier = Modifier.pointerInput(enabled, maximum, index, rowId) {
                    if (!enabled) return@pointerInput
                    var accumulated = 0f
                    var start = 0f
                    detectDragGestures(
                        onDragStart = {
                            accumulated = 0f
                            start = values[index].toFloat()
                        },
                        onDragEnd = {},
                    ) { change, drag ->
                        accumulated += drag.x - drag.y
                        val next = (start + accumulated / 3f).roundToInt().coerceIn(0, maximum)
                        onValue(index, next, hue)
                        change.consume()
                    }
                },
            )
            ColorTextField(
                id = "$rowId$index",
                label = "$title $label (0–$maximum)",
                canonical = channelText(values[index], maximum),
                hue = hue,
                enabled = enabled,
                onFieldFocus = onFieldFocus,
                filter = ::filterChannelInput,
                onValue = { text, previousHue ->
                    text.toIntOrNull()?.let { onValue(index, clampChannelValue(it, maximum), previousHue) }
                },
                modifier = Modifier.width(43.dp).height(28.dp),
                numeric = true,
            )
        }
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
    onOpenBrushLab: () -> Unit = {},
    /**
     * Sprint 29, блок 2: три инструмента правки (`Transform`/`Mesh`/`Warp`) живут в основной
     * панели инструментов, рядом с кистями, а не кнопками в строке кадра.
     */
    editTool: EditTool? = null,
    /** Sprint 29-fix: в «Чистом рисовании» (без таймлайна) инструменты правки выключены. */
    editToolsEnabled: Boolean = true,
    pivot: TransformPivot = TransformPivot.CENTER,
    editFrame: Int = 0,
    /**
     * Спринт 31: минимальный UI эффектов и символов поверх контрактов
     * (`FxStackPolicy`/`SymbolLibraryPolicy`). Тяжёлого рефакторинга нет: секция ниже
     * инструментов правит те же списки, что сохраняются в sidecar проекта.
     */
    fxStack: List<FxLayerSpec> = emptyList(),
    symbols: List<SymbolSpec> = emptyList(),
    selectedSymbolId: Int? = null,
    onFxAdd: (FxKind) -> Unit = {},
    onFxToggle: (Int) -> Unit = {},
    onFxRemove: (Int) -> Unit = {},
    onSymbolAdd: () -> Unit = {},
    onSymbolLoop: (Int) -> Unit = {},
    onSymbolSelect: (Int) -> Unit = {},
    onEditTool: (EditTool?) -> Unit = {},
    onPivot: (TransformPivot) -> Unit = {},
    modifier: Modifier = Modifier.widthIn(min = 238.dp, max = 280.dp),
) {
    // Keep one focus signal for the window's shortcut dispatcher. Initial callbacks from newly
    // composed, unfocused fields and disposal of an unfocused dock must not clear another input.
    val latestOnTextFocus by rememberUpdatedState(onTextFocus)
    val focusedFields = remember { mutableSetOf<String>() }
    val onFieldFocus: (String, Boolean) -> Unit = { id, focused ->
        val before = focusedFields.isNotEmpty()
        if (focused) focusedFields.add(id) else focusedFields.remove(id)
        val after = focusedFields.isNotEmpty()
        if (before != after) latestOnTextFocus(after)
    }
    DisposableEffect(Unit) {
        onDispose { if (focusedFields.isNotEmpty()) latestOnTextFocus(false) }
    }

    val rgb = remember(color) { color.rgb }
    val hex = remember(color) { color.toHex() }
    val colorArgb = remember(color) { color.argbInt }
    val focusManager = LocalFocusManager.current
    BoxWithConstraints(modifier.fillMaxSize().background(StudioPalette.Panel)) {
        // Спринт 32.1: порог сворачивания. В низком окне (док ниже COMPACT_DOCK_HEIGHT)
        // блок FX/символов по умолчанию свёрнут в строку-заголовок, но инструменты,
        // EDIT TOOLS и палитра остаются на месте.
        val compact = maxHeight < COMPACT_DOCK_HEIGHT
        var extrasOpen by remember(compact) { mutableStateOf(!compact) }
        // Док прокручивается целиком. Раньше фиксированные секции (инструменты, EDIT TOOLS,
        // FX/символы) съедали высоту маленького окна, колонка палитры получала 0 dp —
        // панель выбора цвета уходила за край экрана и достать её было нельзя.
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        StudioDockHeader("Tools")
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in StudioTool.entries.chunked(3)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (entry in row) ToolButton(entry, entry == tool, enabled) { onTool(entry) }
                }
            }
        }
        StudioHairline()
        // Sprint 29: инструменты правки — отдельный блок над палитрой, с иконками, хоткеями и
        // статусом («ключ TRANSFORM @ кадр»). Кнопки панели и хоткеи зовут один и тот же переход
        // `EditToolRack.toggle`, поэтому состояние не расходится.
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text("EDIT TOOLS", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.height(4.dp))
            EditToolRackPanel(
                active = editTool,
                pivot = pivot,
                frame = editFrame,
                enabled = enabled && editToolsEnabled,
                onTool = onEditTool,
                onPivot = onPivot,
            )
        }
        StudioHairline()
        // Спринт 31: FX и символы — компактная секция в том же доке. Состояние живёт в `Main`,
        // здесь только вызовы готовых политик, поэтому панель и сохранение не расходятся.
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
            val activeFx = FxStackPolicy.active(fxStack).size
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "FX · ${activeFx}/${fxStack.size}",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = StudioPalette.TextDim,
                )
                if (compact) {
                    Spacer(Modifier.width(6.dp))
                    StudioChip(if (extrasOpen) "свернуть" else "развернуть", extrasOpen, enabled) {
                        extrasOpen = !extrasOpen
                    }
                }
            }
            if (compact && !extrasOpen) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "FX и символы свёрнуты (маленькое окно), символов ${symbols.size}",
                    fontSize = 10.sp,
                    color = StudioPalette.TextDim,
                )
            }
            if (!compact || extrasOpen) {
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                StudioChip("+ Glow", false, enabled) { onFxAdd(FxKind.GLOW) }
                StudioChip("+ Blur", false, enabled) { onFxAdd(FxKind.BLUR) }
                StudioChip("+ Tone", false, enabled) { onFxAdd(FxKind.TONE) }
            }
            if (fxStack.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                for (spec in fxStack.take(FxStackPolicy.MAX_STACK)) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StudioChip(spec.name.take(14), spec.enabled, enabled) { onFxToggle(spec.id) }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "${spec.kind.label} ${(spec.opacity * 100f).toInt()}%",
                            fontSize = 10.sp,
                            color = StudioPalette.TextDim,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "×",
                            fontSize = 12.sp,
                            color = StudioPalette.TextDim,
                            modifier = Modifier.clickable(enabled = enabled) { onFxRemove(spec.id) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "SYMBOLS · ${symbols.size}",
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = StudioPalette.TextDim,
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                StudioChip("+ Symbol", false, enabled) { onSymbolAdd() }
            }
            for (spec in symbols.take(4)) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StudioChip(
                        spec.name.take(12),
                        spec.id == selectedSymbolId,
                        enabled,
                    ) { onSymbolSelect(spec.id) }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "кадры ${spec.startFrame}..${spec.startFrame + spec.lengthFrames - 1}",
                        fontSize = 10.sp,
                        color = StudioPalette.TextDim,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        if (spec.loop) "↻ цикл" else "→ один раз",
                        fontSize = 10.sp,
                        color = StudioPalette.TextDim,
                        modifier = Modifier.clickable(enabled = enabled) { onSymbolLoop(spec.id) },
                    )
                }
            }
            }
        }
        StudioHairline()
        // Палитра больше не единственная прокручиваемая часть: док прокручивается целиком,
        // поэтому здесь обычная колонка без weight (weight внутри scroll не имеет смысла).
        Column(
            Modifier.fillMaxWidth().padding(8.dp),
        ) {
            Text("PALETTE", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                for (row in StudioColor.DEFAULT_SWATCHES.chunked(10)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        for ((_, argb) in row) {
                            val selected = (argb and 0xFFFFFF) == (colorArgb and 0xFFFFFF)
                            StudioSwatch(argb or (0xFF shl 24), selected, 17) {
                                if (enabled) {
                                    focusManager.clearFocus()
                                    onColor(StudioColor.fromArgb(argb, color.hue))
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text("ADVANCED COLOR SELECTOR", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.height(6.dp))
            AdvancedColorSelector(color, enabled) {
                if (focusedFields.isNotEmpty()) focusManager.clearFocus()
                onColor(it)
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("HEX", modifier = Modifier.width(34.dp), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
                ColorTextField(
                    id = "hex",
                    label = "Hex colour",
                    canonical = hex,
                    hue = color.hue,
                    enabled = enabled,
                    onFieldFocus = onFieldFocus,
                    filter = { it.uppercase().take(7) },
                    onValue = { text, previousHue ->
                        StudioColor.parseHex(text)?.let { onColor(it.withHueFallback(previousHue)) }
                    },
                    modifier = Modifier.width(122.dp).height(28.dp),
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.size(28.dp).clip(RoundedCornerShape(3.dp))
                        .background(Color(colorArgb)).border(1.dp, StudioPalette.Border, RoundedCornerShape(3.dp)),
                )
            }
            Spacer(Modifier.height(6.dp))
            ChannelRow(
                title = "RGB",
                rowId = "rgb",
                labels = listOf("R", "G", "B"),
                values = listOf(rgb.first, rgb.second, rgb.third),
                maxima = List(3) { RGB_CHANNEL_MAX },
                hue = color.hue,
                enabled = enabled,
                onFieldFocus = onFieldFocus,
                onValue = { channel, value, previousHue -> onColor(withRgbChannel(color, channel, value, previousHue)) },
            )
            Spacer(Modifier.height(4.dp))
            ChannelRow(
                title = "HSV",
                rowId = "hsv",
                labels = listOf("H", "S", "V"),
                values = listOf(hueChannelValue(color), percentChannelValue(color.saturation), percentChannelValue(color.value)),
                maxima = listOf(HUE_CHANNEL_MAX, PERCENT_CHANNEL_MAX, PERCENT_CHANNEL_MAX),
                hue = color.hue,
                enabled = enabled,
                onFieldFocus = onFieldFocus,
                onValue = { channel, value, _ -> onColor(withHsvChannel(color, channel, value)) },
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StudioCaption("Recent")
                Spacer(Modifier.width(6.dp))
                for (argb in recentColors.take(8)) {
                    StudioSwatch(argb, false, 15) {
                        if (enabled) {
                            focusManager.clearFocus()
                            onColor(StudioColor.fromArgb(argb, color.hue))
                        }
                    }
                    Spacer(Modifier.width(3.dp))
                }
            }
            Spacer(Modifier.height(12.dp))
            // Размер и прозрачность живут в верхней строке — здесь только то, чего там нет.
            Text("TOOL OPTIONS", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.height(6.dp))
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
            Spacer(Modifier.height(8.dp))
            StudioChip("Brush Lab…", false, enabled) { onOpenBrushLab() }
        }
        }
    }
}

/** Высота дока, ниже которой FX/символы сворачиваются (маленькое окно). */
internal val COMPACT_DOCK_HEIGHT = 520.dp
