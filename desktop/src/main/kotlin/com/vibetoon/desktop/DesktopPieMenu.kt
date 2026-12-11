package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.Window
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * Действие сектора пирог-меню. Сектор рисуется **иконкой из реального набора ассетов**
 * (набор `assets/tabler`, те же svg, что в панелях редактора); текстовых
 * подписей внутри колеса нет.
 */
internal enum class PieAction(val icon: String) {
    BRUSH("assets/tabler/brush.svg"),
    MARKER("assets/tabler/marker.svg"),
    ERASER("assets/tabler/eraser.svg"),
    EYEDROPPER("assets/tabler/eyedropper.svg"),
    UNDO("assets/tabler/arrow-back-up.svg"),
    REDO("assets/tabler/arrow-forward-up.svg"),
    ROTATE_LEFT("assets/tabler/rotate-ccw.svg"),
    ROTATE_RIGHT("assets/tabler/rotate-cw.svg"),
    RESET("assets/tabler/focus-2.svg"),
    ;

    companion object {
        /** Порядок секторов по часовой стрелке, начиная с верхнего. */
        val WHEEL = listOf(BRUSH, MARKER, ERASER, EYEDROPPER, UNDO, REDO, ROTATE_LEFT, ROTATE_RIGHT)
    }
}

/**
 * Геометрия и логика колеса, вынесенная из UI, чтобы её можно было проверить unit-тестами.
 *
 * Колесо открывается по правой кнопке. Пока курсор внутри кольца — подсвечивается сектор,
 * отпускание применяет действие. Как только курсор уходит за пределы кольца, включается
 * **свободное вращение**: угол поворота холста равен углу, на который пользователь обвёл
 * курсор вокруг центра (как поворот холста в Krita).
 */
internal class PieMenuController(
    private val onPick: (PieAction) -> Unit,
    private val onRotate: (Float) -> Unit,
) {
    companion object {
        /** Радиусы в dp: пересчитываются в пиксели через плотность экрана. */
        const val INNER_DP = 40f
        const val OUTER_DP = 104f
        /** Запас окна вокруг кольца: место под индикатор поворота. */
        const val HINT_DP = 34f
        /** На сколько нужно выйти за кольцо, чтобы началось вращение. */
        const val ROTATE_MARGIN_DP = 16f

        fun sectorIndex(angleDegrees: Float, sectors: Int): Int {
            val step = 360f / sectors
            var angle = angleDegrees % 360f
            if (angle < 0f) angle += 360f
            return ((angle + step / 2f) / step).toInt() % sectors
        }
    }

    /** Плотность экрана: колесо должно быть одинаковым по размеру на любом DPI. */
    var scale: Float = runCatching {
        java.awt.Toolkit.getDefaultToolkit().screenResolution / 96f
    }.getOrDefault(1f).coerceIn(0.75f, 3f)
    val inner: Float get() = INNER_DP * scale
    val outer: Float get() = OUTER_DP * scale
    val halfWindow: Int get() = ceil((OUTER_DP + HINT_DP) * scale).toInt()

    var isOpen = false
        private set
    var centerX = 0
        private set
    var centerY = 0
        private set
    var hovered: PieAction? = null
        private set
    var rotating = false
        private set
    /** Накопленный угол текущего жеста вращения (для индикатора в центре). */
    var gestureDegrees = 0f
        private set

    private var lastAngle = 0f

    /**
     * Сигнал «состояние колеса изменилось». Окно подписывается на него и перерисовывается;
     * сам контроллер при этом остаётся обычным классом без зависимостей от Compose.
     */
    var onChanged: (() -> Unit)? = null

    private fun changed() {
        onChanged?.invoke()
    }

    fun showAt(screenX: Int, screenY: Int) {
        centerX = screenX
        centerY = screenY
        hovered = null
        rotating = false
        gestureDegrees = 0f
        isOpen = true
        changed()
    }

    /** Возвращает true, если позиция изменила состояние колеса. */
    fun pointerMoved(screenX: Int, screenY: Int): Boolean {
        if (!isOpen) return false
        val dx = (screenX - centerX).toFloat()
        val dy = (screenY - centerY).toFloat()
        val distance = hypot(dx, dy)
        val angle = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()

        if (distance > outer + ROTATE_MARGIN_DP * scale) {
            // Свободное вращение: холст поворачивается на тот же угол, что и курсор.
            if (!rotating) {
                rotating = true
                lastAngle = angle
                gestureDegrees = 0f
            } else {
                var step = angle - lastAngle
                while (step > 180f) step -= 360f
                while (step < -180f) step += 360f
                if (step != 0f) {
                    gestureDegrees += step
                    onRotate(step)
                }
                lastAngle = angle
            }
            hovered = null
            changed()
            return true
        }

        rotating = false
        gestureDegrees = 0f
        val next = when {
            distance <= inner -> PieAction.RESET
            distance > outer -> null
            else -> PieAction.WHEEL[sectorIndex(angle + 90f, PieAction.WHEEL.size)]
        }
        val nextChanged = next != hovered
        hovered = next
        if (nextChanged) changed()
        return nextChanged
    }

    fun commit(screenX: Int, screenY: Int) {
        if (!isOpen) return
        pointerMoved(screenX, screenY)
        val action = hovered
        val wasRotating = rotating
        hide()
        if (action != null && !wasRotating) onPick(action)
    }

    fun hide() {
        if (!isOpen) return
        isOpen = false
        hovered = null
        rotating = false
        gestureDegrees = 0f
        changed()
    }
}

/**
 * Окно колеса. Прозрачное, без рамки, «сквозное» для мыши: события остаются на холсте,
 * поэтому подсветка сектора и свободное вращение работают без захвата курсора.
 */
@Composable
internal fun PieMenuWindowContent(controller: PieMenuController, revision: Int) {
    val density = LocalDensity.current
    // Толщина и радиусы в пикселях: окно позиционируется в пикселях экрана.
    val inner = controller.inner
    val outer = controller.outer
    val iconSize = with(density) {
        (PieMenuController.OUTER_DP - PieMenuController.INNER_DP).dp.toPx() * 0.52f
    }
    val iconSizeDp = with(density) { iconSize.toDp() }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // revision — ключ перерисовки: колесо обновляется на каждое движение курсора.
        val repaintKey = revision
        Canvas(Modifier.fillMaxSize()) {
            if (repaintKey < 0) return@Canvas
            // Небольшая «тень» под колесом, чтобы оно читалось на любом фоне.
            val cx = size.width / 2f
            val cy = size.height / 2f
            drawCircle(Color(0x33000000), radius = outer + 10f, center = Offset(cx, cy))
            val sectors = PieAction.WHEEL
            val step = 360f / sectors.size
            for ((index, action) in sectors.withIndex()) {
                val center = -90f + index * step // 0° — верх, дальше по часовой
                val active = controller.hovered == action
                val start = center - step / 2f
                drawArc(
                    color = if (active) Color(0xE62E6089) else Color(0xE61B1F26),
                    startAngle = start,
                    sweepAngle = step - 1.2f,
                    useCenter = true,
                    topLeft = Offset(cx - outer, cy - outer),
                    size = Size(outer * 2f, outer * 2f),
                )
                drawArc(
                    color = if (active) Color(0x8899D8FF) else Color(0x5568707A),
                    startAngle = start,
                    sweepAngle = step - 1.2f,
                    useCenter = false,
                    topLeft = Offset(cx - outer, cy - outer),
                    size = Size(outer * 2f, outer * 2f),
                    style = Stroke(width = 1.2f * controller.scale),
                )
            }
            // Центральная кнопка «сброс вида».
            val centerActive = controller.hovered == PieAction.RESET
            drawCircle(
                color = if (centerActive) Color(0xF22E6089) else Color(0xF214171B),
                radius = inner,
                center = Offset(cx, cy),
            )
            drawCircle(
                color = if (centerActive) Color(0x8899D8FF) else Color(0x5568707A),
                radius = inner,
                center = Offset(cx, cy),
                style = Stroke(width = 1.2f * controller.scale),
            )
            if (controller.rotating) {
                // Индикатор свободного вращения: дуга + угол.
                val sweep = controller.gestureDegrees
                drawArc(
                    color = Color(0xCC3BA55D),
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(cx - outer - 10f * controller.scale, cy - outer - 10f * controller.scale),
                    size = Size((outer + 10f * controller.scale) * 2f, (outer + 10f * controller.scale) * 2f),
                    style = Stroke(width = 2.5f * controller.scale, cap = StrokeCap.Round),
                )
            }
            // Тонкое кольцо-подсказка «здесь начинается вращение».
            drawCircle(
                color = Color(0x33FFFFFF),
                radius = outer + 12f * controller.scale,
                center = Offset(cx, cy),
                style = Stroke(width = 1f * controller.scale, cap = StrokeCap.Round),
            )
        }

        // Иконки секторов — реальные UI-ассеты (те же svg, что в панелях редактора).
        val step = 360f / PieAction.WHEEL.size
        val radius = (inner + outer) / 2f
        val centerPx = controller.halfWindow.toFloat()
        for ((index, action) in PieAction.WHEEL.withIndex()) {
            val angle = Math.toRadians((-90f + index * step).toDouble())
            val x = centerPx + (Math.cos(angle) * radius).toFloat()
            val y = centerPx + (Math.sin(angle) * radius).toFloat()
            PieIcon(
                action = action,
                painter = painterResource(action.icon),
                active = controller.hovered == action,
                sizeDp = iconSizeDp,
                offset = IntOffset((x - iconSize / 2f).toInt(), (y - iconSize / 2f).toInt()),
            )
        }
        PieIcon(
            action = PieAction.RESET,
            painter = painterResource(PieAction.RESET.icon),
            active = controller.hovered == PieAction.RESET,
            sizeDp = iconSizeDp,
            offset = IntOffset((centerPx - iconSize / 2f).toInt(), (centerPx - iconSize / 2f).toInt()),
        )
        if (controller.rotating) {
            Text(
                text = "${controller.gestureDegrees.toInt()}°",
                color = Color(0xFFEAF4FF),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.TopCenter).offset(y = 4.dp),
            )
        }
    }
}

@Composable
private fun PieIcon(
    action: PieAction,
    painter: Painter,
    active: Boolean,
    sizeDp: androidx.compose.ui.unit.Dp,
    offset: IntOffset,
) {
    androidx.compose.foundation.Image(
        painter = painter,
        contentDescription = action.name,
        colorFilter = ColorFilter.tint(if (active) Color(0xFFFFFFFF) else Color(0xFFCBD3DC)),
        modifier = Modifier.offset { offset }.size(sizeDp),
    )
}

/** Делает окно колеса «сквозным» для мыши и не забирает фокус. */
internal fun configurePieWindow(window: Window) {
    runCatching {
        // Окно уже создано с focusable = false (DialogWindow); здесь только «поверх всех».
        window.isAlwaysOnTop = true
    }
    runCatching {
        val hwnd = NativeSmoke.hwndOfComponent(window)
        if (hwnd != 0L) NativeSmoke.setWindowClickThrough(hwnd, true)
    }.onFailure { VtLog.w("ui", "колесо: окно не стало сквозным (${it.message})") }
}
