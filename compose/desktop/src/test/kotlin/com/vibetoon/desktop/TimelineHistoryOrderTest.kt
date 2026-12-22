package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Порядок отмены между штрихами и таймлайном (Блок 2 перевода на Qt).
 *
 * Две истории (штрихи и кадры) должны вести себя как одна: отменяется то действие, которое
 * пользователь сделал последним, а новая правка обнуляет повтор в обеих историях. До этих
 * правок повтор таймлайна оставался живым после нового штриха и возвращал кадры «как было»,
 * затирая только что нарисованное, — правка исчезала без сообщения.
 */
internal class TimelineHistoryOrderTest {
    private fun solidPatch(x: Int, y: Int, w: Int, h: Int, r: Int, g: Int, b: Int, a: Int): StrokePatchHistory.Patch {
        val bytes = ByteArray(w * h * 4)
        for (i in 0 until w * h) {
            bytes[i * 4] = r.toByte()
            bytes[i * 4 + 1] = g.toByte()
            bytes[i * 4 + 2] = b.toByte()
            bytes[i * 4 + 3] = a.toByte()
        }
        return StrokePatchHistory.Patch(x, y, w, h, bytes)
    }

    @Test
    fun undoFollowsTheOrderTheArtistActuallyWorkedIn() {
        val model = EditableSessionModel.starter(16, 16)
        assertTrue(model.recordStroke(1, solidPatch(0, 0, 2, 2, 0, 0, 0, 0), solidPatch(0, 0, 2, 2, 255, 0, 0, 255)))
        assertTrue(model.addBlankFrame())
        assertTrue(model.recordStroke(1, solidPatch(2, 2, 2, 2, 0, 0, 0, 0), solidPatch(2, 2, 2, 2, 0, 255, 0, 255)))

        // Последнее действие — штрих на втором кадре, значит первым отменяется он.
        assertEquals(HistoryTarget.STROKES, model.nextUndoTarget())
        assertEquals(255, (model.renderExportFrame(1).getRGB(2, 2) ushr 8) and 255)
        assertTrue(model.undoEdit() != null)
        assertEquals(0, (model.renderExportFrame(1).getRGB(2, 2) ushr 8) and 255)

        // Дальше — добавление кадра (таймлайн), затем штрих на первом кадре.
        assertEquals(HistoryTarget.TIMELINE, model.nextUndoTarget())
        assertTrue(model.undoTimeline())
        assertEquals(1, model.frameCount)
        assertEquals(HistoryTarget.STROKES, model.nextUndoTarget())
        assertTrue(model.undoEdit() != null)
        assertEquals(0, (model.renderExportFrame(0).getRGB(0, 0) ushr 24) and 255)
        assertNull(model.nextUndoTarget())
    }

    @Test
    fun newStrokeInvalidatesTimelineRedo() {
        val model = EditableSessionModel.starter(16, 16)
        assertTrue(model.addBlankFrame())
        assertTrue(model.undoTimeline())
        assertEquals(0, model.timelineUndoDepth)
        assertEquals(1, model.timelineRedoDepth)

        assertTrue(model.recordStroke(1, solidPatch(1, 1, 2, 2, 0, 0, 0, 0), solidPatch(1, 1, 2, 2, 0, 0, 255, 255)))
        // Повтор кадра больше не может вернуть «как было» и стереть новый штрих.
        assertEquals(0, model.timelineRedoDepth)
        assertNull(model.nextRedoTarget())
        assertFalse(model.redoTimeline())
        assertEquals(1, model.frameCount)
        assertEquals(255, (model.renderExportFrame(0).getRGB(1, 1) ushr 24) and 255)
    }

    @Test
    fun newTimelineActionInvalidatesStrokeRedo() {
        val model = EditableSessionModel.starter(16, 16)
        assertTrue(model.recordStroke(1, solidPatch(1, 1, 2, 2, 0, 0, 0, 0), solidPatch(1, 1, 2, 2, 200, 0, 0, 255)))
        assertTrue(model.undoEdit() != null)
        assertEquals(1, model.strokeRedoDepth)

        assertTrue(model.addBlankFrame())
        assertEquals(0, model.strokeRedoDepth)
        assertNull(model.nextRedoTarget())
    }

    @Test
    fun timelineHistoryDoesNotSnapshotPixelsOfALargeCanvas() {
        // 2048x2048 на два слоя — больше 32 МиБ: прежний deep-copy снимок в этот лимит не
        // влезал, и `pushTimelineUndo` стирал историю таймлайна целиком. Теперь снимок держит
        // ссылки, а не копии, поэтому история переживает и такой холст.
        val model = EditableSessionModel.starter(2048, 2048)
        assertTrue(model.addBlankFrame())
        assertEquals(1, model.timelineUndoDepth)
        // Снимок не выделяет пиксели: счётчик структуры маленький, удержанных пикселей нет.
        assertTrue(model.retainedTimelineBytes < 1024L * 1024L)
        assertEquals(0L, model.timelineHeldPixels())
        assertTrue(model.undoTimeline())
        assertEquals(1, model.frameCount)
    }

    @Test
    fun deletedFramePixelsAreHeldByHistoryOnlyAndComeBack() {
        val model = EditableSessionModel.starter(16, 16)
        assertTrue(model.addBlankFrame())
        // Рисуем на втором кадре и удаляем его: пиксели этого кадра остаются только в истории.
        assertTrue(model.recordStroke(1, solidPatch(5, 5, 2, 2, 0, 0, 0, 0), solidPatch(5, 5, 2, 2, 0, 255, 255, 255)))
        val liveBytes = model.workingBytesUsed()
        assertTrue(model.deleteActiveFrame())
        assertTrue(model.timelineHeldPixels() > 0L)
        assertTrue(model.workingBytesUsed() < liveBytes)

        assertTrue(model.undoTimeline())
        assertEquals(2, model.frameCount)
        assertEquals(255, (model.renderExportFrame(1).getRGB(5, 5) ushr 8) and 255)
    }

    @Test
    fun undoDiagnosticsMentionsBothHistories() {
        val model = EditableSessionModel.starter(16, 16)
        assertTrue(model.recordStroke(1, solidPatch(0, 0, 2, 2, 0, 0, 0, 0), solidPatch(0, 0, 2, 2, 1, 2, 3, 255)))
        assertTrue(model.addBlankFrame())
        val line = model.undoDiagnostics()
        assertTrue(line.contains("штрихи=1/0"), line)
        assertTrue(line.contains("таймлайн=1/0"), line)
        assertTrue(line.contains("метки="), line)
    }
}
