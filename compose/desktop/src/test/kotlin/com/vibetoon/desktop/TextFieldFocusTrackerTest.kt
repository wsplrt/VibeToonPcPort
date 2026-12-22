package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Учёт фокуса ввода: смена полей, «чужие» события потери фокуса, сброс при деактивации окна.
 *
 * Ключевой кейс — первый: одно булево поле здесь давало `false` при активном вводе, и
 * буквенные хоткеи срабатывали вместо набора текста.
 */
internal class TextFieldFocusTrackerTest {
    @Test
    fun outOfOrderFocusLossDoesNotStopTyping() {
        val tracker = TextFieldFocusTracker()
        // Пользователь ушёл из «Name» в «Width»; событие о потере фокуса пришло последним.
        assertTrue(tracker.set("np.Name", true))
        assertFalse(tracker.set("np.Width", true), "ввод уже идёт, агрегат не меняется")
        assertFalse(tracker.set("np.Name", false), "потеря фокуса старым полем не гасит ввод")
        assertTrue(tracker.editing, "в «Width» всё ещё идёт ввод")
        assertEquals(1, tracker.focusedCount)
    }

    @Test
    fun lastFieldBlurEndsEditing() {
        val tracker = TextFieldFocusTracker()
        tracker.set("np.Name", true)
        tracker.set("np.Width", true)
        assertTrue(tracker.set("np.Name", false).not())
        assertTrue(tracker.set("np.Width", false), "последнее поле отпустило фокус")
        assertFalse(tracker.editing)
    }

    @Test
    fun duplicateFocusEventIsIdempotent() {
        val tracker = TextFieldFocusTracker()
        assertTrue(tracker.set("tools", true))
        assertFalse(tracker.set("tools", true), "повторный фокус ничего не меняет")
        assertEquals(1, tracker.focusedCount)
        assertFalse(tracker.set("tools", false).not())
        assertTrue(tracker.set("tools", false).not(), "повторная потеря фокуса тоже не меняет агрегат")
    }

    @Test
    fun clearResetsEverythingOnWindowDeactivation() {
        val tracker = TextFieldFocusTracker()
        tracker.set("tools", true)
        tracker.set("np.Name", true)
        assertTrue(tracker.clear(), "сброс был осмысленным")
        assertFalse(tracker.editing)
        assertEquals(0, tracker.focusedCount)
        assertFalse(tracker.clear(), "повторный сброс ничего не меняет")
    }

    @Test
    fun clearPrefixDropsOnlyTheClosedDialog() {
        val tracker = TextFieldFocusTracker()
        tracker.set("tools", true)
        tracker.set("np.Width", true)
        assertFalse(tracker.clearPrefix("np."), "док инструментов всё ещё держит ввод")
        assertTrue(tracker.editing)
        assertEquals(1, tracker.focusedCount)

        tracker.clear()
        tracker.set("np.Name", true)
        assertTrue(tracker.clearPrefix("np."), "закрытие диалога закончило ввод")
        assertFalse(tracker.editing)
    }

    @Test
    fun emptyIdentifierIsIgnored() {
        val tracker = TextFieldFocusTracker()
        assertFalse(tracker.set("", true))
        assertFalse(tracker.editing)
    }
}
