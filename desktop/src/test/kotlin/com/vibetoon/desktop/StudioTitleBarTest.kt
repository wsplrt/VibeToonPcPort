package com.vibetoon.desktop

import java.awt.Frame
import java.awt.Point
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Frameless title bar: right-aligned buttons ride on screen-space drag math, not window-local coords. */
class StudioTitleBarTest {
    @Test fun dragFollowsTheScreenPointerDelta() {
        val windowStart = Point(200, 120)
        val pointerStart = Point(900, 400)
        assertEquals(Point(215, 380), draggedWindowLocation(windowStart, pointerStart, Point(915, 660)))
    }

    @Test fun dragNeverUsesTheMovingWindowPosition() {
        // The same anchor and pointer must always produce the same location: a delta that came from
        // window-local coordinates would drift as soon as the window has moved once.
        val windowStart = Point(0, 0)
        val pointerStart = Point(500, 500)
        val first = draggedWindowLocation(windowStart, pointerStart, Point(510, 500))
        val second = draggedWindowLocation(windowStart, pointerStart, Point(510, 500))
        assertEquals(Point(10, 0), first)
        assertEquals(first, second)
    }

    @Test fun onePixelPointerMovesTheWindowOnePixel() {
        // Integer truncation of sub-pixel gesture deltas used to swallow slow drags entirely.
        assertEquals(Point(8, 7), draggedWindowLocation(Point(7, 7), Point(50, 50), Point(51, 50)))
        assertEquals(Point(7, 6), draggedWindowLocation(Point(7, 7), Point(50, 50), Point(50, 49)))
    }

    @Test fun maximizedFramesAreNotDragged() {
        assertFalse(isMaximizedState(0))
        assertFalse(isMaximizedState(Frame.MAXIMIZED_VERT))
        assertFalse(isMaximizedState(Frame.MAXIMIZED_HORIZ))
        assertTrue(isMaximizedState(Frame.MAXIMIZED_BOTH))
        assertTrue(isMaximizedState(Frame.MAXIMIZED_BOTH or Frame.ICONIFIED))
        assertFalse(isFrameMaximized(null))
    }
}
