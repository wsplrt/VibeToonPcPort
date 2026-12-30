package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Контрактные проверки sprint 27 (по исходникам).
 *
 * Композицию, COM и D3D11 в unit-тестах не поднять, поэтому проверяется **источник** — тот же
 * приём, что в sprint 24–26, с обязательным снятием комментариев (иначе KDoc ловит сам себя).
 * Проверяются ровно те инварианты, которые легко сломать незаметно: единый путь к диалогам,
 * нулевая работа кальки при её выключении и курсоры новых инструментов.
 */
internal class Sprint27SourceTest {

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

    private fun allDesktopFiles(): List<Pair<String, String>> =
        desktopSrc?.let { root -> Files.walk(root).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }
                .map { it.fileName.toString() to (code(it) ?: "") }
                .toList()
        } } ?: emptyList()

    @Test
    fun allFileDialogsGoThroughTheWrapper() {
        val files = allDesktopFiles()
        if (files.isEmpty()) return
        val offenders = files.filter { (name, text) ->
            name != "SystemFileDialogs.kt" && "JFileChooser(" in text
        }.map { it.first }
        assertTrue(offenders.isEmpty(), "прямой JFileChooser остался в: $offenders")
        // Обёртка обязана уметь фолбэк и нативный путь — иначе замена бессмысленна.
        val wrapper = desktopFile("SystemFileDialogs.kt") ?: return
        assertTrue("JFileChooser(" in wrapper, "фолбэк на Swing остаётся")
        assertTrue("NativeFileDialog" in wrapper, "основной путь — нативный диалог")
        assertTrue("FileDialogOutcome.FAILED" in wrapper, "сбой нативного диалога различим")
    }

    @Test
    fun nativeDialogIsComBasedAndLinkedIntoTheBuild() {
        val bridge = code(cppSrc?.resolve("jni/FileDialogBridge.cpp")) ?: return
        assertTrue("Java_com_vibetoon_desktop_NativeFileDialogJni_show" in bridge, "JNI-символ совпадает с Kotlin")
        assertTrue("catch (...)" in bridge, "исключение в мосте не должно ломать приложение")
        val win32 = code(cppSrc?.resolve("desktop/FileDialogWin32.cpp")) ?: return
        assertTrue("CLSID_FileOpenDialog" in win32, "открытие — IFileOpenDialog")
        assertTrue("CLSID_FileSaveDialog" in win32, "сохранение — IFileSaveDialog")
        assertTrue("FOS_PICKFOLDERS" in win32, "выбор папки — тот же современный диалог")
        assertTrue("CoInitializeEx" in win32, "COM инициализируется на время вызова")
        assertTrue("RPC_E_CHANGED_MODE" in win32 || "usable()" in win32, "MTA-поток уходит в фолбэк")
        val cmake = code(cppSrc?.resolve("CMakeLists.txt")) ?: return
        assertTrue("desktop/FileDialogWin32.cpp" in cmake, "COM-модуль собран")
        assertTrue("jni/FileDialogBridge.cpp" in cmake, "JNI-мост собран")
        assertTrue("FileDialogPolicyTest" in cmake, "политика диалогов проверяется тестом")
        assertTrue("ole32" in cmake && "shell32" in cmake, "COM/shell линкуются")
    }

    @Test
    fun disabledOnionSkinDoesNoWork() {
        val renderer = code(cppSrc?.resolve("render/d3d11/VibeToonRendererD3D11.cpp")) ?: return
        assertTrue(
            "if (anyOnionSlot) ++stats_.onionOverlayUpdates;" in renderer,
            "счётчик обновлений кальки растёт только при активных слотах",
        )
        assertTrue(
            "if (!onionCanvasDirty_) return true;" in renderer,
            "без изменений накладка не перерисовывается",
        )
        assertTrue(
            renderer.indexOf("if (anyOnionSlot)") < renderer.indexOf("ensureOnionCanvas(error)"),
            "текстура кальки создаётся только после проверки активных слотов",
        )
        val host = code(cppSrc?.resolve("desktop/DesktopRenderHost.cpp")) ?: return
        assertTrue("калька-обновл=%llu" in host, "телеметрия обновлений кальки публикуется")
        // Разбор строки статистики: токен читается отдельно от соседей и не съедает их.
        val line = "чужой-поток=0 без-Undo=0 калька-вывод=0 калька-обновл=0 калька-полных=0 frame=1 us"
        assertEquals(0L, RenderStatsTokens.long(line, "калька-обновл"))
        assertEquals(0L, RenderStatsTokens.long(line, "калька-вывод"))
        val warmed = "калька-вывод=12 калька-обновл=7 калька-полных=5"
        assertEquals(7L, RenderStatsTokens.long(warmed, "калька-обновл"))
        assertEquals(12L, RenderStatsTokens.long(warmed, "калька-вывод"))
        // Kotlin обязан обновлять счётчик из строки статистики.
        val preview = desktopFile("RendererPreview.kt") ?: return
        assertTrue("onionOverlayUpdates" in preview, "поле счётчика есть в превью")
        assertTrue("\"калька-обновл\"" in preview, "токен разбирается из статистики")
        assertTrue(
            "onionSettings.enabled && onionPlan.isNotEmpty()" in preview,
            "при выключенной кальке кадры соседей даже не строятся",
        )
    }

    @Test
    fun editToolsHaveCursorsAndKeyBindings() {
        assertEquals(EditTool.entries.size, EditTool.entries.map { it.glyph }.toSet().size + 1,
            "у инструментов правки разные курсоры (кроме пары Mesh/Warp с общим узлом)")
        for (tool in EditTool.entries) {
            val spec = EditToolCursors.spec(tool)
            assertFalse(spec.hidden, "${tool.label}: курсор не должен исчезать")
            assertTrue(spec.sizePx in ToolCursorPolicy.MIN_SIZE_PX..ToolCursorPolicy.MAX_SIZE_PX)
        }
        assertEquals(KeyKind.TRANSFORM, EditTool.MOVE.keyKind)
        assertEquals(KeyKind.MESH, EditTool.MESH.keyKind)
        assertEquals(KeyKind.WARP, EditTool.WARP.keyKind)
        assertEquals(null, EditTool.SELECT_RECT.keyKind)
        // Инструменты правки не подменяют набор кистей (формат сессий не менялся).
        assertTrue(EditTool.entries.none { it.label in StudioTool.entries.map { tool -> tool.label } })
    }

    @Test
    fun dockExposesTransformMeshWarpKeys() {
        val dock = desktopFile("StudioTimelineDock.kt") ?: return
        // Sprint 29: кнопки-заглушки панели заменены настоящими инструментами в основной панели
        // (`EditToolRack` в `StudioToolBox`); проверяем именно новое место.
        val toolBox = desktopFile("StudioToolBox.kt") ?: return
        assertTrue("EditToolRackPanel(" in toolBox, "инструменты правки встроены в основную панель")
        assertTrue("payloads: EditPayloads" in dock, "данные ключей приходят в док")
        assertTrue("onPayloads" in dock, "правка уходит обратно в состояние проекта")
        val main = desktopFile("Main.kt") ?: return
        // Sprint 31 добавил в тот же вызов FX и символы: проверяем сам факт записи ключей
        // вместе с проектом, а не точный список аргументов.
        assertTrue("TimelineSettingsStore.write(path, timelineSettings, editPayloads" in main,
            "sidecar пишется вместе с данными ключей")
        assertTrue("TimelineSettingsStore.readFile(" in main, "при открытии читаются и данные ключей")
        assertTrue("EditableSessionModel.KeyChange(" in main, "история правок живёт в состоянии проекта")
    }
}
