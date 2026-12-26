package com.vibetoon.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette

/**
 * Полоса быстрых пресетов кисти (sprint 23).
 *
 * Один чип применяет весь набор параметров: размер, прозрачность, жёсткость, spacing,
 * стабилизацию/сглаживание, Taper и — для смоука — силу/длину переноса пигмента.
 * Если после применения параметры поправили руками, рядом появляется чип `Revert` и подпись
 * с тем, что именно изменилось: панель не врёт про «выбранный пресет».
 *
 * Полоса прокручивается по горизонтали: библиотечных пресетов может быть много, а место в
 * доке фиксировано.
 */
@Composable
internal fun StudioQuickPresetBar(
    presets: List<BrushQuickPreset>,
    selectedId: String?,
    modified: List<String>,
    enabled: Boolean,
    onPick: (BrushQuickPreset) -> Unit,
    onRevert: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(StudioPalette.PanelRaised)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "Brushes",
            fontSize = 10.sp,
            color = StudioPalette.TextDim,
            maxLines = 1,
        )
        for (preset in presets) {
            StudioChip(preset.label, preset.id == selectedId, enabled) { onPick(preset) }
        }
        if (modified.isNotEmpty()) {
            Text(
                "изменено: ${modified.joinToString(", ")}",
                fontSize = 10.sp,
                color = StudioPalette.TextDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            StudioChip("Revert", false, enabled) { onRevert() }
        }
    }
}
