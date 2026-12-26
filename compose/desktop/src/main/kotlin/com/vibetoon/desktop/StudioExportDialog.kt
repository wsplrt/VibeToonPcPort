package com.vibetoon.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.export.EXPORT_FORMATS
import com.vibetoon.desktop.export.EXPORT_FPS_PRESETS
import com.vibetoon.desktop.export.ExportFormat
import com.vibetoon.desktop.export.ExportFrameRange
import com.vibetoon.desktop.export.ExportRangePreset
import com.vibetoon.desktop.export.ExportRangePresets
import com.vibetoon.desktop.export.ExportSummary
import com.vibetoon.desktop.export.ExportSummaryBuilder
import com.vibetoon.desktop.export.exportFormatLabel
import com.vibetoon.desktop.theme.StudioPalette

/**
 * Диалог экспорта (sprint 25): формат, FPS, диапазон кадров, быстрые пресеты и сводка.
 *
 * **Первопричина вёрстки sprint 24.** Внутри диалога рисовался полноэкранный затемняющий
 * `Box` (`Color(0xA6000000)`) и поверх него — карточка с жёстким `widthIn(max = 560.dp)` и
 * высотой «по содержимому». Диалог — **отдельное окно**, затемнять в нём нечего, поэтому
 * тестировщик видел маленькую тёмную панель в окружении серых полей. Теперь карточка
 * занимает всё окно (`fillMaxSize`), секции растянуты по ширине, а сводка и кнопки
 * прижаты к низу — пустых зон нет.
 */
@Composable
internal fun StudioExportDialog(
    format: ExportFormat,
    fps: Int,
    frameCount: Int,
    range: ExportFrameRange?,
    canvas: Pair<Int, Int>?,
    activeIndex: Int,
    onFormat: (ExportFormat) -> Unit,
    onFps: (Int) -> Unit,
    onRange: (ExportFrameRange) -> Unit,
    onExport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val timelineFrames = frameCount.coerceAtLeast(1)
    val resolved = ExportFrameRange.resolve(range, timelineFrames)
    val summary: ExportSummary = ExportSummaryBuilder.build(
        format = format,
        fps = fps,
        range = resolved,
        frameCount = timelineFrames,
        canvas = canvas,
    )
    val activePreset = ExportRangePresets.active(resolved, timelineFrames, activeIndex)

    Column(
        Modifier.fillMaxSize()
            .background(StudioPalette.Panel)
            .padding(horizontal = 20.dp, vertical = 18.dp),
    ) {
        Text("Export", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
        Spacer(Modifier.height(4.dp))
        Text(
            "В таймлайне $timelineFrames кадр(ов). Экспорт не перезаписывает файлы: имя должно быть новым.",
            fontSize = 11.sp,
            color = StudioPalette.TextDim,
        )
        Spacer(Modifier.height(14.dp))

        // --- формат ---
        SectionLabel("FORMAT")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (choice in EXPORT_FORMATS) {
                StudioChip(exportFormatLabel(choice), choice == format) { onFormat(choice) }
            }
        }
        Spacer(Modifier.height(14.dp))

        // --- FPS ---
        SectionLabel("FPS · $fps")
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in EXPORT_FPS_PRESETS.chunked(6)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (choice in row) StudioChip("$choice", choice == fps) { onFps(choice) }
                }
            }
        }
        summary.gifNote?.let { note ->
            Spacer(Modifier.height(6.dp))
            Text(note, fontSize = 10.sp, color = StudioPalette.TextDim)
        }
        Spacer(Modifier.height(14.dp))

        // --- диапазон ---
        SectionLabel("FRAME RANGE · ${resolved.summary(timelineFrames)}")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (preset in ExportRangePreset.entries) {
                StudioChip(preset.label, preset == activePreset) {
                    onRange(ExportRangePresets.resolve(preset, timelineFrames, activeIndex))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            RangeRow(
                label = "От",
                value = resolved.from + 1,
                enabled = timelineFrames > 1,
                onMinus = { onRange(resolved.withFrom(resolved.from - 1, timelineFrames)) },
                onPlus = { onRange(resolved.withFrom(resolved.from + 1, timelineFrames)) },
            )
            RangeRow(
                label = "До",
                value = resolved.to + 1,
                enabled = timelineFrames > 1,
                onMinus = { onRange(resolved.withTo(resolved.to - 1, timelineFrames)) },
                onPlus = { onRange(resolved.withTo(resolved.to + 1, timelineFrames)) },
            )
        }
        Spacer(Modifier.height(14.dp))

        // --- сводка ---
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(StudioPalette.PanelRaised)
                .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(6.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text("Что получится", fontSize = 10.sp, color = StudioPalette.TextDim)
            Spacer(Modifier.height(6.dp))
            Text(summary.headline(), fontSize = 11.sp, color = StudioPalette.Text)
            Spacer(Modifier.height(4.dp))
            Text(
                "Файл: ${summary.formatLabel} · ${summary.frames} кадр(ов) · ${summary.durationText}",
                fontSize = 10.sp,
                color = StudioPalette.TextDim,
            )
        }
        Spacer(Modifier.weight(1f))

        // --- действия ---
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StudioChip("Cancel", false) { onDismiss() }
                StudioChip("Export…", true, summary.frames > 0) { onExport() }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, fontSize = 10.sp, color = StudioPalette.TextDim)
    Spacer(Modifier.height(6.dp))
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
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, fontSize = 11.sp, color = StudioPalette.TextDim, modifier = Modifier.widthIn(min = 24.dp))
        StudioChip("−", false, enabled) { onMinus() }
        Box(Modifier.widthIn(min = 44.dp), contentAlignment = Alignment.Center) {
            Text("$value", fontSize = 12.sp, color = StudioPalette.Text)
        }
        StudioChip("+", false, enabled) { onPlus() }
    }
}
