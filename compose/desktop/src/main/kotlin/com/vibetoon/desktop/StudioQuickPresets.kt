package com.vibetoon.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.Divider
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette

/**
 * Секция быстрых пресетов внутри выпадающего списка `Brush` (sprint 24).
 *
 * **Первопричина правки.** В sprint 23 пресеты жили отдельной полосой над холстом: она
 * занимала строку интерфейса, дублировала выбор кисти из `Brush` и не помещалась в левый док
 * при узком окне (чипы уезжали под горизонтальный скролл). По приёмке полоса убрана целиком,
 * а её содержимое — 7 встроенных пресетов, пользовательские `.vtbrush`, индикация
 * «изменено вручную» и `Revert` — переехало в это меню, рядом с `Opacity`.
 *
 * Разметка повторяет поведение полосы один в один: один чип применяет весь набор параметров
 * (размер, прозрачность, жёсткость, spacing, стабилизация, сглаживание, Taper, для смоука —
 * сила/длина переноса), выбранный чип подсвечен, а расхождения показываются подписью и
 * `Revert`, возвращающим значения чипа.
 */
@Composable
internal fun StudioQuickPresetSection(
    presets: List<BrushQuickPreset>,
    selectedId: String?,
    modified: List<String>,
    enabled: Boolean,
    onPick: (BrushQuickPreset) -> Unit,
    onRevert: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (presets.isEmpty()) return
    Column(modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Быстрые пресеты",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = StudioPalette.Text,
            )
            Spacer(Modifier.weight(1f))
            if (modified.isNotEmpty()) {
                Text(
                    "изменено: ${modified.joinToString(", ")}",
                    fontSize = 10.sp,
                    color = StudioPalette.TextDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(6.dp))
                StudioChip("Revert", false, enabled) { onRevert() }
            }
        }
        Spacer(Modifier.height(4.dp))
        // Ряды по 4 (как у FPS-меню): чипы переносятся по строкам, а не уезжают в
        // горизонтальный скролл — именно из-за него полоса sprint 23 не влезала в док.
        for (row in presets.chunked(4)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (preset in row) {
                    StudioChip(preset.label, preset.id == selectedId, enabled) { onPick(preset) }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        if (modified.isEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                "Пресет не менялся: параметры ровно как в чипе",
                fontSize = 10.sp,
                color = StudioPalette.TextDisabled,
            )
        }
        Spacer(Modifier.height(6.dp))
        Divider(color = StudioPalette.BorderSoft)
        Spacer(Modifier.height(4.dp))
        Text("Библиотека кистей", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
        Spacer(Modifier.height(4.dp))
    }
}
