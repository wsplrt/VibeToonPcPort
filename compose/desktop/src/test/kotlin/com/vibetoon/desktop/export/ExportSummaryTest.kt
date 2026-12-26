package com.vibetoon.desktop.export

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Сводка перед экспортом и пресеты диапазона (sprint 25).
 *
 * Приёмка: «добавь быстрый выбор диапазона прямо из состояния таймлайна» и «аккуратную сводку
 * перед экспортом (формат, разрешение, диапазон, количество кадров и расчётная длительность
 * с учётом GifTiming)». Проверяем ровно эти величины — они же уходят в журнал `[export]`.
 */
internal class ExportSummaryTest {

    @Test
    fun gifDurationUsesQuantisedDelays() {
        // 30 кадров при 24 FPS: точная длительность 1.25 c, GIF выдаёт задержки 4/5 cs,
        // сумма которых тоже 125 cs — сводка обязана показывать фактическую длительность файла.
        val summary = ExportSummaryBuilder.build(
            format = ExportFormat.GIF,
            fps = 24,
            range = null,
            frameCount = 30,
            canvas = 1024 to 768,
        )
        val expected = GifTiming.delaysCs(30, 24).sum() / 100.0
        assertEquals(expected, summary.durationSeconds, 1e-9)
        assertTrue(abs(summary.durationSeconds - 1.25) < 0.02, "24 FPS × 30 кадров ≈ 1.25 c")
        assertEquals("1024×768 px", summary.resolutionText)
        assertEquals(30, summary.frames, "без диапазона экспортируется весь ролик")
    }

    @Test
    fun gifNoteOnlyForQuantisedFps() {
        val exact = ExportSummaryBuilder.build(ExportFormat.GIF, 20, null, 20, 640 to 480)
        assertNull(exact.gifNote, "20 FPS делит 100 — пометка об аппроксимации не нужна")

        val quantised = ExportSummaryBuilder.build(ExportFormat.GIF, 24, null, 20, 640 to 480)
        val note = quantised.gifNote ?: error("24 FPS квантуется — пометка обязана быть")
        assertTrue(note.contains("GIF"), note)

        // Для не-GIF форматов пометки нет: там задержки точные.
        assertNull(ExportSummaryBuilder.build(ExportFormat.MOV, 24, null, 20, null).gifNote)
    }

    @Test
    fun nonGifDurationIsExactDivision() {
        assertEquals(2.0, ExportSummaryBuilder.durationSeconds(ExportFormat.ZIP, 10, 20), 1e-9)
        assertEquals(0.5, ExportSummaryBuilder.durationSeconds(ExportFormat.MOV, 48, 24), 1e-9)
        // Один кадр при любом FPS — одна «порция» времени, а не деление на ноль.
        assertTrue(ExportSummaryBuilder.durationSeconds(ExportFormat.PNG, 60, 1) > 0.0)
    }

    @Test
    fun summaryRespectsRequestedRange() {
        val summary = ExportSummaryBuilder.build(
            format = ExportFormat.GIF,
            fps = 12,
            range = ExportFrameRange(4, 11),
            frameCount = 31,
            canvas = 800 to 600,
        )
        assertEquals(8, summary.frames)
        assertEquals(ExportFrameRange(4, 11), summary.range)
        assertEquals(8, GifTiming.delaysCs(8, 12).size)
        assertTrue(summary.headline().contains("кадры 5–12"), summary.headline())
        assertTrue(summary.headline().contains("8 кадр(ов)"), summary.headline())
        assertTrue(summary.lines().any { it.startsWith("Разрешение: 800×600 px") }, "${summary.lines()}")
    }

    @Test
    fun presetsCoverFullFromActiveAndSingleFrame() {
        assertEquals(ExportFrameRange(0, 30), ExportRangePresets.resolve(ExportRangePreset.FULL, 31, 12))
        assertEquals(
            ExportFrameRange(12, 30),
            ExportRangePresets.resolve(ExportRangePreset.FROM_ACTIVE, 31, 12),
            "«от текущего кадра» тянется до конца ролика",
        )
        assertEquals(ExportFrameRange(12, 12), ExportRangePresets.resolve(ExportRangePreset.SINGLE, 31, 12))
    }

    @Test
    fun presetsClampToTimeline() {
        // Индекс за пределами таймлайна (кадр удалили после выбора) не создаёт пустой диапазон.
        val clamped = ExportRangePresets.resolve(ExportRangePreset.FROM_ACTIVE, 4, 99)
        assertEquals(ExportFrameRange(3, 3), clamped)
        assertEquals(1, clamped.count)
        // Один кадр в ролике: все пресеты дают один и тот же непустой диапазон.
        for (preset in ExportRangePreset.entries) {
            assertEquals(1, ExportRangePresets.resolve(preset, 1, 0).count, "$preset")
        }
    }

    @Test
    fun activePresetIsHighlightedForChipState() {
        val full = ExportRangePresets.active(null, 31, 5)
        assertEquals(ExportRangePreset.FULL, full)
        assertEquals(
            ExportRangePreset.FROM_ACTIVE,
            ExportRangePresets.active(ExportFrameRange(5, 30), 31, 5),
        )
        assertEquals(
            ExportRangePreset.SINGLE,
            ExportRangePresets.active(ExportFrameRange(5, 5), 31, 5),
        )
        // Ручной диапазон не подсвечивает ни один пресет — это честно.
        assertNull(ExportRangePresets.active(ExportFrameRange(2, 7), 31, 5))
    }
}
