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
import javax.swing.JComponent
import javax.swing.JWindow
import javax.swing.SwingUtilities
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Действие сектора пирога.
 */
internal enum class PieAction(val label: String, val shortcut: String) {
    BRUSH("Brush", "B"),
    MARKER("Marker", "M"),
    ERASER("Eraser", "E"),
    EYEDROPPER("Eyedropper", "I"),
    UNDO("Undo", "Ctrl+Z"),
    REDO("Redo", "Ctrl+Y"),
    ROTATE_LEFT("Rotate −15°", ""),
    ROTATE_RIGHT("Rotate +15°", ""),
    RESET("Reset view", "Ctrl+0"),
    ;

    companion object {
        /**
         * Порядок секторов по часовой стрелке, начиная с верхнего. Undo/Redo здесь не
         * случайно: Ctrl+Z на некоторых машинах не доходил до приложения, и меню по
         * правой кнопке — запасной, всегда доступный путь.
         */
        val WHEEL = listOf(BRUSH, MARKER, ERASER, EYEDROPPER, UNDO, REDO, ROTATE_LEFT, ROTATE_RIGHT)
    }
}

/**
 * Круговое меню по правой кнопке (как палитра в Krita).
 *
 * Окно полупрозрачное и «сквозное» для мыши: события остаются на холсте, поэтому
 * подсветка сектора и выбор работают без перехвата курсора. Если увести указатель
 * далеко за кольцо и вести его в сторону, холст начинает свободно вращаться
 * (по 0.4° на пиксель) — это и есть «поворот на произвольный угол».
 */
internal class PieMenuWindow(
    private val onPick: (PieAction) -> Unit,
    private val onRotateDelta: (Float) -> Unit,
    private val onClosed: () -> Unit = {},
) {
    companion object {
        const val INNER = 52
        const val OUTER = 124
        /** Радиус окна: кольцо + место под подписи секторов и режим вращения. */
        private const val HALF = OUTER + 96
        private const val ROTATE_MARGIN = 34
    }

    private var window: JWindow? = null
    private var surface: PieSurface? = null
    private var centerX = 0
    private var centerY = 0
    private var hovered: PieAction? = null
    private var rotateMode = false
    private var lastDragX = 0
    var isOpen = false
        private set

    private inner class PieSurface : JComponent() {
        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                val cx = width / 2.0
                val cy = height / 2.0
                val actions = PieAction.WHEEL
                val step = 360.0 / actions.size
                for ((index, action) in actions.withIndex()) {
                    // Java2D отсчитывает углы против часовой стрелки от 3 часов, а сектора
                    // нумеруются по часовой от 12 — отсюда A = 90 - index * step.
                    val arcCenter = 90.0 - index * step
                    val active = action == hovered
                    val shape = Arc2D.Double(
                        cx - OUTER, cy - OUTER, OUTER * 2.0, OUTER * 2.0,
                        arcCenter - step / 2.0, step, Arc2D.PIE,
                    )
                    val hole = Ellipse2D.Double(cx - INNER, cy - INNER, INNER * 2.0, INNER * 2.0)
                    val sector = java.awt.geom.Area(shape).apply { subtract(java.awt.geom.Area(hole)) }
                    g2.color = if (active) Color(46, 96, 140, 235) else Color(22, 26, 32, 225)
                    g2.fill(sector)
                    g2.color = if (active) Color(120, 210, 255, 240) else Color(90, 100, 112, 200)
                    g2.stroke = BasicStroke(1.2f)
                    g2.draw(sector)

                    val mid = Math.toRadians(-90.0 + index * step) // y вниз: 0 — 12 часов
                    val labelRadius = (INNER + OUTER) / 2.0
                    val lx = cx + Math.cos(mid) * labelRadius
                    val ly = cy + Math.sin(mid) * labelRadius
                    g2.font = Font("Segoe UI", Font.PLAIN, 13)
                    g2.color = if (active) Color.WHITE else Color(214, 220, 228)
                    drawCentered(g2, action.label, lx, ly, 13)
                    if (action.shortcut.isNotEmpty()) {
                        g2.font = Font("Segoe UI", Font.PLAIN, 10)
                        g2.color = if (active) Color(210, 235, 255) else Color(140, 150, 162)
                        drawCentered(g2, action.shortcut, lx, ly + 13, 10)
                    }
                }
                // Центральная кнопка: сброс вида.
                val center = Ellipse2D.Double(cx - INNER, cy - INNER, INNER * 2.0, INNER * 2.0)
                val centerActive = hovered == PieAction.RESET
                g2.color = if (centerActive) Color(46, 96, 140, 240) else Color(16, 18, 22, 230)
                g2.fill(center)
                g2.color = if (centerActive) Color(120, 210, 255, 240) else Color(90, 100, 112, 200)
                g2.stroke = BasicStroke(1.2f)
                g2.draw(center)
                g2.color = if (centerActive) Color.WHITE else Color(214, 220, 228)
                drawCentered(g2, "Reset", cx, cy - 4, 12)
                g2.color = Color(150, 158, 170)
                drawCentered(g2, "Ctrl+0", cx, cy + 11, 10)

                // Подсказка про свободный поворот.
                g2.color = Color(150, 158, 170)
                g2.font = Font("Segoe UI", Font.PLAIN, 10)
                val hint = if (rotateMode) "вращение холста" else "уведите курсор за кольцо — свободный поворот"
                drawCentered(g2, hint, width / 2.0, height - 6.0, 10)
            } finally {
                g2.dispose()
            }
        }

        private fun drawCentered(g2: Graphics2D, text: String, x: Double, y: Double, size: Int) {
            g2.font = g2.font.deriveFont(Font.PLAIN, size.toFloat())
            val metrics = g2.fontMetrics
            val w = metrics.stringWidth(text)
            g2.drawString(text, (x - w / 2.0).toFloat(), (y + metrics.ascent / 2.0 - 1).toFloat())
        }
    }

    fun showAt(screenX: Int, screenY: Int) {
        if (!SwingUtilities.isEventDispatchThread()) return
        val win = window ?: JWindow().also { created ->
            // Полупрозрачный фон поддерживается не всеми драйверами: без него меню
            // просто будет с чёрным прямоугольником, но работать не перестанет.
            runCatching { created.background = Color(0, 0, 0, 0) }
            created.isAlwaysOnTop = true
            created.focusableWindowState = false
            val surface = PieSurface()
            surface.isOpaque = false
            created.contentPane.add(surface)
            (created.contentPane as javax.swing.JComponent).isOpaque = false
            window = created
            this.surface = surface
        }
        centerX = screenX
        centerY = screenY
        hovered = null
        rotateMode = false
        isOpen = true
        win.setBounds(screenX - HALF, screenY - HALF, HALF * 2, HALF * 2)
        win.isVisible = true
        // Peer (и HWND) появляется только после показа, поэтому «сквозность» ставим после.
        if (!makeClickThrough(win)) {
            // Без «сквозности» окно меню съело бы мышь у холста: лучше не показывать его вовсе.
            VtLog.w("ui", "пирог-меню: не удалось сделать окно сквозным для мыши — меню отключено")
            hide()
            return
        }
        (surface ?: win.contentPane.getComponent(0)).repaint()
    }

    fun updatePointer(screenX: Int, screenY: Int) {
        if (!isOpen) return
        val dx = (screenX - centerX).toDouble()
        val dy = (screenY - centerY).toDouble()
        val distance = hypot(dx, dy)
        if (distance > OUTER + ROTATE_MARGIN) {
            // Вне кольца — свободное вращение холста по горизонтали.
            rotateMode = true
            if (lastDragX != 0) {
                val delta = (screenX - lastDragX) * 0.4f
                if (delta != 0f) onRotateDelta(delta)
            }
            lastDragX = screenX
            hovered = null
            surface?.repaint()
            return
        }
        rotateMode = false
        lastDragX = 0
        val next = when {
            distance <= INNER -> PieAction.RESET
            distance > OUTER -> null
            else -> {
                // 0° — вверх, дальше по часовой стрелке.
                var angle = Math.toDegrees(atan2(dy, dx)) + 90.0
                if (angle < 0) angle += 360.0
                PieAction.WHEEL[(angle / (360.0 / PieAction.WHEEL.size)).toInt() % PieAction.WHEEL.size]
            }
        }
        if (next != hovered) {
            hovered = next
            surface?.repaint()
        }
    }

    fun commit(screenX: Int, screenY: Int) {
        if (!isOpen) return
        updatePointer(screenX, screenY)
        // hide() сбрасывает режимы, поэтому решение фиксируем до него.
        val action = hovered
        val wasRotating = rotateMode
        hide()
        if (action != null && !wasRotating) onPick(action)
    }

    fun hide() {
        if (!isOpen) return
        isOpen = false
        hovered = null
        rotateMode = false
        lastDragX = 0
        window?.isVisible = false
        onClosed()
    }

    /** Окно не должно перехватывать мышь: события обязаны остаться на холсте. */
    private fun makeClickThrough(win: Window): Boolean = runCatching {
        val hwnd = NativeSmoke.hwndOfComponent(win)
        if (hwnd == 0L) return@runCatching false
        NativeSmoke.setWindowClickThrough(hwnd, true)
        true
    }.getOrDefault(false)
}
