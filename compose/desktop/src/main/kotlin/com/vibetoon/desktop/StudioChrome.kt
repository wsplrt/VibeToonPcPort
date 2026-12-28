package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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

/**
 * Спринт 33: системное перемещение окна вместо ручного.
 *
 * Отдаём жест Windows (`WM_NCLBUTTONDOWN/HTCAPTION`): окно двигает системный модальный цикл,
 * Compose не пересобирает иерархию и не делает Skia-Present на каждый пиксель. Пока цикл идёт,
 * приходят `WM_ENTERSIZEMOVE`/`WM_EXITSIZEMOVE` — по ним ставится [WindowGestureState], поэтому
 * фоновые обновления стартового экрана и холста на это время приостанавливаются.
 *
 * @return `true` — жест отдан системе (ручной перенос не нужен); `false` — платформа без Win32
 *   или HWND не получен, тогда работает прежний путь с [WindowGeometryThrottle].
 */
internal fun beginSystemWindowMove(window: AwtWindow): Boolean {
    val frame = window as? Frame ?: return false
    if (isFrameMaximized(frame)) return false
    val hwnd = runCatching { NativeSmoke.hwndOfComponent(frame) }.getOrDefault(0L)
    if (hwnd == 0L) {
        VtLog.w("render", "системное перемещение окна: HWND не получен — ручной перенос")
        return false
    }
    val before = frame.location
    // Пауза фоновых обновлений включается до вызова: окно не должно пересобирать кадры,
    // пока система крутит свой цикл перемещения.
    WindowGestureState.begin(1)
    val startedAtNanos = System.nanoTime()
    VtLog.i("render", "окно: системное перемещение началось (hwnd=$hwnd, ${before.x},${before.y})")
    // Спринт 34: вызов синхронный — на Windows он крутит модальный цикл перемещения и
    // возвращается после отпускания кнопки. `PostMessage` (спринт 33) возвращал управление
    // сразу, жест «терялся», и окно не двигалось ни на стартовом экране, ни в проекте.
    val accepted = runCatching { NativeSmoke.beginWindowMove(hwnd) }.getOrDefault(false)
    WindowGestureState.end()
    val after = frame.location
    val millis = (System.nanoTime() - startedAtNanos) / 1_000_000.0
    VtLog.i(
        "render",
        "окно: системное перемещение завершено (%.0f мс, %d,%d → %d,%d)".format(
            millis, before.x, before.y, after.x, after.y,
        ),
    )
    if (!accepted) {
        VtLog.w("render", "системное перемещение окна недоступно (hwnd=$hwnd) — ручной перенос")
        return false
    }
    // Жест прошёл мимо Compose: кадр заказывается один раз после него (во время — отложен).
    frame.invalidate()
    return true
}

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
    startScreen: Boolean,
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
    // Геометрия окна пишется не чаще кадра: каждое `window.location = …` — это relayout
    // Compose и Skia-Present на EDT, а событий за жест приходит десятки.
    val dragThrottle = remember(window, startScreen) {
        WindowGeometryThrottle(apply = { location, _ ->
            if (location != null && window.isDisplayable && location != window.location) window.location = location
        }, minIntervalNanos = if (startScreen) START_GEOMETRY_INTERVAL_NANOS else WINDOW_GEOMETRY_MIN_INTERVAL_NANOS)
    }
    Row(
        Modifier.fillMaxWidth().height(StudioTitleHeight).background(StudioPalette.Surface)
            .pointerInput(window, dragThrottle) {
                detectDragGestures(
                    onDragStart = {
                        dragAnchor[0] = null
                        val frame = window as? Frame ?: return@detectDragGestures
                        if (isFrameMaximized(frame)) return@detectDragGestures
                        // Спринт 33: перемещение отдаётся системе — окно двигает Win32, а не
                        // Compose (иначе каждый пиксель жеста = relayout + Skia-Present на EDT).
                        if (beginSystemWindowMove(window)) return@detectDragGestures
                        val pointer = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                        dragAnchor[0] = TitleDragAnchor(window.location, pointer)
                        WindowGestureState.begin(1)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val anchor = dragAnchor[0] ?: return@detectDragGestures
                        val pointerNow = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                        dragThrottle.submit(
                            location = draggedWindowLocation(anchor.windowStart, anchor.pointerStart, pointerNow),
                        )
                    },
                    onDragEnd = { dragAnchor[0] = null; dragThrottle.flush(); WindowGestureState.end() },
                    onDragCancel = { dragAnchor[0] = null; dragThrottle.flush(); WindowGestureState.end() },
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

/**
 * Слайдер панели студии. Захват указателя держится до отпускания кнопки: раньше
 * Material Slider терял мышь при быстром «дёргании», и ползунок оставался на месте.
 * Дорожка, заливка и бегунок считаются по одной геометрии, поэтому слева не остаётся
 * незакрашенного хвоста.
 */
/**
 * Числовое поле ползунка: реальный диапазон величины. Благодаря ему значение можно
 * набрать с клавиатуры (клик по числу) и «проскрабить» перетаскиванием по подписи —
 * как в Krita/Blender, где любое число рядом с ползунком тянется мышью.
 */
internal data class StudioSliderNumber(
    val range: ClosedFloatingPointRange<Float>,
    val value: Float,
    val suffix: String = "",
    val decimals: Int = 0,
    val onChange: (Float) -> Unit,
)

@Composable
internal fun StudioSliderBar(
    label: String,
    valueText: String,
    fraction: Float,
    enabled: Boolean,
    onFraction: (Float) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    number: StudioSliderNumber? = null,
) {
    val value = fraction.coerceIn(0f, 1f)
    val span = number?.let { (it.range.endInclusive - it.range.start).takeIf { d -> d > 0f } }
    var editing by remember(label) { mutableStateOf(false) }
    var draft by remember(label) { mutableStateOf("") }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val shownText = number?.let {
        val digits = it.decimals
        val text = if (digits <= 0) it.value.roundToInt().toString() else "%.${digits}f".format(it.value)
        text + it.suffix
    } ?: valueText
    Row(modifier.heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            modifier = Modifier.widthIn(min = 48.dp).then(
                if (number != null && enabled) {
                    // Скраб по подписи: 1 единица за ~4 px, Shift — в 5 раз точнее.
                    Modifier.pointerInput(number, enabled) {
                        var accumulated = 0f
                        var startValue = 0f
                        detectDragGestures(
                            onDragStart = { accumulated = 0f; startValue = number.value },
                            onDragEnd = {},
                        ) { change, drag ->
                            accumulated += drag.x
                            val step = if (change.pressed) 1f else 1f
                            val units = accumulated / 4f
                            val next = (startValue + units).coerceIn(number.range.start, number.range.endInclusive)
                            number.onChange(next)
                            change.consume()
                        }
                    }.pointerInput(number, enabled) {
                        detectTapGestures(onDoubleTap = { editing = true; draft = shownText.filter { it.isDigit() || it == '.' || it == '-' } })
                    }
                } else Modifier
            ),
            fontSize = 11.sp,
            color = StudioPalette.TextDim,
            maxLines = 1,
        )
        Spacer(Modifier.width(6.dp))
        Box(Modifier.weight(1f).widthIn(min = 64.dp).height(22.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                val inset = 7.dp.toPx()
                val usable = (size.width - inset * 2f).coerceAtLeast(1f)
                val cy = size.height * 0.5f
                val barHeight = 4.dp.toPx()
                val radius = CornerRadius(barHeight * 0.5f)
                drawRoundRect(
                    color = StudioPalette.Sunken,
                    topLeft = Offset(inset, cy - barHeight * 0.5f),
                    size = Size(usable, barHeight),
                    cornerRadius = radius,
                )
                val filled = usable * value
                if (filled > 0.01f) {
                    drawRoundRect(
                        color = if (enabled) StudioPalette.Accent else StudioPalette.AccentSoft,
                        topLeft = Offset(inset, cy - barHeight * 0.5f),
                        size = Size(filled, barHeight),
                        cornerRadius = radius,
                    )
                }
                val thumbRadius = if (enabled) 6.dp.toPx() else 5.dp.toPx()
                drawCircle(
                    color = if (enabled) StudioPalette.TextOnAccent else StudioPalette.TextDisabled,
                    radius = thumbRadius,
                    center = Offset(inset + filled, cy),
                )
                drawCircle(
                    color = StudioPalette.Border,
                    radius = thumbRadius,
                    center = Offset(inset + filled, cy),
                    style = Stroke(width = 1f),
                )
            }
            Box(
                Modifier.fillMaxSize().pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val insetPx = 7.dp.toPx()
                        val usable = (size.width.toFloat() - insetPx * 2f).coerceAtLeast(1f)
                        fun report(x: Float) {
                            onFraction(((x - insetPx) / usable).coerceIn(0f, 1f))
                        }
                        val down = awaitFirstDown(requireUnconsumed = false)
                        report(down.position.x)
                        down.consume()
                        // Ведём указатель до отпускания, даже если он вышел за пределы слайдера.
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                                ?: break
                            report(change.position.x)
                            change.consume()
                            if (!change.pressed) break
                        }
                    }
                },
            )
        }
        Spacer(Modifier.width(6.dp))
        if (editing && number != null) {
            BasicTextField(
                value = draft,
                onValueChange = { raw -> draft = raw.filter { it.isDigit() || it == '.' || it == '-' }.take(8) },
                singleLine = true,
                enabled = enabled,
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, color = StudioPalette.Text),
                cursorBrush = SolidColor(StudioPalette.AccentCel),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                ),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = {
                    draft.toFloatOrNull()?.let { typed ->
                        number.onChange(typed.coerceIn(number.range.start, number.range.endInclusive))
                    }
                    editing = false
                    focusManager.clearFocus()
                }),
                modifier = Modifier.width(62.dp).height(20.dp)
                    .clip(RoundedCornerShape(3.dp)).background(StudioPalette.Sunken)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        } else {
            Text(
                shownText,
                modifier = Modifier.then(
                    if (number != null && enabled) {
                        Modifier.pointerInput(number, enabled) {
                            detectTapGestures(
                                onDoubleTap = {
                                    editing = true
                                    draft = shownText.filter { it.isDigit() || it == '.' || it == '-' }
                                },
                            )
                        }
                    } else Modifier
                ),
                fontSize = 11.sp,
                color = if (enabled) StudioPalette.Text else StudioPalette.TextDisabled,
                maxLines = 1,
            )
        }
    }
}

/** Регистр открытых меню-попапов: при деактивации окна их нужно закрыть все сразу. */
internal object StudioPopups {
    var epoch by mutableStateOf(0)
        private set

    fun dismissAll() {
        epoch++
    }
}

/**
 * Стартовая заставка: показывается, пока живо не создано D3D11-устройство, не
 * скомпилированы шейдеры и не отрисован первый кадр. Закрывает собой рабочий стол,
 * поэтому пользователь не видит «полусобранный» интерфейс.
 */
@Composable
internal fun StartupSplash(stage: String, progress: Float = 0.15f) {
    Box(
        Modifier.fillMaxSize().background(StudioPalette.Window),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                painterResource("icons/vibetoon_icon.png"),
                contentDescription = null,
                modifier = Modifier.size(96.dp),
            )
            Spacer(Modifier.height(18.dp))
            Text("VibeToon", fontSize = 26.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
            Spacer(Modifier.height(6.dp))
            Text(
                "2D animation & painting studio",
                fontSize = 11.sp,
                color = StudioPalette.TextDim,
            )
            Spacer(Modifier.height(26.dp))
            // Детерминированный индикатор вместо бесконечной анимации: пока на заставке
            // крутится indeterminate-прогресс, Compose перерисовывает окно каждый кадр, а на
            // перетаскивании окна это Skiko-Present на EDT (в журнале «EDT занят >1.5 c»).
            androidx.compose.material.LinearProgressIndicator(
                progress = progress.coerceIn(0f, 1f),
                modifier = Modifier.width(180.dp).height(3.dp),
                color = StudioPalette.Accent,
                backgroundColor = StudioPalette.PanelRaised,
            )
            Spacer(Modifier.height(12.dp))
            Text(stage, fontSize = 11.sp, color = StudioPalette.TextDim)
            Spacer(Modifier.height(18.dp))
            // Если заставка «висит», тестировщику нужен путь к журналу — показываем его сразу.
            val logPath = VtLog.logPath()?.toString()
            if (logPath != null) {
                Text(
                    "Журнал: $logPath",
                    fontSize = 9.sp,
                    color = StudioPalette.TextDisabled,
                    modifier = Modifier.width(420.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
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
    current: BrushPreset? = null,
    // Sprint 24: быстрые пресеты (7 встроенных + пользовательские `.vtbrush`) живут здесь,
    // а не отдельной полосой над холстом. Параметры с дефолтами, чтобы меню можно было
    // использовать и без пресетов (например, в тестах компоновки).
    quickPresets: List<BrushQuickPreset> = emptyList(),
    selectedQuickId: String? = null,
    quickModified: List<String> = emptyList(),
    onPickQuick: (BrushQuickPreset) -> Unit = {},
    onRevertQuick: () -> Unit = {},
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
        StudioDropdown(expanded = expanded, onDismissRequest = { expanded = false }, width = 552.dp, maxHeight = 520.dp) {
            // Выбор кисти — отдельное меню с превью ВСЕХ кистей, а не лаборатория:
            // Brush Lab отвечает только за создание и правку пресета.
            StudioQuickPresetSection(
                presets = quickPresets,
                selectedId = selectedQuickId,
                modified = quickModified,
                enabled = enabled,
                onPick = { quick ->
                    expanded = false
                    onPickQuick(quick)
                },
                onRevert = onRevertQuick,
            )
            Text("Кисти · ${presets.size}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = StudioPalette.Text)
            Spacer(Modifier.height(6.dp))
            if (presets.isEmpty()) {
                Text(
                    "Библиотека пуста. Создайте кисть в Brush Lab.",
                    fontSize = 11.sp,
                    color = StudioPalette.TextDim,
                )
            }
            val chosen = current?.name ?: currentName
            for (row in presets.chunked(3)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (preset in row) {
                        BrushCard(preset, preset.name == chosen, enabled) {
                            expanded = false
                            onPick(preset)
                        }
                    }
                    // Добиваем ряд пустыми местами, чтобы карточки не растягивались.
                    repeat(3 - row.size) { Spacer(Modifier.width(168.dp)) }
                }
                Spacer(Modifier.height(6.dp))
            }
            Divider(color = StudioPalette.BorderSoft)
            StudioDropdownItem(label = "Открыть Brush Lab (создание кисти)") { expanded = false; onOpenLab() }
        }
    }
}

/** Карточка кисти: живой мазок тем же движком, что и на холсте, плюс ключевые числа. */
@Composable
private fun BrushCard(preset: BrushPreset, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val stroke = remember(preset) { BrushPreview.build(preset, capacity = 512) }
    Column(
        Modifier.width(168.dp).height(76.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (selected) StudioPalette.AccentSoft else StudioPalette.Sunken)
            .border(1.dp, if (selected) StudioPalette.AccentHover else StudioPalette.Border, RoundedCornerShape(4.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(5.dp),
    ) {
        Canvas(Modifier.fillMaxWidth().height(38.dp)) {
            if (stroke.count > 0) {
                val spanX = max(1f, stroke.maxX - stroke.minX)
                val spanY = max(1f, stroke.maxY - stroke.minY)
                val scale = min(size.width / spanX, size.height / spanY)
                val offsetX = (size.width - spanX * scale) * 0.5f - stroke.minX * scale
                val offsetY = (size.height - spanY * scale) * 0.5f - stroke.minY * scale
                for (i in 0 until stroke.count) {
                    val radius = max(0.4f, stroke.radii[i] * scale)
                    val alpha = (stroke.alphas[i] * preset.opacity).coerceIn(0.03f, 1f)
                    drawCircle(
                        StudioPalette.Text.copy(alpha = alpha),
                        radius,
                        Offset(stroke.xs[i] * scale + offsetX, stroke.ys[i] * scale + offsetY),
                    )
                }
            }
        }
        Text(preset.name.take(22), fontSize = 10.sp, color = StudioPalette.Text, maxLines = 1)
        Text(
            "${preset.diameter.roundToInt()} px · ${(preset.opacity * 100f).roundToInt()}% · H${(preset.hardness * 100f).roundToInt()}",
            fontSize = 9.sp,
            color = StudioPalette.TextDisabled,
            maxLines = 1,
        )
    }
}

@Composable
internal fun StudioChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    emphasis: Boolean = false,
    onClick: () -> Unit,
) {
    // Разделяем кнопки снаружи, а не «раздуванием» изнутри: внутренний отступ
    // остаётся компактным, а зазор между чипами даёт внешний padding(end).
    // emphasis — крупная кнопка (Undo/Redo): 13 sp и больше воздуха, чтобы попадать мышью
    // и читать подпись без прищуривания.
    // Межстрочный интервал задаётся явно: при maxLines=1 и шрифте по умолчанию Compose
    // обрезал нижние выносные элементы подписи («y», «» у стрелок) на один-два пикселя.
    val fontSize = if (emphasis) 14.sp else 11.sp
    Box(Modifier.padding(end = 6.dp)) {
        Text(
            label,
            fontSize = fontSize,
            lineHeight = (fontSize.value * 1.5f).sp,
            color = when {
                !enabled -> StudioPalette.TextDisabled
                selected -> StudioPalette.TextOnAccent
                else -> StudioPalette.TextDim
            },
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .clip(RoundedCornerShape(4.dp))
                .background(if (selected && enabled) StudioPalette.Accent else StudioPalette.PanelRaised)
                .clickable(enabled = enabled) { onClick() }
                .padding(
                    horizontal = if (emphasis) 12.dp else 8.dp,
                    vertical = if (emphasis) 6.dp else 5.dp,
                ),
        )
    }
}

/**
 * Перетаскиваемая граница панели.
 *
 * Зона захвата 10 dp, но видимая линия — 2 dp по центру: раньше полоска была 6 dp,
 * попасть по ней мышью и стилусом было тяжело («ресайз неудобный»). Курсор над
 * границей меняется на ↔/↕, а при наведении линия подсвечивается ещё до нажатия.
 */
@Composable
internal fun StudioSplitterVertical(onDrag: (Float) -> Unit) {
    StudioSplitter(onDrag, vertical = true)
}

/** Горизонтальная перетаскиваемая граница (между холстом и таймлайном). */
@Composable
internal fun StudioSplitterHorizontal(onDrag: (Float) -> Unit) {
    StudioSplitter(onDrag, vertical = false)
}

@Composable
private fun StudioSplitter(onDrag: (Float) -> Unit, vertical: Boolean) {
    var dragging by remember { mutableStateOf(false) }
    // Наведение через стабильный foundation-API (hoverable), а не через
    // экспериментальный onPointerEvent: подсветка появляется до нажатия.
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val cursor = remember(vertical) {
        PointerIcon(
            java.awt.Cursor.getPredefinedCursor(
                if (vertical) java.awt.Cursor.E_RESIZE_CURSOR else java.awt.Cursor.S_RESIZE_CURSOR,
            ),
        )
    }
    val hitArea = if (vertical) Modifier.width(10.dp).fillMaxHeight() else Modifier.fillMaxWidth().height(10.dp)
    Box(
        hitArea
            .pointerHoverIcon(cursor)
            .hoverable(interaction)
            .pointerInput(vertical) {
                detectDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, drag ->
                    onDrag(if (vertical) drag.x else drag.y)
                    change.consume()
                }
            },
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        val thickness = if (dragging) 4.dp else if (hovered) 3.dp else 2.dp
        Box(
            if (vertical) {
                Modifier.width(thickness).fillMaxHeight(0.9f)
            } else {
                Modifier.height(thickness).fillMaxWidth(0.9f)
            }.background(if (hovered || dragging) StudioPalette.AccentCel else StudioPalette.Border),
        )
    }
}

/** Вертикальный разделитель в строке кнопок: визуально группирует, не занимая места. */
@Composable
internal fun StudioHairlineVertical() {
    Box(
        Modifier.padding(horizontal = 4.dp).width(1.dp).height(18.dp).background(StudioPalette.Border),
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
    trailing: @Composable () -> Unit = {},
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
        trailing()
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
