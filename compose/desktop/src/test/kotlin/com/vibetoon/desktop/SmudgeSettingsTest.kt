package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Параметры смоука и учёт обращений к D3D-хосту по потокам.
 *
 * Смоук считается в нативной части (`render/SmudgePolicy.h`) по CPU-копии слоя, поэтому
 * единственное, что должно быть верным на стороне Kotlin, — это передаваемые значения
 * (сила, длина переноса, spacing, давление) и их санитизация: NaN/огромные значения из
 * пресета не должны доезжать до рендера и портить штрих.
 */
class SmudgeSettingsTest {
    @Test
    fun defaultsAreWithinNativeBounds() {
        val clean = SmudgeSettings().sanitized()
        assertEquals(0.65f, clean.strength)
        assertEquals(36f, clean.lengthPx)
        assertEquals(0f, clean.spacingPx)
        assertEquals(0.6f, clean.pressureInfluence)
        // Те же пределы, что у vt::smudge::Params::sanitized().
        assertTrue(clean.strength in 0.01f..1f)
        assertTrue(clean.lengthPx in 1f..4096f)
        assertTrue(clean.spacingPx in 0f..128f)
        assertTrue(clean.pressureInfluence in 0f..1f)
    }

    @Test
    fun invalidValuesAreClampedInsteadOfReachingTheRenderer() {
        val clean = SmudgeSettings(
            strength = Float.NaN,
            lengthPx = -100f,
            spacingPx = 1e9f,
            pressureInfluence = Float.POSITIVE_INFINITY,
        ).sanitized()
        assertEquals(0.65f, clean.strength)
        assertEquals(1f, clean.lengthPx)
        assertEquals(128f, clean.spacingPx)
        assertEquals(0.6f, clean.pressureInfluence)

        val tooBig = SmudgeSettings(strength = 5f, lengthPx = 1e9f, spacingPx = -5f, pressureInfluence = 9f).sanitized()
        assertEquals(1f, tooBig.strength)
        assertEquals(4096f, tooBig.lengthPx)
        assertEquals(0f, tooBig.spacingPx)
        assertEquals(1f, tooBig.pressureInfluence)
    }

    @Test
    fun presetsKeepTheirIntentAfterSanitising() {
        // «Мягкий» тянет пигмент дальше «резкого» — это смысл пресетов.
        assertTrue(SmudgeSettings.SOFT.lengthPx > SmudgeSettings.SHARP.lengthPx)
        assertTrue(SmudgeSettings.SHARP.strength > SmudgeSettings.SOFT.strength)
        assertEquals(SmudgeSettings.SOFT, SmudgeSettings.SOFT.sanitized())
        assertEquals(SmudgeSettings.SHARP, SmudgeSettings.SHARP.sanitized())
    }

    @Test
    fun smudgeIsAWireLevelStrokeTool() {
        // Проводной контракт с нативным хостом: 0 кисть, 1 ластик, 2 маркер, 3 смоук.
        assertEquals(3, StrokeTool.SMUDGE.wire)
        assertEquals(StrokeTool.SMUDGE, StudioTool.SMUDGE.strokeTool)
        assertEquals(StudioTool.SMUDGE, StudioTool.fromLetter('s'))
        assertTrue(StudioTool.SMUDGE.isPainting)
    }
}

/**
 * Единый нативный хост: swapchain, ResizeBuffers и Present принадлежат рендер-потоку.
 * EDT только складывает намерения. Серия move/resize событий не должна давать ни одного
 * обращения к D3D с EDT — иначе получаем `vibetoon-edt-watchdog: EDT занят >1.5 c`.
 */
class RenderThreadAccessGuardTest {
    @Test
    fun edtNeverTouchesTheD3DHostDuringAMoveResizeSeries() {
        val guard = RenderThreadAccessGuard()
        // 200 событий перетаскивания/ресайза: каждое только просит кадр у воркера.
        repeat(200) {
            // Намерение с EDT: размер/кольцо обновляются как поля, D3D не трогаем.
            assertFalse(guard.record("resize", threadName = "AWT-EventQueue-0"))
            assertFalse(guard.record("present", threadName = "AWT-EventQueue-0"))
        }
        assertEquals(400L, guard.offThreadCalls, "обращения с EDT учтены, а не потеряны")
        assertEquals(0L, guard.renderThreadCalls)

        // Реальная работа: одна пере-презентация готового кадра на каждый жест.
        repeat(200) { assertTrue(guard.record("present", threadName = RenderThreadAccessGuard.RENDER_THREAD_NAME)) }
        repeat(200) { assertTrue(guard.record("resize", threadName = RenderThreadAccessGuard.RENDER_THREAD_NAME)) }
        assertEquals(400L, guard.renderThreadCalls)
        assertTrue(guard.diagnostics().contains("чужой-поток=400"))
        assertEquals("present@AWT-EventQueue-0", guard.lastOffender)
    }

    @Test
    fun loggingIsThrottledToOneMessagePerSecond() {
        val guard = RenderThreadAccessGuard()
        assertTrue(guard.shouldLog(0L))
        assertFalse(guard.shouldLog(500_000_000L), "второй лог в ту же секунду не нужен")
        assertTrue(guard.shouldLog(1_500_000_000L))
    }

    @Test
    fun ownerThreadIsTheRenderWorker() {
        assertEquals("vibetoon-render", RenderThreadAccessGuard.RENDER_THREAD_NAME)
        val guard = RenderThreadAccessGuard()
        assertTrue(guard.record("present", threadName = RenderThreadAccessGuard.RENDER_THREAD_NAME))
        assertEquals(0L, guard.offThreadCalls)
        assertTrue(guard.diagnostics().contains("рендер-поток=1"))
    }
}
