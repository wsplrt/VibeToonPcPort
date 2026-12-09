package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.vibetoon.desktop.theme.StudioPalette
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Конструктор кистей: живой предпросмотр штриха и правка всех параметров пресета.
 *
 * Предпросмотр считается тем же [StrokeEngine], что и настоящий мазок (интерполяция, Taper,
 * давление), поэтому панель показывает именно то, что окажется на холсте. Штрих строится в
 * «единицах слоя» и масштабируется в размер панели, так что пресет на 4 px и на 400 px
 * выглядят одинаково читаемо.
 */
@Composable
internal fun BrushLabPanel(
    preset: BrushPreset,
    enabled: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    presets: List<BrushPreset>,
    status: String?,
    qr: QrMatrix?,
    qrText: String,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onClose: () -> Unit,
    onEdit: ((BrushPreset) -> BrushPreset) -> Unit,
    onPickPreset: (BrushPreset) -> Unit,
    onSavePreset: () -> Unit,
    onDeletePreset: () -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onShowQr: () -> Unit,
    onSaveQrPng: () -> Unit,
    onImportQr: () -> Unit,
    onImportQrText: () -> Unit,
    onQrText: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Column(
        Modifier.width(272.dp).fillMaxHeight().background(StudioPalette.Panel)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("BRUSH LAB", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.width(8.dp))
            StudioChip("Undo", false, enabled && canUndo) { onUndo() }
            Spacer(Modifier.width(4.dp))
            StudioChip("Redo", false, enabled && canRedo) { onRedo() }
            Spacer(Modifier.weight(1f))
            StudioChip("Close", false, true) { onClose() }
        }
        Spacer(Modifier.height(8.dp))

        StrokePreview(preset)
        Spacer(Modifier.height(8.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            for (tool in listOf(StudioTool.BRUSH, StudioTool.MARKER, StudioTool.ERASER)) {
                StudioChip(tool.label, preset.tool == tool, enabled) { onEdit { p -> p.copy(tool = tool) } }
                Spacer(Modifier.width(4.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            for (mode in listOf(StrokeInterpolation.OFF, StrokeInterpolation.SOFT, StrokeInterpolation.STRONG)) {
                StudioChip(mode.label, preset.interpolation == mode, enabled) {
                    onEdit { p -> p.copy(interpolation = mode) }
                }
                Spacer(Modifier.width(4.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StudioChip("Stabilizer", preset.stabilizer, enabled) { onEdit { p -> p.copy(stabilizer = !p.stabilizer) } }
            Spacer(Modifier.width(4.dp))
            StudioChip("Taper", preset.taper.enabled, enabled) {
                onEdit { p -> p.copy(taper = p.taper.copy(enabled = !p.taper.enabled)) }
            }
        }
        Spacer(Modifier.height(8.dp))

        StudioSliderBar(
            "Size",
            "${preset.diameter.toInt()} px",
            (preset.diameter - MIN_BRUSH_DIAMETER) / (MAX_BRUSH_DIAMETER - MIN_BRUSH_DIAMETER),
            enabled,
            { onEdit { p -> p.copy(diameter = MIN_BRUSH_DIAMETER + it * (MAX_BRUSH_DIAMETER - MIN_BRUSH_DIAMETER)) } },
        )
        StudioSliderBar(
            "Opacity",
            "${(preset.opacity * 100f).toInt()}%",
            preset.opacity,
            enabled,
            { onEdit { p -> p.copy(opacity = it.coerceIn(BrushPreset.MIN_OPACITY, 1f)) } },
        )
        StudioSliderBar("Hardness", "${(preset.hardness * 100f).toInt()}%", preset.hardness, enabled,
            { onEdit { p -> p.copy(hardness = it) } })
        StudioSliderBar("Spacing", "${(preset.spacing * 100f).toInt()}%", preset.spacing, enabled,
            { onEdit { p -> p.copy(spacing = it.coerceAtLeast(BrushPreset.MIN_SPACING)) } })
        StudioSliderBar(
            "Stabilize",
            "${(preset.stabilizerStrength * 100f).toInt()}%",
            preset.stabilizerStrength,
            enabled && preset.stabilizer,
            { onEdit { p -> p.copy(stabilizerStrength = it) } },
        )
        StudioSliderBar(
            "Taper len",
            "${preset.taper.entryLength.toInt()} px",
            (preset.taper.entryLength / StrokeTaper.MAX_LENGTH).coerceIn(0f, 1f),
            enabled && preset.taper.enabled,
            { onEdit { p -> p.copy(taper = p.taper.copy(entryLength = it * StrokeTaper.MAX_LENGTH)) } },
        )
        StudioSliderBar(
            "Taper out",
            "${preset.taper.exitLength.toInt()} px",
            (preset.taper.exitLength / StrokeTaper.MAX_LENGTH).coerceIn(0f, 1f),
            enabled && preset.taper.enabled,
            { onEdit { p -> p.copy(taper = p.taper.copy(exitLength = it * StrokeTaper.MAX_LENGTH)) } },
        )
        StudioSliderBar(
            "Taper str",
            "${(preset.taper.strength * 100f).toInt()}%",
            preset.taper.strength,
            enabled && preset.taper.enabled,
            { onEdit { p -> p.copy(taper = p.taper.copy(strength = it)) } },
        )
        StudioSliderBar("Press→size", "${(preset.pressureSize * 100f).toInt()}%", preset.pressureSize, enabled,
            { onEdit { p -> p.copy(pressureSize = it) } })
        StudioSliderBar("Press→alpha", "${(preset.pressureOpacity * 100f).toInt()}%", preset.pressureOpacity, enabled,
            { onEdit { p -> p.copy(pressureOpacity = it) } })
        StudioSliderBar("Tilt→size", "${(preset.tiltSize * 100f).toInt()}%", preset.tiltSize, enabled,
            { onEdit { p -> p.copy(tiltSize = it) } })
        Spacer(Modifier.height(8.dp))

        Text("NAME", fontSize = 10.sp, color = StudioPalette.TextDim)
        BasicTextField(
            value = preset.name,
            onValueChange = { raw ->
                val clean = raw.replace("\n", " ").take(BrushPreset.MAX_NAME)
                onEdit { p -> p.copy(name = clean) }
            },
            singleLine = true,
            enabled = enabled,
            textStyle = TextStyle(fontSize = 12.sp, color = StudioPalette.Text),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            cursorBrush = SolidColor(StudioPalette.AccentCel),
            modifier = Modifier.fillMaxWidth().height(24.dp)
                .clip(RoundedCornerShape(3.dp)).background(StudioPalette.Sunken).padding(horizontal = 6.dp, vertical = 3.dp),
        )
        Spacer(Modifier.height(8.dp))

        Text("LIBRARY (${presets.size})", fontSize = 10.sp, color = StudioPalette.TextDim)
        Spacer(Modifier.height(2.dp))
        for (item in presets.take(12)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StudioChip(item.name.take(18), item.name == preset.name, enabled) { onPickPreset(item) }
                Spacer(Modifier.width(4.dp))
                Text("${item.diameter.toInt()}px", fontSize = 10.sp, color = StudioPalette.TextDim)
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StudioChip("Save", false, enabled) { onSavePreset() }
            Spacer(Modifier.width(4.dp))
            StudioChip("Delete", false, enabled && presets.any { it.name == preset.name }) { onDeletePreset() }
            Spacer(Modifier.width(4.dp))
            StudioChip("Export", false, enabled) { onExport() }
            Spacer(Modifier.width(4.dp))
            StudioChip("Import", false, enabled) { onImport() }
        }
        Spacer(Modifier.height(8.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            StudioChip("QR code", qr != null, enabled) { onShowQr() }
            Spacer(Modifier.width(4.dp))
            StudioChip("Save PNG", false, enabled && qr != null) { onSaveQrPng() }
            Spacer(Modifier.width(4.dp))
            StudioChip("From PNG", false, enabled) { onImportQr() }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StudioChip("From text", false, enabled && qrText.isNotBlank()) { onImportQrText() }
        }
        if (qr != null) {
            Spacer(Modifier.height(6.dp))
            QrView(qr, Modifier.fillMaxWidth().height(160.dp))
            Spacer(Modifier.height(4.dp))
            StudioCaption("Отсканируйте код или вставьте строку в поле ниже")
        }
        Spacer(Modifier.height(6.dp))
        BasicTextField(
            value = qrText,
            onValueChange = onQrText,
            singleLine = false,
            maxLines = 3,
            enabled = enabled,
            textStyle = TextStyle(fontSize = 10.sp, color = StudioPalette.Text),
            cursorBrush = SolidColor(StudioPalette.AccentCel),
            modifier = Modifier.fillMaxWidth().height(46.dp)
                .clip(RoundedCornerShape(3.dp)).background(StudioPalette.Sunken).padding(6.dp),
        )
        if (status != null) {
            Spacer(Modifier.height(6.dp))
            StudioCaption(status)
        }
    }
}

/** Рисует QR по модулям: масштаб подбирается под панель, светлая «тихая зона» сохрана. */
@Composable
private fun QrView(matrix: QrMatrix, modifier: Modifier) {
    Box(modifier.background(Color.White)) {
        Canvas(Modifier.fillMaxWidth().fillMaxHeight()) {
            val border = 4
            val side = min(size.width, size.height)
            val module = side / (matrix.size + border * 2)
            val originX = (size.width - module * (matrix.size + border * 2)) * 0.5f + module * border
            val originY = (size.height - module * (matrix.size + border * 2)) * 0.5f + module * border
            for (row in 0 until matrix.size) {
                for (col in 0 until matrix.size) {
                    if (!matrix.isDark(row, col)) continue
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(originX + col * module, originY + row * module),
                        size = Size(module, module),
                    )
                }
            }
        }
    }
}

/** Заранее посчитанные штампы предпросмотра: пересчитываются только при смене пресета. */
private class PreviewStroke(
    val xs: FloatArray,
    val ys: FloatArray,
    val radii: FloatArray,
    val alphas: FloatArray,
    val count: Int,
) {
    val minX = if (count == 0) 0f else (0 until count).minOf { xs[it] - radii[it] }
    val maxX = if (count == 0) 1f else (0 until count).maxOf { xs[it] + radii[it] }
    val minY = if (count == 0) 0f else (0 until count).minOf { ys[it] - radii[it] }
    val maxY = if (count == 0) 1f else (0 until count).maxOf { ys[it] + radii[it] }
}

private fun buildPreviewStroke(preset: BrushPreset): PreviewStroke {
    val clean = preset.sanitized()
    val engine = StrokeEngine(PREVIEW_CAPACITY)
    engine.brushRadius = clean.radius
    engine.interpolation = clean.interpolation
    engine.taper = clean.taper

    // Путь в «единицах слоя»: длина и амплитуда кратны диаметру, поэтому любой размер читаем.
    val diameter = clean.diameter
    val length = diameter * 26f
    val amplitude = diameter * 3.2f
    val steps = 96
    val xs = FloatArray(PREVIEW_CAPACITY * StrokeEngine.STRIDE)
    val ys = FloatArray(PREVIEW_CAPACITY * StrokeEngine.STRIDE)
    val radii = FloatArray(PREVIEW_CAPACITY * StrokeEngine.STRIDE)
    val alphas = FloatArray(PREVIEW_CAPACITY * StrokeEngine.STRIDE)
    var count = 0

    fun collect() {
        var i = 0
        while (i < engine.count * StrokeEngine.STRIDE && count < xs.size) {
            xs[count] = engine.samples[i]
            ys[count] = engine.samples[i + 1]
            alphas[count] = engine.samples[i + 2]
            radii[count] = engine.samples[i + 3]
            count++
            i += StrokeEngine.STRIDE
        }
    }

    fun pressureAt(t: Float): Float {
        // Давление 0.35..1: на предпросмотре видно, как работает динамика пера.
        val base = 1f - clean.pressureSize * 0.45f
        return (base * (0.7f + 0.3f * sin(t * 6.2831855f))).coerceIn(0.05f, 1f)
    }

    fun yAt(t: Float): Float = amplitude * sin(t * 6.2831855f * 1.15f) * (0.35f + 0.65f * t)

    engine.begin(0f, yAt(0f), pressureAt(0f))
    collect()
    for (step in 1..steps) {
        val t = step.toFloat() / steps
        engine.move(length * t, yAt(t), pressureAt(t))
        collect()
    }
    engine.end(length, yAt(1f), pressureAt(1f))
    collect()
    return PreviewStroke(xs, ys, radii, alphas, count)
}

/** Живой предпросмотр: тот же движок штриха, что и на холсте. */
@Composable
private fun StrokePreview(preset: BrushPreset) {
    val stroke = remember(preset) { buildPreviewStroke(preset) }
    Box(
        Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(3.dp)).background(Color.White),
    ) {
        Canvas(Modifier.fillMaxWidth().fillMaxHeight().padding(6.dp)) {
            if (stroke.count == 0) return@Canvas
            val spanX = max(1f, stroke.maxX - stroke.minX)
            val spanY = max(1f, stroke.maxY - stroke.minY)
            val scale = min(size.width / spanX, size.height / spanY)
            val offsetX = (size.width - spanX * scale) * 0.5f - stroke.minX * scale
            val offsetY = (size.height - spanY * scale) * 0.5f - stroke.minY * scale
            val paint = Color(0xFF101820)
            for (i in 0 until stroke.count) {
                val radius = max(0.35f, stroke.radii[i] * scale)
                val alpha = (stroke.alphas[i] * preset.opacity).coerceIn(0.02f, 1f)
                val center = Offset(stroke.xs[i] * scale + offsetX, stroke.ys[i] * scale + offsetY)
                // Мягкость кромки: жёсткое ядро плюс полупрозрачная «шуба» до полного радиуса.
                drawCircle(paint.copy(alpha = alpha), radius * (0.45f + 0.55f * preset.hardness), center)
                if (preset.hardness < 0.98f) {
                    drawCircle(
                        paint.copy(alpha = alpha * (1f - preset.hardness) * 0.55f),
                        radius,
                        center,
                    )
                }
            }
        }
    }
}

private const val PREVIEW_CAPACITY = 2048
