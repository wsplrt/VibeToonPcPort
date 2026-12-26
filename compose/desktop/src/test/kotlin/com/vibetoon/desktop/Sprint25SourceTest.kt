package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Исходные проверки sprint 25: кодировка консоли, вёрстка окна экспорта, ветка Space.
 *
 * Compose-композиция и нативная консоль в unit-тестах недоступны (нужны окно, GPU и Windows-
 * терминал), поэтому проверяем **источник** — так же, как [StudioLayoutSourceTest] для sprint 24.
 * Тест мягкий к окружению: если исходники не найдены (другой рабочий каталог), проверка
 * пропускается вместо ложного падения.
 */
internal class Sprint25SourceTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private val cppSrc: Path? = sequenceOf(
        Path.of("../app/src/main/cpp"),
        Path.of("compose/app/src/main/cpp"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun readDesktop(name: String): String? =
        desktopSrc?.resolve(name)?.takeIf { Files.isRegularFile(it) }?.let { stripComments(Files.readString(it)) }

    /**
     * Убирает комментарии: в KDoc этого же файла перечислены **удалённые** конструкции
     * (`Color(0xA6000000)`, `widthIn(...)`), иначе проверка «этого больше нет» ловила бы
     * собственное описание бага вместо кода.
     */
    private fun stripComments(source: String): String =
        source.replace(Regex("/\\*[\\s\\S]*?\\*/"), "").replace(Regex("//[^\\n]*"), "")

    private fun readCpp(name: String): String? =
        cppSrc?.resolve(name)?.takeIf { Files.isRegularFile(it) }?.let { stripComments(Files.readString(it)) }

    @Test
    fun consoleIsSwitchedToUtf8BeforeTheFirstLogLine() {
        val log = readDesktop("VtLog.kt") ?: return
        val install = log.substringAfter("fun install()").substringBefore("fun i(")
        assertTrue(
            "requestUtf8Console()" in install,
            "install() обязан просить нативный слой переключить консоль на UTF-8",
        )
        assertTrue(
            install.indexOf("requestUtf8Console()") < install.indexOf("installConsole("),
            "переключение кодировки должно происходить ДО создания System.err (installConsole)",
        )
        assertTrue("mirrorCharset(" in log, "решение о кодировке зеркала — отдельная проверяемая функция")
    }

    @Test
    fun nativeSideSwitchesConsoleAtLibraryLoad() {
        val bridge = readCpp("desktop/DesktopBridge.cpp") ?: return
        assertTrue("JNI_OnLoad" in bridge, "переключение кодировки должно быть в JNI_OnLoad")
        val onLoad = bridge.substringAfter("JNI_OnLoad").substringBefore("}")
        assertTrue(
            "ensureUtf8ConsoleOutput" in onLoad,
            "JNI_OnLoad обязан выставлять UTF-8 до первого вывода журнала",
        )
        assertTrue(
            "Java_com_vibetoon_desktop_NativeSmoke_ensureUtf8Console" in bridge,
            "Kotlin вызывает переключение через JNI-метод ensureUtf8Console",
        )

        val encoding = readCpp("desktop/ConsoleEncoding.cpp") ?: return
        assertTrue("SetConsoleOutputCP(CP_UTF8)" in encoding, "кодовая страница выставляется в CP_UTF8")

        val host = readCpp("desktop/DesktopRenderHost.cpp") ?: return
        assertTrue(
            "ConsoleEncoding.h" in host,
            "хост обязан использовать общий модуль кодировки, а не собственную копию",
        )
        assertTrue(
            "SetConsoleOutputCP" !in host,
            "вторая точка переключения кодировки посреди сессии — и есть причина «кракозябр после [warmup]»",
        )
    }

    @Test
    fun exportDialogFillsItsWindow() {
        val dialog = readDesktop("StudioExportDialog.kt") ?: return
        assertTrue(
            "Color(0xA6000000)" !in dialog,
            "затемняющий scrim нужен оверлею, а не отдельному окну: из-за него карточка выглядела «маленькой тёмной панелью»",
        )
        assertTrue("fillMaxSize()" in dialog, "карточка обязана занимать всё окно диалога")
        assertTrue(
            "widthIn(min = 460.dp, max = 560.dp)" !in dialog,
            "жёсткое ограничение ширины карточки убрано — из-за него оставались серые поля по бокам",
        )
        assertTrue("ExportRangePreset.entries" in dialog, "пресеты диапазона должны быть в самом диалоге")
        assertTrue("ExportSummaryBuilder.build(" in dialog, "сводка перед экспортом строится из общей модели")
        assertTrue("Spacer(Modifier.weight(1f))" in dialog, "кнопки прижаты к низу, а не «висят» посередине")
    }

    @Test
    fun exportDialogWindowMatchesTheCard() {
        val main = readDesktop("Main.kt") ?: return
        val window = main.substringAfter("if (showExportDialog)")
        assertTrue("resizable = true" in window, "окно экспорта можно растянуть под содержимое")
        assertTrue("DpSize(560.dp, 640.dp)" in window, "размер окна совпадает с размером карточки")
        assertTrue("canvas = canvasGeometry" in window, "сводка получает реальное разрешение холста")
        assertTrue("activeIndex = timelineSnap?.activeIndex" in window, "пресет «от текущего кадра» знает активный кадр")
    }

    @Test
    fun spaceBranchUsesTheSharedPlaybackDecision() {
        val main = readDesktop("Main.kt") ?: return
        val space = main.substringAfter("if (code == java.awt.event.KeyEvent.VK_SPACE")
            .substringBefore("Единая маршрутизация")
        assertTrue("PlaybackToggle.decide(" in space, "Space обязан решать через общую функцию PlaybackToggle")
        assertTrue(
            "PlaybackIntent.TEXT_INPUT" in space,
            "в поле ввода пробел печатается, а не переключает воспроизведение",
        )
        assertTrue("toggleTimelinePlay(\"Space\")" in space, "решение применяется тем же кодом, что и кнопка Play")
        assertTrue(
            "textFocus.editing" in space,
            "состояние ввода передаётся в решение (а не глушит ветку отдельным if)",
        )
        assertTrue(
            "onCanvasPressed" in main,
            "клик по холсту снимает «залипший» ввод текста",
        )
    }
}
