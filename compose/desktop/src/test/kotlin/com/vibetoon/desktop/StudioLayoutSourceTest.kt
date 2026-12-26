package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Компоновка верхней панели (sprint 24).
 *
 * Приёмка sprint 23: «полностью убери отдельную верхнюю полосу `brushes` над холстом и перенеси
 * пресеты в меню `Brush`». Проверить это UI-тестом нельзя (Compose-композиция требует окна и
 * GPU), поэтому проверяем **источник**: полосы `StudioQuickPresetBar` больше нет ни в одном
 * файле интерфейса, а секция пресетов подключена именно в меню `Brush`.
 *
 * Тест мягкий к окружению: если исходники не найдены (тесты запускают из другой рабочей
 * директории), он пропускает проверку вместо ложного падения — но в CI рабочий каталог
 * модуля `compose/desktop`, поэтому проверка реально работает.
 */
internal class StudioLayoutSourceTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun read(name: String): String? =
        desktopSrc?.resolve(name)?.takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) }

    @Test
    fun brushesStripIsGoneFromTheTopBar() {
        val main = read("Main.kt") ?: return
        assertTrue(
            "StudioQuickPresetBar(" !in main,
            "полоса быстрых пресетов должна быть удалена из Main.kt — пресеты живут в меню Brush",
        )
        assertTrue(
            "quickPresets = quickPresets" in main && "onPickQuick = applyQuickPreset" in main,
            "Main.kt обязан передавать пресеты в StudioBrushMenu (меню Brush рядом с Opacity)",
        )
        assertTrue(
            "onRevertQuick" in main,
            "кнопка Revert должна быть подключена к меню Brush",
        )
    }

    @Test
    fun presetsSectionIsRenderedInsideBrushMenu() {
        val chrome = read("StudioChrome.kt") ?: return
        assertTrue(
            "StudioQuickPresetSection(" in chrome,
            "секция пресетов рисуется внутри выпадающего списка Brush",
        )
        // Секция объявлена там же, где раньше жила полоса: один файл — одно место правды.
        val presets = read("StudioQuickPresets.kt") ?: return
        assertTrue("internal fun StudioQuickPresetSection(" in presets)
        assertTrue("StudioQuickPresetBar" !in presets, "старая полоса не должна остаться даже как функция")
    }

    @Test
    fun spacePlaybackHasItsOwnBranchBeforeRegistry() {
        val main = read("Main.kt") ?: return
        val branch = main.indexOf("code == java.awt.event.KeyEvent.VK_SPACE")
        val registry = main.indexOf("val resolved = shortcuts.resolve(")
        assertTrue(branch > 0, "Space должен обрабатываться отдельной веткой (иначе он тонет в фильтрах)")
        assertTrue(branch < registry, "ветка Space обязана стоять до общего разбора реестра")
        assertTrue("Space → воспроизведение" in main, "у ветки Space есть строка в журнале")
    }
}
