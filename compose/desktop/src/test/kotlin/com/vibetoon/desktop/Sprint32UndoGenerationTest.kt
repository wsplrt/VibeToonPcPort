package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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

    /** Нативные исходники: путь зависит от того, из какого каталога запущен тест. */
    private val nativeSrc: Path? = sequenceOf(
        Path.of("../app/src/main/cpp/desktop"),
        Path.of("app/src/main/cpp/desktop"),
        Path.of("compose/app/src/main/cpp/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun native(name: String): String? = nativeSrc?.resolve(name)
        ?.takeIf { Files.isRegularFile(it) }
        ?.let { Files.readString(it) }
        ?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        ?.replace(Regex("//[^\\n]*"), "")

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

    // --- 3. барьер штриха (Krita: барьерная блокировка) ---------------------------------------

    @Test
    fun strokeBarrierRunsBeforeStrokeRestoreAndReplaceRetry() {
        val preview = code("RendererPreview.kt") ?: return
        val undoPath = preview.substringAfter("is EditableSessionModel.EditAction.Stroke ->", "")
            .substringBefore("is EditableSessionModel.EditAction.ToggleVisibility")
        val barrier = undoPath.indexOf("strokeBarrier(\"undo/redo слоя")
        val restore = undoPath.indexOf("NativeSmoke.restoreLayerStrokePatch(")
        assertTrue(barrier >= 0, "undo штриха ставит барьер активного штриха")
        assertTrue(barrier < restore, "барьер идёт до восстановления патча, а не после отказа натива")
        assertTrue(
            "if (last.first == -3 && strokeBarrier(\"замена пикселей слоя" in preview,
            "повтор после -3 сначала фиксирует залипший штрих",
        )
        assertTrue(
            "external fun flushStrokeBarrier(host: Long): Boolean" in (code("NativeSmoke.kt") ?: ""),
            "JNI-вход барьера объявлен в NativeSmoke",
        )
    }

    @Test
    fun nativeBarrierReleasesStrokeBeforeLayerChange() {
        val host = native("DesktopRenderHost.cpp") ?: return
        assertTrue(
            "bool DesktopRenderHost::flushStrokeBarrier(std::string& error)" in host,
            "барьер штриха реализован в нативном хосте",
        )
        val replace = host.substringAfter("int DesktopRenderHost::replaceLayerChecked", "")
            .substringBefore("int64_t DesktopRenderHost::layerGeneration")
        // Живой штрих нельзя фиксировать под пером: контракт `-3` (смоук `PenHostSmoke`)
        // остаётся, а барьер ставит вызывающая сторона перед повтором.
        assertTrue("return -3;" in replace, "замена во время штриха по-прежнему отвечает -3")
        assertTrue("flushStrokeBarrier(" !in replace, "барьер не трогает живой штрих под пером")
        val restore = host.substringAfter("bool DesktopRenderHost::restoreLayerStrokePatch", "")
            .substringBefore("const unsigned char* DesktopRenderHost::frameData")
        assertTrue("flushStrokeBarrier(barrierError)" in restore, "undo/redo фиксирует незакрытый штрих")
        assertTrue(
            "strokeActive_ || generation == 0" in restore,
            "проверка поколения текстуры осталась: старый патч по-прежнему отвергается",
        )
        val bridge = native("DesktopBridge.cpp") ?: return
        assertTrue(
            "Java_com_vibetoon_desktop_NativeSmoke_flushStrokeBarrier" in bridge,
            "барьер доступен из JVM",
        )
        assertTrue(
            "if (result == -3) return -3;" in bridge,
            "-3 остаётся контрактом возврата, а не исключением",
        )
    }

    // --- 4. полный цикл: штрих -> деформация -> Ctrl+Z -> Ctrl+Shift+Z -> штрих ----------------

    private fun patch(fill: Int) = StrokePatchHistory.Patch(0, 0, 2, 2, ByteArray(2 * 2 * 4) { fill.toByte() })

    @Test
    fun fullCycleStrokeDeformUndoRedoThenStrokeAgain() {
        val model = EditableSessionModel.starter(16, 16)
        val layerId = model.layers.first().info.id
        val history = EditHistory()

        // 1. Штрих кистью: запись в штриховую историю.
        assertTrue(model.recordStroke(layerId, patch(0x00), patch(0xFF)))
        assertEquals(1, model.strokeUndoDepth)

        // 2. Transform/Mesh/Warp: пиксели заменены целиком, снимок «до/после» уходит в историю ключей.
        val before = model.layerPixelsForFrame(layerId)!!.copyOf()
        val deformed = ByteArray(before.size) { 0x40 }
        assertTrue(model.replaceActiveLayerPixels(layerId, deformed))
        assertEquals(1, model.dropStrokeHistoryForLayer(layerId), "патч старого изображения снят")
        assertEquals(0, model.strokeUndoDepth, "старый штрих не остаётся в очереди с чужим поколением")
        val snapshotBefore = LayerDeform.LayerPixelSnapshot(layerId, 16, 16, before)
        val snapshotAfter = LayerDeform.LayerPixelSnapshot(layerId, 16, 16, deformed.copyOf())
        assertTrue(history.push("Transform", byteArrayOf(1), byteArrayOf(2)))
        assertTrue(history.attachPixels(snapshotBefore, snapshotAfter))

        // 3. Ctrl+Z: возвращаются пиксели «до», модель получает те же байты.
        assertNotNull(history.undo())
        val undone = assertNotNull(history.pendingPixels)
        assertEquals(layerId, undone.layerId)
        assertTrue(undone.rgba.contentEquals(before), "отмена возвращает исходные пиксели")
        assertTrue(model.replaceActiveLayerPixels(layerId, undone.rgba.copyOf()))
        assertTrue(model.layerPixelsForFrame(layerId)!!.contentEquals(before), "модель отдаёт пиксели «до»")

        // 4. Ctrl+Shift+Z: возвращаются пиксели «после».
        assertNotNull(history.redo())
        val redone = assertNotNull(history.pendingPixels)
        assertTrue(redone.rgba.contentEquals(deformed))
        assertTrue(model.replaceActiveLayerPixels(layerId, redone.rgba.copyOf()))
        assertTrue(model.layerPixelsForFrame(layerId)!!.contentEquals(deformed), "модель отдаёт пиксели «после»")

        // 5. Повторный штрих по деформированному слою: штриховая история снова живая,
        //    отмена и повтор идут без «Stale texture generation» (модель не знает старых патчей).
        assertTrue(model.recordStroke(layerId, patch(0x10), patch(0x20)))
        assertEquals(1, model.strokeUndoDepth)
        assertNotNull(model.undoEdit())
        assertEquals(1, model.strokeRedoDepth)
        assertNotNull(model.redoEdit())
        assertEquals(1, model.strokeUndoDepth)
    }

    @Test
    fun deformExitOrderIsLockedInOnePlace() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue(
            "private fun handDeformLayerBackToComposite(path: String, rebindPresent: Boolean)" in preview,
            "выход из Transform/Mesh/Warp — одна транзакция на все пути",
        )
        val tool = preview.substringAfter("internal fun setEditTool", "").substringBefore("internal fun resetForNewDocument")
        assertTrue(
            "handDeformLayerBackToComposite(\"выход из инструмента\", rebindPresent = true)" in tool,
            "кнопка инструмента идёт через транзакцию выхода",
        )
        val reset = preview.substringAfter("internal fun resetForNewDocument", "")
        assertTrue(
            "handDeformLayerBackToComposite(\"новый документ\", rebindPresent = false)" in reset,
            "открытие файла идёт через ту же транзакцию",
        )
    }

    @Test
    fun texturesLoadOnlyOnRenderWorker() {
        val preview = code("RendererPreview.kt") ?: return
        val sync = preview.substringAfter("private fun syncSessionToHost", "")
            .substringBefore("wanted")
        assertTrue(
            "check(!SwingUtilities.isEventDispatchThread())" in sync,
            "загрузка текстур запрещена на EDT: сторож ловит регрессию лагов сразу",
        )
        val tool = preview.substringAfter("internal fun setEditTool", "").substringBefore("internal fun resetForNewDocument")
        assertFalse("syncSessionToHost(" in tool, "смена инструмента не грузит текстуры на EDT")
    }

    @Test
    fun splashIsNotPushedToRenderFrames() {
        val preview = code("RendererPreview.kt") ?: return
        // Пока стартовый экран висит, кадры не заказываются: иначе окно конкурирует за GPU.
        assertTrue("if (startScreenCovered) return" in preview, "стартовый экран приостанавливает кадры")
        assertTrue(
            "fun setStartScreenCovered(" in preview && "startScreenCovered = covered" in preview,
            "состояние стартового экрана переключается одним входом",
        )
    }
}
