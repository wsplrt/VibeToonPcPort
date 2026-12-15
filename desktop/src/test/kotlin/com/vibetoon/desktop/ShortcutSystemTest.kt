package com.vibetoon.desktop

import java.awt.event.KeyEvent
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Единая система горячих клавиш: маршрутизация по контекстам, приоритет конкретного
 * контекста над глобальным, блокировка в текстовых полях и попапах, переназначение,
 * сброс и JSON-профиль.
 */
internal class ShortcutSystemTest {
    private fun chord(code: Int, ctrl: Boolean = false, shift: Boolean = false, alt: Boolean = false) =
        KeyChord(code, ctrl = ctrl, shift = shift, alt = alt)

    @Test
    fun defaultsAreResolved() {
        val registry = ShortcutRegistry(profilePath = null)
        assertEquals(ActionId.UNDO, registry.resolve(chord(KeyEvent.VK_Z, ctrl = true)))
        assertEquals(ActionId.REDO, registry.resolve(chord(KeyEvent.VK_Y, ctrl = true)))
        assertEquals(ActionId.REDO, registry.resolve(chord(KeyEvent.VK_Z, ctrl = true, shift = true)))
        assertEquals(ActionId.TOOL_BRUSH, registry.resolve(chord(KeyEvent.VK_B)))
        assertEquals(ActionId.PLAY_TOGGLE, registry.resolve(chord(KeyEvent.VK_SPACE)))
        assertEquals(ActionId.HOLD_FRAME, registry.resolve(chord(KeyEvent.VK_F5)))
        assertEquals(ActionId.HELP, registry.resolve(chord(KeyEvent.VK_F1)))
    }

    @Test
    fun canvasAndTimelineHotkeysKeepTheirModifierContracts() {
        val registry = ShortcutRegistry(profilePath = null)
        assertEquals(ActionId.TOOL_BRUSH, registry.resolve(chord(KeyEvent.VK_B)))
        assertEquals(ActionId.TOOL_MARKER, registry.resolve(chord(KeyEvent.VK_M)))
        assertEquals(ActionId.TOOL_ERASER, registry.resolve(chord(KeyEvent.VK_E)))
        assertEquals(ActionId.TOOL_EYEDROPPER, registry.resolve(chord(KeyEvent.VK_I)))
        assertEquals(ActionId.BRUSH_SMALLER, registry.resolve(chord(KeyEvent.VK_OPEN_BRACKET)))
        assertEquals(ActionId.BRUSH_LARGER, registry.resolve(chord(KeyEvent.VK_CLOSE_BRACKET, shift = true)))
        assertEquals(ActionId.PLAY_TOGGLE, registry.resolve(chord(KeyEvent.VK_SPACE)))
        assertEquals(ActionId.FRAME_PREV, registry.resolve(chord(KeyEvent.VK_LEFT)))
        assertEquals(ActionId.FRAME_NEXT, registry.resolve(chord(KeyEvent.VK_RIGHT)))
        assertEquals(ActionId.UNDO, registry.resolve(chord(KeyEvent.VK_Z, ctrl = true)))
        assertEquals(ActionId.REDO, registry.resolve(chord(KeyEvent.VK_Z, ctrl = true, shift = true)))
        assertNull(registry.resolve(chord(KeyEvent.VK_SPACE, alt = true)))
    }

    @Test
    fun ctrlZeroResetsViewAndPlainZeroIsNotResetView() {
        val registry = ShortcutRegistry(profilePath = null)
        assertEquals(ActionId.RESET_VIEW, registry.resolve(chord(KeyEvent.VK_0, ctrl = true)))
        // «0» без Ctrl — не действие реестра (100 % зум живёт на холсте), конфликта нет.
        assertNull(registry.resolve(chord(KeyEvent.VK_0)))
    }

    @Test
    fun textFieldBlocksLetterShortcutsButKeepsCtrlOnes() {
        val registry = ShortcutRegistry(profilePath = null)
        // «B» в текстовом поле — это буква, а не кисть.
        assertNull(registry.resolve(chord(KeyEvent.VK_B), inTextField = true))
        // Ctrl+Z обязан работать и при вводе текста.
        assertEquals(ActionId.UNDO, registry.resolve(chord(KeyEvent.VK_Z, ctrl = true), inTextField = true))
    }

    @Test
    fun popupKeepsOnlyGlobalActions() {
        val registry = ShortcutRegistry(profilePath = null)
        assertEquals(ActionId.UNDO, registry.resolve(chord(KeyEvent.VK_Z, ctrl = true), popupOpen = true))
        assertNull(registry.resolve(chord(KeyEvent.VK_B), popupOpen = true))
    }

    @Test
    fun remapMovesChordFromPreviousOwner() {
        val registry = ShortcutRegistry(profilePath = null)
        // Кисть уезжает на «Q», а «B» теперь — маркер: у каждого действия одна комбинация.
        registry.assign(ActionId.TOOL_BRUSH, listOf(chord(KeyEvent.VK_Q)))
        assertEquals(ActionId.TOOL_BRUSH, registry.resolve(chord(KeyEvent.VK_Q)))
        assertNull(registry.resolve(chord(KeyEvent.VK_B)))
        registry.assign(ActionId.TOOL_MARKER, listOf(chord(KeyEvent.VK_B)))
        assertTrue(registry.isCustomized(ActionId.TOOL_MARKER))
    }

    @Test
    fun assigningSameChordTwiceLeavesSingleOwner() {
        val registry = ShortcutRegistry(profilePath = null)
        registry.assign(ActionId.TOOL_ERASER, listOf(chord(KeyEvent.VK_B)))
        // «B» больше не принадлежит кисти — конфликта нет.
        assertTrue(registry.conflicts().none { it.first == ActionId.TOOL_BRUSH || it.second == ActionId.TOOL_BRUSH })
        assertEquals(ActionId.TOOL_ERASER, registry.resolve(chord(KeyEvent.VK_B)))
    }

    @Test
    fun resetRestoresDefault() {
        val registry = ShortcutRegistry(profilePath = null)
        registry.assign(ActionId.UNDO, listOf(chord(KeyEvent.VK_U, ctrl = true)))
        assertEquals(ActionId.UNDO, registry.resolve(chord(KeyEvent.VK_U, ctrl = true)))
        registry.reset(ActionId.UNDO)
        assertEquals(ActionId.UNDO, registry.resolve(chord(KeyEvent.VK_Z, ctrl = true)))
        assertNull(registry.resolve(chord(KeyEvent.VK_U, ctrl = true)))
    }

    @Test
    fun multipleChordsPerAction() {
        val registry = ShortcutRegistry(profilePath = null)
        registry.add(ActionId.TOOL_BRUSH, chord(KeyEvent.VK_P))
        assertEquals(ActionId.TOOL_BRUSH, registry.resolve(chord(KeyEvent.VK_P)))
        assertEquals(ActionId.TOOL_BRUSH, registry.resolve(chord(KeyEvent.VK_B)))
    }

    @Test
    fun jsonProfileRoundTrip() {
        val dir = Files.createTempDirectory("vt-shortcuts")
        val file = dir.resolve("shortcuts.json")
        val registry = ShortcutRegistry(profilePath = file)
        registry.assign(ActionId.TOOL_ERASER, listOf(chord(KeyEvent.VK_E, shift = true)))
        registry.assign(ActionId.RESET_VIEW, listOf(chord(KeyEvent.VK_HOME)))
        assertTrue(registry.save())
        val json = Files.readString(file)
        assertTrue(json.contains("\"TOOL_ERASER\""))

        val restored = ShortcutRegistry(profilePath = file)
        assertEquals(2, restored.load())
        assertEquals(ActionId.TOOL_ERASER, restored.resolve(chord(KeyEvent.VK_E, shift = true)))
        assertEquals(ActionId.RESET_VIEW, restored.resolve(chord(KeyEvent.VK_HOME)))
        // Незатронутые действия остались по умолчанию.
        assertEquals(ActionId.UNDO, restored.resolve(chord(KeyEvent.VK_Z, ctrl = true)))
        dir.toFile().deleteRecursively()
    }

    /**
     * Токен из лога (`ctrl+90` — это VK_Z в любой раскладке, в том числе русской) обязан
     * указывать на отмену: именно по такой строке профиль восстанавливает Ctrl+Z.
     */
    @Test
    fun rawChordTokenFromLogResolvesToUndo() {
        val registry = ShortcutRegistry(profilePath = null)
        val parsed = assertNotNull(KeyChord.parse("ctrl+90"))
        assertEquals(KeyEvent.VK_Z, parsed.keyCode)
        assertTrue(parsed.ctrl)
        assertEquals(ActionId.UNDO, registry.resolve(parsed))
        // Ctrl+Shift+Z и Ctrl+Y — повтор, а не отмена.
        assertEquals(ActionId.REDO, registry.resolve(assertNotNull(KeyChord.parse("ctrl+shift+90"))))
        assertEquals(ActionId.REDO, registry.resolve(assertNotNull(KeyChord.parse("ctrl+89"))))
    }

    /**
     * Отмена должна оставаться доступной в любом окружении маршрутизации: без модальностей,
     * с открытым попапом и при вводе текста. Иначе «Ctrl+Z не работает» воспроизводится
     * только в конкретном состоянии интерфейса.
     */
    @Test
    fun undoSurvivesEveryRoutingScope() {
        val registry = ShortcutRegistry(profilePath = null)
        val ctrlZ = chord(KeyEvent.VK_Z, ctrl = true)
        assertEquals(ActionId.UNDO, registry.resolve(ctrlZ))
        assertEquals(ActionId.UNDO, registry.resolve(ctrlZ, inTextField = true))
        assertEquals(ActionId.UNDO, registry.resolve(ctrlZ, popupOpen = true))
        assertEquals(ActionId.UNDO, registry.resolve(ctrlZ, inTextField = true, popupOpen = true))
        // Без Ctrl «Z» — это инструмент «лупа», а не отмена.
        assertEquals(ActionId.TOOL_ZOOM, registry.resolve(chord(KeyEvent.VK_Z)))
    }

    @Test
    fun brokenProfileIsIgnored() {
        val registry = ShortcutRegistry(profilePath = null)
        val applied = registry.loadJson("{ \"bindings\": { \"NOT_AN_ACTION\": [\"ctrl+90\"], \"UNDO\": [\"мусор\"] } }")
        assertEquals(1, applied)   // UNDO распознан, но с пустым списком — мусорная комбинация отброшена
        assertNull(registry.resolve(chord(KeyEvent.VK_Z, ctrl = true)))
    }

    @Test
    fun chordTokensAreStable() {
        assertEquals("ctrl+shift+90", KeyChord(KeyEvent.VK_Z, ctrl = true, shift = true).token())
        val parsed = KeyChord.parse("ctrl+shift+90")
        assertNotNull(parsed)
        assertEquals(KeyEvent.VK_Z, parsed.keyCode)
        assertTrue(parsed.ctrl && parsed.shift && !parsed.alt)
        assertNull(KeyChord.parse("ctrl+"))
        assertNull(KeyChord.parse("ctrl+shift"))
    }

    @Test
    fun chordDisplayIsHumanReadable() {
        val text = KeyChord(KeyEvent.VK_Z, ctrl = true, shift = true).display()
        assertTrue(text.startsWith("Ctrl+"))
        assertTrue(text.endsWith("Z"))
    }

    /**
     * Переназначение забирает комбинацию у прежнего владельца и разводит конфликт, а не
     * оставляет два действия на одно нажатие (второе было бы недостижимо и выглядело бы
     * как «хоткей не работает»).
     */
    @Test
    fun reassignmentTakesTheChordFromThePreviousOwner() {
        val registry = ShortcutRegistry(profilePath = null)
        val space = chord(KeyEvent.VK_SPACE)
        assertEquals(ActionId.PLAY_TOGGLE, registry.resolve(space))

        registry.assign(ActionId.UNDO, listOf(space))
        assertEquals(ActionId.UNDO, registry.resolve(space))
        assertTrue(registry.chords(ActionId.PLAY_TOGGLE).isEmpty(), "у прежнего владельца клавиша забрана")
        assertTrue(registry.shadowed().isEmpty(), "конфликта быть не должно: комбинация одна")

        // Сброс возвращает действие по умолчанию, а не «пусто».
        registry.reset(ActionId.UNDO)
        assertEquals(ActionId.PLAY_TOGGLE, registry.resolve(space))
        assertEquals(ActionId.UNDO, registry.resolve(chord(KeyEvent.VK_Z, ctrl = true)))
    }

    /**
     * Профиль, где две строки просят одну комбинацию, не должен оставить два действия на одно
     * нажатие: загрузка идёт через `assign`, победитель известен, проигравший лишается клавиши.
     */
    @Test
    fun profileWithDuplicateChordsResolvesToOneOwner() {
        val registry = ShortcutRegistry(profilePath = null)
        val applied = registry.loadJson(
            "{ \"bindings\": { \"TOOL_ERASER\": [\"ctrl+90\"], \"TOOL_BRUSH\": [\"ctrl+90\", \"66\"] } }",
        )
        assertEquals(2, applied)
        assertEquals(ActionId.TOOL_BRUSH, registry.resolve(chord(KeyEvent.VK_Z, ctrl = true)))
        assertTrue(registry.chords(ActionId.TOOL_ERASER).isEmpty())
        assertTrue(registry.chords(ActionId.TOOL_BRUSH).contains(chord(KeyEvent.VK_B)))
        assertTrue(registry.shadowed().isEmpty())
    }

    /**
     * Пустой/недописанный профиль (например, обрезанный при падении) не должен обнулять
     * привязки: раньше `loadJson` начинал с `overrides.clear()`, и все хоткеи «слетали».
     */
    @Test
    fun emptyOrBrokenProfileKeepsCurrentBindings() {
        val registry = ShortcutRegistry(profilePath = null)
        assertEquals(0, registry.loadJson("{ \"bindings\": { } }"))
        assertEquals(ActionId.UNDO, registry.resolve(chord(KeyEvent.VK_Z, ctrl = true)))
        assertEquals(0, registry.loadJson(""))
        assertEquals(0, registry.loadJson("{ \"bindings\": { \"NOT_AN_ACTION\": [\"ctrl+90\"] } }"))
        assertEquals(ActionId.REDO, registry.resolve(chord(KeyEvent.VK_Y, ctrl = true)))
    }

    /** Сохранение атомарное: временный файл не остаётся, JSON читается обратно. */
    @Test
    fun saveIsAtomicAndLeavesNoTempFile() {
        val dir = Files.createTempDirectory("vt-shortcuts-atomic")
        val file = dir.resolve("shortcuts.json")
        val registry = ShortcutRegistry(profilePath = file)
        registry.assign(ActionId.HELP, listOf(chord(KeyEvent.VK_F2)))
        assertTrue(registry.save())
        assertTrue(Files.exists(file))
        assertTrue(Files.list(dir).use { stream -> stream.noneMatch { it.fileName.toString().endsWith(".tmp") } })
        val restored = ShortcutRegistry(profilePath = file)
        assertEquals(1, restored.load())
        assertEquals(ActionId.HELP, restored.resolve(chord(KeyEvent.VK_F2)))
        dir.toFile().deleteRecursively()
    }

    /** Сводка профиля попадает в лог: видно число действий, перенастроек и конфликтов. */
    @Test
    fun profileSummaryDescribesTheMap() {
        val registry = ShortcutRegistry(profilePath = null)
        val plain = registry.profileSummary()
        assertTrue(plain.contains("действий ${ActionId.entries.size}"), plain)
        assertTrue(plain.contains("перенастроено 0"), plain)

        registry.assign(ActionId.TOOL_MARKER, emptyList())
        val customized = registry.profileSummary()
        assertTrue(customized.contains("перенастроено 1"), customized)
        assertTrue(customized.contains("без клавиши 1"), customized)
    }

    @Test
    fun everyActionHasAContextAndUniqueDefaultChord() {
        for (action in ActionId.entries) {
            assertTrue(action.title.isNotBlank())
            val duplicates = action.default.groupBy { it }.filterValues { it.size > 1 }
            assertTrue(duplicates.isEmpty(), "${action.name}: повтор комбинации в списке по умолчанию")
        }
        // По умолчанию две привязки одного контекста не должны совпадать.
        assertTrue(ShortcutRegistry(profilePath = null).conflicts().isEmpty())
    }
}
