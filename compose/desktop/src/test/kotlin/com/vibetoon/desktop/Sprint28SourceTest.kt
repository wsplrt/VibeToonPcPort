package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Контрактные проверки sprint 28 (по исходникам).
 *
 * Композицию, AWT-жесты и GPU в unit-тестах не поднять, поэтому проверяется источник — тем же
 * приёмом, что в sprint 24–27, и обязательно со снятием комментариев (иначе KDoc ловит сам себя).
 * Здесь ровно те инварианты, которые ломаются незаметно: высота дока (холст не должен снова
 * схлопнуться в 0×0), единый путь `Ctrl+Z`, отсутствие readback в жесте и телеметрия кальки.
 */
internal class Sprint28SourceTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private val cppSrc: Path? = sequenceOf(
        Path.of("../app/src/main/cpp"),
        Path.of("compose/app/src/main/cpp"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun code(path: Path?): String? = path?.takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) }
        ?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        ?.replace(Regex("//[^\\n]*"), "")

    private fun desktopFile(name: String): String? = code(desktopSrc?.resolve(name))

    private fun cppFile(name: String): String? = code(cppSrc?.resolve(name))

    @Test
    fun gestureIsWiredIntoCanvasMousePath() {
        val preview = assertNotNull(desktopFile("RendererPreview.kt"))
        // Жест начинается/продолжается/завершается в обработчиках холста, а не только в панели.
        assertTrue(preview.contains("beginEditGesture(e)"), "нет начала жеста в mousePressed")
        assertTrue(preview.contains("continueEditGesture(e)"), "нет продолжения жеста в mouseDragged")
        assertTrue(preview.contains("finishEditGesture(e)"), "нет коммита в mouseReleased")
        // Коммит идёт через EditPipeline (единственный путь записи ключей), а не напрямую.
        assertTrue(preview.contains("onEditCommit?.invoke(step)"))
        assertFalse(preview.contains("commitTransform("), "RendererPreview не должен писать ключи сам")
    }

    @Test
    fun hotPathHasNoReadbackOrHistoryPolling() {
        val preview = assertNotNull(desktopFile("RendererPreview.kt"))
        val gesture = assertNotNull(desktopFile("EditGesture.kt"))
        // В жесте нет ни нативных вызовов, ни чтения пикселей: только математика.
        assertFalse(gesture.contains("NativeSmoke"), "жест не должен ходить в JNI")
        assertFalse(gesture.contains("readLayer"), "жест не должен читать слой")
        assertTrue(preview.contains("paintEditOverlay"), "оверлей рисуется AWT-слоем")
    }

    @Test
    fun editToolKeepsOverlayVisibleByDroppingPresent() {
        val preview = assertNotNull(desktopFile("RendererPreview.kt"))
        val setter = preview.substringAfter("internal fun setEditTool", "")
        // Sprint 29-fix: прежняя строка `presentSwapsEnabled = value == null && presentAllowed`
        // оставляла прямой вывод выключенным и после выхода из инструмента (жёлтый CPU-кадр,
        // 0.2–1.6 к/с). Теперь политика одна: инструмент приостанавливает present, выход
        // возвращает swapchain сразу.
        assertTrue(setter.contains("presentSwapsEnabled = EditModePolicy.usePresentPath("),
            "режим present управляется единой политикой правки")
        assertTrue(setter.contains("dropPresentMode("),
            "пока инструмент правки активен, прямой вывод приостанавливается — иначе оверлей не виден")
        assertTrue(setter.contains("attachPresentNow("),
            "выход из инструмента возвращает прямой вывод сразу, а не по таймеру")
    }

    @Test
    fun undoGoesThroughOneRouterForKeysAndMenus() {
        val main = assertNotNull(desktopFile("Main.kt"))
        // Горячие клавиши и пункты меню — один путь.
        assertTrue(main.contains("undoRouter.decide("), "нет маршрутизации в runHistoryCommand")
        assertTrue(main.contains("runAction(ActionId.UNDO)"), "пункт меню Undo должен идти общим путём")
        assertTrue(main.contains("runAction(ActionId.REDO)"), "пункт меню Redo должен идти общим путём")
        // Смоук-пути проверяют нативную историю напрямую — это нормально; запрещён обход
        // маршрутизатора только в UI (меню и кнопки верхней полосы).
        val menuStart = main.indexOf("val menus = listOf(")
        val menuBlock = if (menuStart >= 0) main.substring(menuStart) else ""
        assertFalse(menuBlock.contains("moveStrokeHistory"), "меню обходит маршрутизатор Undo/Redo")
        assertTrue(main.contains("undoDecisionLog.shouldLog("), "решение логируется с троттлингом")
        assertTrue(main.contains("onStrokeHistoryChanged = { undo, redo ->"), "доступность истории штрихов прокидывается")
    }

    @Test
    fun dockStaysCompactSoCanvasKeepsHeight() {
        val main = assertNotNull(desktopFile("Main.kt"))
        val dock = assertNotNull(desktopFile("StudioTimelineDock.kt"))
        // Панель правки остаётся одной невысокой строкой: рост дока отбирал высоту у холста
        // (регрессия sprint 27, кадры не заказывались вовсе).
        // Sprint 29: панель-строка заменена инструментами в основной панели, а состояние инструмента
        // по-прежнему одно (`editTool`) — проверяем связь панели и превью.
        val toolBox = assertNotNull(desktopFile("StudioToolBox.kt"))
        assertTrue("EditToolRackPanel(" in toolBox, "инструменты правки должны быть в основной панели")
        assertFalse(dock.contains(".height(84.dp)"), "высокого превью в доке быть не должно")
        // Sprint 29: файл панели-строки удалён вместе с кнопками-заглушками `Transform`/`+Mesh`/
        // `+Warp`; высота дока от этого только уменьшилась, а превью сетки рисует холст.
        assertNull(desktopFile("StudioEditKeys.kt"), "панель-строка с кнопками-заглушками удалена")
        // В окне холста остаётся вес, а док — wrap-content: значит высота дока критична.
        assertTrue(main.contains("Column(Modifier.weight(1f).fillMaxHeight())"))
    }

    @Test
    fun editSceneComesFromCurrentKeysAndSidecar() {
        assertTrue(assertNotNull(desktopFile("Main.kt")).contains("EditPipeline.gridFor("))
        // Кодек sidecar живёт в TimelineModes.kt: magic VTT1 и блок payloads (VTT2) читаются
        // одним файлом, поэтому проверяем именно его, а не обёртку-хранилище.
        val codec = assertNotNull(desktopFile("TimelineModes.kt"))
        assertTrue(codec.contains("EditPayloadsCodec"), "данные правок должны быть в sidecar")
        // Magic VTT1 = 0x56545431: в тексте он только числом, подпись `// VTT1` снимается
        // вместе с комментариями, поэтому сверяем само значение.
        assertTrue(codec.contains("0x56545431"), "обратная совместимость: старый magic на месте")
        assertTrue(assertNotNull(desktopFile("TimelineSettingsStore.kt")).contains("TimelineSettingsCodec"))
    }

    @Test
    fun onionTelemetryCountersStillExist() {
        val host = assertNotNull(cppFile("desktop/DesktopRenderHost.cpp"))
        val renderer = assertNotNull(cppFile("render/d3d11/VibeToonRendererD3D11.cpp"))
        val all = host + "\n" + renderer
        assertTrue(all.contains("калька-обновл"), "счётчик обновлений кальки пропал")
        assertTrue(all.contains("калька-вывод"), "счётчик вывода кальки пропал")
        assertTrue(all.contains("штрих-readback"))
        assertTrue(all.contains("layer-readback"))
    }

    @Test
    fun sprintNumberInWorkflowIsAtLeastTwentyEight() {
        val workflow = sequenceOf(
            Path.of("../../.github/workflows/sprint1-native.yml"),
            Path.of("../.github/workflows/sprint1-native.yml"),
            Path.of(".github/workflows/sprint1-native.yml"),
            Path.of("compose/../.github/workflows/sprint1-native.yml"),
        ).map { it.normalize() }.firstOrNull { Files.isRegularFile(it) }
        val text = assertNotNull(workflow?.let { Files.readString(it) })
        // Суффикс архива только растёт: sprint28 → sprint29 (+bugfix) → sprint30. Проверяем, что
        // номер не откатился назад и что он вообще присутствует; точное значение для текущего
        // спринта проверяет свой source-тест (`Sprint30SourceTest`).
        assertTrue(
            text.contains("VIBETOON_SPRINT: sprint32") || text.contains("VIBETOON_SPRINT: sprint31") ||
                text.contains("VIBETOON_SPRINT: sprint30") ||
                text.contains("VIBETOON_SPRINT: sprint29") || text.contains("VIBETOON_SPRINT: sprint28"),
            "суффикс архива должен называть текущий спринт (не ниже sprint28)",
        )
    }
}
