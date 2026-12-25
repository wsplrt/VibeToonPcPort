package com.vibetoon.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/**
 * Реальные иконки студии: один набор SVG-ассетов (`resources/assets/tabler`) на всё приложение.
 *
 * Раньше было две разные «иконки инструмента»: колесо-пирог рисовало настоящие tabler-svg, а
 * левая панель — синтетические векторные глифы, собранные из линий прямо в Canvas. Из-за этого
 * один и тот же инструмент выглядел по-разному в двух местах, а глифы «плыли» по толщине штриха
 * и плохо читались на тёмной теме. Теперь источник один: [assetFor] отдаёт путь к тому же svg,
 * что стоит в секторе колеса, а [icon]/[bitmap] растрируют и перекрашивают его одинаково.
 *
 * Растеризация: иконка рисуется через Skia с запасом 3x, обрезается по непрозрачным пикселям и
 * вписывается в квадрат нужного размера по центру (tabler-иконки имеют поля 24x24, без обрезки
 * они прижимались к углу и казались «съехавшими»). Перекраска — по альфа-маске: цвет задаёт
 * панель, поэтому контраст на тёмной теме такой же, как у подписи под иконкой.
 *
 * Кэш ограничен: одна и та же иконка в одном размере и цвете растрируется ровно один раз, но
 * карта не растёт бесконечно (DPI/состояния дают единицы комбинаций).
 */
/** Сколько записей держим: 7 инструментов × состояния × 2–3 размера с запасом. */
private const val ICON_CACHE_ENTRIES = 96

internal object StudioIcons {

    /** SVG инструмента левой панели — тот же ассет, что у соответствующего сектора колеса. */
    fun assetFor(tool: StudioTool): String = when (tool) {
        StudioTool.BRUSH -> "assets/tabler/brush.svg"
        StudioTool.MARKER -> "assets/tabler/marker.svg"
        // Смоук — «растирание пальцем»: в наборе tabler это hand-finger.
        StudioTool.SMUDGE -> "assets/tabler/hand-finger.svg"
        StudioTool.ERASER -> "assets/tabler/eraser.svg"
        StudioTool.EYEDROPPER -> "assets/tabler/eyedropper.svg"
        // Панорамирование — классическая «ладонь» (pan tool).
        StudioTool.HAND -> "assets/tabler/hand-stop.svg"
        StudioTool.ZOOM -> "assets/tabler/zoom-in.svg"
    }

    /** Есть ли ассет в classpath (используется тестом полноты набора). */
    fun assetExists(path: String): Boolean =
        runCatching { StudioIcons::class.java.getResourceAsStream("/$path") != null }.getOrDefault(false)

    /**
     * Перекрашенная иконка для Java2D (колесо-пирог).
     *
     * @param rgb цвет обводки без альфы; [active] выбирает светлый/приглушённый оттенок панели.
     */
    fun icon(path: String, sizePx: Int, active: Boolean): BufferedImage? {
        val rgb = if (active) ACTIVE_RGB else IDLE_RGB
        return icon(path, sizePx, rgb)
    }

    /**
     * Перекрашенная иконка в заданный цвет (`0xRRGGBB`).
     *
     * Смещения нет: колесо-пирог рисует глиф ровно в центре сектора.
     */
    fun icon(path: String, sizePx: Int, rgb: Int): BufferedImage? = icon(path, sizePx, rgb, 0)

    /** То же самое со сдвигом вниз на [offsetY] px (левая панель, см. [toolGlyphOffsetPx]). */
    fun icon(path: String, sizePx: Int, rgb: Int, offsetY: Int): BufferedImage? =
        tinted.getOrPut(CacheKey(path, sizePx, rgb, offsetY)) {
            val mono = mono.getOrPut(CacheKey(path, sizePx, 0, offsetY)) { rasterize(path, sizePx, offsetY) }
            mono?.let { paint(it, rgb) }
        }

    /**
     * Та же иконка как [ImageBitmap] для Compose (левая панель инструментов).
     *
     * [offsetY] — небольшой вертикальный сдвиг внутри слота: приёмка sprint22 показала, что
     * глиф, поставленный строго по центру квадрата, в плитке инструмента читается чуть выше
     * подписи. Сдвиг считается от размера ([toolGlyphOffsetPx]) и не выходит за нижний край:
     * вписывание уменьшает рабочую высоту на величину сдвига.
     */
    fun bitmap(path: String, sizePx: Int, argb: Int, offsetY: Int = 0): ImageBitmap? =
        bitmaps.getOrPut(CacheKey(path, sizePx, argb, offsetY)) {
            icon(path, sizePx, argb and 0xFFFFFF, offsetY)?.toComposeImageBitmap()
        }

    /**
     * Вертикальный сдвиг иконки инструмента в левой панели, px.
     *
     * Доля от размера (а не константа в px), чтобы при DPI 125/150/200 % сдвиг оставался тем
     * же визуально: ~1 px при 20 dp, 2 px при 40 px растра. Ограничен четвертью слота, чтобы
     * глиф физически не мог уехать под нижний край.
     */
    fun toolGlyphOffsetPx(sizePx: Int): Int =
        kotlin.math.round(sizePx * TOOL_GLYPH_DROP).toInt().coerceIn(0, (sizePx / 4).coerceAtLeast(0))

    /** Сбрасывает кэши: нужно тестам и смене масштаба экрана. */
    fun clearCaches() {
        mono.clear()
        tinted.clear()
        bitmaps.clear()
    }

    private const val IDLE_RGB = 0x9A9A9A
    private const val ACTIVE_RGB = 0xF3F3F3

    private data class CacheKey(val path: String, val sizePx: Int, val rgb: Int, val offsetY: Int = 0)

    private val mono = BoundedCache<CacheKey, BufferedImage?>()
    private val tinted = BoundedCache<CacheKey, BufferedImage?>()
    private val bitmaps = BoundedCache<CacheKey, ImageBitmap?>()

    private class BoundedCache<K, V> : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean =
            size > ICON_CACHE_ENTRIES
    }

    /** Перекраска по альфа-маске: цвет иконки задаёт тема, форма остаётся ассетной. */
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

    private fun rasterize(path: String, sizePx: Int, offsetY: Int = 0): BufferedImage? = runCatching {
        val stream = StudioIcons::class.java.getResourceAsStream("/$path") ?: return null
        val bytes = stream.use { it.readBytes() }
        val renderSize = (sizePx * 3).coerceAtLeast(24)
        val dom = org.jetbrains.skia.svg.SVGDOM(org.jetbrains.skia.Data.makeFromBytes(bytes))
        // В skiko размер контейнера svg задаётся точкой (ширина, высота).
        dom.setContainerSize(org.jetbrains.skia.Point(renderSize.toFloat(), renderSize.toFloat()))
        val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(renderSize, renderSize)
        surface.canvas.clear(0x00000000)
        dom.render(surface.canvas)
        val data = surface.makeImageSnapshot().encodeToData() ?: return null
        val image = ImageIO.read(java.io.ByteArrayInputStream(data.bytes)) ?: return null
        surface.close()
        normalize(image, sizePx, offsetY)
    }.getOrNull()

    /**
     * Обрезает прозрачные поля и вписывает содержимое в квадрат [sizePx] по центру.
     *
     * @param offsetY сдвиг вниз внутри квадрата (0 — строго по центру, как в колесе). Рабочая
     * высота уменьшается на величину сдвига, поэтому нижний край глифа никогда не обрезается,
     * а горизонтальное центрирование остаётся точным при любом значении.
     */
    internal fun normalize(source: BufferedImage, sizePx: Int, offsetY: Int = 0): BufferedImage {
        var minX = source.width
        var minY = source.height
        var maxX = -1
        var maxY = -1
        for (y in 0 until source.height) {
            for (x in 0 until source.width) {
                if (((source.getRGB(x, y) ushr 24) and 0xFF) <= 8) continue
                if (x < minX) minX = x
                if (y < minY) minY = y
                if (x > maxX) maxX = x
                if (y > maxY) maxY = y
            }
        }
        val out = BufferedImage(sizePx, sizePx, BufferedImage.TYPE_INT_ARGB)
        if (maxX < minX || maxY < minY) return out
        val boxW = maxX - minX + 1
        val boxH = maxY - minY + 1
        // Сдвиг вниз уменьшает рабочую высоту: вписывание остаётся внутри квадрата.
        val drop = offsetY.coerceIn(0, sizePx / 4)
        val usable = (sizePx - drop).coerceAtLeast(1)
        val fit = minOf(sizePx.toDouble() / boxW, usable.toDouble() / boxH) * ICON_FIT
        val drawW = (boxW * fit).toInt().coerceAtLeast(1)
        val drawH = (boxH * fit).toInt().coerceAtLeast(1)
        val left = (sizePx - drawW) / 2
        val top = ((sizePx - drawH) / 2 + drop).coerceIn(0, (sizePx - drawH).coerceAtLeast(0))
        val g = out.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(
                source,
                left, top, left + drawW, top + drawH,
                minX, minY, maxX + 1, maxY + 1,
                null,
            )
        } finally {
            g.dispose()
        }
        return out
    }

    /** Небольшой воздух вокруг иконки: 24x24 tabler-глиф не должен липнуть к краю плитки. */
    internal const val ICON_FIT = 0.94

    /**
     * Насколько ниже центра рисуется иконка инструмента в левой панели (доля от размера).
     *
     * 0.05 → ~1 px при 20 dp и 2 px при 40 px: этого достаточно, чтобы глиф встал на
     * оптическую линию плитки с подписью, и мало, чтобы сдвиг читался как «съехавшая» иконка.
     */
    internal const val TOOL_GLYPH_DROP = 0.05
}
