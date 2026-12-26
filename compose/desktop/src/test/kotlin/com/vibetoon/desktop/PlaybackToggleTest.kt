package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Переключение воспроизведения (sprint 25).
 *
 * Приёмка sprint 24: «Space считывается обработчиком, но воспроизведение не переключается;
 * найди точку, где команда теряется». Тест фиксирует решение [PlaybackToggle] целиком —
 * включая граничный случай с одним кадром и приоритет ввода текста.
 */
internal class PlaybackToggleTest {

    private fun decide(
        playing: Boolean = false,
        textInput: Boolean = false,
        hasPreview: Boolean = true,
        interactive: Boolean = true,
        strokePending: Boolean = false,
        frameCount: Int = 12,
    ) = PlaybackToggle.decide(playing, textInput, hasPreview, interactive, strokePending, frameCount)

    @Test
    fun spaceStartsAndStopsPlayback() {
        val start = decide(playing = false)
        assertEquals(PlaybackIntent.START, start.intent, "без проигрывания Space обязан запускать его")
        assertNull(start.reason)
        assertTrue(start.handled)

        val stop = decide(playing = true)
        assertEquals(PlaybackIntent.STOP, stop.intent, "во время проигрывания Space ставит на паузу")
        assertTrue(stop.handled)
    }

    @Test
    fun pauseWorksEvenWithOneFrameAndDuringStroke() {
        // Остановить проигрывание должно быть можно всегда: иначе «залипшее» проигрывание
        // не выключить ничем, кроме кнопки.
        assertEquals(PlaybackIntent.STOP, decide(playing = true, frameCount = 1).intent)
        assertEquals(PlaybackIntent.STOP, decide(playing = true, strokePending = true).intent)
        assertEquals(PlaybackIntent.STOP, decide(playing = true, interactive = false).intent)
    }

    @Test
    fun textFieldKeepsTheSpaceCharacter() {
        val decision = decide(textInput = true)
        assertEquals(PlaybackIntent.TEXT_INPUT, decision.intent, "в поле ввода пробел печатается")
        assertFalse(decision.handled, "клавишу нельзя забирать у поля ввода")
        // Даже если проигрывание идёт, ввод текста важнее: пробел не должен останавливать ролик.
        assertEquals(PlaybackIntent.TEXT_INPUT, decide(textInput = true, playing = true).intent)
    }

    @Test
    fun singleFrameExplainsWhyPlaybackCannotStart() {
        val decision = decide(frameCount = 1)
        assertEquals(PlaybackIntent.REJECT, decision.intent)
        val reason = decision.reason ?: error("причина обязана быть")
        assertTrue(reason.contains("1 кадр"), "причина должна называть число кадров: $reason")
        assertTrue(reason.contains("+ Frame"), "и подсказывать, что делать: $reason")
        assertTrue(decision.actionText().contains("отклонено"))
    }

    @Test
    fun missingContextIsNamed() {
        assertTrue(decide(hasPreview = false).reason!!.contains("превью"))
        assertTrue(decide(interactive = false).reason!!.contains("документ"))
        assertTrue(decide(strokePending = true).reason!!.contains("штрих"))
    }

    @Test
    fun frameCountUsesTheFreshestKnownSource() {
        // Снапшот превью на старте может быть null — панель таймлайна уже знает число кадров.
        assertEquals(5, PlaybackToggle.frameCount(snapshot = null, panel = 5))
        assertEquals(7, PlaybackToggle.frameCount(snapshot = 7, panel = 5))
        // Ничего не известно — «1» (и причина в журнале), а не «0 кадров».
        assertEquals(1, PlaybackToggle.frameCount(snapshot = null, panel = null))
    }

    @Test
    fun rejectLogIsThrottled() {
        val throttle = PlaybackLogThrottle(intervalMs = 1500)
        assertTrue(throttle.allow("1 кадр", nowMs = 0), "первый отказ пишем всегда")
        assertFalse(throttle.allow("1 кадр", nowMs = 100), "удержание Space не должно спамить")
        assertFalse(throttle.allow("1 кадр", nowMs = 1499))
        assertTrue(throttle.allow("1 кадр", nowMs = 1500), "после окна — снова пишем")
        assertTrue(throttle.allow("нет документа", nowMs = 1510), "другая причина пишется сразу")
        throttle.reset()
        assertTrue(throttle.allow("1 кадр", nowMs = 1520), "после сброса (старт/пауза) — пишем снова")
    }
}
