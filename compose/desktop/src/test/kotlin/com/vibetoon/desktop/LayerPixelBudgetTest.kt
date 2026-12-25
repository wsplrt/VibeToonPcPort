package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Пиксели слоёв большого PSD (Блок 2 перевода на Qt).
 *
 * На холсте 4800x7000 один слой — 134 МиБ. Раньше `putInitialLayerPixels` держал две копии
 * (base + cel первого кадра), поэтому в бюджет влезало вдвое меньше слоёв, а отказ был
 * молчаливым: слои в панели были, картинки в них — нет. Здесь проверяется, что копия одна,
 * что отказ виден в диагностике и что бюджет можно поднять явно.
 */
internal class LayerPixelBudgetTest {
    private fun layer(id: Int, name: String, width: Int, height: Int) = LayerInfo(
        id = id,
        name = name,
        x = 0,
        y = 0,
        width = width,
        height = height,
        opacity = 1f,
        isVisible = true,
        kindCode = 0,
        parentId = -1,
        blendMode = "norm",
        isClipped = false,
        hasAlphaChannel = true,
    )

    private fun model(width: Int, height: Int, budget: Long? = null): EditableSessionModel =
        EditableSessionModel(
            documentId = "psd-budget",
            canvasWidth = width,
            canvasHeight = height,
            compositeCanvas = true,
            initialLayers = listOf(
                EditableSessionModel.LayerEntry(layer(1, "Фон", width, height)),
                EditableSessionModel.LayerEntry(layer(2, "Обычный слой", width, height)),
            ),
            pixelBudgetOverride = budget,
        )

    @Test
    fun singleFrameKeepsOnePixelBufferPerLayer() {
        val session = model(64, 64)
        val bytes = ByteArray(64 * 64 * 4) { 7 }
        assertTrue(session.putInitialLayerPixels(1, bytes))
        // base и cel первого кадра делят один массив: 64x64 RGBA — это 16 384 байта, не 32 768.
        assertEquals(64L * 64L * 4L, session.workingBytesUsed())
        assertTrue(session.hasLayerPixels(1, 0))
        assertTrue(session.hasLayerPixelsAnywhere(1))
    }

    @Test
    fun secondFrameGetsItsOwnCopy() {
        val session = model(64, 64)
        val bytes = ByteArray(64 * 64 * 4) { 3 }
        assertTrue(session.putInitialLayerPixels(1, bytes))
        assertTrue(session.addBlankFrame())
        // Второй кадр — отдельный (пустой) рисунок: два буфера, а не три и не четыре.
        assertEquals(2L * 64L * 64L * 4L, session.workingBytesUsed())
    }

    @Test
    fun refusalIsVisibleInsteadOfSilent() {
        val width = 128
        val height = 128
        val oneLayer = width.toLong() * height * 4L
        // Бюджет ровно на один слой: второй обязан быть отклонён с понятной причиной.
        val session = model(width, height, budget = oneLayer)
        assertTrue(session.putInitialLayerPixels(1, ByteArray(oneLayer.toInt())))
        assertFalse(session.putInitialLayerPixels(2, ByteArray(oneLayer.toInt())))

        assertEquals(1, session.refusedPixelLayerCount)
        val reason = assertNotNull(session.lastPixelRefusal)
        assertTrue(reason.contains("Обычный слой"), reason)
        assertTrue(reason.contains("свободно"), reason)
        val summary = session.pixelLoadSummary()
        assertTrue(summary.contains("без пикселей 1"), summary)
        assertTrue(summary.contains("занято"), summary)
    }

    @Test
    fun detachedLayerBytesAreCountedOnce() {
        val session = model(32, 32)
        assertTrue(session.putInitialLayerPixels(1, ByteArray(32 * 32 * 4)))
        assertEquals(0, session.retainedDetachedBytes)
        // Удаление слоя паркует его пиксели в истории структуры. base и cel — один массив,
        // поэтому в счётчик он попадает один раз, а не дважды (иначе бюджет «съедался» вдвое).
        assertTrue(session.deleteLayer(0))
        assertEquals(32 * 32 * 4, session.retainedDetachedBytes)
    }

   @Test
    fun budgetCanBeRaisedBySystemProperty() {
        val previous = System.getProperty("vibetoon.pixelBudgetMiB")
        try {
            System.setProperty("vibetoon.pixelBudgetMiB", "12288")
            assertEquals(12288L * 1024L * 1024L, EditableSessionModel.adaptivePixelBudget())
            // Значение меньше нижней границы не уменьшает бюджет: защита от опечатки.
            System.setProperty("vibetoon.pixelBudgetMiB", "1")
            assertEquals(
                EditableSessionModel.MAX_WORKING_PIXEL_BYTES,
                EditableSessionModel.adaptivePixelBudget(),
            )
        } finally {
            if (previous == null) System.clearProperty("vibetoon.pixelBudgetMiB")
            else System.setProperty("vibetoon.pixelBudgetMiB", previous)
        }
    }
}
