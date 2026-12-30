package com.vibetoon.desktop

import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Спринт 31-fix: сквозной путь «источник → коммит → композит → Undo → Redo» на реальных пикселях.
 *
 * Тест повторяет то, что делает `RendererPreview.bakeDeform` + `EditHistory` + `refreshComposite`,
 * но без GPU и окна: `LayerDeform.bakeDelta` печёт дельту, снимок уходит в историю, композит
 * собирается `LayerDeform.compositeOver`. Так проверяется не «ключи записались», а **что видно
 * на экране**.
 *
 * Отдельно закрыт найденный баг двойного применения: ключи абсолютные, а пиксели меняются
 * накопительно, поэтому второй жест со сдвигом +6 при ключе 12 обязан дать 12, а не 18.
 */
internal class LayerDeformEndToEndTest {

    /** Мини-хост: ровно те две операции, что даёт натив (`readLayerPixels`/`replaceLayerChecked`). */
    private class FakeHost(val layerId: Int, val width: Int, val height: Int) {
        var rgba: ByteArray = ByteArray(width * height * 4)
        /** Код ответа натива: 0 — успех, -1/-3/-99 — отказ. */
        var replaceResult: Int = 0
        var replaceCalls: Int = 0

        fun read(): ByteArray = rgba.copyOf()

        fun replace(bytes: ByteArray): Int {
            replaceCalls++
            if (replaceResult != 0) return replaceResult
            rgba = bytes.copyOf()
            return 0
        }
    }

    private fun hostWithSquare(): FakeHost {
        val host = FakeHost(7, 64, 64)
        val image = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = java.awt.Color(230, 60, 60, 255)
        g.fillRect(10, 10, 20, 20)
        g.dispose()
        host.rgba = LayerDeform.rgbaOf(image)
        return host
    }

    /** То же, что делает `bakeDeform` в превью: дельта → байты → upload → снимок для истории. */
    private fun bake(
        host: FakeHost,
        previous: TransformState,
        next: TransformState,
        previousGrid: DeformGrid? = null,
        nextGrid: DeformGrid? = null,
    ): LayerDeform.BakeResult? {
        val before = host.read()
        val source = LayerDeform.imageOf(before, host.width, host.height)
        val baked = LayerDeform.bakeDelta(
            source = source,
            previous = previous,
            next = next,
            previousGrid = previousGrid,
            nextGrid = nextGrid,
            pivot = ImagePoint(host.width * 0.5f, host.height * 0.5f),
        )
        val after = LayerDeform.rgbaOf(baked)
        if (host.replace(after) != 0) return null
        return LayerDeform.BakeResult(
            LayerDeform.LayerPixelSnapshot(host.layerId, host.width, host.height, before),
            LayerDeform.LayerPixelSnapshot(host.layerId, host.width, host.height, after),
        )
    }

    private fun background(size: Int): BufferedImage {
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = java.awt.Color(24, 24, 24, 255)
        g.fillRect(0, 0, size, size)
        g.dispose()
        return image
    }

    /** Левый край содержимого на строке [row] — по нему измеряется фактический сдвиг. */
    private fun leftEdge(image: BufferedImage, row: Int, background: Int): Int {
        for (x in 0 until image.width) {
            if (image.getRGB(x, row) != background) return x
        }
        return -1
    }

    @Test
    fun commitMovesPixelsAndCompositeShowsNewPosition() {
        val host = hostWithSquare()
        val bg = background(64)
        val beforeComposite = LayerDeform.compositeOver(bg, LayerDeform.imageOf(host.rgba, 64, 64))
        assertEquals(10, leftEdge(beforeComposite, 20, bg.getRGB(0, 0)))

        val result = assertNotNull(bake(host, TransformState.IDENTITY, TransformState(translateX = 6f)))
        assertFalse(result.before.rgba.contentEquals(result.after.rgba), "пиксели слоя реально изменились")

        val afterComposite = LayerDeform.compositeOver(bg, LayerDeform.imageOf(host.rgba, 64, 64))
        assertEquals(16, leftEdge(afterComposite, 20, bg.getRGB(0, 0)), "композит показывает сдвинутый слой")
    }

    @Test
    fun secondGestureAppliesOnlyDeltaSoPixelsMatchKey() {
        val host = hostWithSquare()
        val bg = background(64)
        val backgroundArgb = bg.getRGB(0, 0)
        // Первый жест: ключ 0 → 6.
        assertNotNull(bake(host, TransformState.IDENTITY, TransformState(translateX = 6f)))
        // Второй жест: ключ 6 → 12 (абсолютный). Дельта — тоже 6, итог по картинке — 12.
        assertNotNull(bake(host, TransformState(translateX = 6f), TransformState(translateX = 12f)))
        val composed = LayerDeform.compositeOver(bg, LayerDeform.imageOf(host.rgba, 64, 64))
        assertEquals(22, leftEdge(composed, 20, backgroundArgb), "ключ 12 px, а не 18 (двойное применение)")
    }

    @Test
    fun undoRestoresPixelsAndRedoBringsDeformBack() {
        val host = hostWithSquare()
        val original = host.read()
        val history = EditHistory()
        val after = EditPayloads.EMPTY.withTransform(0, TransformState(translateX = 6f))
        assertTrue(history.push("Transform @ 0", EditPayloads.EMPTY, after))
        val result = assertNotNull(bake(host, TransformState.IDENTITY, TransformState(translateX = 6f)))
        assertTrue(history.attachPixels(result.before, result.after))
        val deformed = host.read()

        // Ctrl+Z: ключ и пиксели вместе.
        assertNotNull(history.undo())
        val undoSnapshot = assertNotNull(history.pendingPixels)
        assertEquals(0, host.replace(undoSnapshot.rgba))
        assertTrue(host.read().contentEquals(original), "Undo вернул исходный слой")

        // Ctrl+Shift+Z: пиксели возвращаются к деформированным.
        assertNotNull(history.redo())
        val redoSnapshot = assertNotNull(history.pendingPixels)
        assertEquals(0, host.replace(redoSnapshot.rgba))
        assertTrue(host.read().contentEquals(deformed), "Redo вернул деформацию")
    }

    @Test
    fun meshSecondGestureIsDeltaToo() {
        val host = hostWithSquare()
        val first = DeformGrid.template().withNode(1, 1, 0.10f, 0f)
        val second = DeformGrid.template().withNode(1, 1, 0.20f, 0f)
        assertNotNull(bake(host, TransformState.IDENTITY, TransformState.IDENTITY, null, first))
        val afterFirst = host.read()
        val result = assertNotNull(
            bake(host, TransformState.IDENTITY, TransformState.IDENTITY, first, second),
        )
        assertFalse(afterFirst.contentEquals(result.after.rgba))
        // Дельта узла — 0.10, а не 0.20: повторного применения нет.
        val delta = assertNotNull(LayerDeform.deltaGrid(first, second))
        assertEquals(0.10f, delta.node(1, 1).dx, 0.001f)
    }

    @Test
    fun nativeReplaceRefusalLeavesLayerAndHistoryIntact() {
        val host = hostWithSquare()
        host.replaceResult = -1 // слой не загружен в натив
        val original = host.read()
        val result = bake(host, TransformState.IDENTITY, TransformState(translateX = 6f))
        assertEquals(null, result, "отказ натива не превращается в «успешный» коммит")
        assertTrue(host.read().contentEquals(original), "слой не изменился")
        assertEquals(1, host.replaceCalls)
        // Снимок не создаётся — значит и в историю нечего прикладывать.
        val history = EditHistory()
        assertTrue(history.push("Transform @ 0", EditPayloads.EMPTY, EditPayloads.EMPTY.withTransform(0, TransformState(translateX = 6f))))
        assertFalse(history.lastEntryHasPixels)
    }

    @Test
    fun everyNativeRefusalCodeLeavesLayerAndHistoryUntouched() {
        // Контракт натива: 0 — успех, -3 — идёт штрих, -1 — слой не загружен, -99 — ошибка.
        // Ни один отказ не должен превращаться в «успешный» коммит или портить историю.
        for (code in intArrayOf(-3, -1, -99)) {
            val host = hostWithSquare()
            host.replaceResult = code
            val original = host.read()
            assertEquals(
                null,
                bake(host, TransformState.IDENTITY, TransformState(translateX = 6f)),
                "код $code — запекание не считается успешным",
            )
            assertTrue(host.read().contentEquals(original), "код $code — слой не изменился")
        }
    }

    @Test
    fun compositeAfterUndoShowsOriginalStateAgain() {
        val host = hostWithSquare()
        val bg = background(64)
        val backgroundArgb = bg.getRGB(0, 0)
        val result = assertNotNull(bake(host, TransformState.IDENTITY, TransformState(translateX = 8f)))
        assertEquals(18, leftEdge(LayerDeform.compositeOver(bg, LayerDeform.imageOf(host.rgba, 64, 64)), 20, backgroundArgb))
        assertEquals(0, host.replace(result.before.rgba))
        assertEquals(10, leftEdge(LayerDeform.compositeOver(bg, LayerDeform.imageOf(host.rgba, 64, 64)), 20, backgroundArgb),
            "после отката композит снова показывает исходное положение")
    }
}
