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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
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
    var qrOpen by remember { mutableStateOf(false) }

    Column(
        Modifier.width(304.dp).fillMaxHeight().background(StudioPalette.Panel)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("BRUSH LAB", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
            Spacer(Modifier.width(10.dp))
            StudioChip("\u21B6", false, enabled && canUndo) { onUndo() }
            StudioChip("\u21B7", false, enabled && canRedo) { onRedo() }
            Spacer(Modifier.weight(1f))
            StudioChip("\u2715", false, true) { onClose() }
        }
        Spacer(Modifier.height(10.dp))

        // Предпросмотр — первым: сначала результат, потом ручки.
        StrokePreview(preset)

        BrushLabSection("PRESET")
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
            modifier = Modifier.fillMaxWidth().height(26.dp)
                .clip(RoundedCornerShape(3.dp)).background(StudioPalette.Sunken)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            for (tool in listOf(StudioTool.BRUSH, StudioTool.MARKER, StudioTool.ERASER)) {
                StudioChip(tool.label, preset.tool == tool, enabled) { onEdit { p -> p.copy(tool = tool) } }
            }
        }

        BrushLabSection("SHAPE")
        Row(verticalAlignment = Alignment.CenterVertically) {
            StudioChip("Taper", preset.taper.enabled, enabled) {
                onEdit { p -> p.copy(taper = p.taper.copy(enabled = !p.taper.enabled)) }
            }
            StudioChip("Stabilizer", preset.stabilizer, enabled) {
                onEdit { p -> p.copy(stabilizer = !p.stabilizer) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Smoothing", fontSize = 10.sp, color = StudioPalette.TextDim, modifier = Modifier.width(64.dp))
            for (mode in listOf(StrokeInterpolation.OFF, StrokeInterpolation.SOFT, StrokeInterpolation.STRONG)) {
                StudioChip(mode.label, preset.interpolation == mode, enabled) {
                    onEdit { p -> p.copy(interpolation = mode) }
                }
            }
        }

        BrushLabSection("DYNAMICS")
        StudioSliderBar(
            "Size",
            "${preset.diameter.toInt()} px",
            (preset.diameter - MIN_BRUSH_DIAMETER) / (MAX_BRUSH_DIAMETER - MIN_BRUSH_DIAMETER),
            enabled,
            { onEdit { p -> p.copy(diameter = MIN_BRUSH_DIAMETER + it * (MAX_BRUSH_DIAMETER - MIN_BRUSH_DIAMETER)) } },
            number = StudioSliderNumber(MIN_BRUSH_DIAMETER..MAX_BRUSH_DIAMETER, preset.diameter, " px", 0) {
                onEdit { p -> p.copy(diameter = it.coerceIn(MIN_BRUSH_DIAMETER, MAX_BRUSH_DIAMETER)) }
            },
        )
        StudioSliderBar(
            "Opacity",
            "${(preset.opacity * 100f).toInt()}%",
            preset.opacity,
            enabled,
            { onEdit { p -> p.copy(opacity = it.coerceIn(BrushPreset.MIN_OPACITY, 1f)) } },
            number = StudioSliderNumber(1f..100f, preset.opacity * 100f, "%", 0) {
                onEdit { p -> p.copy(opacity = (it / 100f).coerceIn(BrushPreset.MIN_OPACITY, 1f)) }
            },
        )
        StudioSliderBar("Hardness", "${(preset.hardness * 100f).toInt()}%", preset.hardness, enabled,
            { onEdit { p -> p.copy(hardness = it) } },
            number = StudioSliderNumber(0f..100f, preset.hardness * 100f, "%", 0) {
                onEdit { p -> p.copy(hardness = (it / 100f).coerceIn(0f, 1f)) }
            })
        StudioSliderBar("Spacing", "${(preset.spacing * 100f).toInt()}%", preset.spacing, enabled,
            { onEdit { p -> p.copy(spacing = it.coerceAtLeast(BrushPreset.MIN_SPACING)) } },
            number = StudioSliderNumber(1f..200f, preset.spacing * 100f, "%", 0) {
                onEdit { p -> p.copy(spacing = (it / 100f).coerceAtLeast(BrushPreset.MIN_SPACING)) }
            })

        BrushLabSection("PRESSURE & TILT")
        StudioSliderBar("Press→size", "${(preset.pressureSize * 100f).toInt()}%", preset.pressureSize, enabled,
            { onEdit { p -> p.copy(pressureSize = it) } })
        StudioSliderBar("Press→alpha", "${(preset.pressureOpacity * 100f).toInt()}%", preset.pressureOpacity, enabled,
            { onEdit { p -> p.copy(pressureOpacity = it) } })
        StudioSliderBar("Tilt→size", "${(preset.tiltSize * 100f).toInt()}%", preset.tiltSize, enabled,
            { onEdit { p -> p.copy(tiltSize = it) } })

        BrushLabSection("TAPER")
        StudioSliderBar(
            "In",
            "${preset.taper.entryLength.toInt()} px",
            (preset.taper.entryLength / StrokeTaper.MAX_LENGTH).coerceIn(0f, 1f),
            enabled && preset.taper.enabled,
            { onEdit { p -> p.copy(taper = p.taper.copy(entryLength = it * StrokeTaper.MAX_LENGTH)) } },
        )
        StudioSliderBar(
            "Out",
            "${preset.taper.exitLength.toInt()} px",
            (preset.taper.exitLength / StrokeTaper.MAX_LENGTH).coerceIn(0f, 1f),
            enabled && preset.taper.enabled,
            { onEdit { p -> p.copy(taper = p.taper.copy(exitLength = it * StrokeTaper.MAX_LENGTH)) } },
        )
        StudioSliderBar(
            "Strength",
            "${(preset.taper.strength * 100f).toInt()}%",
            preset.taper.strength,
            enabled && preset.taper.enabled,
            { onEdit { p -> p.copy(taper = p.taper.copy(strength = it)) } },
        )
        StudioSliderBar(
            "Smooth",
            "${(preset.stabilizerStrength * 100f).toInt()}%",
            preset.stabilizerStrength,
            enabled && preset.stabilizer,
            { onEdit { p -> p.copy(stabilizerStrength = it) } },
        )

        BrushLabSection("LIBRARY (${presets.size})")
        if (presets.isEmpty()) {
            StudioCaption("Пока пусто — сохраните пресет кнопкой ниже")
        }
        for (item in presets.take(12)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StudioChip(item.name.take(20), item.name == preset.name, enabled) { onPickPreset(item) }
                Spacer(Modifier.width(6.dp))
                Text("${item.diameter.toInt()} px", fontSize = 10.sp, color = StudioPalette.TextDim)
            }
            Spacer(Modifier.height(2.dp))
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            StudioChip("Save", false, enabled) { onSavePreset() }
            StudioChip("Delete", false, enabled && presets.any { it.name == preset.name }) { onDeletePreset() }
            StudioChip("Export .vtbrush", false, enabled) { onExport() }
            StudioChip("Import", false, enabled) { onImport() }
        }

        BrushLabSection("SHARE")
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Обмен по QR нужен редко: по умолчанию блок свёрнут, чтобы не занимать панель.
            StudioChip(if (qrOpen) "QR \u25BE" else "QR \u25B8", qrOpen, enabled) { qrOpen = !qrOpen }
            StudioChip("From PNG", false, enabled) { onImportQr() }
            if (qrOpen) {
                StudioChip("Show", false, enabled) { onShowQr() }
                StudioChip("Save PNG", false, enabled && qr != null) { onSaveQrPng() }
            }
        }
        if (qrOpen) {
            if (qr != null) {
                Spacer(Modifier.height(6.dp))
                QrView(qr, Modifier.fillMaxWidth().height(168.dp))
                Spacer(Modifier.height(4.dp))
                StudioCaption("Отсканируйте код или вставьте строку ниже")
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
                modifier = Modifier.fillMaxWidth().height(52.dp)
                    .clip(RoundedCornerShape(3.dp)).background(StudioPalette.Sunken).padding(6.dp),
            )
            Spacer(Modifier.height(4.dp))
            StudioChip("Import from text", false, enabled && qrText.isNotBlank()) { onImportQrText() }
        }

        if (status != null) {
            Spacer(Modifier.height(8.dp))
            StudioCaption(status)
        }
    }
}

/** Заголовок секции конструктора: держит панель читаемой при длинном списке параметров. */
@Composable
private fun BrushLabSection(title: String) {
    Spacer(Modifier.height(10.dp))
    Text(title, fontSize = 9.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDisabled)
    Spacer(Modifier.height(6.dp))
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

/**
 * Предпросмотр кисти: три честные плитки вместо одной картинки.
 *
 * 1. «Мазок» — тот же [StrokeEngine], что и на холсте: интерполяция, taper, давление.
 * 2. «Печать» — оттиски с шагом Spacing: видно, где начнут появляться промежутки.
 * 3. «Точка» — профиль края по Hardness (жёсткое ядро и мягкая кромка).
 *
 * Раньше здесь был только мазок, и по нему нельзя было понять, что даст Spacing или
 * жёсткость — предпросмотр «показывал не то».
 */
@Composable
private fun StrokePreview(preset: BrushPreset) {
    val stroke = remember(preset) { BrushPreview.build(preset) }
    val ink = Color(0xFF101820)
    Column(Modifier.fillMaxWidth()) {
        PreviewPaper("Мазок · давление ${(preset.pressureOpacity * 100f).toInt()}% · taper") {
            if (stroke.count == 0) return@PreviewPaper
            val spanX = max(1f, stroke.maxX - stroke.minX)
            val spanY = max(1f, stroke.maxY - stroke.minY)
            val scale = min(size.width / spanX, size.height / spanY)
            val offsetX = (size.width - spanX * scale) * 0.5f - stroke.minX * scale
            val offsetY = (size.height - spanY * scale) * 0.5f - stroke.minY * scale
            val minGap = (preset.spacing * preset.diameter).coerceAtLeast(0.4f)
            var lastX = Float.NaN
            var lastY = Float.NaN
            for (i in 0 until stroke.count) {
                val px = stroke.xs[i]
                val py = stroke.ys[i]
                if (!lastX.isNaN()) {
                    val dx = px - lastX
                    val dy = py - lastY
                    if (kotlin.math.sqrt(dx * dx + dy * dy) < minGap) continue
                }
                lastX = px
                lastY = py
                val radius = max(0.35f, stroke.radii[i] * scale)
                val rawAlpha = (stroke.alphas[i] * preset.opacity).coerceIn(0.02f, 1f)
                // Тот же пересчёт перекрытия, что и на холсте: предпросмотр показывает
                // ровно тот мазок, который ляжет на слой.
                val alpha = BrushPreview.accumulateAlpha(rawAlpha, preset.spacing)
                val center = Offset(px * scale + offsetX, py * scale + offsetY)
                drawCircle(ink.copy(alpha = alpha), radius * (0.45f + 0.55f * preset.hardness), center)
                if (preset.hardness < 0.98f) {
                    drawCircle(ink.copy(alpha = alpha * (1f - preset.hardness) * 0.5f), radius, center)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        PreviewPaper("Печать · spacing ${(preset.spacing * 100f).toInt()}%") {
            val radius = min(size.height * 0.34f, 14.dp.toPx())
            val step = (radius * 2f * preset.spacing).coerceAtLeast(1.5f)
            val alpha = BrushPreview.accumulateAlpha(preset.opacity.coerceIn(0.05f, 1f), preset.spacing)
            var x = radius + 2.dp.toPx()
            var guard = 0
            while (x < size.width - radius && guard++ < 400) {
                drawCircle(ink.copy(alpha = alpha * 0.9f), radius * (0.45f + 0.55f * preset.hardness), Offset(x, size.height * 0.5f))
                if (preset.hardness < 0.98f) {
                    drawCircle(ink.copy(alpha = alpha * (1f - preset.hardness) * 0.5f), radius, Offset(x, size.height * 0.5f))
                }
                x += step
            }
        }
        Spacer(Modifier.height(4.dp))
        PreviewPaper("Точка · жёсткость ${(preset.hardness * 100f).toInt()}%") {
            val radius = min(size.height * 0.42f, size.width * 0.18f)
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            val hard = preset.hardness.coerceIn(0.01f, 1f)
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(0f to ink, hard to ink, 1f to ink.copy(alpha = 0f)),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
                alpha = preset.opacity.coerceIn(0.05f, 1f),
            )
            drawCircle(
                Color(0x22000000),
                radius = radius,
                center = center,
                style = androidx.compose.ui.graphics.drawscope.Stroke(1f),
            )
        }
    }
}

/** Белая «бумага» с подписью параметра: одна плитка предпросмотра. */
@Composable
private fun PreviewPaper(caption: String, content: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(caption, fontSize = 9.sp, color = StudioPalette.TextDisabled, maxLines = 1)
        Spacer(Modifier.height(2.dp))
        Canvas(
            Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(3.dp)).background(Color.White)
                .padding(4.dp),
        ) { content() }
    }
}
