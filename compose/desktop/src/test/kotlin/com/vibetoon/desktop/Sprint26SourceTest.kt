package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Исходные проверки sprint 26: переименование режима, курсоры, режимы таймлайна, автосейв.
 *
 * UI-композиция и нативные вызовы в unit-тестах недоступны, поэтому проверяется **источник** —
 * тем же приёмом, что в sprint 24/25. Комментарии снимаются: в KDoc соседних файлов перечислены
 * удалённые/нежелательные конструкции, и без этого проверка ловила бы собственный текст.
 */
internal class Sprint26SourceTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun code(name: String): String? {
        val raw = desktopSrc?.resolve(name)?.takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) } ?: return null
        return raw.replace(Regex("/\\*[\\s\\S]*?\\*/"), "").replace(Regex("//[^\\n]*"), "")
    }

    @Test
    fun animationModeIsRenamedAndDrawingStays() {
        val start = code("StartScreen.kt") ?: return
        assertTrue("StudioChip(\"Анимация\"" in start, "кнопка режима анимации должна называться «Анимация»")
        assertTrue("Покадровая анимация" !in start, "старая подпись «Покадровая анимация» убрана")
        assertTrue(
            "StudioChip(\"Чистое рисование\"" in start,
            "вторая кнопка «Чистое рисование» остаётся как была",
        )
        // Логика/состояние не менялись: обе кнопки по-прежнему переключают ProjectMode.
        assertTrue("ProjectMode.ANIMATION" in start && "ProjectMode.DRAWING" in start)
    }

    @Test
    fun canvasCursorUsesTheToolPolicy() {
        val preview = code("RendererPreview.kt") ?: return
        val refresh = preview.substringAfter("private fun refreshCanvasCursor()").substringBefore("\n    }")
        assertTrue("ToolCursorPolicy.specFor(" in refresh, "курсор холста обязан считаться политикой инструментов")
        assertTrue("ToolCursors.cursorFor(spec)" in refresh, "готовые курсоры берутся из кэша")
        assertTrue(
            "hiddenAwtCursor" !in refresh,
            "курсор не должен безусловно скрываться: именно из-за этого он пропадал у пипетки/панорамы/зума",
        )
    }

    @Test
    fun timelineDockRendersModesKeysAndCurves() {
        val dock = code("StudioTimelineDock.kt") ?: return
        assertTrue("StudioTimelineModeBar(" in dock, "в доке есть переключатель режимов таймлайна")
        // Sprint 29: полоса ключей переехала из дока в панель ключей (`StudioTimelineSlot.kt`),
        // поэтому проверяем её наличие в файле слота: фигуры и оверлей кривой остались те же.
        val slot = code("StudioTimelineSlot.kt") ?: return
        assertTrue("TimelineKeyStrip(" in slot || "KeyTrackCanvas(" in slot, "в панели ключей есть дорожка ключей с фигурами")
        assertTrue("settings: TimelineSettings" in dock, "настройки приходят из состояния проекта")
        val strip = code("StudioTimelineModes.kt") ?: return
        for (shape in KeyShape.entries) {
            assertTrue("KeyShape.$shape" in strip, "форма $shape должна рисоваться")
        }
        assertTrue("drawKeyShape(" in strip, "фигуры рисуются общей функцией с контрастной обводкой")
        assertTrue("CurveMath.sample(" in (code("TimelineModes.kt") ?: ""), "значения считает существующий движок кривых")
    }

    @Test
    fun autosaveStartsOnlyAfterFirstSave() {
        val main = code("Main.kt") ?: return
        assertTrue("AutosavePolicy.INTERVAL_MS" in main, "автосейв идёт по расписанию политики")
        assertTrue("AutosavePolicy.decide(" in main, "решение автосейва — отдельная проверяемая политика")
        assertTrue("activeProjectPath" in main, "путь берётся из последнего реального сохранения")
        assertTrue("saveProject(recovery" in main, "запись идёт нативным сохранением, а не на EDT")
        // Sidecar настроек таймлайна пишется вместе с проектом, а recovery чистится.
        assertTrue("TimelineSettingsStore.write(path" in main)
        assertTrue("AutosavePolicy.clearRecovery(" in main)
        // Ctrl+S при отсутствии пути ведёт в «Сохранить как» (это существующий контракт).
        val quick = main.substringAfter("fun saveProjectQuick()").substringBefore("fun chooseProjectOpen()")
        assertTrue("saveProjectAs()" in quick, "Ctrl+S на несохранённом проекте открывает «Сохранить как»")
    }

    @Test
    fun recoveryBannerAndKeyToggleAreWired() {
        val main = code("Main.kt") ?: return
        assertTrue("AutosavePolicy.restoreCandidate(" in main, "на старте проверяется recovery-файл")
        assertTrue("Найден несохранённый вариант" in main, "пользователю показывается понятный баннер")
        assertTrue("onToggleKeyAt" in main, "клик по полосе ключей добавляет/убирает ключ")
    }
}
