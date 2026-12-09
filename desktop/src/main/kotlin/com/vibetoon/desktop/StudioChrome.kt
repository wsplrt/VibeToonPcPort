package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Divider
import androidx.compose.material.DropdownMenu
import androidx.compose.material.DropdownMenuItem
import androidx.compose.material.Slider
import androidx.compose.material.SliderDefaults
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette
import java.awt.Frame
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Window as AwtWindow

internal val StudioTitleHeight = 38.dp
internal val StudioMenuHeight = 30.dp
internal val StudioOptionsHeight = 48.dp
internal val StudioStatusHeight = 24.dp

/** One entry of a top-level studio menu; `null` entries render as separators. */
internal data class StudioMenuEntry(
    val label: String,
    val shortcut: String = "",
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

internal data class StudioMenu(val title: String, val entries: List<StudioMenuEntry?>)

@Composable
private fun StudioMenuButton(menu: StudioMenu) {
    var open by remember { mutableStateOf(false) }
    Box {
        Text(
            menu.title,
            color = if (open) StudioPalette.Text else StudioPalette.TextDim,
            fontSize = 12.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(3.dp))
                .background(if (open) StudioPalette.PanelRaised else Color.Transparent)
                .clickable { open = !open }
                .padding(horizontal = 9.dp, vertical = 4.dp),
        )
        StudioDropdown(expanded = open, onDismissRequest = { open = false }, width = 248.dp) {
            for (entry in menu.entries) {
                if (entry == null) {
                    Divider(color = StudioPalette.BorderSoft)
                } else {
                    StudioDropdownItem(
                        label = entry.label,
                        shortcut = entry.shortcut,
                        enabled = entry.enabled,
                        onClick = { open = false; entry.onClick() },
                    )
                }
            }
        }
    }
}

/** Studio-style menu strip below the custom title bar. */
@Composable
internal fun StudioMenuBar(menus: List<StudioMenu>, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().height(StudioMenuHeight).background(StudioPalette.Window)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (menu in menus) StudioMenuButton(menu)
        Spacer(Modifier.weight(1f))
        trailing()
    }
}

/** Flat vector window button (minimise / maximise-restore / close) drawn without icon assets. */
@Composable
private fun WindowControlButton(kind: Int, restore: Boolean = false, onClick: () -> Unit) {
    var hovered by remember { mutableStateOf(false) }
    val background = when {
        !hovered -> Color.Transparent
        kind == 2 -> Color(0xFFB43232)
        else -> StudioPalette.PanelRaised
    }
    // Hover is tracked by the same pointer handler that feeds the click, so the bar
    // never steals the drag gesture used for moving the frameless window.
    Box(
        Modifier.width(46.dp).fillMaxHeight()
            .background(background)
            .pointerInput(kind) { detectTapGestures(onPress = { hovered = true; tryAwaitRelease(); hovered = false }) }
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(12.dp)) {
            val stroke = 1.2.dp.toPx()
            val c = Color(0xFFD8D8D8)
            when (kind) {
                0 -> drawLine(c, Offset(1f, size.height * 0.62f), Offset(size.width - 1f, size.height * 0.62f), stroke)
                1 -> if (restore) {
                    // Restore glyph: the smaller front rectangle plus the offset back pane.
                    drawRect(
                        color = c,
                        topLeft = Offset(3.5f, 1.5f),
                        size = Size(size.width - 5f, size.height - 5f),
                        style = Stroke(stroke),
                    )
                    drawLine(c, Offset(1.5f, size.height - 3.5f), Offset(1.5f, 3.5f), stroke)
                    drawLine(c, Offset(1.5f, 3.5f), Offset(size.width - 5f, 3.5f), stroke)
                } else {
                    drawRect(
                        color = c,
                        topLeft = Offset(1.5f, 1.5f),
                        size = Size(size.width - 3f, size.height - 3f),
                        style = Stroke(stroke),
                    )
                }
                else -> {
                    drawLine(c, Offset(1.5f, 1.5f), Offset(size.width - 1.5f, size.height - 1.5f), stroke)
                    drawLine(c, Offset(size.width - 1.5f, 1.5f), Offset(1.5f, size.height - 1.5f), stroke)
                }
            }
        }
    }
}

/** Screen-space anchors captured when a title-bar drag starts (never window-local coordinates). */
private class TitleDragAnchor(val windowStart: Point, val pointerStart: Point)

/**
 * Pure drag math for the frameless window: the window follows the pointer delta measured in screen
 * coordinates, so moving the window cannot feed back into the delta (that feedback made dragging
 * stutter and creep), and fractional deltas are never truncated away.
 */
internal fun draggedWindowLocation(windowStart: Point, pointerStart: Point, pointerNow: Point): Point =
    Point(
        windowStart.x + (pointerNow.x - pointerStart.x),
        windowStart.y + (pointerNow.y - pointerStart.y),
    )

/** Pure maximised-state test (AWT `Frame.extendedState` bits); no window instance needed. */
internal fun isMaximizedState(extendedState: Int): Boolean =
    (extendedState and Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH

/** True when the frame is currently maximised; a maximised frameless window is not dragged. */
internal fun isFrameMaximized(frame: Frame?): Boolean = frame != null && isMaximizedState(frame.extendedState)

/**
 * Frameless title bar: drag to move, double-click to maximise, vector window buttons.
 * The left brand/document group takes the free space in front of a right-aligned, fixed-width
 * button cluster, so minimise/maximise/close always sit in the top-right corner at any width.
 * The AWT window keeps its real title so the Windows capture script and CI can find it.
 */
@Composable
internal fun StudioTitleBar(
    window: AwtWindow,
    documentLabel: String,
    subtitle: String,
    onClose: () -> Unit,
) {
    var maximized by remember(window) { mutableStateOf(isFrameMaximized(window as? Frame)) }
    fun toggleMaximize() {
        val frame = window as? Frame ?: return
        val nowMaximized = !isFrameMaximized(frame)
        frame.extendedState = if (nowMaximized) Frame.MAXIMIZED_BOTH else Frame.NORMAL
        maximized = nowMaximized
    }
    val dragAnchor = remember { arrayOfNulls<TitleDragAnchor>(1) }
    Row(
        Modifier.fillMaxWidth().height(StudioTitleHeight).background(StudioPalette.Surface)
            .pointerInput(window) {
                detectDragGestures(
                    onDragStart = {
                        dragAnchor[0] = null
                        val frame = window as? Frame ?: return@detectDragGestures
                        if (isFrameMaximized(frame)) return@detectDragGestures
                        val pointer = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                        dragAnchor[0] = TitleDragAnchor(window.location, pointer)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val anchor = dragAnchor[0] ?: return@detectDragGestures
                        val pointerNow = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                        window.location = draggedWindowLocation(anchor.windowStart, anchor.pointerStart, pointerNow)
                    },
                    onDragEnd = { dragAnchor[0] = null },
                    onDragCancel = { dragAnchor[0] = null },
                )
            }
            .pointerInput(window) { detectTapGestures(onDoubleTap = { toggleMaximize() }) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).fillMaxHeight().padding(start = 8.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(painter = painterResource("icons/vibetoon_icon.png"), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("VibeToon", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
            Spacer(Modifier.width(10.dp))
            Text(
                documentLabel,
                fontSize = 11.sp,
                color = StudioPalette.TextDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (subtitle.isNotEmpty()) {
                Spacer(Modifier.width(12.dp))
                Text(subtitle, fontSize = 10.sp, color = StudioPalette.TextDisabled, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        WindowControlButton(0) {
            (window as? Frame)?.let { it.extendedState = Frame.ICONIFIED }
        }
        WindowControlButton(1, restore = maximized) { toggleMaximize() }
        WindowControlButton(2) { onClose() }
    }
}

/** Steel-blue progress slider used by tool options, layers and tool settings. */
@Composable
internal fun StudioSliderBar(
    label: String,
    valueText: String,
    fraction: Float,
    enabled: Boolean,
    onFraction: (Float) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    // Ширину задаёт вызывающий: в доке — во всю панель, в верхней строке — фиксированную,
    // иначе первый слайдер растягивался на полпанели и второй уезжал за экран.
    Row(modifier.height(28.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.widthIn(min = 48.dp), fontSize = 11.sp, color = StudioPalette.TextDim, maxLines = 1)
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier.weight(1f).widthIn(min = 60.dp).height(22.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            // Material Slider positions the thumb centre one thumb-radius (10 dp) in from
            // either edge. Draw the track over that same range so the fill meets the thumb.
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(StudioPalette.Sunken))
            Box(
                Modifier.fillMaxWidth().height(22.dp).padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(
                    Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (enabled) StudioPalette.Accent else StudioPalette.AccentSoft),
                )
            }
            Slider(
                value = fraction.coerceIn(0f, 1f),
                onValueChange = onFraction,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().height(22.dp),
                colors = SliderDefaults.colors(
                    thumbColor = StudioPalette.TextOnAccent,
                    activeTrackColor = Color.Transparent,
                    inactiveTrackColor = Color.Transparent,
                ),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(valueText, fontSize = 11.sp, color = if (enabled) StudioPalette.Text else StudioPalette.TextDisabled, maxLines = 1)
    }
}

/**
 * Замок слоя как векторная иконка: эмодзи в UI рисовались системным цветным шрифтом и
 * выбивались из палитры. Закрытый замок — корпус и дужка сверху, открытый — дужка сбоку.
 */
@Composable
internal fun StudioLockIcon(
    locked: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.size(11.dp)) {
        val w = size.width
        val h = size.height
        val bodyTop = h * 0.45f
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.12f, bodyTop),
            size = Size(w * 0.76f, h * 0.5f),
            cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
        )
        val stroke = Stroke(width = (w * 0.14f).coerceAtLeast(1.2f))
        if (locked) {
            drawArc(
                color = tint,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(w * 0.25f, h * 0.12f),
                size = Size(w * 0.5f, h * 0.5f),
                style = stroke,
            )
        } else {
            drawArc(
                color = tint,
                startAngle = 200f,
                sweepAngle = 160f,
                useCenter = false,
                topLeft = Offset(w * 0.45f, h * 0.12f),
                size = Size(w * 0.5f, h * 0.5f),
                style = stroke,
            )
        }
    }
}

/** Компактный выбор кисти в верхней строке: заготовки, свои пресеты и вход в конструктор. */
@Composable
internal fun StudioBrushMenu(
    currentName: String,
    presets: List<BrushPreset>,
    enabled: Boolean,
    onPick: (BrushPreset) -> Unit,
    onOpenLab: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(3.dp))
                .background(StudioPalette.PanelRaised)
                .clickable(enabled = enabled) { expanded = true }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Brush: ${currentName.ifBlank { "Custom" }}",
                fontSize = 11.sp,
                color = if (enabled) StudioPalette.TextDim else StudioPalette.TextDisabled,
                maxLines = 1,
            )
            Text("  \u25BE", fontSize = 9.sp, color = StudioPalette.TextDisabled)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (presets.isEmpty()) {
                DropdownMenuItem(onClick = { expanded = false; onOpenLab() }) {
                    Text("Библиотека пуста — открыть конструктор", fontSize = 11.sp)
                }
            }
            for (preset in presets) {
                DropdownMenuItem(onClick = { expanded = false; onPick(preset) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(preset.name.take(24), fontSize = 11.sp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "${preset.diameter.toInt()} px",
                            fontSize = 10.sp,
                            color = StudioPalette.TextDim,
                        )
                    }
                }
            }
            Divider(color = StudioPalette.BorderSoft)
            DropdownMenuItem(onClick = { expanded = false; onOpenLab() }) {
                Text("Brush Lab…", fontSize = 11.sp)
            }
        }
    }
}

@Composable
internal fun StudioChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Text(
        label,
        fontSize = 11.sp,
        color = when {
            !enabled -> StudioPalette.TextDisabled
            selected -> StudioPalette.TextOnAccent
            else -> StudioPalette.TextDim
        },
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(if (selected && enabled) StudioPalette.Accent else StudioPalette.PanelRaised)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/** Bottom status bar: document geometry, rotation and zoom read-outs. */
@Composable
internal fun StudioStatusBar(
    geometry: String,
    rotationText: String,
    zoomText: String,
    message: String?,
    samplesText: String,
) {
    Row(
        Modifier.fillMaxWidth().height(StudioStatusHeight).background(StudioPalette.Surface)
            .border(width = 1.dp, color = StudioPalette.Border)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(geometry, fontSize = 11.sp, color = StudioPalette.TextDim)
        Spacer(Modifier.width(14.dp))
        Text(rotationText, fontSize = 11.sp, color = StudioPalette.TextDim)
        Spacer(Modifier.weight(1f))
        if (message != null) {
            Text(
                message,
                fontSize = 11.sp,
                color = StudioPalette.Text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).padding(horizontal = 10.dp),
            )
            Spacer(Modifier.weight(1f))
        }
        if (samplesText.isNotEmpty()) {
            Text(samplesText, fontSize = 10.sp, color = StudioPalette.TextDisabled)
            Spacer(Modifier.width(10.dp))
        }
        Text(zoomText, fontSize = 11.sp, color = StudioPalette.Text)
    }
}

/** Section header used by every right-hand dock. */
@Composable
internal fun StudioDockHeader(title: String, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().height(24.dp).background(StudioPalette.Panel).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title.uppercase(), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.TextDim)
        Spacer(Modifier.weight(1f))
        trailing()
    }
}

@Composable
internal fun StudioHairline() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(StudioPalette.Border))
}

@Composable
internal fun StudioVHairline() {
    Box(Modifier.width(1.dp).fillMaxHeight().background(StudioPalette.Border))
}

@Composable
internal fun StudioCaption(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        fontSize = 11.sp,
        color = StudioPalette.TextDim,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
internal fun StudioDockColumn(width: Dp, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.width(width).fillMaxHeight().background(StudioPalette.Panel), content = content)
}
