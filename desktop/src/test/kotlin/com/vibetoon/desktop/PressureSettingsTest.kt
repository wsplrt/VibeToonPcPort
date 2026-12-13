package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Настройки нажима обязаны совпадать с тем, что считает нативный хост
 * (DesktopRenderHost::pressureShaped/pressureOpacityFactor/pressureRadiusFactor),
 * иначе предпросмотр в окне Settings начнёт «врать» про холст.
 */
internal class PressureSettingsTest {
    @Test
    fun defaultsKeepPreviousBehaviour() {
        val s = PressureSettings()
        // gamma=1 → кривая нейтральна
        assertEquals(0.25f, s.shaped(0.25f), 1e-6f)
        assertEquals(1f, s.shaped(1f), 1e-6f)
        // размер от нажима не зависит
        assertEquals(1f, s.radiusFactor(0f), 1e-6f)
        assertEquals(1f, s.radiusFactor(1f), 1e-6f)
        // непрозрачность пропорциональна нажиму (как до появления настроек)
        assertEquals(0.25f, s.opacityFactor(0.25f), 1e-6f)
        assertEquals(1f, s.opacityFactor(1f), 1e-6f)
    }

    @Test
    fun influencesScaleMonotonically() {
        val s = PressureSettings(gamma = 1f, sizeInfluence = 0.6f, alphaInfluence = 0.4f)
        assertEquals(1f, s.radiusFactor(1f), 1e-6f)
        assertEquals(0.4f, s.radiusFactor(0f), 1e-6f)
        assertEquals(1f, s.opacityFactor(1f), 1e-6f)
        assertEquals(0.6f, s.opacityFactor(0f), 1e-6f)
        var previous = -1f
        for (i in 0..10) {
            val p = i / 10f
            val factor = s.opacityFactor(p)
            assertTrue(factor >= previous - 1e-6f, "opacity factor должен расти с нажимом")
            previous = factor
        }
    }

    @Test
    fun curveShapesLightPressure() {
        val soft = PressureSettings(gamma = 0.5f)
        val hard = PressureSettings(gamma = 2f)
        assertTrue(soft.shaped(0.25f) > 0.25f, "gamma<1 поднимает лёгкое нажатие")
        assertTrue(hard.shaped(0.25f) < 0.25f, "gamma>1 опускает лёгкое нажатие")
        assertEquals(1f, soft.shaped(1f), 1e-6f)
        assertEquals(0f, hard.shaped(0f), 1e-6f)
    }

    @Test
    fun invalidValuesAreSanitized() {
        val s = PressureSettings(gamma = Float.NaN, sizeInfluence = 7f, alphaInfluence = -3f).sanitized()
        assertEquals(1f, s.gamma, 1e-6f)
        assertEquals(1f, s.sizeInfluence, 1e-6f)
        assertEquals(0f, s.alphaInfluence, 1e-6f)
        val clamped = PressureSettings(gamma = 100f, sizeInfluence = 0.5f, alphaInfluence = 0.5f).sanitized()
        assertEquals(PressureSettings.MAX_GAMMA, clamped.gamma, 1e-6f)
    }

    @Test
    fun adaptivePixelBudgetStaysInsideItsBounds() {
        val budget = EditableSessionModel.adaptivePixelBudget()
        assertTrue(budget >= EditableSessionModel.MAX_WORKING_PIXEL_BYTES, "бюджет не ниже нижней границы")
        assertTrue(budget <= EditableSessionModel.MAX_ADAPTIVE_PIXEL_BYTES, "бюджет не выше верхней границы")
        // Сессия без явного переопределения берёт адаптивный бюджет.
        val starter = EditableSessionModel.starter(64, 64)
        assertEquals(EditableSessionModel.adaptivePixelBudget(), starter.workingPixelBudget)
        // Явное переопределение (используется тестами) имеет приоритет.
        assertEquals(1234L, EditableSessionModel.starter(64, 64, 1234L).workingPixelBudget)
    }
}
