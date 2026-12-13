package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Пирог-меню: попадание в сектор, выбор действия по отпусканию и — главное — свободное
 * вращение холста, когда курсор выведен за пределы колеса и обводится вокруг центра.
 */
internal class PieMenuControllerTest {
    private class Recorder {
        val picked = mutableListOf<PieAction>()
        val rotations = mutableListOf<Float>()
        fun total(): Float = rotations.sum()
    }

    private fun controller(rec: Recorder) = PieMenuController(
        onPick = { rec.picked += it },
        onRotate = { rec.rotations += it },
    ).apply { scale = 1f }

    @Test
    fun sectorIndexMapsTopToFirstSector() {
        assertEquals(0, PieMenuController.sectorIndex(0f, 8))       // верх — кисть
        assertEquals(2, PieMenuController.sectorIndex(90f, 8))      // справа
        assertEquals(4, PieMenuController.sectorIndex(180f, 8))     // низ
        assertEquals(6, PieMenuController.sectorIndex(270f, 8))     // слева
        assertEquals(0, PieMenuController.sectorIndex(360f, 8))
        assertEquals(0, PieMenuController.sectorIndex(-720f, 8))
    }

    @Test
    fun hoverInsideRingSelectsSectorAndApplyOnRelease() {
        val rec = Recorder()
        val pie = controller(rec)
        pie.showAt(500, 500)
        val radius = (pie.inner + pie.outer) / 2f
        // Точка справа от центра: третий сектор (ERASER в порядке колеса).
        pie.pointerMoved((500 + radius).toInt(), 500)
        assertEquals(PieAction.ERASER, pie.hovered)
        pie.commit(500 + radius.toInt(), 500)
        assertEquals(listOf(PieAction.ERASER), rec.picked)
        assertTrue(!pie.isOpen)
    }

    @Test
    fun centerDiscResetsView() {
        val rec = Recorder()
        val pie = controller(rec)
        pie.showAt(300, 300)
        pie.pointerMoved(302, 298)
        assertEquals(PieAction.RESET, pie.hovered)
        pie.commit(302, 298)
        assertEquals(listOf(PieAction.RESET), rec.picked)
    }

    @Test
    fun releasingOutsideRingAppliesNothing() {
        val rec = Recorder()
        val pie = controller(rec)
        pie.showAt(200, 200)
        pie.pointerMoved(200, 200 - (pie.outer + 100).toInt())
        // За пределами кольца — это жест вращения, а не сектор.
        assertNull(pie.hovered)
        pie.commit(200, 200 - (pie.outer + 100).toInt())
        assertTrue(rec.picked.isEmpty())
    }

    @Test
    fun movingCursorAroundCenterRotatesCanvas() {
        val rec = Recorder()
        val pie = controller(rec)
        pie.showAt(400, 400)
        val r = (pie.outer + 40f).toInt()
        // Обводим курсором четверть круга (сверху → вправо) за 9 шагов по 10°.
        for (step in 0..9) {
            val angle = Math.toRadians((-90.0 + step * 10.0))
            val x = 400 + (Math.cos(angle) * r).toInt()
            val y = 400 + (Math.sin(angle) * r).toInt()
            pie.pointerMoved(x, y)
        }
        assertTrue(pie.rotating)
        assertEquals(90f, rec.total(), 2f)
        assertEquals(0, rec.picked.size)
    }

    @Test
    fun fullCircleReturnsToZeroRotation() {
        val rec = Recorder()
        val pie = controller(rec)
        pie.showAt(0, 0)
        val r = (pie.outer + 60f).toInt()
        for (step in 0..120) {
            val angle = Math.toRadians(step * 3.0 - 90.0)
            pie.pointerMoved((Math.cos(angle) * r).toInt(), (Math.sin(angle) * r).toInt())
        }
        // Полный оборот: суммарный поворот ≈ 360°, но по частям (ни одного скачка > 180°).
        assertEquals(360f, rec.total(), 6f)
        assertTrue(rec.rotations.all { kotlin.math.abs(it) <= 180f })
    }

    @Test
    fun returningInsideRingStopsRotation() {
        val rec = Recorder()
        val pie = controller(rec)
        pie.showAt(100, 100)
        val outside = (pie.outer + 50f).toInt()
        pie.pointerMoved(100 + outside, 100)
        assertTrue(pie.rotating)
        val inside = ((pie.inner + pie.outer) / 2f).toInt()
        pie.pointerMoved(100 + inside, 100)
        assertTrue(!pie.rotating)
        assertEquals(0f, pie.gestureDegrees, 0.001f)
    }

    @Test
    fun cancelClosesWithoutAction() {
        val rec = Recorder()
        val pie = controller(rec)
        pie.showAt(10, 10)
        pie.pointerMoved(10, 10)
        pie.hide()
        assertTrue(!pie.isOpen)
        assertTrue(rec.picked.isEmpty())
        // Повторное закрытие безопасно.
        pie.hide()
    }

    @Test
    fun everySectorUsesAnExistingAssetPath() {
        assertEquals(8, PieAction.WHEEL.size)
        for (action in PieAction.entries) {
            assertTrue(action.icon.startsWith("assets/tabler/"), "${action.name}: ${action.icon}")
            assertTrue(action.icon.endsWith(".svg"))
        }
    }
}
