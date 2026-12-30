package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Спринт 32.1: точечные регрессии ручного теста Win11 / GTX 1650.
 *
 * 1. При активном Transform / Mesh / Warp окно «полностью зависало» до выхода из инструмента.
 *    Причина — работа на EDT во время движения мыши: `LayerDeform.previewDelta` (он кладёт слой
 *    в буфер холста и растеризует его) и масштабирование полноразмерного кадра/слоя в Java2D
 *    на каждую перерисовку. Теперь превью считается на рабочем потоке (последний запрос
 *    побеждает), а AWT-слою достаются уменьшенные копии, посчитанные вне EDT.
 *
 * 2. В маленьком окне панель выбора цвета уходила за край: док инструментов не прокручивался,
 *    фиксированные секции съедали высоту, а колонка палитры получала 0 dp. Теперь док
 *    прокручивается целиком, а блок FX/символов сворачивается по порогу высоты.
 */
internal class Sprint32NonBlockingEditTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun code(name: String): String? = desktopSrc?.resolve(name)
        ?.takeIf { Files.isRegularFile(it) }
        ?.let { Files.readString(it) }
        ?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        ?.replace(Regex("//[^\\n]*"), "")

    // --- 1. живое превью не считается на EDT ------------------------------------------------

    @Test
    fun deformPreviewIsRasterizedOffEdt() {
        val preview = code("RendererPreview.kt") ?: return
        val update = preview.substringAfter("private fun updateDeformPreview(")
            .substringBefore("private data class DeformPreviewRequest")
        assertFalse(
            "LayerDeform.previewDelta(" in update,
            "растеризация превью не идёт с EDT: на 4K-слое это десятки мс на каждое движение мыши",
        )
        assertTrue(
            "deformPreviewRequest.set(" in update,
            "EDT только складывает последний запрос (последний побеждает)",
        )
        assertTrue("scheduleDeformPreview(" in update, "расчёт ставится в очередь рабочего потока")
        val schedule = preview.substringAfter("private fun scheduleDeformPreview()")
            .substringBefore("private fun overlayScaled(")
        assertTrue("worker.execute" in schedule, "превью считается на рабочем потоке")
        assertTrue("LayerDeform.previewDelta(" in schedule, "тот же вызов, что и раньше, но вне EDT")
        assertTrue(
            "deformPreviewBusy.compareAndSet(false, true)" in schedule,
            "один расчёт за раз: промежуточные кадры жеста не нужны",
        )
        assertTrue(
            "deformPreviewRequest.getAndSet(null)" in schedule,
            "пока кадр считался, пришёл более свежий жест — показывается он",
        )
    }

    @Test
    fun dragReleaseAndBakeOnlyRepaintTheOverlay() {
        val preview = checkNotNull(code("RendererPreview.kt"))
        val gesture = preview.substringAfter("private fun continueEditGesture(").substringBefore("private class EditSource")
        val bake = preview.substringAfter("internal fun bakeDeform(").substringBefore("private fun strokeBarrier(")
        for (body in listOf(gesture, bake)) {
            assertFalse("readLayerPixels(" in body)
            assertFalse("refreshComposite(" in body)
            assertFalse("requestEditCompose(" in body)
            assertTrue("requestEditOverlay()" in body)
        }
        assertTrue("source.rgba = after" in bake && "val before = source.rgba" in bake)
        val frame = preview.substringAfter("private fun requestFrame()").substringBefore("busySinceNanos =")
        assertTrue("editComposeRetry.start()" in frame)
        assertTrue(frame.indexOf("editComposeRequested = false") > frame.indexOf("ResizeSmoothing.Action.DEFER"))
        val hover = preview.substringAfter("override fun mouseMoved(").substringBefore("override fun mouseExited(")
        assertTrue("requestEditOverlay()" in hover)
        val publish = preview.substringAfter("private fun scheduleDeformPreview()").substringBefore("private fun overlayScaled(")
        assertTrue("request.epoch != previewEpoch" in publish)
        assertTrue("requestEditOverlay()" in publish.substringAfter("deformPreviewImage = image", ""))
        val fallback = preview.substringAfter("private fun paintDeformLayerFallback(")
        assertTrue("bounds.offsetX, bounds.offsetY, deformLayerWidth, deformLayerHeight" in fallback)
    }

    @Test
    fun editModeDrawsScaledCachesBuiltOffEdt() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue("private fun overlayScaled(" in preview, "копия под AWT-слой считается на воркере")
        assertTrue(
            "internal const val EDIT_BASE_MAX_WIDTH = 1600" in preview,
            "предел ширины копии кадра зафиксирован",
        )
        assertTrue(
            "internal const val DEFORM_SOURCE_MAX_WIDTH = 1600" in preview,
            "предел ширины копии слоя зафиксирован",
        )
        val paint = preview.substringAfter("private fun paintPreview(")
        assertTrue(
            "val image = if (editTool != null && !presentMode) (editBaseImage ?: frame) else frame" in paint,
            "в режиме правки AWT рисует уменьшенный кадр, а не 4K",
        )
        assertTrue(
            "previewScreenBrushRadius(" in paint && "fullImage.width" in paint,
            "радиус прицела считается по полному кадру, а не по уменьшенной копии",
        )
        val fallback = preview.substringAfter("private fun paintDeformLayerFallback(")
            .substringBefore("private fun paintEditOverlay(")
        assertTrue(
            "deformSourcePreview ?: deformSource" in fallback,
            "слой рисуется из уменьшенной копии (полный буфер — только запасной путь)",
        )
        val source = preview.substringAfter("private fun refreshDeformSource()")
            .substringBefore("private fun clearDeformPreview()")
        assertTrue("overlayScaled(image, DEFORM_SOURCE_MAX_WIDTH)" in source, "копия слоя считается на воркере")
        val bake = preview.substringAfter("internal fun bakeDeform(")
            .substringBefore("private fun strokeBarrier(")
        assertTrue("overlayScaled(bakedImage, DEFORM_SOURCE_MAX_WIDTH)" in bake, "после запекания копия тоже на воркере")
    }

    @Test
    fun noOpExitOnlyRemovesOverlay() {
        assertFalse(EditModePolicy.needsCompositeOnExit(-1, true))
        assertFalse(EditModePolicy.needsCompositeOnExit(0, false))
        assertTrue(EditModePolicy.needsCompositeOnExit(0, true))
        val preview = checkNotNull(code("RendererPreview.kt"))
        val exit = preview.substringAfter("private fun handDeformLayerBackToComposite(")
            .substringBefore("private fun clearDeformPreview()")
        assertTrue("EditModePolicy.needsCompositeOnExit(restoreLayer, rebindPresent)" in exit)
        assertTrue(exit.indexOf("if (!rebuild)") in 0 until exit.indexOf("refreshComposite("))
        assertFalse("readLayerPixels(" in exit)
    }

    @Test
    fun awtFrameKeepsPremultipliedBytesAndNeverReusesPlaybackSnapshots() {
        val rgba = java.nio.ByteBuffer.allocateDirect(4)
        rgba.putInt(0, 0x40102080)
        val view = directFrameImage(rgba, 1, 1)
        assertTrue(view.isAlphaPremultiplied)
        assertTrue(view.colorModel.componentSize.contentEquals(intArrayOf(8, 8, 8, 8)))
        assertEquals(0x40102080, rgba.duplicate().order(java.nio.ByteOrder.BIG_ENDIAN).getInt(0))
        val frames = AwtFrameBuffer()
        val first = frames.update(rgba, 1, 1, false)
        val retained = frames.update(rgba, 1, 1, true)
        val second = frames.update(rgba, 1, 1, false)
        assertTrue(first !== second)
        assertEquals(0x80401020.toInt(), (first.raster.dataBuffer as java.awt.image.DataBufferInt).data[0])
        rgba.putInt(0, 0)
        assertTrue(first === frames.update(rgba, 1, 1, false))
        assertEquals(0, first.getRGB(0, 0))
        assertEquals(0x80401020.toInt(), (retained.raster.dataBuffer as java.awt.image.DataBufferInt).data[0])
    }

    @Test
    fun overlayBufferIsBoundedPremultipliedAndClearedBetweenFrames() {
        val buffer = EditOverlayBuffer()
        val first = buffer.render(4096, 3072) { g ->
            g.color = java.awt.Color(255, 0, 0, 128)
            g.fillRect(0, 0, 32, 32)
        }
        assertEquals(1024, buffer.width)
        assertEquals(768, buffer.height)
        assertTrue(first.isDirect)
        assertEquals(0x80800000.toInt(), first.getInt(0))
        val second = buffer.render(4096, 3072) {}
        assertTrue(first === second)
        assertEquals(0, second.getInt(0))
        val portrait = buffer.render(600, 2400) {}
        assertTrue(first === portrait)
        assertEquals(256, buffer.width)
        assertEquals(1024, buffer.height)
    }

    @Test
    fun toolExitReturnsCompositeOnceAndDropsCaches() {
        val preview = code("RendererPreview.kt") ?: return
        assertEquals(
            3,
            Regex("handDeformLayerBackToComposite").findAll(preview).count(),
            "транзакция выхода объявлена один раз и вызывается из двух мест (инструмент, документ)",
        )
        val exit = preview.substringAfter("private fun handDeformLayerBackToComposite(")
            .substringBefore("private fun clearDeformPreview()")
        assertTrue("editBaseImage = null" in exit, "копия кадра не переживает выход из правки")
        assertTrue("deformSourcePreview = null" in exit, "копия слоя не переживает выход из правки")
        val hidden = exit.indexOf("deformHiddenLayerId = -1")
        val reapply = exit.indexOf("reapplySceneForDeform(")
        val composite = exit.indexOf("refreshComposite(\"выход из режима правки\")")
        assertTrue(hidden in 0 until reapply && reapply < composite, "порядок слой → композит → кадр сохранён")
        assertTrue(
            composite == exit.lastIndexOf("refreshComposite("),
            "на выходе ровно один пересчёт композита, без двойного запроса кадра",
        )
    }

    // --- 2. док инструментов в маленьком окне ------------------------------------------------

    @Test
    fun toolDockScrollsSoPaletteStaysReachable() {
        val box = code("StudioToolBox.kt") ?: return
        assertTrue(
            "BoxWithConstraints(modifier.fillMaxSize().background(StudioPalette.Panel))" in box,
            "док знает свой размер и умеет сворачиваться по порогу",
        )
        val scrolls = Regex("verticalScroll\\(rememberScrollState\\(\\)\\)").findAll(box).count()
        assertEquals(1, scrolls, "прокручивается весь док, вложенных прокруток нет")
        assertTrue(
            "Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()))" in box,
            "прокрутка висит на корневой колонке дока",
        )
        assertTrue(
            "Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())" !in box,
            "у колонки палитры больше нет weight внутри scroll (иначе она получала 0 dp)",
        )
        assertTrue(
            "Modifier.fillMaxWidth().padding(8.dp)," in box,
            "палитра — обычная колонка внутри прокрутки",
        )
    }

    @Test
    fun compactThresholdCollapsesExtrasButKeepsPalette() {
        val box = code("StudioToolBox.kt") ?: return
        assertTrue("val compact = maxHeight < COMPACT_DOCK_HEIGHT" in box, "порог сворачивания по высоте дока")
        assertTrue("if (!compact || extrasOpen) {" in box, "FX/символы сворачиваются в низком окне")
        assertTrue(
            "StudioChip(if (extrasOpen) \"свернуть\" else \"развернуть\"" in box,
            "свёрнутый блок можно развернуть кнопкой",
        )
        assertTrue(
            "PALETTE" in box && "AdvancedColorSelector(" in box,
            "палитра и выбор цвета остаются в доке при любом размере окна",
        )
        assertEquals(520f, COMPACT_DOCK_HEIGHT.value, "порог сворачивания — 520 dp")
    }
}
