package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette

/**
 * Спринт 29, блок 3: один контрол кривой вместо пяти кнопок и стрелок.
 *
 * До спринта в строке настроек жили пять чипов (`Linear`, `Ease In`, `Ease Out`, `Ease In-Out`,
 * `Custom`), отдельная миниатюра справа и курсор-переключатель: три элемента управляли одним
 * значением `TimelineSettings.curve`. Здесь ровно один контрол:
 *
 *  * кнопка с **живой миниатюрой** графика (тот же `CurveMath.bezierEase`, что считает оверлей
 *    и воспроизведение, — расхождения картинки и математики нет);
 *  * компактная метка профиля рядом (`Ease In-Out`), клик по ней открывает список;
 *  * клик по миниатюре переключает профиль по кругу (быстрый выбор без открытия меню).
 *
 * Заимствование: в мобильном VibeToon кривая тоже одна на проект и показывается графиком —
 * `app/src/main/java/com/vibetoon/domain/anim/CurveMath.kt` (выборка значения) и
 * `app/src/main/java/com/vibetoon/ui/timeline/CurveEditor.kt` (превью профиля рисуется по
 * `CurveMath`, а не по своей формуле). Оверлей на дорожке ключей (`TimelineKeyStrip`) берёт
 * профиль из `settings.curve` — то есть контрол и оверлей синхронны по построению.
 */
internal object CurveProfileModel {

    /** Следующий профиль по кругу — порт `nextCurve` из sprint 26, оставлен как единственный путь. */
    fun next(current: CurvePreset): CurvePreset {
        val all = CurvePreset.entries
        return all[(all.indexOf(current) + 1).mod(all.size)]
    }

    /** Предыдущий профиль: Shift+клик по миниатюре. */
    fun previous(current: CurvePreset): CurvePreset {
        val all = CurvePreset.entries
        return all[(all.indexOf(current) - 1).mod(all.size)]
    }

    /** Короткая метка для узкой панели: длинные названия не должны ломать строку. */
    fun shortLabel(preset: CurvePreset): String = when (preset) {
        CurvePreset.LINEAR -> "Linear"
        CurvePreset.EASE_IN -> "Ease In"
        CurvePreset.EASE_OUT -> "Ease Out"
        CurvePreset.EASE_IN_OUT -> "In-Out"
        CurvePreset.CUSTOM -> "Custom"
    }

    /** Значения графика 0..1 по времени: ровно то, что рисуется и то, что интерполируется. */
    fun thumbnail(preset: CurvePreset, steps: Int = 24): FloatArray {
        val count = steps.coerceIn(2, 256)
        return FloatArray(count + 1) { i ->
            val t = i.toFloat() / count
            CurveMath.bezierEase(t, preset)
        }
    }

    /** Подпись контрола: профиль + режим заполнения — то, что реально влияет на интерполяцию. */
    fun describe(settings: TimelineSettings): String =
        "${settings.curve.label} · ${settings.gapFill.label}"
}

/**
 * Единственный контрол профиля кривой.
 *
 * `enabled = false` не выключает клики: профиль можно посмотреть и на пустом проекте, как и
 * раньше (вкладки и режимы оставались кликабельными, чтобы до них можно было добраться).
 */
@Composable
internal fun CurveProfileControl(
    settings: TimelineSettings,
    enabled: Boolean,
    onCurve: (CurvePreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("Кривая", fontSize = 10.sp, color = StudioPalette.TextDim)
        // Миниатюра = кнопка: клик по кругу, Shift+клик — назад. Это и есть «быстрый выбор».
        Box(
            Modifier
                .size(width = 76.dp, height = 26.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(StudioPalette.Sunken)
                .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(4.dp))
                .pointerInput(settings, enabled) {
                    detectTapGestures { offset ->
                        if (!enabled) return@detectTapGestures
                        // Правая половина миниатюры — «вперёд», левая — «назад»: две стрелки
                        // не нужны, а поведение видно по тому, куда нажали.
                        onCurve(
                            if (offset.x >= size.width / 2f) CurveProfileModel.next(settings.curve)
                            else CurveProfileModel.previous(settings.curve),
                        )
                    }
                }
                .semantics {
                    contentDescription = "Профиль кривой ${settings.curve.label}: клик справа — следующий, слева — предыдущий"
                },
        ) {
            CurveThumbnail(settings.curve)
        }
        // Компактная метка профиля: открывает список всех профилей.
        Box {
            Box(
                Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (menuOpen) StudioPalette.PanelRaised else StudioPalette.Sunken)
                    .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(4.dp))
                    .clickable { menuOpen = true }
                    .padding(horizontal = 6.dp, vertical = 5.dp)
                    .semantics { contentDescription = "Профиль кривой: ${CurveProfileModel.describe(settings)}" },
            ) {
                Text(
                    CurveProfileModel.shortLabel(settings.curve),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = StudioPalette.Text,
                    maxLines = 1,
                )
            }
            StudioDropdown(expanded = menuOpen, onDismissRequest = { menuOpen = false }, width = 196.dp) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (preset in CurvePreset.entries) {
                        Row(
                            Modifier
                                .width(180.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (preset == settings.curve) StudioPalette.PanelRaised else StudioPalette.Sunken)
                                .clickable {
                                    onCurve(preset)
                                    menuOpen = false
                                }
                                .padding(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(Modifier.size(width = 64.dp, height = 20.dp)) {
                                CurveThumbnail(preset, selected = preset == settings.curve)
                            }
                            Text(
                                preset.label,
                                fontSize = 10.sp,
                                color = if (preset == settings.curve) StudioPalette.Accent else StudioPalette.Text,
                            )
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

/** Миниатюра графика: рисуется по `CurveMath`, поэтому совпадает с оверлеем и воспроизведением. */
@Composable
private fun CurveThumbnail(preset: CurvePreset, selected: Boolean = false) {
    val accent = if (selected) StudioPalette.Accent else StudioPalette.AccentCel
    val border = StudioPalette.BorderSoft
    Canvas(Modifier.fillMaxSize().padding(2.dp)) {
        val steps = 24
        val values = CurveProfileModel.thumbnail(preset, steps)
        drawLine(border, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1f)
        val path = Path()
        for (i in 0..steps) {
            val x = size.width * i.toFloat() / steps
            val y = size.height * (1f - values[i])
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, accent, style = Stroke(width = 1.6f))
    }
}
