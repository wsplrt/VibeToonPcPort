package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Спринт 21, п.2: меню на панелях открываются плавно, но не «медленно», и первый кадр уже
 * виден — иначе на старте анимации просвечивает фон окна под попапом.
 */
class MenuAnimationTest {
    @Test fun openAnimationIsShortButVisible() {
        assertTrue(MenuAnimationPolicy.isSmooth())
        assertTrue(MenuAnimationPolicy.OPEN_MILLIS in MenuAnimationPolicy.SMOOTH_MILLIS)
        assertEquals(110..150, MenuAnimationPolicy.SMOOTH_MILLIS)
        // 400 мс «плавно» ощущается как лаг, 0 мс — как рывок.
        assertFalse(MenuAnimationPolicy.isSmooth(0))
        assertFalse(MenuAnimationPolicy.isSmooth(400))
    }

    @Test fun firstFrameIsVisibleAndScaleIsSubtle() {
        assertTrue(MenuAnimationPolicy.firstFrameVisible())
        assertTrue(MenuAnimationPolicy.scaleIsSubtle())
        // Полностью прозрачный первый кадр — это и было «мигание пустым/белым».
        assertFalse(MenuAnimationPolicy.firstFrameVisible(alpha = 0f))
        assertFalse(MenuAnimationPolicy.firstFrameVisible(alpha = 1f))
        // Прыжок из нуля выглядит как «хлопок», а не как раскрытие.
        assertFalse(MenuAnimationPolicy.scaleIsSubtle(0f))
        assertFalse(MenuAnimationPolicy.scaleIsSubtle(1.4f))
        assertTrue(MenuAnimationPolicy.SLIDE_DP in 1f..12f)
    }

    @Test fun popupWarmupRunsOnlyForRealStudioWindow() {
        assertEquals(PopupWarmupMode.WARM, PopupWarmupPlan.decide(smoke = false, triangle = false, alreadyWarmed = false))
        assertTrue(PopupWarmupPlan.shouldWarm(smoke = false, triangle = false, alreadyWarmed = false))
        // Smoke сравнивает кадры: лишнее окно попапа не должно в них попадать.
        assertEquals(PopupWarmupMode.SKIP_SMOKE, PopupWarmupPlan.decide(smoke = true, triangle = false, alreadyWarmed = false))
        assertEquals(PopupWarmupMode.SKIP_TRIANGLE, PopupWarmupPlan.decide(smoke = false, triangle = true, alreadyWarmed = false))
        // Второй раз прогревать нечего.
        assertEquals(PopupWarmupMode.SKIP_ALREADY_WARMED, PopupWarmupPlan.decide(smoke = false, triangle = false, alreadyWarmed = true))
        assertFalse(PopupWarmupPlan.shouldWarm(smoke = false, triangle = false, alreadyWarmed = true))
        assertTrue(PopupWarmupPlan.WARMUP_LIFETIME_MILLIS in 100L..2_000L)
    }
}
