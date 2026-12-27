package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Спринт 29, блок 1 и 3: слоты таймлайна, шкала времени, раскладка дорожки ключей и единый
 * контрол кривой.
 *
 * Проверяются именно инварианты, из-за которых спринт и затевался:
 *  * две панели не могут быть видимы одновременно (взаимоисключающие слоты);
 *  * высота слота никогда не нулевая и не меньше нижней границы — иначе рядом схлопывается холст;
 *  * шкала и дорожка считают одно и то же «кадр ↔ пиксель»;
 *  * переход по ключам идёт по ключам всех типов (порт `KeyMode.step` мобильного VibeToon);
 *  * профиль кривой у контрола один и тот же для миниатюры и для `CurveMath`.
 */
internal class TimelineSlotTest {

    @Test
    fun modesAreMutuallyExclusiveSlots() {
        val frame = TimelineSlotPlan.of(TimelineMode.FRAME_BY_FRAME, frameCount = 12, tracksHeightDp = 200f)
        val keys = TimelineSlotPlan.of(TimelineMode.KEYFRAMES, frameCount = 12, tracksHeightDp = 200f)
        assertTrue(frame.frameByFrameVisible && !frame.keyframesVisible, "покадровый режим показывает только панель кадров")
        assertTrue(keys.keyframesVisible && !keys.frameByFrameVisible, "режим ключей показывает только панель ключей")
        assertTrue(frame.exclusive && keys.exclusive, "ровно одна панель на слот")
        assertEquals(frame.panelHeightDp, keys.panelHeightDp, "панели одной высоты: переключение не прыгает")
        assertEquals(200f, frame.panelHeightDp)
        assertEquals(TimelineSlot.FRAME_BY_FRAME, frame.slot)
        assertEquals(TimelineSlot.KEYFRAMES, keys.slot)
    }

    @Test
    fun slotNeverCollapsesToZeroHeight() {
        // Именно нулевая высота панели доки давала холст 0×0 в sprint 28.
        val tiny = TimelineSlotPlan.of(TimelineMode.FRAME_BY_FRAME, frameCount = 0, tracksHeightDp = 0f)
        assertTrue(tiny.panelHeightDp >= TimelineSlotPlan.MIN_PANEL_HEIGHT_DP, "высота слота не ниже минимума")
        assertTrue(tiny.hasDrawableStrip, "полоса кадров есть даже у пустого проекта")
        assertEquals(1, tiny.frameCount, "пустой проект — один кадр, а не ноль")
        val nan = TimelineSlotPlan.of(TimelineMode.KEYFRAMES, frameCount = 3, tracksHeightDp = Float.NaN)
        assertEquals(TimelineSlotPlan.DEFAULT_PANEL_HEIGHT_DP, nan.panelHeightDp)
    }

    @Test
    fun timeRulerKeepsLabelsReadableAndMapsFramesBothWays() {
        // Узкая дорожка и много кадров: шаг подписей растёт, подписи не слипаются.
        val step = TimeRuler.tickStep(frames = 200, widthPx = 600f)
        assertTrue(step * (600f / 200f) >= TimeRuler.MIN_LABEL_PX, "подпись шире минимума при шаге $step")
        val ticks = TimeRuler.ticks(frames = 200, step = step)
        assertTrue(ticks.first() == 0, "шкала начинается с кадра 0")
        assertTrue(ticks.last() == 199, "последний кадр подписан всегда")
        // Обратный переход: центр кадра указывает на тот же кадр.
        for (frame in listOf(0, 1, 7, 42, 119)) {
            val x = TimeRuler.xOf(frame, frames = 120, widthPx = 960f)
            assertEquals(frame, TimeRuler.frameAt(x, frames = 120, widthPx = 960f), "кадр $frame читается по своему центру")
        }
        // Клик за границей не выходит за проект.
        assertEquals(0, TimeRuler.frameAt(-50f, frames = 10, widthPx = 400f))
        assertEquals(9, TimeRuler.frameAt(9999f, frames = 10, widthPx = 400f))
    }

    @Test
    fun keyTrackPlacesKindsOnStableRowsAndSummarises() {
        val settings = TimelineSettings(
            keys = listOf(
                TimelineKey(0, KeyKind.TRANSFORM),
                TimelineKey(6, KeyKind.TRANSFORM),
                TimelineKey(6, KeyKind.WARP),
            ),
        )
        val keys = KeyTrackLayout.visibleKeys(settings, frames = 12)
        assertEquals(3, keys.size, "все ключи в границах проекта видны")
        assertEquals(0, KeyTrackLayout.rowOf(KeyKind.TRANSFORM), "трансформ — верхняя строка")
        assertEquals(2, KeyTrackLayout.rowOf(KeyKind.WARP), "warp — нижняя строка")
        assertEquals(3, KeyTrackLayout.rowsFor(keys.map { it.kind }), "строк столько, сколько нужно типам")
        assertEquals(3 * KeyTrackLayout.ROW_HEIGHT_DP, KeyTrackLayout.trackHeightDp(keys.map { it.kind }))
        // Ключи за пределами проекта не рисуются: дорожка показывает только существующие кадры.
        assertEquals(1, KeyTrackLayout.visibleKeys(settings, frames = 6).size)
        val summary = KeyTrackLayout.summary(settings, frames = 12)
        assertTrue(summary.contains("3 кл."), "подпись дорожки считает ключи: $summary")
        assertTrue(summary.contains("Warp"), "подпись дорожки называет типы: $summary")
        // Вертикаль: центр строки внутри дорожки.
        assertEquals(9f, KeyTrackLayout.yOf(0, rows = 1, heightPx = 18f))
    }

    @Test
    fun keyNavigationStepsThroughAllKinds() {
        val settings = TimelineSettings(
            keys = listOf(
                TimelineKey(0, KeyKind.TRANSFORM),
                TimelineKey(5, KeyKind.MESH),
                TimelineKey(9, KeyKind.WARP),
            ),
        )
        assertEquals(5, KeyTrackLayout.step(settings, from = 2, forward = true, frames = 12))
        assertEquals(0, KeyTrackLayout.step(settings, from = 2, forward = false, frames = 12))
        assertNull(KeyTrackLayout.step(settings, from = 9, forward = true, frames = 12), "дальше ключей нет")
        assertEquals(9, KeyTrackLayout.step(settings, from = 5, forward = true, frames = 12), "шаг идёт и по Warp-ключам")
    }

    @Test
    fun frameStripColumnStaysBetweenBounds() {
        assertEquals(FrameStripLayout.MIN_COLUMN_DP, FrameStripLayout.columnWidthDp(frames = 120, availableWidthDp = 400f))
        assertEquals(FrameStripLayout.MAX_COLUMN_DP, FrameStripLayout.columnWidthDp(frames = 2, availableWidthDp = 900f))
        val column = FrameStripLayout.columnWidthDp(frames = 12, availableWidthDp = 360f)
        assertTrue(column in FrameStripLayout.MIN_COLUMN_DP..FrameStripLayout.MAX_COLUMN_DP)
        assertTrue(FrameStripLayout.thumbSizeDp(column, 30f) >= 8f, "мини-превью не вырождается")
        assertEquals(12, FrameStripLayout.visibleFrames(12, 360f, 30f))
    }

    @Test
    fun curveControlHasOneModelForThumbnailAndMath() {
        assertEquals(CurvePreset.EASE_IN, CurveProfileModel.next(CurvePreset.LINEAR))
        assertEquals(CurvePreset.CUSTOM, CurveProfileModel.previous(CurvePreset.LINEAR))
        // Цикл замкнут: пять профилей, пятый клик возвращает первый.
        var preset = CurvePreset.LINEAR
        repeat(CurvePreset.entries.size) { preset = CurveProfileModel.next(preset) }
        assertEquals(CurvePreset.LINEAR, preset)
        // Миниатюра считается тем же `CurveMath`, что оверлей и воспроизведение.
        for (entry in CurvePreset.entries) {
            val values = CurveProfileModel.thumbnail(entry, steps = 24)
            assertEquals(25, values.size)
            assertTrue(kotlin.math.abs(values.first()) < 1e-4f, "кривая начинается в 0: $entry")
            assertTrue(kotlin.math.abs(values.last() - 1f) < 1e-4f, "кривая заканчивается в 1: $entry")
            assertTrue(
                kotlin.math.abs(CurveMath.bezierEase(0.5f, entry) - values[12]) < 1e-5f,
                "миниатюра $entry не расходится с CurveMath.sample",
            )
        }
        val settingsForLabel = TimelineSettings(curve = CurvePreset.EASE_OUT, gapFill = GapFillMode.LINEAR)
        val describe = CurveProfileModel.describe(settingsForLabel)
        assertTrue(describe.contains("Ease Out"), "подпись контрола называет профиль: $describe")
        assertTrue(
            describe.contains(settingsForLabel.gapFill.label),
            "подпись контрола называет режим заполнения: $describe",
        )
        assertEquals("In-Out", CurveProfileModel.shortLabel(CurvePreset.EASE_IN_OUT))
    }
}
