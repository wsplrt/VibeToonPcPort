package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Спринт 29: исходные проверки архитектуры и «карты заимствований».
 *
 * UI-композиция и GPU в unit-тестах недоступны, поэтому проверяется **источник** (тем же приёмом,
 * что в sprint 24–28). Комментарии снимаются там, где проверяется код, и **не** снимаются там, где
 * проверяется карта заимствований: требование спринта — явно указывать в коде, какой файл
 * мобильного VibeToon откуда взят.
 */
internal class Sprint29SourceTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun raw(name: String): String? =
        desktopSrc?.resolve(name)?.takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) }

    private fun code(name: String): String? =
        raw(name)?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")?.replace(Regex("//[^\\n]*"), "")

    @Test
    fun timelineHasExactlyOneSlotAndNoSecondKeyStrip() {
        val dock = code("StudioTimelineDock.kt") ?: return
        assertTrue("TimelineSlotPlan.of(" in dock, "слот таймлайна считается планом, а не двумя флагами")
        assertTrue("KeyframeSlotPanel(" in dock, "панель ключей занимает место в слоте")
        assertTrue("slotPlan.frameByFrameVisible" in dock, "панель кадров включается планом слота")
        // Полоса ключей и панель-строка инструментов больше не отдельные треки дока.
        assertFalse("TimelineKeyStrip(" in dock, "полоса ключей больше не висит отдельным треком над сеткой")
        assertFalse("StudioEditKeysPanel(" in dock, "служебные кнопки правки кадра убраны из дока")
        assertFalse("curvesTab" in dock, "третьего состояния «вкладка Curves» больше нет")
        assertFalse("StudioEditKeys.kt" in (desktopSrc?.toFile()?.list()?.joinToString(",") ?: ""), "файл панели-заглушки удалён")
        // Ключи и навигация идут через чистые модели блока 1.
        assertTrue("KeyTrackLayout." in code("StudioTimelineSlot.kt").orEmpty(), "дорожка ключей считает раскладку моделью")
        assertTrue("TimeRuler." in code("StudioTimelineSlot.kt").orEmpty(), "шкала времени считается моделью")
    }

    @Test
    fun threeEditToolsLiveInTheMainToolPanelWithHotkeysAndCursors() {
        val toolBox = code("StudioToolBox.kt") ?: return
        assertTrue("EditToolRackPanel(" in toolBox, "три инструмента встроены в основную панель инструментов")
        val rack = code("EditToolRack.kt") ?: return
        val rackRaw = raw("EditToolRack.kt") ?: return
        assertTrue("TRANSFORM(" in rack && "MESH(" in rack && "WARP(" in rack, "три отдельных инструмента")
        assertTrue("EditToolSlot.entries" in rack, "панель рисует все три инструмента")
        assertTrue("EditToolCursors.cursor(" in rack, "курсор инструмента — через общую политику")
        assertTrue("WARP_LATTICE_STEPS = 4" in rack, "шаблон Warp канонного размера 4×4")
        assertTrue(
            "DeformAutoKey.kt" in rackRaw && "WarpMath.kt" in rackRaw && "MeshMath.kt" in rackRaw &&
                "DeformBrush.kt" in rackRaw,
            "карта заимствований в коде: Mesh/Warp/авто-ключи/кисть деформации",
        )
        val main = code("Main.kt") ?: return
        for (key in listOf("VK_V", "VK_G", "VK_F", "VK_X", "VK_R")) {
            assertTrue("KeyEvent.$key ->" in main, "хоткей $key привязан к инструменту правки")
        }
        assertTrue("EditToolRack.escape(editTool)" in main, "Esc сбрасывает инструмент правки")
        assertTrue("EditToolRack.toggle(" in main, "кнопки и хоткеи идут через один переход")
        assertTrue("pivot = selection.bounds?.let { TransformPivotPolicy.pivotOf(" in main, "опорная точка приходит в сцену правки")
        assertTrue("WarpInfluence.defaultRadiusPx(" in main, "радиус влияния Warp — из канонной формулы")
        assertTrue("DeformAutoKeyPolicy.key(" in main, "авто-ключи деформации подключены к коммиту")
        val preview = code("RendererPreview.kt") ?: return
        assertTrue("overlay.pivot" in preview, "маркер опорной точки рисуется на холсте")
    }

    @Test
    fun warpToolCommitsWholeGridWithRadiusInfluence() {
        val gesture = code("EditGesture.kt") ?: return
        assertTrue("warpRadiusPx" in gesture, "у сцены правки есть радиус влияния")
        assertTrue("WarpInfluence.apply(" in gesture, "жест Warp применяет деформацию по радиусу")
        assertTrue("EditPipeline.commitGrid(" in gesture, "Warp коммитит всю сетку, а не один узел")
        assertTrue("TransformPivotPolicy.bake(" in gesture, "поворот вокруг опоры запекается в сдвиг")
        val pipeline = code("EditTools.kt") ?: return
        assertTrue("fun commitGrid(" in pipeline, "конвейер умеет писать сетку целиком")
        assertTrue("val frame: Int = 0" in pipeline, "шаг помнит кадр для авто-ключей")
        val influence = raw("WarpInfluence.kt") ?: return
        assertTrue("DeformBrush.kt" in influence, "формула спада ссылается на канон")
        assertTrue("MAX_SHIFT = 1000f" in influence, "ограничение сдвига канонное")
        val autoKey = raw("DeformAutoKeyPolicy.kt") ?: return
        assertTrue("DeformAutoKey.kt" in autoKey, "правила ключей ссылаются на канон")
        assertTrue("baselineAtZero" in autoKey, "правило «исходная форма на кадре 0» реализовано")
    }

    @Test
    fun curveControlIsSingleAndOverlaySharesTheSameMath() {
        val modes = code("StudioTimelineModes.kt") ?: return
        val modesRaw = raw("StudioTimelineModes.kt") ?: return
        assertTrue("CurveProfileControl(" in modes, "в настройках таймлайна один контрол кривой")
        assertFalse(
            "for (preset in CurvePreset.entries)" in modes,
            "пяти кнопок профиля больше нет — выбор идёт через один контрол",
        )
        assertFalse("CurvePreview(" in modes, "отдельной миниатюры сбоку больше нет")
        val control = raw("CurveProfileControl.kt") ?: return
        assertTrue("CurveMath.bezierEase" in control, "миниатюра считается тем же CurveMath, что оверлей")
        assertTrue("CurveEditor.kt" in control || "CurveMath.kt" in control, "карта заимствований контрола кривой")
        assertTrue("CurveProfileControl(" in modesRaw, "оверлей и контрол читают один profile из настроек")
    }

    @Test
    fun editModeResetFixIsWiredIntoPreviewAndUi() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue("resetForNewDocument(" in preview, "смена документа сбрасывает состояние правки")
        assertTrue(
            preview.contains("resetForNewDocument(EditSessionResetPlan.FOR_NEW_DOCUMENT)"),
            "новый проект использует план полного сброса",
        )
        assertTrue(
            preview.contains("EditSessionResetPlan.forOpenedDocument()"),
            "открытие файла не обнуляет ключи из sidecar",
        )
        assertTrue("EditModePolicy.shouldCompose(" in preview, "CPU-кадр в режиме правки троттлится")
        assertTrue("EditModePolicy.usePresentPath(" in preview, "present-путь управляется одной политикой")
        assertTrue("attachPresentNow(" in preview, "выход из режима возвращает swapchain сразу")
        assertTrue("onEditToolReset" in preview, "превью сообщает UI о сбросе инструмента")
        val main = code("Main.kt") ?: return
        assertTrue("target.onEditToolReset = {" in main, "UI выключает инструмент при смене документа")
        assertTrue("timelineSettings = TimelineSettings()" in main, "новый проект не наследует ключи старого")
        assertTrue("editPayloads = EditPayloads.EMPTY" in main, "новый проект не наследует payloads старого")
        assertTrue("editToolsEnabled = !drawingOnly" in main, "в чистом рисовании инструменты правки выключены")
        val policy = raw("EditSessionReset.kt") ?: return
        assertTrue("EDIT_COMPOSE_MIN_INTERVAL_MS" in policy, "интервал пересчёта кадра задан явно")
        assertTrue("FOR_NEW_DOCUMENT" in policy && "forOpenedDocument" in policy, "два плана сброса")
    }

    @Test
    fun timelineTopBarIsAdaptiveAndScrollable() {
        val dock = code("StudioTimelineDock.kt") ?: return
        assertTrue("AdaptiveHeader.layout(maxWidth.value)" in dock, "раскладка верхней панели зависит от ширины")
        assertTrue("HeaderScrollHint(" in dock, "виден индикатор прокрутки")
        assertTrue("horizontalScroll(rememberScrollState())" in dock, "строка настроек прокручивается по горизонтали")
        assertTrue("HeaderItemId.CELS" in dock && "HeaderItemId.KEYS" in dock, "переключатель слота использует адаптивные подписи")
        val header = code("AdaptiveHeader.kt") ?: return
        assertTrue("PLAY(0" in header || "PLAY(" in header, "у элементов есть приоритет")
        assertTrue("COMPACT_WIDTH_DP" in header, "порог компактных подписей явный")
        val slot = raw("TimelineSlot.kt") ?: return
        assertTrue("TimelineModes.kt" in slot, "слоты ссылаются на канон режимов таймлайна")
        assertTrue("MIN_PANEL_HEIGHT_DP" in slot, "нижняя граница высоты слота зафиксирована")
    }
}
