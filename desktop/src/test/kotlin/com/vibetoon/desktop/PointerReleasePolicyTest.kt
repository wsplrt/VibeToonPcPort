package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Решение «что делать со штрихом при потере фокуса окна».
 *
 * Образец — Krita (`KisShortcutMatcher::lostFocusEvent` → `forceEndRunningShortcut`):
 * незавершённое действие закрывается, а не откатывается.
 */
internal class PointerReleasePolicyTest {
    @Test
    fun activeStrokeIsFinishedOnFocusLoss() {
        assertEquals(FocusLossStrokeAction.FINISH, focusLossStrokeAction(strokeDown = true, finishing = false))
    }

    @Test
    fun alreadyFinishingStrokeIsNotFinishedTwice() {
        assertEquals(FocusLossStrokeAction.NONE, focusLossStrokeAction(strokeDown = false, finishing = true))
        assertEquals(FocusLossStrokeAction.NONE, focusLossStrokeAction(strokeDown = true, finishing = true))
    }

    @Test
    fun noStrokeMeansNothingToDo() {
        assertEquals(FocusLossStrokeAction.NONE, focusLossStrokeAction(strokeDown = false, finishing = false))
    }
}
