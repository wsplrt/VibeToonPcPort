package com.vibetoon.desktop

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Window
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.swing.JComponent
import javax.swing.JWindow
import javax.swing.SwingUtilities
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max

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
 * Окно колеса: **лёгкое AWT-окно (JWindow), созданное один раз**, содержимое рисуется
 * Java2D по тем же координатам, что и попадания курсора.
 *
 * Почему так: раньше колесо открывалось новым Compose-`DialogWindow` (прозрачный,
 * always-on-top, click-through через JAWT). Создание такого окна прямо в обработчике правой
 * кнопки подвешивало всё приложение, а иконки позиционировались в пикселях внутри
 * Compose-`Box` с центровкой — из-за этого они «съезжали» с кольца. Теперь окно живёт всё
 * время, пока открыт редактор, а открытие колеса — это `setLocation` + `setVisible` для уже
 * существующего окна.
 */
internal class PieMenuOverlay(
    private val controller: PieMenuController,
    owner: Window,
) {
    private val canvas = PieMenuCanvas(controller)
    private val window: JWindow = JWindow(owner).apply {
        isAlwaysOnTop = true
        // Колесо — подсказка, а не диалог: фокус остаётся у холста.
        focusableWindowState = false
        // UTILITY — только чтобы окно не появлялось отдельной кнопкой на панели задач.
        runCatching { type = Window.Type.UTILITY }
        // Per-pixel прозрачность без собственных native-вызовов: Java делает окно
        // layered сама, поэтому уголки кольца не закрашиваются чёрным.
        background = Color(0, 0, 0, 0)
        contentPane = canvas
        (rootPane as? JComponent)?.isOpaque = false
    }

    init {
        canvas.isOpaque = false
        // Peer создаём заранее: первое открытие колеса не должно создавать AWT-окно
        // в обработчике правой кнопки — именно это и подвешивало редактор.
        runCatching {
            val side = controller.halfWindow * 2
            canvas.preferredSize = java.awt.Dimension(side, side)
            window.setSize(side, side)
            window.pack()
        }
        // «Сквозное» окно настраиваем один раз при старте, а не в обработчике правой кнопки:
        // JAWT-вызов в момент открытия колеса — это тоже лишний шанс подвесить EDT.
        SwingUtilities.invokeLater {
            runCatching {
                val hwnd = NativeSmoke.hwndOfComponent(window)
                if (hwnd != 0L) NativeSmoke.setWindowClickThrough(hwnd, true)
            }.onFailure { VtLog.w("ui", "колесо: окно не стало сквозным (${it.message})") }
        }
    }

    fun show(centerX: Int, centerY: Int) {
        val half = controller.halfWindow
        val side = half * 2
        window.setSize(side, side)
        window.setLocation(centerX - half, centerY - half)
        if (!window.isVisible) window.isVisible = true
        canvas.repaint()
    }

    fun refresh() {
        if (window.isVisible) canvas.repaint()
    }

    fun hide() {
        if (window.isVisible) window.isVisible = false
    }

    fun dispose() {
        runCatching { window.dispose() }
    }
}

/** Рисование колеса в Java2D: центр — середина окна, всё в одних и тех же пикселях. */
private class PieMenuCanvas(private val controller: PieMenuController) : JComponent() {
    override fun paintComponent(g0: Graphics) {
        if (!controller.isOpen) return
        val g = g0.create() as Graphics2D
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            val cx = width / 2.0
            val cy = height / 2.0
            val outer = controller.outer.toDouble()
            val inner = controller.inner.toDouble()
            val scale = controller.scale.toDouble()
            val sectors = PieAction.WHEEL
            val step = 360.0 / sectors.size
            val side = outer * 2.0
            val x0 = cx - outer
            val y0 = cy - outer

            // Тень под колесом, чтобы оно читалось на светлом холсте.
            g.color = Color(0, 0, 0, 0x33)
            val shadow = outer + 10.0
            g.fill(Ellipse2D.Double(cx - shadow, cy - shadow, shadow * 2, shadow * 2))

            // Секторы. В Java2D углы отсчитываются против часовой стрелки от 3 часов,
            // а в контроллере — по часовой (экранные координаты), поэтому знак обратный.
            val fillStroke = BasicStroke((1.2 * scale).toFloat())
            for ((index, action) in sectors.withIndex()) {
                val center = -90.0 + index * step
                val startScreen = center - step / 2.0
                val active = controller.hovered == action
                val arc = Arc2D.Double(x0, y0, side, side, -startScreen, -(step - 1.2), Arc2D.PIE)
                g.color = if (active) Color(0xE6, 0x2E, 0x60, 0x89) else Color(0xE6, 0x1B, 0x1F, 0x26)
                g.fill(arc)
                val outline = Arc2D.Double(x0, y0, side, side, -startScreen, -(step - 1.2), Arc2D.OPEN)
                g.color = if (active) Color(0x88, 0x99, 0xD8, 0xFF) else Color(0x55, 0x68, 0x70, 0x7A)
                g.stroke = fillStroke
                g.draw(outline)
            }

            // Центральная кнопка «сброс вида».
            val centerActive = controller.hovered == PieAction.RESET
            g.color = if (centerActive) Color(0xF2, 0x2E, 0x60, 0x89) else Color(0xF2, 0x14, 0x17, 0x1B)
            g.fill(Ellipse2D.Double(cx - inner, cy - inner, inner * 2, inner * 2))
            g.color = if (centerActive) Color(0x88, 0x99, 0xD8, 0xFF) else Color(0x55, 0x68, 0x70, 0x7A)
            g.draw(Ellipse2D.Double(cx - inner, cy - inner, inner * 2, inner * 2))

            // Тонкое кольцо-подсказка «здесь начинается вращение».
            g.color = Color(0x33, 0xFF, 0xFF, 0xFF)
            g.stroke = BasicStroke(max(1.0, scale).toFloat())
            val hint = outer + 12.0 * scale
            g.draw(Ellipse2D.Double(cx - hint, cy - hint, hint * 2, hint * 2))

            if (controller.rotating) {
                // Индикатор свободного вращения: дуга от верхней точки.
                g.color = Color(0xCC, 0x3B, 0xA5, 0x5D)
                g.stroke = BasicStroke((2.5 * scale).toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                val r = outer + 10.0 * scale
                g.draw(Arc2D.Double(cx - r, cy - r, r * 2, r * 2, 90.0, -controller.gestureDegrees.toDouble(), Arc2D.OPEN))
            }

            // Иконки секторов: те же ассеты, что в панелях редактора.
            val iconSize = ((PieMenuController.OUTER_DP - PieMenuController.INNER_DP) * controller.scale * 0.52f)
                .toInt().coerceAtLeast(12)
            val radius = (inner + outer) / 2.0
            for ((index, action) in sectors.withIndex()) {
                val angle = Math.toRadians(-90.0 + index * step)
                val x = cx + Math.cos(angle) * radius
                val y = cy + Math.sin(angle) * radius
                drawIcon(g, action, x, y, iconSize)
            }
            drawIcon(g, PieAction.RESET, cx, cy, iconSize)

            if (controller.rotating) {
                val text = "${controller.gestureDegrees.toInt()}\u00B0"
                g.font = Font(Font.SANS_SERIF, Font.PLAIN, (12 * controller.scale).toInt().coerceAtLeast(10))
                g.color = Color(0xEA, 0xF4, 0xFF)
                val metrics = g.fontMetrics
                g.drawString(text, (cx - metrics.stringWidth(text) / 2.0).toFloat(), (cy - outer + metrics.ascent).toFloat())
            }
        } finally {
            g.dispose()
        }
    }

    private fun drawIcon(g: Graphics2D, action: PieAction, x: Double, y: Double, sizePx: Int) {
        val icon = PieIcons.icon(action.icon, sizePx, controller.hovered == action) ?: return
        g.drawImage(icon, (x - sizePx / 2.0).toInt(), (y - sizePx / 2.0).toInt(), null)
    }

}

/**
 * SVG-иконки колеса, растрированные через Skia и перекрашенные в цвет панели.
 * Кэш на процесс: раскодирование svg в обработчике правой кнопки — это те же «тормоза»,
 * что и создание окна, поэтому иконки готовятся один раз.
 */
private object PieIcons {
    private val rasterized = HashMap<String, BufferedImage?>()
    private val tinted = HashMap<Int, BufferedImage?>()

    fun icon(path: String, sizePx: Int, active: Boolean): BufferedImage? {
        val rgb = if (active) 0xFFFFFF else 0xCBD3DC
        val key = path.hashCode() * 31 + sizePx
        return tinted.getOrPut(key * 31 + rgb) {
            val mono = rasterized.getOrPut("$path@$sizePx") { runCatching { rasterize(path, sizePx) }.getOrNull() }
            mono?.let { paint(it, rgb) }
        }
    }

    private fun paint(source: BufferedImage, rgb: Int): BufferedImage {
        val out = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until source.height) {
            for (x in 0 until source.width) {
                val alpha = (source.getRGB(x, y) ushr 24) and 0xFF
                out.setRGB(x, y, (alpha shl 24) or rgb)
            }
        }
        return out
    }

    private fun rasterize(path: String, sizePx: Int): BufferedImage? {
        val stream = PieIcons::class.java.getResourceAsStream("/$path") ?: return null
        val bytes = stream.use { it.readBytes() }
        val dom = org.jetbrains.skia.svg.SVGDOM(org.jetbrains.skia.Data.makeFromBytes(bytes))
        // В skiko размер контейнера svg задаётся точкой (ширина, высота).
        dom.setContainerSize(org.jetbrains.skia.Point(sizePx.toFloat(), sizePx.toFloat()))
        val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(sizePx, sizePx)
        surface.canvas.clear(0x00000000)
        dom.render(surface.canvas)
        val data = surface.makeImageSnapshot().encodeToData() ?: return null
        val image = ImageIO.read(java.io.ByteArrayInputStream(data.bytes)) ?: return null
        surface.close()
        return image
    }
}
