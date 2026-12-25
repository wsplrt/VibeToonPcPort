package com.vibetoon.desktop

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P0-п.5 «Управление холстом как в Krita»: зум колесом привязан к курсору — точка холста под
 * мышью не смещается при масштабировании, а панорама пересчитывается в пикселях кадра.
 */
class ZoomAnchorTest {
    private val width = 1600
    private val height = 900

    private fun close(a: Double, b: Double, eps: Double = 1e-3) = abs(a - b) <= eps

    @Test fun pointUnderTheCursorStaysFixedWhileZoomingIn() {
        val zoom = 1f
        val panX = 0f
        val panY = 0f
        val cursorX = 1234.0
        val cursorY = 640.0
        // Точка кадра, которая сейчас под курсором.
        val frame = ZoomAnchor.frameAtScreen(cursorX, cursorY, zoom, panX, panY, width, height)

        val nextZoom = 1.15f
        val pan = assertNotNull(
            ZoomAnchor.panAfterZoom(panX, panY, zoom, nextZoom, cursorX, cursorY, width, height),
        )
        val screen = ZoomAnchor.screenOf(frame.first, frame.second, nextZoom, pan.first, pan.second, width, height)
        assertTrue(close(screen.first, cursorX), "X под курсором не должен смещаться")
        assertTrue(close(screen.second, cursorY), "Y под курсором не должен смещаться")
    }

    @Test fun anchorHoldsWithExistingPanAndZoomOut() {
        val zoom = 2.4f
        val panX = -320f
        val panY = 145f
        val cursorX = 210.0
        val cursorY = 700.0
        val frame = ZoomAnchor.frameAtScreen(cursorX, cursorY, zoom, panX, panY, width, height)

        val nextZoom = 2.4f / 1.15f
        val pan = assertNotNull(ZoomAnchor.panAfterZoom(panX, panY, zoom, nextZoom, cursorX, cursorY, width, height))
        val screen = ZoomAnchor.screenOf(frame.first, frame.second, nextZoom, pan.first, pan.second, width, height)
        assertTrue(close(screen.first, cursorX))
        assertTrue(close(screen.second, cursorY))
    }

    @Test fun zoomInTheCanvasCentreKeepsThePanUnchanged() {
        // Курсор ровно в центре кадра — панорама не должна «уезжать».
        val pan = assertNotNull(
            ZoomAnchor.panAfterZoom(0f, 0f, 1f, 2f, width * 0.5, height * 0.5, width, height),
        )
        assertEquals(0f, pan.first)
        assertEquals(0f, pan.second)
    }

    @Test fun unchangedOrInvalidZoomIsNotAnOperation() {
        assertNull(ZoomAnchor.panAfterZoom(0f, 0f, 1f, 1f, 10.0, 10.0, width, height))
        assertNull(ZoomAnchor.panAfterZoom(0f, 0f, 0f, 2f, 10.0, 10.0, width, height))
        assertNull(ZoomAnchor.panAfterZoom(0f, 0f, 1f, Float.NaN, 10.0, 10.0, width, height))
        assertNull(ZoomAnchor.panAfterZoom(0f, 0f, 1f, 2f, 10.0, 10.0, 0, 0))
    }

    @Test fun screenAndFrameConversionsAreInverse() {
        val zoom = 0.75f
        val panX = 44f
        val panY = -18f
        for (sx in listOf(0.0, 320.0, 800.0, 1599.0)) {
            for (sy in listOf(0.0, 200.0, 450.0, 899.0)) {
                val frame = ZoomAnchor.frameAtScreen(sx, sy, zoom, panX, panY, width, height)
                val screen = ZoomAnchor.screenOf(frame.first, frame.second, zoom, panX, panY, width, height)
                assertTrue(close(screen.first, sx) && close(screen.second, sy))
            }
        }
    }

    @Test fun wheelStepsMapToExpectedFactors() {
        // Тот же шаг, что в обработчике колеса: 15 % за щелчок, вверх — приближение.
        var factor = 1f
        repeat(3) { factor *= 1.15f }
        assertTrue(abs(factor - 1.520875f) < 1e-6f)
        var out = 1f
        repeat(2) { out *= 1f / 1.15f }
        assertTrue(out < 1f)
    }
}
