package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Пункт 3 отчёта: быстрые пресеты кальки.
 *
 * Пресеты живут целиком на CPU и уходят в тот же D3D11-контур (`setOnionSettings`), поэтому
 * проверяются обычным unit-тестом: границы ядра (`ONION_MAX_DISTANCE`, `ONION_MAX_SLOTS`,
 * квантование альфы 1/255), сохранение тумблера включённости и однозначность подсветки чипа.
 */
internal class OnionPresetsTest {

    @Test
    fun catalogIsStableAndDistinct() {
        assertEquals(4, ONION_PRESETS.size, "меню и чипы рассчитаны на четыре пресета")
        assertEquals(
            listOf("pair", "pair2", "prev-only", "keyframes"),
            ONION_PRESETS.map { it.id },
            "идентификаторы попадают в журнал и отчёт — порядок и имена фиксированы",
        )
        assertEquals(ONION_PRESETS.size, ONION_PRESETS.map { it.id }.toSet().size)
        assertEquals(ONION_PRESETS.size, ONION_PRESETS.map { it.label }.toSet().size)
        for (preset in ONION_PRESETS) {
            assertTrue(preset.label.isNotBlank() && preset.hint.isNotBlank())
            assertEquals(preset, onionPresetById(preset.id))
        }
    }

    @Test
    fun everyPresetIsInsideTheRendererLimits() {
        for (preset in ONION_PRESETS) {
            val settings = preset.settings
            assertTrue(settings.before in 0..ONION_MAX_DISTANCE, "${preset.id}: before вне ядра")
            assertTrue(settings.after in 0..ONION_MAX_DISTANCE, "${preset.id}: after вне ядра")
            assertTrue(settings.opacity > 0f && settings.opacity <= 1f, "${preset.id}: opacity")
            assertTrue(settings.falloff in 0f..1f, "${preset.id}: falloff")
            // Санитизация ничего не меняет: иначе пресет «тихо» отличался бы от своего описания.
            assertEquals(preset, preset.sanitized())
            // Слоты не выходят за пределы рендерера и не повторяются.
            val slots = settings.slots
            assertTrue(slots.size <= ONION_MAX_SLOTS, "${preset.id}: слотов больше, чем в ядре")
            assertEquals(slots.size, slots.map { it.slot }.toSet().size, "${preset.id}: слот дважды")
            for (slot in slots) {
                assertTrue(slot.offset != 0, "${preset.id}: смещение 0 — это текущий кадр")
                assertTrue(slot.alpha >= 1f / 255f, "${preset.id}: альфа ниже квантования")
                assertTrue(slot.alpha <= 1f)
            }
        }
    }

    @Test
    fun previousOnlyPresetHasNoFutureSlots() {
        val preset = ONION_PRESETS.first { it.id == "prev-only" }
        assertEquals(0, preset.settings.after)
        assertTrue(preset.settings.slots.all { it.offset < 0 }, "только прошлые кадры")
        assertEquals(2, preset.settings.slots.size)
    }

    @Test
    fun applyingPresetKeepsTheOnionToggle() {
        val off = OnionSkinSettings(enabled = false, before = 5, after = 5, opacity = 0.9f)
        val applied = off.applyPreset(ONION_PRESETS.first { it.id == "pair2" })
        assertEquals(false, applied.enabled, "пресет не включает кальку за пользователя")
        assertEquals(2, applied.before)
        assertEquals(2, applied.after)
        assertEquals(0.32f, applied.opacity)

        val on = OnionSkinSettings(enabled = true)
        assertEquals(true, on.applyPreset(ONION_PRESETS.first()).enabled, "и не выключает её")
    }

    @Test
    fun activePresetIsDetectedForChipHighlighting() {
        for (preset in ONION_PRESETS) {
            val settings = OnionSkinSettings(enabled = false).applyPreset(preset)
            assertEquals(preset.id, settings.matchingPreset()?.id, "${preset.id}: чип не подсветится")
            // Включённость на подсветку не влияет: она про параметры, а не про тумблер.
            assertEquals(preset.id, settings.copy(enabled = true).matchingPreset()?.id)
        }
        assertNull(OnionSkinSettings(before = 4, after = 4, opacity = 0.11f).matchingPreset())
        assertNull(OnionSkinSettings(before = 1, after = 1, opacity = 0.38f, keyframesOnly = true).matchingPreset())
    }

    @Test
    fun keyframesPresetUsesAlternateTintsAndKeyframeFilter() {
        val preset = ONION_PRESETS.first { it.id == "keyframes" }
        assertTrue(preset.settings.keyframesOnly)
        assertEquals(ONION_PREV_TINTS[1].first, preset.settings.previousTint)
        assertEquals(ONION_NEXT_TINTS[2].first, preset.settings.nextTint)
        assertEquals(6, preset.settings.slots.size, "3 до + 3 после")
    }

    @Test
    fun sanitizingAPresetRepairsOutOfRangeValues() {
        val broken = OnionPreset(
            id = "broken",
            label = "broken",
            hint = "broken",
            settings = OnionSkinSettings(enabled = true, before = 99, after = -3, opacity = 4f, falloff = -2f),
        )
        val clean = broken.sanitized().settings
        assertEquals(ONION_MAX_DISTANCE, clean.before)
        assertEquals(0, clean.after)
        assertEquals(1f, clean.opacity)
        assertEquals(0f, clean.falloff)
    }
}
