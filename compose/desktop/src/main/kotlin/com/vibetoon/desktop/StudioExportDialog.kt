package com.vibetoon.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.export.ExportFormat
import com.vibetoon.desktop.export.ExportFrameRange
import com.vibetoon.desktop.export.GifTiming
import com.vibetoon.desktop.theme.StudioPalette

/**
 * Диалог экспорта (sprint 24): формат, FPS и **диапазон кадров**.
 *
 * Что изменилось по сравнению с sprint 23:
 *  * диапазон `от`/`до` — по умолчанию весь ролик, границы зажимаются по таймлайну
 *    ([ExportFrameRange.resolve]) и переставляются, если пользователь задал их «задом наперёд»;
 *  * FPS больше не требует кратности 100 для GIF: при неделимом FPS под шкалой появляется
 *    **пометка об аппроксимации** ([GifTiming.note]) — экспорт при этом не блокируется;
 *  * подпись показывает, сколько кадров реально уйдёт в файл.
 */
@Composable
internal fun StudioExportDialog(
    format: ExportFormat,
    fps: Int,
    frameCount: Int,
    range: ExportFrameRange?,
    onFormat: (ExportFormat) -> Unit,
    onFps: (Int) -> Unit,
    onRange: (ExportFrameRange) -> Unit,
    onExport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val resolved = ExportFrameRange.resolve(range, frameCount)
    Box(Modifier.fillMaxSize().background(Color(0xA6000000)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(min = 460.dp, max = 560.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(StudioPalette.Panel)
                .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(6.dp))
                .padding(16.dp),
        ) {
            Text("Export", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
            Spacer(Modifier.height(4.dp))
            Text(
                "В таймлайне $frameCount кадр(ов). Экспорт не перезаписывает файлы: имя должно быть новым.",
                fontSize = 10.sp, color = StudioPalette.TextDim,
            )
            Spacer(Modifier.height(12.dp))

            Text("FORMAT", fontSize = 10.sp, color = StudioPalette.TextDim)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (choice in EXPORT_FORMATS) {
                    StudioChip(exportFormatLabel(choice), choice == format) { onFormat(choice) }
                }
            }
            Spacer(Modifier.height(12.dp))

            Text("FPS · $fps", fontSize = 10.sp, color = StudioPalette.TextDim)
            Spacer(Modifier.height(6.dp))
            for (row in EXPORT_FPS_PRESETS.chunked(5)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (choice in row) StudioChip("$choice", choice == fps) { onFps(choice) }
                }
                Spacer(Modifier.height(4.dp))
            }
            // Подсказка об аппроксимации: только для GIF и только когда задержка не точная.
            val gifNote = if (format == ExportFormat.GIF) GifTiming.note(resolved.count, fps) else null
            if (gifNote != null) {
                Spacer(Modifier.height(4.dp))
                Text(gifNote, fontSize = 10.sp, color = StudioPalette.TextDim)
            }
            Spacer(Modifier.height(12.dp))

            Text("FRAME RANGE · ${resolved.summary(frameCount)}", fontSize = 10.sp, color = StudioPalette.TextDim)
            Spacer(Modifier.height(6.dp))
            RangeRow(
                label = "От",
                value = resolved.from + 1,
                enabled = frameCount > 1,
                onMinus = { onRange(resolved.withFrom(resolved.from - 1, frameCount)) },
                onPlus = { onRange(resolved.withFrom(resolved.from + 1, frameCount)) },
            )
            Spacer(Modifier.height(4.dp))
            RangeRow(
                label = "До",
                value = resolved.to + 1,
                enabled = frameCount > 1,
                onMinus = { onRange(resolved.withTo(resolved.to - 1, frameCount)) },
                onPlus = { onRange(resolved.withTo(resolved.to + 1, frameCount)) },
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StudioChip("Весь ролик", resolved == ExportFrameRange.full(frameCount)) {
                    onRange(ExportFrameRange.full(frameCount))
                }
                StudioChip("1 кадр", resolved.count == 1) {
                    onRange(ExportFrameRange(resolved.from, resolved.from))
                }
            }
            Spacer(Modifier.height(16.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StudioChip("Export…", true, frameCount > 0) { onExport() }
                StudioChip("Cancel", false) { onDismiss() }
            }
        }
    }
}

/** Строка «От / До»: минус, номер кадра, плюс — без текстового ввода, чтобы не спорить с хоткеями. */
@Composable
private fun RangeRow(
    label: String,
    value: Int,
    enabled: Boolean,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 11.sp, color = StudioPalette.TextDim, modifier = Modifier.widthIn(min = 24.dp))
        StudioChip("−", false, enabled) { onMinus() }
        Text("$value", fontSize = 12.sp, color = StudioPalette.Text, modifier = Modifier.widthIn(min = 40.dp))
        StudioChip("+", false, enabled) { onPlus() }
    }
}

/** Подпись формата для пользователя: MOV-контейнер QuickTime — это и есть «MP4» из приёмки. */
internal fun exportFormatLabel(format: ExportFormat): String = when (format) {
    ExportFormat.PNG -> "PNG"
    ExportFormat.ZIP -> "ZIP"
    ExportFormat.GIF -> "GIF"
    ExportFormat.MOV -> "MP4"
}

/** Форматы в диалоге: MOV — это MP4-контейнер QuickTime, который уже умеет jcodec. */
internal val EXPORT_FORMATS = listOf(ExportFormat.PNG, ExportFormat.ZIP, ExportFormat.GIF, ExportFormat.MOV)

/** Сетка FPS: привычные значения анимации плюс «неделимые» 12/24/30/60 — они больше не запрещены. */
internal val EXPORT_FPS_PRESETS = listOf(2, 5, 10, 12, 15, 20, 24, 25, 30, 48, 50, 60)
