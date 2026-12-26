package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Быстрые пресеты кисти (sprint 23): каталог и правило «изменено вручную».
 *
 * Пресеты — чистые данные: каталог, поиск, конвертация библиотечного `.vtbrush` в чип и
 * разложение отличий по полям проверяются без Compose, без JNI и без D3D.
 */
internal class BrushQuickPresetsTest {

    private val builtins = BrushQuickPresets.BUILTINS

    @Test
    fun catalogIsStableDistinctAndInsideEngineLimits() {
        assertTrue(builtins.size >= 6, "чипов должно хватать на основные кисти (было ${builtins.size})")
        assertEquals(builtins.size, builtins.map { it.id }.toSet().size, "идентификаторы уникальны")
        assertEquals(builtins.size, builtins.map { it.label }.toSet().size, "подписи уникальны")
        assertEquals(
            listOf("ink", "ink-soft", "pencil", "marker", "smudge-soft", "smudge-sharp", "eraser"),
            builtins.map { it.id },
            "порядок чипов фиксирован: он же порядок в панели и в отчёте",
        )
        for (quick in builtins) {
            assertTrue(quick.builtin && quick.label.isNotBlank())
            assertEquals(quick.preset, quick.preset.sanitized(), "${quick.id}: пресет уже санитизирован")
            val diameter = quick.preset.diameter
            assertTrue(diameter in MIN_BRUSH_DIAMETER..MAX_BRUSH_DIAMETER, "${quick.id}: размер $diameter вне диапазона")
            assertTrue(quick.preset.opacity in BrushPreset.MIN_OPACITY..1f, "${quick.id}: прозрачность")
            assertTrue(quick.preset.spacing >= BrushPreset.MIN_SPACING, "${quick.id}: spacing")
            assertTrue(quick.paints, "${quick.id}: инструмент пресета должен рисовать")
            assertEquals(quick, BrushQuickPresets.byId(quick.id))
        }
    }

    @Test
    fun appliedPresetIsNotReportedAsManuallyModified() {
        for (quick in builtins) {
            assertTrue(BrushQuickPresets.matches(quick, quick.preset, quick.smudge), "${quick.id}: сразу после применения — не изменён")
            assertTrue(BrushQuickPresets.differences(quick, quick.preset, quick.smudge).isEmpty())
        }
    }

    @Test
    fun subPercentJitterDoesNotCountAsManualChange() {
        // Та же ловушка, что была в журнале [input]: сравнение Float «в лоб» помечало пресет
        // изменённым от дрожания ползунка. Сравнение квантованное — тысячные не считаются.
        val ink = assertNotNull(BrushQuickPresets.byId("ink"))
        val jittered = ink.preset.copy(diameter = ink.preset.diameter + 0.02f, opacity = 1f - 0.001f)
        assertTrue(BrushQuickPresets.matches(ink, jittered), "дрожание в пределах квантования не считается правкой")
        val real = ink.preset.copy(diameter = ink.preset.diameter + 4f)
        assertEquals(listOf("размер"), BrushQuickPresets.differences(ink, real))
    }

    @Test
    fun everyTrackedFieldIsNamedInTheDiff() {
        val ink = assertNotNull(BrushQuickPresets.byId("ink"))
        val base = ink.preset
        // (правка) -> (ожидаемая подпись)
        assertTrue("прозрачность" in BrushQuickPresets.differences(ink, base.copy(opacity = 0.5f)))
        assertTrue("жёсткость" in BrushQuickPresets.differences(ink, base.copy(hardness = 0.1f)))
        assertTrue("spacing" in BrushQuickPresets.differences(ink, base.copy(spacing = 0.4f)))
        assertTrue("стабилизатор" in BrushQuickPresets.differences(ink, base.copy(stabilizer = true)))
        assertTrue("стабилизатор" in BrushQuickPresets.differences(ink, base.copy(stabilizerStrength = 0.9f)))
        assertTrue("сглаживание" in BrushQuickPresets.differences(ink, base.copy(interpolation = StrokeInterpolation.STRONG)))
        assertTrue("Taper" in BrushQuickPresets.differences(ink, base.copy(taper = StrokeTaper(enabled = false))))
        assertTrue("нажим" in BrushQuickPresets.differences(ink, base.copy(pressureSize = 0.05f)))
        assertTrue("инструмент" in BrushQuickPresets.differences(ink, base.copy(tool = StudioTool.MARKER)))
        // Несколько правок сразу — несколько подписей, без дублей.
        val many = BrushQuickPresets.differences(ink, base.copy(diameter = 40f, opacity = 0.4f, spacing = 0.5f))
        assertEquals(listOf("размер", "прозрачность", "spacing"), many)
        assertEquals(many.size, many.toSet().size, "подписи не дублируются")
    }

    @Test
    fun smudgePresetsCarryCpuOnlySettings() {
        val smudges = builtins.filter { it.preset.tool == StudioTool.SMUDGE }
        assertEquals(2, smudges.size, "два смоук-пресета: мягкий и резкий")
        for (quick in smudges) {
            val smudge = assertNotNull(quick.smudge, "${quick.id}: у смоука обязательны параметры переноса")
            assertEquals(smudge, smudge.sanitized(), "${quick.id}: параметры уже в границах")
            assertTrue(smudge.strength in SmudgeSettings.MIN_STRENGTH..1f, "${quick.id}: сила переноса")
            assertTrue(smudge.lengthPx in SmudgeSettings.MIN_LENGTH..SmudgeSettings.MAX_LENGTH, "${quick.id}: длина переноса")
            assertTrue(smudge.spacingPx <= SmudgeSettings.MAX_SPACING, "${quick.id}: spacing смоука")
            // Перенос считается по CPU-копии слоя, поэтому пресет не требует ни одного readback.
            assertTrue(quick.preset.tool == StudioTool.SMUDGE && smudge.pressureInfluence in 0f..1f)
        }
        // Изменение смоука помечает пресет изменённым, но только у смоук-пресета.
        val soft = assertNotNull(BrushQuickPresets.byId("smudge-soft"))
        val other = (soft.smudge ?: SmudgeSettings()).copy(strength = 0.2f)
        assertTrue("смоук" in BrushQuickPresets.differences(soft, soft.preset, other))
        val ink = assertNotNull(BrushQuickPresets.byId("ink"))
        assertFalse("смоук" in BrushQuickPresets.differences(ink, ink.preset, other))
        assertNull(ink.smudge, "у кисти нет параметров смоука")
    }

    @Test
    fun libraryPresetsBecomeUserChipsWithoutCollidingWithBuiltins() {
        val library = listOf(
            BrushPreset(name = "My Ink", diameter = 30f),
            BrushPreset(name = "Rough", diameter = 12f, spacing = 0.3f),
            // Дубликат имени не должен давать два одинаковых чипа.
            BrushPreset(name = "My Ink", diameter = 30f),
        )
        val all = BrushQuickPresets.all(library)
        assertEquals(builtins.size + 2, all.size, "дубликаты по имени схлопываются")
        assertEquals(all.size, all.map { it.id }.toSet().size, "идентификаторы уникальны вместе с библиотекой")
        val user = all.filter { !it.builtin }
        assertEquals(listOf("user:my ink", "user:rough"), user.map { it.id })
        for (quick in user) {
            assertTrue(quick.id.startsWith(BrushQuickPresets.USER_PREFIX))
            assertTrue(quick.label.isNotBlank())
            assertTrue(BrushQuickPresets.matches(quick, quick.preset), "${quick.id}: чип совпадает со своим пресетом")
        }
        assertEquals(user.first(), BrushQuickPresets.byId("user:my ink", library))
        assertNull(BrushQuickPresets.byId("user:нет такого", library))
        assertNull(BrushQuickPresets.byId("", library))
    }

    @Test
    fun libraryOverflowIsBounded() {
        val library = (1..(BrushQuickPresets.MAX_USER + 10)).map { BrushPreset(name = "Brush $it") }
        val all = BrushQuickPresets.all(library)
        assertEquals(builtins.size + BrushQuickPresets.MAX_USER, all.size, "пользовательских чипов не больше лимита")
    }
}
