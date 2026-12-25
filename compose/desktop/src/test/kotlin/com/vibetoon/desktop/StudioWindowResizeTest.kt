package com.vibetoon.desktop

import java.awt.Cursor
import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Frameless window resize math: every edge/corner drag must move exactly the edges it owns, keep the
 * opposite edge anchored, never invert the window and never drift on the free axis. A screen-space
 * delta means the same delta must always produce the same rectangle (no feedback from the window
 * rectangle the drag itself produced).
 */
class StudioWindowResizeTest {
    private val start = Rectangle(100, 200, 800, 600)
    private val minimum = Dimension(720, 480)

    @Test fun everyEdgeOwnsItsCursor() {
        assertEquals(Cursor.N_RESIZE_CURSOR, StudioResizeEdge.TOP.cursorType)
        assertEquals(Cursor.S_RESIZE_CURSOR, StudioResizeEdge.BOTTOM.cursorType)
        assertEquals(Cursor.W_RESIZE_CURSOR, StudioResizeEdge.LEFT.cursorType)
        assertEquals(Cursor.E_RESIZE_CURSOR, StudioResizeEdge.RIGHT.cursorType)
        assertEquals(Cursor.NW_RESIZE_CURSOR, StudioResizeEdge.TOP_LEFT.cursorType)
        assertEquals(Cursor.NE_RESIZE_CURSOR, StudioResizeEdge.TOP_RIGHT.cursorType)
        assertEquals(Cursor.SW_RESIZE_CURSOR, StudioResizeEdge.BOTTOM_LEFT.cursorType)
        assertEquals(Cursor.SE_RESIZE_CURSOR, StudioResizeEdge.BOTTOM_RIGHT.cursorType)
        assertEquals(
            StudioResizeEdge.entries.size,
            StudioResizeEdge.entries.map { it.cursorType }.toSet().size,
            "two edges share a cursor, so one of them would be indistinguishable",
        )
        for (edge in StudioResizeEdge.entries) {
            assertTrue(edge.cursorType in setOf(Cursor.N_RESIZE_CURSOR, Cursor.S_RESIZE_CURSOR, Cursor.W_RESIZE_CURSOR, Cursor.E_RESIZE_CURSOR, Cursor.NW_RESIZE_CURSOR, Cursor.NE_RESIZE_CURSOR, Cursor.SW_RESIZE_CURSOR, Cursor.SE_RESIZE_CURSOR), "$edge")
        }
    }

    @Test fun edgesGrabOneAxisAndCornersGrabTwo() {
        for (edge in listOf(StudioResizeEdge.TOP, StudioResizeEdge.BOTTOM)) {
            assertTrue(edge.grabsTop != edge.grabsBottom, "$edge")
            assertEquals(edge.grabsLeft, false, "$edge")
            assertEquals(edge.grabsRight, false, "$edge")
        }
        for (edge in listOf(StudioResizeEdge.LEFT, StudioResizeEdge.RIGHT)) {
            assertTrue(edge.grabsLeft != edge.grabsRight, "$edge")
            assertEquals(edge.grabsTop, false, "$edge")
            assertEquals(edge.grabsBottom, false, "$edge")
        }
        for (edge in listOf(StudioResizeEdge.TOP_LEFT, StudioResizeEdge.TOP_RIGHT, StudioResizeEdge.BOTTOM_LEFT, StudioResizeEdge.BOTTOM_RIGHT)) {
            assertTrue(edge.grabsLeft != edge.grabsRight, "$edge")
            assertTrue(edge.grabsTop != edge.grabsBottom, "$edge")
        }
    }

    @Test fun rightEdgeGrowsWidthAndKeepsTheOrigin() {
        assertEquals(Rectangle(100, 200, 840, 600), resized(StudioResizeEdge.RIGHT, 40, 0))
        assertEquals(Rectangle(100, 200, 760, 600), resized(StudioResizeEdge.RIGHT, -40, 0))
    }

    @Test fun leftEdgeMovesTheOriginAndKeepsTheRightEdge() {
        val wider = resized(StudioResizeEdge.LEFT, -40, 0)
        assertEquals(Rectangle(60, 200, 840, 600), wider)
        assertEquals(900, wider.x + wider.width)

        val narrower = resized(StudioResizeEdge.LEFT, 40, 0)
        assertEquals(Rectangle(140, 200, 760, 600), narrower)
        assertEquals(900, narrower.x + narrower.width)
    }

    @Test fun topEdgeMovesTheOriginAndKeepsTheBottomEdge() {
        val taller = resized(StudioResizeEdge.TOP, 0, -50)
        assertEquals(Rectangle(100, 150, 800, 650), taller)
        assertEquals(800, taller.y + taller.height)

        val shorter = resized(StudioResizeEdge.TOP, 0, 50)
        assertEquals(Rectangle(100, 250, 800, 550), shorter)
        assertEquals(800, shorter.y + shorter.height)
    }

    @Test fun bottomEdgeGrowsHeightAndKeepsTheTopEdge() {
        assertEquals(Rectangle(100, 200, 800, 640), resized(StudioResizeEdge.BOTTOM, 0, 40))
        assertEquals(Rectangle(100, 200, 800, 560), resized(StudioResizeEdge.BOTTOM, 0, -40))
    }

    @Test fun cornersResizeBothAxes() {
        assertEquals(Rectangle(100, 200, 820, 610), resized(StudioResizeEdge.BOTTOM_RIGHT, 20, 10))
        assertEquals(Rectangle(80, 190, 820, 610), resized(StudioResizeEdge.TOP_LEFT, -20, -10))
        assertEquals(Rectangle(100, 190, 820, 610), resized(StudioResizeEdge.TOP_RIGHT, 20, -10))
        assertEquals(Rectangle(80, 200, 820, 610), resized(StudioResizeEdge.BOTTOM_LEFT, -20, 10))
    }

    @Test fun clampingTheLeftEdgeKeepsTheWindowFromInverting() {
        // Dragged 500 px to the right: the window would be 300 px wide, so it stops at the minimum
        // and the right edge stays where it was.
        val clamped = resized(StudioResizeEdge.LEFT, 500, 0)
        assertEquals(Rectangle(180, 200, 720, 600), clamped)
        assertEquals(900, clamped.x + clamped.width)
        assertTrue(clamped.width >= minimum.width)
    }

    @Test fun clampingTheTopEdgeKeepsTheWindowFromInverting() {
        val clamped = resized(StudioResizeEdge.TOP, 0, 400)
        assertEquals(Rectangle(100, 320, 800, 480), clamped)
        assertEquals(800, clamped.y + clamped.height)
    }

    @Test fun clampingTheRightEdgeKeepsTheOrigin() {
        val clamped = resized(StudioResizeEdge.RIGHT, -5000, 0)
        assertEquals(Rectangle(100, 200, 720, 600), clamped)
    }

    @Test fun clampingTheBottomEdgeKeepsTheTopEdge() {
        val clamped = resized(StudioResizeEdge.BOTTOM, 0, -5000)
        assertEquals(Rectangle(100, 200, 800, 480), clamped)
    }

    @Test fun clampingOneAxisNeverChangesTheOtherAxis() {
        assertEquals(Rectangle(100, 200, 720, 650), resized(StudioResizeEdge.BOTTOM_RIGHT, -5000, 50))
        assertEquals(Rectangle(180, 320, 720, 480), resized(StudioResizeEdge.TOP_LEFT, 5000, 5000))
    }

    @Test fun aSingleEdgeDragNeverTouchesTheFreeAxis() {
        for (edge in StudioResizeEdge.entries) {
            val before = start
            val after = resized(edge, 17, 11)
            if (!edge.grabsTop && !edge.grabsBottom) {
                assertEquals(before.y, after.y, "$edge moved the top edge")
                assertEquals(before.height, after.height, "$edge resized the height")
            }
            if (!edge.grabsLeft && !edge.grabsRight) {
                assertEquals(before.x, after.x, "$edge moved the left edge")
                assertEquals(before.width, after.width, "$edge resized the width")
            }
        }
    }

    @Test fun theStartRectangleIsNeverMutated() {
        val bounds = Rectangle(100, 200, 800, 600)
        val before = Rectangle(bounds)
        resizedWindowBounds(bounds, StudioResizeEdge.BOTTOM_RIGHT, Point(40, 40), minimum)
        assertEquals(before, bounds)
    }

    @Test fun aZeroDeltaIsTheIdentity() {
        for (edge in StudioResizeEdge.entries) {
            assertEquals(start, resized(edge, 0, 0), "$edge")
        }
    }

    @Test fun theSameScreenDeltaAlwaysProducesTheSameRectangle() {
        // The driver re-applies the total screen delta on every pointer move; re-applying it to the
        // captured start must not accumulate (that drift made the drag crawl).
        val once = resizedWindowBounds(start, StudioResizeEdge.LEFT, Point(-30, 0), minimum)
        val again = resizedWindowBounds(start, StudioResizeEdge.LEFT, Point(-30, 0), minimum)
        assertEquals(once, again)
        assertNotEquals(start, once)
        // Returning the pointer to its origin restores the original rectangle exactly.
        assertEquals(start, resizedWindowBounds(start, StudioResizeEdge.LEFT, Point(0, 0), minimum))
    }

    @Test fun undecoratedWindowsFallBackToADefaultMinimumSize() {
        assertEquals(StudioDefaultMinimumWindowSize, effectiveMinimumSize(null))
        assertEquals(StudioDefaultMinimumWindowSize, effectiveMinimumSize(Dimension(0, 0)))
        assertEquals(StudioDefaultMinimumWindowSize, effectiveMinimumSize(Dimension(-4, 900)))
        assertEquals(StudioDefaultMinimumWindowSize, effectiveMinimumSize(Dimension(900, 0)))
    }

    @Test fun declaredMinimumSizeIsRespectedAndCopied() {
        val declared = Dimension(1000, 700)
        val effective = effectiveMinimumSize(declared)
        assertEquals(declared, effective)
        assertEquals(700, effective.height)
        // The minimum applies to the whole result rectangle: the 800x600 start is under the declared
        // 700 px height, so the height is lifted to the minimum even though only the width was dragged.
        val clamped = resizedWindowBounds(start, StudioResizeEdge.RIGHT, Point(-5000, 0), effective)
        assertEquals(Rectangle(100, 200, 1000, 700), clamped)
    }

    private fun resized(edge: StudioResizeEdge, dx: Int, dy: Int): Rectangle =
        resizedWindowBounds(start, edge, Point(dx, dy), minimum)
}
