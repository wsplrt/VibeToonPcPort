package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Спринт 32-fix: регрессии ручного теста на Win11/GTX 1650.
 *
 * 1. `Ctrl+Z` после деформации падал:
 *    `Layer error: Stroke history failed: IllegalStateException: Stale texture generation or active stroke`
 *    и превью умирало (`Layer preview unavailable`). Причина: `replaceLayerChecked` выдаёт слою новое
 *    поколение текстуры, а `uploadedLayerGenerations` и штриховая история оставались на старом —
 *    первый же Ctrl+Z присылал в натив старое поколение, JNI бросал исключение, общий `catch`
 *    вызывал `publishRendererFailure` (мёртвое превью и «навсегда занятая» история).
 * 2. Начальное окно снова лагало: полноразмерные копии холста (`canvasOf`) делались на EDT при
 *    входе в инструмент, после запекания и при отмене жеста.
 *
 * Здесь проверяется и контракт по исходникам, и живая модель: после замены пикселей модель отдаёт
 * новые пиксели, а штриховые записи этого слоя сняты, поэтому `Ctrl+Z` идёт в историю ключей.
 */
internal class Sprint32UndoGenerationTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun code(name: String): String? = desktopSrc?.resolve(name)
        ?.takeIf { Files.isRegularFile(it) }
        ?.let { Files.readString(it) }
        ?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        ?.replace(Regex("//[^\\n]*"), "")

    // --- 1. поколение текстуры и штриховая история -------------------------------------------

    @Test
    fun layerReplacementRefreshesTextureGenerationAndModel() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue(
            "private fun noteLayerPixelsReplaced(" in preview,
            "после замены пикселей есть единственное место, где синхронизируются кэш, модель и история",
        )
        assertTrue(
            "uploadedLayerGenerations[layerId] = generation" in preview,
            "кэш поколений узнаёт новое поколение: иначе Ctrl+Z пришлёт старое",
        )
        assertTrue(
            "NativeSmoke.layerGeneration(host, layerId)" in preview,
            "поколение читается у натива, а не угадывается",
        )
        assertTrue(
            "model?.replaceActiveLayerPixels(layerId, bytes.copyOf())" in preview,
            "модель получает те же пиксели: иначе следующий sync вернёт картинку «до деформации»",
        )
        assertTrue(
            "model?.dropStrokeHistoryForLayer(layerId)" in preview,
            "патчи старого изображения снимаются вместе со старым поколением",
        )
    }

    @Test
    fun staleStrokeRestoreIsLocalFailureNotDeadPreview() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue(
            "runCatching {" in preview && "NativeSmoke.restoreLayerStrokePatch(" in preview,
            "восстановление штриха ловится локально",
        )
        assertTrue(
            "штрих не восстановлен (" in preview,
            "отказ виден в журнале с причиной натива",
        )
        val restoreBlock = preview.substringAfter("NativeSmoke.restoreLayerStrokePatch(", "")
            .substringBefore("applySceneConfiguration(model)")
        assertFalse(
            "publishRendererFailure" in restoreBlock,
            "устаревшее поколение не должно убивать превью через publishRendererFailure",
        )
    }

    @Test
    fun strokeThenDeformThenUndoKeepsModelConsistent() {
        val model = EditableSessionModel.starter(16, 16)
        val layerId = model.layers.first().info.id
        val before = StrokePatchHistory.Patch(0, 0, 2, 2, ByteArray(2 * 2 * 4))
        val after = StrokePatchHistory.Patch(0, 0, 2, 2, ByteArray(2 * 2 * 4) { 0xFF.toByte() })
        assertTrue(model.recordStroke(layerId, before, after), "штрих записан в историю")
        assertEquals(1, model.strokeUndoDepth)

        // Деформация заменила слой целиком: модель получает новые пиксели.
        val deformed = ByteArray(16 * 16 * 4) { 0x40 }
        assertTrue(model.replaceActiveLayerPixels(layerId, deformed), "пиксели модели обновлены")
        val current = model.layerPixelsForFrame(layerId)
        assertTrue(current != null && current.contentEquals(deformed), "модель отдаёт деформированный слой")

        // Патч описывает старое изображение и старое поколение — снимаем его.
        assertEquals(1, model.dropStrokeHistoryForLayer(layerId), "штриховая запись слоя снята")
        assertEquals(0, model.strokeUndoDepth, "штриховая отмена недоступна — Ctrl+Z идёт в историю ключей")
        assertNull(model.undoEdit(), "отменять по штрихам больше нечего (никаких Stale generation)")

        // Записи другого слоя не тронуты.
        val otherId = model.layers[1].info.id
        assertTrue(model.recordStroke(otherId, before, after))
        assertEquals(1, model.strokeUndoDepth)
        assertEquals(0, model.dropStrokeHistoryForLayer(layerId), "чужой слой остаётся в истории")
        assertEquals(1, model.strokeUndoDepth)
    }

    @Test
    fun restoredPixelsDoNotOutliveRejectionPath() {
        // replaceActiveLayerPixels обязан отвергать чужой размер, не ломая бюджет и историю.
        val model = EditableSessionModel.starter(16, 16)
        val layerId = model.layers.first().info.id
        assertFalse(model.replaceActiveLayerPixels(layerId, ByteArray(16 * 16 * 4 - 4)), "размер проверяется")
        assertFalse(model.replaceActiveLayerPixels(-5, ByteArray(16 * 16 * 4)), "чужой слой отвергнут")
        assertEquals(0, model.dropStrokeHistoryForLayer(layerId))
    }

    // --- 2. EDT: без полноразмерных копий -----------------------------------------------------

    @Test
    fun edtPathsDoNotAllocateFullCanvasCopies() {
        val preview = code("RendererPreview.kt") ?: return
        assertFalse(
            "canvasOf(" in preview,
            "в превью нет полноразмерных копий холста на EDT (лаги стартового окна и драга)",
        )
        assertTrue(
            "private fun paintDeformLayerFallback(" in preview,
            "слой рисуется по своей рамке без копии",
        )
        val deform = code("LayerDeform.kt") ?: return
        assertTrue("fun canvasOf(" in deform, "копия холста осталась только в математике растеризации")
    }

    @Test
    fun splashIsNotPushedToRenderFrames() {
        val preview = code("RendererPreview.kt") ?: return
        // Пока стартовый экран висит, кадры не заказываются: иначе окно конкурирует за GPU.
        assertTrue("if (startScreenCovered) return" in preview, "стартовый экран приостанавливает кадры")
        assertTrue(
            "internal fun setStartScreenCovered(" in preview && "startScreenCovered = covered" in preview,
            "состояние стартового экрана переключается одним входом",
        )
    }
}
