package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Спринт 30, P1: контракты FX и символов проверяются без UI и без рендера.
 *
 * Задача блока — «заложить структуры, не рискуя стабильностью», поэтому тесты фиксируют ровно
 * правила: нормализацию стека эффектов и арифметику ссылок на символ (цикл/один раз).
 */
internal class FxSymbolContractsTest {

    @Test
    fun fxStackIsNormalizedAndClamped() {
        val stack = listOf(
            FxLayerSpec(1, "glow", FxKind.GLOW, opacity = 2f, radiusPx = 999f),
            FxLayerSpec(2, "blur", FxKind.BLUR, enabled = false),
            FxLayerSpec(-1, "bad", FxKind.TONE),
        )
        val normalized = FxStackPolicy.normalize(stack)
        assertEquals(2, normalized.size, "невалидный id отброшен")
        assertEquals(1f, normalized[0].opacity, "прозрачность зажата в 0..1")
        assertEquals(FxStackPolicy.MAX_RADIUS_PX, normalized[0].radiusPx, "радиус зажат потолком")
        assertEquals(listOf(1), FxStackPolicy.active(stack).map { it.id }, "выключенный эффект не идёт в рендер")
        assertTrue(FxStackPolicy.cost(stack) in 0f..1f)
        assertEquals(0f, FxStackPolicy.cost(emptyList()))
        assertEquals(FxKind.BLUR, FxKind.fromCode(2))
        assertEquals(null, FxKind.fromCode(99))
    }

    @Test
    fun fxStackKeepsOrderAndLimit() {
        val many = (0 until FxStackPolicy.MAX_STACK + 4).map { FxLayerSpec(it, "fx$it", FxKind.GLOW) }
        val normalized = FxStackPolicy.normalize(many)
        assertEquals(FxStackPolicy.MAX_STACK, normalized.size)
        assertEquals(many.take(FxStackPolicy.MAX_STACK).map { it.id }, normalized.map { it.id }, "порядок стека значим")
    }

    @Test
    fun symbolLoopWrapsAndOneShotClamps() {
        val looped = SymbolSpec(id = 1, name = "walk", startFrame = 10, lengthFrames = 4, loop = true)
        assertEquals(10, SymbolLibraryPolicy.frameFor(looped, 0))
        assertEquals(13, SymbolLibraryPolicy.frameFor(looped, 3))
        assertEquals(10, SymbolLibraryPolicy.frameFor(looped, 4), "цикл заворачивает на первый кадр")
        assertEquals(12, SymbolLibraryPolicy.frameFor(looped, -2), "отрицательное смещение тоже заворачивается")
        val once = SymbolSpec(id = 2, name = "boom", startFrame = 0, lengthFrames = 3, loop = false)
        assertEquals(2, SymbolLibraryPolicy.frameFor(once, 7), "без цикла смещение упирается в последний кадр")
        assertEquals(listOf(looped), SymbolLibraryPolicy.covering(listOf(looped, once), 11))
        assertEquals(3, SymbolLibraryPolicy.nextId(listOf(looped, once)))
        assertTrue(SymbolLibraryPolicy.isValid(looped))
        assertFalse(SymbolLibraryPolicy.isValid(looped.copy(lengthFrames = 0)))
        assertFalse(SymbolLibraryPolicy.isValid(looped.copy(name = " ")))
    }

    @Test
    fun sessionResolvesSymbolInstancesWithoutChangingLegacyPixels() {
        val session = EditableSessionModel.starter(4, 4)
        val walk = SymbolSpec(7, "walk", startFrame = 2, lengthFrames = 3, loop = true)
        val invalid = SymbolSpec(-1, "bad", startFrame = 0, lengthFrames = 2)
        session.setSymbols(listOf(walk, invalid))
        assertEquals(3, session.symbolFrameAt(7, 0), "ссылка до начала диапазона идёт по канонической арифметике")
        assertEquals(2, session.symbolFrameAt(7, 5), "цикл символа заворачивает диапазон")
        assertEquals(listOf(walk), session.symbolsAt(2))
        assertEquals(listOf(walk), session.symbolsAt(4))
        assertTrue(session.symbolsAt(8).isEmpty())
    }
}
