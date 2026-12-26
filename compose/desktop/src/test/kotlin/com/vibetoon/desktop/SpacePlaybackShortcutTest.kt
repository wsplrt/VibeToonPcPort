package com.vibetoon.desktop

import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Space → воспроизведение (sprint 24).
 *
 * Первопричина бага sprint 23: Space не переключал воспроизведение, хотя Ctrl+S/Ctrl+Z
 * доходили. Причина в маршрутизации: не-Ctrl клавиши идут единственным путём (AWT-диспетчер),
 * а общий разбор отбрасывал действие play в двух случаях — режим ввода текста (`inTextField`)
 * и открытый попап (`popupOpen`). Ctrl-хоткеи при этом выживали, потому что у них
 * `worksInText = true` и они обрабатываются до этих фильтров.
 *
 * Тест фиксирует: Space находится как `PLAY_TOGGLE` в обычном состоянии, **не** находится при
 * вводе текста (пробел должен печататься) и при открытом меню, а также что действие помечено
 * как не работающее в текстовом поле.
 */
internal class SpacePlaybackShortcutTest {

    private val space = KeyChord(KeyEvent.VK_SPACE)
    private val registry = ShortcutRegistry(profilePath = null)

    @Test
    fun spaceResolvesToPlaybackByDefault() {
        assertEquals(ActionId.PLAY_TOGGLE, registry.resolve(space))
        assertEquals(ActionId.PLAY_TOGGLE, registry.resolve(space, inTextField = false, popupOpen = false))
        assertTrue(ActionId.PLAY_TOGGLE.chordsOrEmpty(registry).contains(space), "Space — привязка по умолчанию")
    }

    @Test
    fun spaceIsNotSwallowedWhileTyping() {
        // Ввод текста: пробел печатается, воспроизведение не трогаем.
        assertNull(registry.resolve(space, inTextField = true))
        assertFalse(ActionId.PLAY_TOGGLE.worksInText, "play не должен срабатывать в текстовом поле")
    }

    @Test
    fun ctrlShortcutsSurviveTextInputButSpaceDoesNot() {
        val ctrlS = KeyChord(KeyEvent.VK_S, ctrl = true)
        assertEquals(ActionId.SAVE, registry.resolve(ctrlS, inTextField = true), "Ctrl+S работает и в поле ввода")
        assertNull(registry.resolve(space, inTextField = true), "а Space — нет")
    }

    @Test
    fun openPopupKeepsOnlyGlobalActions() {
        // Меню/попап: у play контекст TIMELINE, он не глобальный — значит попап его гасит.
        // Space в интерфейсе обрабатывается отдельной веткой до общего разбора (см. Main):
        // здесь фиксируем, что сама политика остаётся консервативной.
        assertNull(registry.resolve(space, popupOpen = true))
        assertEquals(ActionId.SAVE, registry.resolve(KeyChord(KeyEvent.VK_S, ctrl = true), popupOpen = true))
    }

    @Test
    fun playHasTimelineContextAndShiftSpaceIsNotTaken() {
        assertEquals(ShortcutContext.TIMELINE, ActionId.PLAY_TOGGLE.context)
        // Shift+Space — не наша комбинация: она не должна запускать воспроизведение.
        assertNull(registry.resolve(KeyChord(KeyEvent.VK_SPACE, shift = true)))
    }
}

private fun ActionId.chordsOrEmpty(registry: ShortcutRegistry): List<KeyChord> = registry.chords(this)
