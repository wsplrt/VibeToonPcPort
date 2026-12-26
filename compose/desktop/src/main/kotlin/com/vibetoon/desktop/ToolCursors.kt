package com.vibetoon.desktop

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics2D
import java.awt.Point
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.image.BufferedImage

/**
 * Курсоры инструментов (sprint 26).
 *
 * **Первопричина.** Курсор холста всегда скрывался (`canvas.cursor = hiddenAwtCursor`), а
 * видимый «прицел» рисовал D3D-рендерер — но только для инструментов со штрихом
 * (`strokeTool != null`: кисть, маркер, ластик, размазывание). У пипетки, панорамы и зума
 * прицел не рисуется вовсе, поэтому курсор на холсте просто **исчезал**: непонятно ни где
 * перо, ни что произойдёт по клику.
 *
 * Решение — явная политика: для каждого инструмента либо нативный прицел (кисти, где нужен
 * точный размер в пикселях холста), либо собственный AWT-курсор с читаемой графикой.
 * Графика рисуется процедурно (светлый контур + тёмная заливка: одинаково читаемо на светлом
 * и тёмном холсте), масштабируется по DPI и зуму и кэшируется — на горячий путь штриха это
 * не влияет, пока инструмент не меняется.
 */
internal enum class CursorGlyph {
    /** Нативный прицел D3D: кольцо размера кисти рисует рендерер (кисти/ластик/смадж). */
    NATIVE_RING,

    /** Перекрестье с точкой в центре: пипетка. */
    PICKER,

    /** Ладонь: панорама. */
    HAND,

    /** Лупа: зум. */
    MAGNIFIER,

    /** Перекрестье: запасной вариант для инструментов без своей графики. */
    CROSSHAIR,
}

/**
 * Что показать для инструмента.
 *
 * @param glyph какая графика
 * @param sizePx размер курсора в пикселях экрана (с учётом DPI и зума)
 * @param hotspot точка «действия» в координатах изображения курсора
 */
internal data class ToolCursorSpec(
    val glyph: CursorGlyph,
    val sizePx: Int,
    val hotspot: Point,
) {
    /** Курсор скрыт: видимый прицел рисует нативный рендерер. */
    val hidden: Boolean get() = glyph == CursorGlyph.NATIVE_RING
}

internal object ToolCursorPolicy {

    /** Ниже этого размера графика не читается, выше — мешает видеть холст. */
    const val MIN_SIZE_PX = 16
    const val MAX_SIZE_PX = 96

    /** Базовый размер графики (в «логических» пикселях при 100 % и DPI 96). */
    private const val BASE_SIZE_PX = 24f

    /**
     * Курсор для [tool].
     *
     * @param brushDiameterPx диаметр кисти в пикселях холста (для кольцевых инструментов)
     * @param zoom масштаб холста: размер кольца на экране масштабируется вместе с ним
     * @param dpiScale масштаб системы (1.0 = 96 DPI, 1.5 = 144 DPI): на HiDPI курсор мельче
     *   физически, поэтому размер умножается на масштаб
     */
    fun specFor(tool: StudioTool, brushDiameterPx: Float, zoom: Float, dpiScale: Float): ToolCursorSpec {
        val safeZoom = if (zoom.isFinite() && zoom > 0f) zoom else 1f
        val safeDpi = if (dpiScale.isFinite() && dpiScale > 0f) dpiScale.coerceIn(0.5f, 4f) else 1f
        val glyph = when (tool) {
            // Прицел этих инструментов рисует D3D: там важен точный диаметр в пикселях холста.
            StudioTool.BRUSH, StudioTool.MARKER, StudioTool.SMUDGE, StudioTool.ERASER ->
                CursorGlyph.NATIVE_RING
            StudioTool.EYEDROPPER -> CursorGlyph.PICKER
            StudioTool.HAND -> CursorGlyph.HAND
            StudioTool.ZOOM -> CursorGlyph.MAGNIFIER
        }
        if (glyph == CursorGlyph.NATIVE_RING) {
            return ToolCursorSpec(glyph, sizePx = 0, hotspot = Point(0, 0))
        }
        // Для прицельных инструментов (пипетка) размер учитывает диаметр кисти — палец/перо
        // видит и точку выбора, и то, насколько крупная кисть станет активной.
        val scaled = when (glyph) {
            CursorGlyph.PICKER -> maxOf(BASE_SIZE_PX, brushDiameterPx.coerceAtLeast(0f) * safeZoom)
            else -> BASE_SIZE_PX
        } * safeDpi
        val size = scaled.roundToIntSafe().coerceIn(MIN_SIZE_PX, MAX_SIZE_PX)
        return ToolCursorSpec(glyph, size, hotspot = hotspotFor(glyph, size))
    }

    /** Точка «действия»: у пипетки это центр, у ладони — центр, у лупы — центр линзы. */
    fun hotspotFor(glyph: CursorGlyph, sizePx: Int): Point = when (glyph) {
        CursorGlyph.NATIVE_RING -> Point(0, 0)
        CursorGlyph.PICKER -> Point(sizePx / 2, sizePx / 2)
        CursorGlyph.HAND -> Point(sizePx / 2, sizePx / 2)
        CursorGlyph.MAGNIFIER -> Point(sizePx / 2, sizePx / 2)
        CursorGlyph.CROSSHAIR -> Point(sizePx / 2, sizePx / 2)
    }

    private fun Float.roundToIntSafe(): Int = if (isFinite()) kotlin.math.round(this).toInt() else BASE_SIZE_PX.toInt()

    /**
     * Рисует графику курсора [sizePx] × [sizePx].
     *
     * Контраст строится на двух слоях: сначала тёмный контур толщиной 3, потом светлая
     * обводка толщиной 1.5 — такой курсор виден и на белом, и на чёрном холсте (тот же приём,
     * что у Blender/Krita). Рисование процедурное: без файлов ресурсов и без загрузки с диска.
     */
    fun render(glyph: CursorGlyph, sizePx: Int): BufferedImage {
        val size = sizePx.coerceIn(MIN_SIZE_PX, MAX_SIZE_PX)
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            val inset = 3.0
            val extent = size - 2 * inset
            when (glyph) {
                CursorGlyph.PICKER -> {
                    // Перекрестье с точкой: половина линий, чтобы центр оставался открытым.
                    val center = size / 2.0
                    val arm = extent / 2.0
                    stroked(g, 3.0, Color(0x1A, 0x1A, 0x1A)) {
                        g.drawLine(center.toInt(), (center - arm).toInt(), center.toInt(), (center - arm / 3).toInt())
                        g.drawLine(center.toInt(), (center + arm / 3).toInt(), center.toInt(), (center + arm).toInt())
                        g.drawLine((center - arm).toInt(), center.toInt(), (center - arm / 3).toInt(), center.toInt())
                        g.drawLine((center + arm / 3).toInt(), center.toInt(), (center + arm).toInt(), center.toInt())
                        g.drawOval((center - 2).toInt(), (center - 2).toInt(), 4, 4)
                    }
                    stroked(g, 1.5, Color.WHITE) {
                        g.drawLine(center.toInt(), (center - arm).toInt(), center.toInt(), (center - arm / 3).toInt())
                        g.drawLine(center.toInt(), (center + arm / 3).toInt(), center.toInt(), (center + arm).toInt())
                        g.drawLine((center - arm).toInt(), center.toInt(), (center - arm / 3).toInt(), center.toInt())
                        g.drawLine((center + arm / 3).toInt(), center.toInt(), (center + arm).toInt(), center.toInt())
                        g.drawOval((center - 2).toInt(), (center - 2).toInt(), 4, 4)
                    }
                }
                CursorGlyph.HAND -> {
                    val c = size / 2.0
                    stroked(g, 3.0, Color(0x1A, 0x1A, 0x1A)) {
                        // Четыре «пальца» и ладонь: силуэт узнаваем при 16 px.
                        g.drawRoundRect((c - extent / 2).toInt(), (c - extent / 3).toInt(), extent.toInt(), (extent * 0.7).toInt(), 6, 6)
                        for (i in 0 until 3) {
                            val x = (c - extent / 3 + i * extent / 3).toInt()
                            g.drawLine(x, (c - extent / 3).toInt(), x, (c - extent / 2).toInt())
                        }
                    }
                    stroked(g, 1.5, Color.WHITE) {
                        g.drawRoundRect((c - extent / 2).toInt(), (c - extent / 3).toInt(), extent.toInt(), (extent * 0.7).toInt(), 6, 6)
                        for (i in 0 until 3) {
                            val x = (c - extent / 3 + i * extent / 3).toInt()
                            g.drawLine(x, (c - extent / 3).toInt(), x, (c - extent / 2).toInt())
                        }
                    }
                }
                CursorGlyph.MAGNIFIER -> {
                    val lens = extent * 0.6
                    stroked(g, 3.0, Color(0x1A, 0x1A, 0x1A)) {
                        g.drawOval(inset.toInt(), inset.toInt(), lens.toInt(), lens.toInt())
                        g.drawLine(inset.toInt() + (lens * 0.75).toInt(), inset.toInt() + (lens * 0.75).toInt(), size - inset.toInt(), size - inset.toInt())
                        g.drawLine((inset + lens / 3).toInt(), (inset + lens / 2).toInt(), (inset + lens / 3).toInt(), (inset + lens / 2).toInt())
                    }
                    stroked(g, 1.5, Color.WHITE) {
                        g.drawOval(inset.toInt(), inset.toInt(), lens.toInt(), lens.toInt())
                        g.drawLine(inset.toInt() + (lens * 0.75).toInt(), inset.toInt() + (lens * 0.75).toInt(), size - inset.toInt(), size - inset.toInt())
                    }
                }
                CursorGlyph.NATIVE_RING, CursorGlyph.CROSSHAIR -> {
                    // Запасное перекрестье: используется, если инструмент не описан политикой.
                    stroked(g, 3.0, Color(0x1A, 0x1A, 0x1A)) {
                        g.drawLine(size / 2, 0, size / 2, size - 1)
                        g.drawLine(0, size / 2, size - 1, size / 2)
                    }
                    stroked(g, 1.5, Color.WHITE) {
                        g.drawLine(size / 2, 0, size / 2, size - 1)
                        g.drawLine(0, size / 2, size - 1, size / 2)
                    }
                }
            }
        } finally {
            g.dispose()
        }
        return image
    }

    private inline fun stroked(g: Graphics2D, width: Double, color: Color, draw: () -> Unit) {
        g.color = color
        g.stroke = BasicStroke(width.toFloat(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        draw()
    }

    /** Масштаб системы: 96 DPI — 1.0, 144 DPI — 1.5. Ошибки toolkit'а не ломают курсор. */
    fun dpiScale(resolution: Int = runCatching { Toolkit.getDefaultToolkit().screenResolution }.getOrDefault(96)): Float {
        if (resolution <= 0) return 1f
        return (resolution / 96f).coerceIn(1f, 4f)
    }
}

/**
 * Кэш AWT-курсоров: `createCustomCursor` на каждое движение пера — лишние аллокации на EDT,
 * а курсор нужен только при смене инструмента, диаметра, зума или DPI.
 */
internal object ToolCursors {

    private const val MAX_ENTRIES = 32
    private val cache = object : LinkedHashMap<String, java.awt.Cursor>(MAX_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, java.awt.Cursor>): Boolean =
            size > MAX_ENTRIES
    }

    /** Скрытый курсор для нативного прицела (создаётся один раз). */
    val hidden: java.awt.Cursor by lazy {
        val image = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
        runCatching {
            Toolkit.getDefaultToolkit().createCustomCursor(image, Point(0, 0), "vibetoon-hidden-cursor")
        }.getOrDefault(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.CROSSHAIR_CURSOR))
    }

    /** Курсор для спецификации: `hidden` для нативного прицела, иначе — нарисованный. */
    fun cursorFor(spec: ToolCursorSpec): java.awt.Cursor {
        if (spec.hidden) return hidden
        val key = "${spec.glyph}:${spec.sizePx}"
        synchronized(cache) { cache[key]?.let { return it } }
        val image = ToolCursorPolicy.render(spec.glyph, spec.sizePx)
        val cursor = runCatching {
            Toolkit.getDefaultToolkit().createCustomCursor(image, spec.hotspot, "vibetoon-${spec.glyph}-${spec.sizePx}")
        }.getOrDefault(
            java.awt.Cursor.getPredefinedCursor(
                when (spec.glyph) {
                    CursorGlyph.PICKER -> java.awt.Cursor.CROSSHAIR_CURSOR
                    CursorGlyph.HAND -> java.awt.Cursor.HAND_CURSOR
                    CursorGlyph.MAGNIFIER -> java.awt.Cursor.CROSSHAIR_CURSOR
                    else -> java.awt.Cursor.DEFAULT_CURSOR
                },
            ),
        )
        synchronized(cache) { cache[key] = cursor }
        return cursor
    }

    /** Сколько курсоров сейчас в кэше (диагностика и тесты). */
    internal fun cachedCount(): Int = synchronized(cache) { cache.size }

    internal fun clearCache() {
        synchronized(cache) { cache.clear() }
    }
}
