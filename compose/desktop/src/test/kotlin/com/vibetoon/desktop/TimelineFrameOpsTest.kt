package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Быстрые операции с кадрами таймлайна (sprint 23).
 *
 * Политика ключевых кадров проверяется как чистая функция, а операции модели — на живом
 * `EditableSessionModel`: очистка слоя кадра обязана отменяться **побайтово**, а переход по
 * ключам — не писать в историю таймлайна и не трогать пиксели.
 */
internal class TimelineFrameOpsTest {

    private fun solidPatch(x: Int, y: Int, w: Int, h: Int, r: Int, g: Int, b: Int, a: Int): StrokePatchHistory.Patch =
        StrokePatchHistory.Patch(
            x, y, w, h,
            ByteArray(w * h * 4).also { rgba ->
                for (i in rgba.indices step 4) {
                    rgba[i] = r.toByte()
                    rgba[i + 1] = g.toByte()
                    rgba[i + 2] = b.toByte()
                    rgba[i + 3] = a.toByte()
                }
            },
        )

    private fun paint(model: EditableSessionModel, layerId: Int) {
        assertTrue(
            model.recordStroke(
                layerId,
                solidPatch(0, 0, 4, 4, 0, 0, 0, 0),
                solidPatch(0, 0, 4, 4, 255, 0, 0, 255),
            ),
            "штрих по слою $layerId",
        )
    }

    // --- Политика ключевых кадров ---

    @Test
    fun keyframeIndicesAreSortedDistinctAndBounded() {
        assertEquals(emptyList(), TimelineFrameOps.keyframeIndices(listOf(0, 1), 0), "нет кадров — нет ключей")
        assertEquals(listOf(0), TimelineFrameOps.keyframeIndices(emptyList(), 1), "кадр 0 — всегда ключ")
        assertEquals(
            listOf(0, 1, 3),
            TimelineFrameOps.keyframeIndices(listOf(3, 1, 1, 0, 3, 99, -2), 4),
            "дубликаты и выход за таймлайн отбрасываются",
        )
        assertEquals(
            listOf(2),
            TimelineFrameOps.keyframeIndices(listOf(2), 5, includeFirst = false),
            "без includeFirst ключом считается только реальный старт cel'а",
        )
    }

    @Test
    fun nextKeyWalksForwardBackwardAndWrapsOnlyWhenAsked() {
        val keys = listOf(0, 2, 5)
        assertEquals(2, TimelineFrameOps.nextKey(keys, 0, +1), "вперёд — ближайший следующий ключ")
        assertEquals(5, TimelineFrameOps.nextKey(keys, 3, +1), "с середины cel'а — следующий ключ")
        assertNull(TimelineFrameOps.nextKey(keys, 5, +1), "за последним ключом без wrap — никуда")
        assertEquals(0, TimelineFrameOps.nextKey(keys, 5, +1, wrap = true), "с wrap — к первому ключу")
        assertEquals(2, TimelineFrameOps.nextKey(keys, 5, -1), "назад — ближайший предыдущий ключ")
        assertNull(TimelineFrameOps.nextKey(keys, 0, -1), "перед первым ключом без wrap — никуда")
        assertEquals(5, TimelineFrameOps.nextKey(keys, 0, -1, wrap = true), "с wrap — к последнему ключу")
        assertNull(
            TimelineFrameOps.nextKey(listOf(2), 2, +1, wrap = true),
            "единственный ключ — переходить некуда, wrap не выдумывает цель",
        )
        assertNull(TimelineFrameOps.nextKey(emptyList(), 0, +1, wrap = true))
        assertNull(TimelineFrameOps.nextKey(keys, 0, 0), "нулевое направление не двигает")
    }

    @Test
    fun availabilityMatrixMatchesTheTimelineState() {
        assertTrue(TimelineFrameOps.canRun(TimelineFrameOp.DUPLICATE, 3, true, true))
        assertTrue(TimelineFrameOps.canRun(TimelineFrameOp.INSERT_EMPTY, 1, false, false), "слой не нужен — кадр пустой")
        assertFalse(
            TimelineFrameOps.canRun(TimelineFrameOp.DUPLICATE, EditableSessionModel.MAX_FRAMES, true, true),
            "упёрлись в предел кадров",
        )
        assertFalse(TimelineFrameOps.canRun(TimelineFrameOp.CLEAR_LAYER, 3, false, true), "нужен выбранный слой")
        assertFalse(TimelineFrameOps.canRun(TimelineFrameOp.CLEAR_LAYER, 3, true, false), "стирать нечего")
        assertTrue(TimelineFrameOps.canRun(TimelineFrameOp.CLEAR_LAYER, 3, true, true))
        assertFalse(TimelineFrameOps.canRun(TimelineFrameOp.NEXT_KEY, 1, true, true), "один кадр — переходов нет")
        assertTrue(TimelineFrameOps.canRun(TimelineFrameOp.PREV_KEY, 2, true, true))
        // Операции знают, structural они или навигация: по этому флагу панель решает,
        // перезагружать ли текстуры слоёв после действия.
        assertEquals(
            setOf("DUPLICATE", "INSERT_EMPTY", "CLEAR_LAYER"),
            TimelineFrameOp.entries.filter { it.structural }.map { it.name }.toSet(),
            "структурные правки — те, что пишут историю",
        )
        assertEquals(
            setOf("NEXT_KEY", "PREV_KEY"),
            TimelineFrameOp.entries.filterNot { it.structural }.map { it.name }.toSet(),
            "переходы по ключам историю не трогают",
        )
        assertTrue(TimelineFrameOp.NEXT_KEY.label.isNotBlank() && TimelineFrameOp.CLEAR_LAYER.label.isNotBlank())
    }

    // --- Модель: очистка слоя кадра ---

    @Test
    fun clearActiveCelIsByteExactThroughUndoAndRedo() {
        val model = EditableSessionModel.starter(16, 16)
        paint(model, 1)
        val before = assertNotNull(model.layerPixelsForFrame(1, 0), "у слоя есть пиксели").copyOf()
        assertTrue(before.any { it != 0.toByte() }, "перед очисткой кадр не пустой")
        assertTrue(model.celHasArt(1, 0))

        assertTrue(model.clearActiveCel(1), "очистка рисунка кадра")
        assertFalse(model.celHasArt(1, 0), "после очистки рисунка нет")
        assertTrue(assertNotNull(model.layerPixelsForFrame(1, 0)).all { it == 0.toByte() }, "пиксели стёрты")
        // Cel остаётся на месте: экспозиция и наличие рисунка на кадре не изменились.
        assertEquals(1, model.celExposure(1, 0), "очистка не удаляет cel")
        assertTrue(model.hasLayerPixels(1, 0), "cel по-прежнему занимает кадр")

        assertFalse(model.clearActiveCel(1), "стирать пустой cel — не операция (и не запись истории)")

        assertTrue(model.undoTimeline(), "undo очистки")
        assertContentEquals(before, model.layerPixelsForFrame(1, 0), "undo возвращает те же байты")
        assertTrue(model.celHasArt(1, 0))

        assertTrue(model.redoTimeline(), "redo очистки")
        assertTrue(assertNotNull(model.layerPixelsForFrame(1, 0)).all { it == 0.toByte() })
    }

    @Test
    fun clearActiveCelRejectsUnknownOrEmptyLayers() {
        val model = EditableSessionModel.starter(16, 16)
        assertFalse(model.clearActiveCel(999), "неизвестный слой")
        assertFalse(model.clearActiveCel(1), "стартовый cel пустой — стирать нечего")
        paint(model, 1)
        // Кадр 1 существует, но cel'а слоя 1 там нет — очищать нечего.
        assertTrue(model.addBlankFrame())
        assertTrue(model.deleteCel(1, 1))
        assertFalse(model.clearActiveCel(1), "на этом кадре у слоя нет cel'а")
    }

    // --- Модель: переход по ключевым кадрам ---

    @Test
    fun keyframeNavigationMovesWithoutTouchingHistoryOrPixels() {
        val model = EditableSessionModel.starter(16, 16)
        paint(model, 1)
        assertTrue(model.addBlankFrame())          // кадр 1
        assertTrue(model.addBlankFrame())          // кадр 2
        paint(model, 1)                            // рисунок и на кадре 2
        // У слоя 1 нет cel'а на кадре 1: ключи его дорожки — {0, 2}.
        assertTrue(model.deleteCel(1, 1))
        assertEquals(listOf(0, 2), model.keyframeIndices(1), "ключи дорожки слоя")
        // Дорожка «все слои»: у слоя 2 cel'ы есть на каждом кадре (стартовые пиксели + addBlankFrame).
        assertEquals(listOf(0, 1, 2), model.keyframeIndices())

        assertTrue(model.seekFrame(0))
        val pixelsBefore = assertNotNull(model.layerPixelsForFrame(1, 0)).copyOf()

        assertTrue(model.stepKeyframe(1, wrap = false, layerId = 1), "вперёд к ключу")
        assertEquals(2, model.activeFramePosition)
        assertFalse(model.stepKeyframe(1, wrap = false, layerId = 1), "дальше ключей нет")
        assertTrue(model.stepKeyframe(-1, wrap = false, layerId = 1), "назад к ключу")
        assertEquals(0, model.activeFramePosition)
        assertTrue(model.stepKeyframe(-1, wrap = true, layerId = 1), "с края — по кругу к последнему ключу")
        assertEquals(2, model.activeFramePosition)

        // Навигация ничего не испортила: пиксели кадра 0 те же, а история по-прежнему
        // отменяет удаление cel'а (значит переходов в ней нет).
        assertContentEquals(pixelsBefore, model.layerPixelsForFrame(1, 0))
        assertTrue(model.undoTimeline(), "undo относится к правке кадров, а не к переходам")
        assertTrue(model.hasLayerPixels(1, 1), "удалённый cel вернулся — история не съедена навигацией")
    }

    @Test
    fun keyframeNavigationNeedsMoreThanOneFrame() {
        val model = EditableSessionModel.starter(16, 16)
        assertEquals(1, model.frameCount)
        assertFalse(model.stepKeyframe(1), "один кадр — переходить некуда")
    }
}
