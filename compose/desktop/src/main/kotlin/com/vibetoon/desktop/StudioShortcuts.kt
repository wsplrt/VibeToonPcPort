package com.vibetoon.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette

/** Keyboard map shown by F1 / Help, and the single source of truth for the shortcut list. */
internal data class StudioShortcut(val keys: String, val action: String)

internal val STUDIO_SHORTCUTS: List<Pair<String, List<StudioShortcut>>> = listOf(
    "Tools" to listOf(
        StudioShortcut("B", "Brush"),
        StudioShortcut("M", "Marker"),
        StudioShortcut("E", "Eraser"),
        StudioShortcut("I", "Eyedropper"),
        StudioShortcut("H", "Pan (drag canvas)"),
        StudioShortcut("Z", "Zoom (click to zoom in, Alt-click out)"),
        StudioShortcut("[ / ]", "Decrease / increase brush size"),
        StudioShortcut("Esc", "Back to Brush"),
    ),
    "Edit" to listOf(
        StudioShortcut("Ctrl+Z", "Undo stroke edit"),
        StudioShortcut("Ctrl+Shift+Z / Ctrl+Y", "Redo stroke edit"),
        StudioShortcut("Ctrl+N", "New project"),
        StudioShortcut("Ctrl+O", "Open PSD"),
        StudioShortcut("Ctrl+S", "Save session metadata"),
    ),
    "Animation" to listOf(
        StudioShortcut("Left / Right", "Previous / next frame"),
        StudioShortcut("Space", "Play / pause timeline"),
        StudioShortcut("+ / -", "Zoom in / out"),
        StudioShortcut("Ctrl+0 / 0", "Reset view / 100% zoom"),
        StudioShortcut("F1", "This shortcut list"),
    ),
    "Canvas & windows" to listOf(
        StudioShortcut("Middle drag", "Pan the canvas"),
        StudioShortcut("Wheel", "Zoom at cursor"),
        StudioShortcut("Right click", "Radial menu: tools, brushes, canvas rotation"),
        StudioShortcut("Drag panel edge", "Resize a dock; drag above timeline — resize timeline"),
        StudioShortcut("Drag the number", "Scrub any slider value; double-click to type it"),
    ),
)

/**
 * Редактор горячих клавиш (F1). Показывает единый реестр действий с привязками и позволяет
 * переназначить комбинацию, сбросить одну или все, сохранить/загрузить JSON-профиль.
 */
@Composable
internal fun ShortcutsOverlay(
    registry: ShortcutRegistry,
    revision: Int,
    capture: ActionId?,
    onCapture: (ActionId?) -> Unit,
    onChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Снимок привязок: revision — ключ, по которому список перерисовывается после правок.
    val chordsByAction = androidx.compose.runtime.remember(revision) {
        ActionId.entries.associateWith { registry.chords(it) }
    }
    // Перекрытые комбинации: одно нажатие умеет запускать только одно действие, поэтому
    // проигравший хоткей мёртв. Показываем это прямо в окне, а не оставляем «просто не работает».
    val shadowed = androidx.compose.runtime.remember(revision) { registry.shadowed() }
    Box(Modifier.fillMaxSize().background(Color(0xA6000000)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(640.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(StudioPalette.Panel)
                .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(6.dp))
                .padding(16.dp),
        ) {
            Text("Горячие клавиши", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
            Text(
                if (capture == null) "«Изменить» → нажмите нужную комбинацию. Escape отменяет захват."
                else "Ждём комбинацию для «${capture.title}»…",
                fontSize = 10.sp,
                color = StudioPalette.TextDim,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
            if (shadowed.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0x33FF6B4A))
                        .padding(8.dp),
                ) {
                    Text(
                        "Перекрытые комбинации (${shadowed.size}): второе действие не сработает",
                        fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text,
                    )
                    for ((chord, winner, loser) in shadowed.take(4)) {
                        Text(
                            "${chord.display()}: ${winner.title} перекрывает ${loser.title}",
                            fontSize = 10.sp, color = StudioPalette.TextDim,
                        )
                    }
                }
            }
            Column(Modifier.height(360.dp).verticalScroll(rememberScrollState())) {
                for (context in ShortcutContext.entries) {
                    Text(
                        context.title.uppercase(),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = StudioPalette.TextDim,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                    )
                    for (action in ActionId.entries.filter { it.context == context }) {
                        val chords = chordsByAction[action].orEmpty()
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(action.title, fontSize = 11.sp, color = StudioPalette.Text, modifier = Modifier.width(240.dp))
                            Text(
                                if (capture == action) "… нажмите клавишу"
                                else chords.joinToString(" / ") { it.display() }.ifEmpty { "не задано" },
                                fontSize = 11.sp,
                                color = if (registry.isCustomized(action)) StudioPalette.Accent else StudioPalette.TextDim,
                                modifier = Modifier.width(210.dp),
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SmallLink("Изменить") { onCapture(if (capture == action) null else action) }
                                Spacer(Modifier.width(8.dp))
                                SmallLink("Сброс") {
                                    registry.reset(action)
                                    if (capture == action) onCapture(null)
                                    onChanged()
                                }
                            }
                        }
                    }
                }
                Text(
                    "МЫШЬ",
                    fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
                for (entry in MOUSE_SHORTCUTS) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(entry.action, fontSize = 11.sp, color = StudioPalette.Text)
                        Text(entry.keys, fontSize = 11.sp, color = StudioPalette.TextDim)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = {
                    onCapture(null)
                    registry.resetAll()
                    registry.save()
                    onChanged()
                }) { Text("Сбросить всё", fontSize = 12.sp) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    if (registry.save()) onChanged()
                }) { Text("Сохранить профиль", fontSize = 12.sp) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    registry.load()
                    onChanged()
                }) { Text("Загрузить профиль", fontSize = 12.sp) }
                Spacer(Modifier.width(8.dp))
                Button(onClick = onDismiss) { Text("Закрыть", fontSize = 12.sp) }
            }
        }
    }
}

/** Компактная текстовая кнопка: список действий длинный, Button на каждую строку был бы тяжёлым. */
@Composable
private fun SmallLink(text: String, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 10.sp,
        color = StudioPalette.Accent,
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .clickable { onClick() }
            .background(Color(0x22000000))
            .padding(horizontal = 6.dp, vertical = 3.dp),
    )
}

/** Мышиные жесты: их нельзя переназначить, но они часть схемы управления. */
private val MOUSE_SHORTCUTS: List<StudioShortcut> = listOf(
    StudioShortcut("Средняя кнопка, Space+ЛКМ", "Панорама холста"),
    StudioShortcut("Колесо", "Зум вокруг курсора"),
    StudioShortcut("Колесо + ПКМ/Shift", "Поворот холста"),
    StudioShortcut("ПКМ", "Пирог-меню; вывести курсор за колесо и обвести — поворот холста"),
    StudioShortcut("Перетаскивание рамки панели", "Размер панели/таймлайна"),
    StudioShortcut("Перетаскивание числа", "Скраббинг значения; двойной клик — ввод"),
)

/** «About» — отдельное окно, потому что оверлей в главном окне уходит под D3D-холст. */
@Composable
internal fun AboutPanel(onDismiss: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(StudioPalette.Panel),
        contentAlignment = Alignment.TopStart,
    ) {
        Column(Modifier.padding(20.dp)) {
            Text("VibeToon", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
            Spacer(Modifier.height(4.dp))
            Text("Windows desktop port · Direct3D 11 renderer", fontSize = 12.sp, color = StudioPalette.TextDim)
            Spacer(Modifier.height(14.dp))
            Text(
                "2D animation and painting studio: PSD documents, per-layer cels, onion skin, " +
                    "interpolation curves and brush lab.",
                fontSize = 11.sp,
                color = StudioPalette.TextDim,
            )
            Spacer(Modifier.height(12.dp))
            Text("Логи: %USERPROFILE%\\.vibetoon\\vibetoon.log", fontSize = 10.sp, color = StudioPalette.TextDisabled)
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Button(onClick = onDismiss) { Text("Close", fontSize = 12.sp) }
            }
        }
    }
}

/** Инструкция к вкладке Curves — вместо «непонятных» кривых без объяснения. */
@Composable
internal fun CurvesHelpBlock() {
    Column(Modifier.fillMaxWidth().padding(8.dp)) {
        Text("How curves work", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
        Spacer(Modifier.height(6.dp))
        for (line in CURVES_HELP) {
            Text("• $line", fontSize = 10.sp, color = StudioPalette.TextDim)
            Spacer(Modifier.height(3.dp))
        }
    }
}

internal val CURVES_HELP: List<String> = listOf(
    "«Animate layer» создаёт кривую для выделенного слоя: слева кадр 0, справа последний кадр cel'а.",
    "Точки — ключи. Тяните точку мышью вверх/вниз: это значение свойства на этом кадре.",
    "Пресеты Linear / Ease In / Ease Out / Ease In-Out задают форму движения одним кликом.",
    "Custom открывает вертикальные ручки Безье: чем длиннее ручка, тем мягче разгон.",
    "Loop: Once — один раз, Loop — повтор, Ping-Pong — туда-обратно, Offset — со сдвигом.",
    "Clear удаляет кривую: слой снова показывается без анимации свойства.",
)

/** Small clickable text link used in dock headers. */
@Composable
internal fun StudioLink(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 11.sp,
        color = if (enabled) StudioPalette.AccentCel else StudioPalette.TextDisabled,
        modifier = Modifier.clip(RoundedCornerShape(3.dp)).clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}
