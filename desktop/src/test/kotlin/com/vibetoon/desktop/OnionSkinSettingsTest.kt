package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Шаг 2а «Расширенный Onion Skin»: раскладка слотов кальки, затухание прозрачности по удалённости,
 * разные тинты прошлых и будущих кадров. Формулы совпадают с vt::core::onionSlotAlpha/onionSlots,
 * которые проверяет ComposeCoreTest.
 */
class OnionSkinSettingsTest {
    @Test fun defaultsShowOneFrameEachSide() {
        val slots = OnionSkinSettings(enabled = true).slots
        assertEquals(2, slots.size)
        assertEquals(-1, slots[0].offset)
        assertEquals(1, slots[1].offset)
        assertEquals(0, slots[0].slot)
        assertEquals(ONION_MAX_DISTANCE, slots[1].slot)
        assertEquals(ONION_PREV_TINT, slots[0].tint)
        assertEquals(ONION_NEXT_TINT, slots[1].tint)
        assertEquals(ONION_ALPHA, slots[0].alpha, 1e-6f)
    }

    @Test fun slotsAreCappedAtFiveFramesEachSide() {
        val slots = OnionSkinSettings(enabled = true, before = 9, after = 9, falloff = 0f).slots
        assertEquals(ONION_MAX_SLOTS, slots.size)
        // Прошлые кадры идут от ближнего к дальнему, как и слоты рендерера.
        assertEquals((-1 downTo -ONION_MAX_DISTANCE).toList(), slots.filter { it.offset < 0 }.map { it.offset })
        assertEquals((1..ONION_MAX_DISTANCE).toList(), slots.filter { it.offset > 0 }.map { it.offset })
        // Слоты уникальны: 0..4 — прошлые кадры, 5..9 — будущие.
        assertEquals((0 until ONION_MAX_SLOTS).toSet(), slots.map { it.slot }.toSet())
    }

    @Test fun alphaFallsOffWithDistance() {
        val base = 0.5f
        assertEquals(base, onionSlotAlpha(base, 1, 0.5f), 1e-6f)
        assertEquals(base * 0.5f, onionSlotAlpha(base, 2, 0.5f), 1e-6f)
        assertEquals(base * 0.25f, onionSlotAlpha(base, 3, 0.5f), 1e-6f)
        // За окном 1..5 кадров альфа нулевая.
        assertEquals(0f, onionSlotAlpha(base, 0, 0.5f))
        assertEquals(0f, onionSlotAlpha(base, ONION_MAX_DISTANCE + 1, 0f))
    }

    @Test fun fullFalloffLeavesOnlyTheNearestFrame() {
        val slots = OnionSkinSettings(enabled = true, before = 5, after = 5, opacity = 0.4f, falloff = 1f).slots
        // falloff = 1 гасит всё дальше первого кадра: остаются только ±1.
        assertEquals(listOf(-1, 1), slots.map { it.offset })
        assertTrue(slots.all { it.alpha > 0f })
    }

    @Test fun alphaIsQuantizedToEightBits() {
        // Слишком бледные кадры (меньше 1/255) не рисуются вовсе — так же, как в нативном ядре.
        assertEquals(0f, onionSlotAlpha(0.01f, 5, 0.9f))
        assertEquals(0f, onionSlotAlpha(0f, 1, 0f))
    }

    @Test fun settingsAreClampedToTheirRanges() {
        val clamped = OnionSkinSettings(enabled = true, before = 42, after = -5, opacity = 5f, falloff = -2f).clamped
        assertEquals(ONION_MAX_DISTANCE, clamped.before)
        assertEquals(0, clamped.after)
        assertEquals(1f, clamped.opacity)
        assertEquals(0f, clamped.falloff)
        // NaN не ломает раскладку: остаётся значение по умолчанию.
        val nan = OnionSkinSettings(opacity = Float.NaN, falloff = Float.NaN).clamped
        assertEquals(ONION_ALPHA, nan.opacity)
        assertEquals(ONION_FALLOFF, nan.falloff)
    }

    @Test fun disabledSettingsProduceNoSlotsWhenAskedToShowNothing() {
        val none = OnionSkinSettings(enabled = true, before = 0, after = 0)
        assertTrue(none.slots.isEmpty())
        assertFalse(OnionSkinSettings().enabled, "по умолчанию калька выключена")
    }

    @Test fun tintPresetsKeepPreviousAndNextSeparate() {
        val settings = OnionSkinSettings(enabled = true, before = 2, after = 1)
        val previousTint = ONION_PREV_TINTS[1].first
        val nextTint = ONION_NEXT_TINTS[2].first
        val slots = settings.copy(previousTint = previousTint, nextTint = nextTint).slots
        assertTrue(slots.filter { it.offset < 0 }.all { it.tint == previousTint })
        assertTrue(slots.filter { it.offset > 0 }.all { it.tint == nextTint })
    }

    @Test fun modelOnionReferencesFollowTheSettingsWindow() {
        val model = EditableSessionModel.starter(8, 8)
        repeat(5) { model.addBlankFrame() }
        model.seekFrame(3)
        // Окно кальки задаётся настройками: по одному кадру — только соседи.
        assertEquals(listOf(2, 4), model.onionReferenceFrames(1, 1))
        // Расширенное окно: до трёх кадров назад и до двух вперёд, ближние первыми.
        assertEquals(listOf(2, 1, 0, 4, 5), model.onionReferenceFrames(3, 2))
        // Пары «смещение, кадр» для слотов рендерера.
        assertEquals(listOf(-1 to 2, -2 to 1, -3 to 0, 1 to 4, 2 to 5), model.onionReferenceSlots(3, 2))
        // За границами таймлайна кадров нет: список обрезается, а не падает.
        model.seekFrame(0)
        assertEquals(listOf(1, 2), model.onionReferenceFrames(3, 2))
    }
}
