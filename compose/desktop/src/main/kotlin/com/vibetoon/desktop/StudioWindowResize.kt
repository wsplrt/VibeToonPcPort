package com.vibetoon.desktop

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Frame
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.Window as AwtWindow

/**
 * Edge/corner resizing for the frameless studio window (item 8: window management).
 *
 * The studio window is `undecorated = true`, so Windows gives it no resize border. Two things make
 * resizing possible here without touching the native canvas:
 *
 * - [StudioWindowResizeHandles] draws thin, invisible grab strips on the outermost
 *   [StudioResizeBorder] of the window and sets the matching resize cursor with
 *   `Modifier.pointerHoverIcon`. The strips live above Compose chrome only: at every edge the
 *   strips overlap the title bar, the tool dock, the layers dock or the status bar — never the
 *   `SwingPanel` that hosts the native canvas, because that interop panel is always inset by the
 *   docks and the status bar. Interop (heavyweight/lightweight) therefore cannot swallow the
 *   gestures.
 * - The gesture is translated into a new window rectangle by the pure [resizedWindowBounds] math,
 *   driven by the *screen* pointer delta exactly like the title-bar drag (see [draggedWindowLocation]).
 *   A window-local delta would feed the size change back into the pointer delta and make the
 *   resize stutter, creep or oscillate.
 *
 * Callers wrap the whole window content in [StudioWindowResizeFrame] and are expected to declare a
 * sane `window.minimumSize` (the drag math falls back to [StudioDefaultMinimumWindowSize]).
 */
internal enum class StudioResizeEdge(val cursorType: Int) {
    TOP(Cursor.N_RESIZE_CURSOR),
    BOTTOM(Cursor.S_RESIZE_CURSOR),
    LEFT(Cursor.W_RESIZE_CURSOR),
    RIGHT(Cursor.E_RESIZE_CURSOR),
    TOP_LEFT(Cursor.NW_RESIZE_CURSOR),
    TOP_RIGHT(Cursor.NE_RESIZE_CURSOR),
    BOTTOM_LEFT(Cursor.SW_RESIZE_CURSOR),
    BOTTOM_RIGHT(Cursor.SE_RESIZE_CURSOR),
    ;

    /** True when the drag moves the window's left edge (and therefore its `x` origin). */
    internal val grabsLeft: Boolean
        get() = this == LEFT || this == TOP_LEFT || this == BOTTOM_LEFT

    /** True when the drag moves the window's right edge (width changes, `x` stays). */
    internal val grabsRight: Boolean
        get() = this == RIGHT || this == TOP_RIGHT || this == BOTTOM_RIGHT

    /** True when the drag moves the window's top edge (and therefore its `y` origin). */
    internal val grabsTop: Boolean
        get() = this == TOP || this == TOP_LEFT || this == TOP_RIGHT

    /** True when the drag moves the window's bottom edge (height changes, `y` stays). */
    internal val grabsBottom: Boolean
        get() = this == BOTTOM || this == BOTTOM_LEFT || this == BOTTOM_RIGHT

    /** AWT resize cursor for this edge; the shared predefined instances, so no cursor is leaked. */
    internal val cursor: Cursor
        get() = Cursor.getPredefinedCursor(cursorType)
}

/** Thickness of the invisible grab strip along every window edge. */
internal val StudioResizeBorder = 5.dp

/** Side of the square grab strip in each window corner; corner strips take priority over edges. */
internal val StudioResizeCorner = 14.dp

/** Used only when the window declares no usable `minimumSize`. */
internal val StudioDefaultMinimumWindowSize = Dimension(720, 480)

/**
 * Minimum window size for a resize drag: the declared `minimumSize` when it is usable, otherwise
 * [StudioDefaultMinimumWindowSize]. A declared `0x0` (the AWT default) would let a drag collapse the
 * window into nothing, which also hides the grab strips and makes the window unrecoverable.
 */
internal fun effectiveMinimumSize(declared: Dimension?): Dimension =
    if (declared != null && declared.width > 0 && declared.height > 0) {
        Dimension(declared.width, declared.height)
    } else {
        Dimension(StudioDefaultMinimumWindowSize.width, StudioDefaultMinimumWindowSize.height)
    }

/**
 * Pure resize math: applies a screen-space [delta] to the dragged [edge] of [start].
 *
 * The edge opposite the dragged one stays put; the dragged edge follows the pointer until the
 * window reaches [minimum], after which it is clamped (the window never inverts and never grows
 * back past the pointer). Dragging `TOP_LEFT` only affects `x`/`width` and `y`/`height` together;
 * an edge drag never changes the perpendicular axis, so there is no drift on the free axis.
 */
internal fun resizedWindowBounds(
    start: Rectangle,
    edge: StudioResizeEdge,
    delta: Point,
    minimum: Dimension,
): Rectangle {
    val minWidth = minimum.width.coerceAtLeast(1)
    val minHeight = minimum.height.coerceAtLeast(1)
    var x = start.x
    var y = start.y
    var width = start.width
    var height = start.height
    if (edge.grabsLeft) {
        x += delta.x
        width -= delta.x
    }
    if (edge.grabsRight) width += delta.x
    if (edge.grabsTop) {
        y += delta.y
        height -= delta.y
    }
    if (edge.grabsBottom) height += delta.y
    if (width < minWidth) {
        // Clamped: the right edge is the anchor, so the origin moves instead of the anchor.
        if (edge.grabsLeft) x = start.x + start.width - minWidth
        width = minWidth
    }
    if (height < minHeight) {
        if (edge.grabsTop) y = start.y + start.height - minHeight
        height = minHeight
    }
    return Rectangle(x, y, width, height)
}

/**
 * Wraps the whole window content and adds the [StudioWindowResizeHandles] on top of it.
 *
 * The handles are drawn last, so they sit above the Compose chrome; they are placed on the outer
 * [StudioResizeBorder] ring only and never over the native canvas interop panel.
 */
@Composable
internal fun StudioWindowResizeFrame(
    window: AwtWindow,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.fillMaxSize()) {
        content()
        StudioWindowResizeHandles(window, enabled)
    }
}

/**
 * The eight grab strips of the frameless window. Must be called inside the `Box` that spans the
 * entire window content; the strips are invisible and only handle pointer input and the cursor.
 *
 * A maximised window has no resize border, so the strips disappear (and the cursor goes back to
 * the standard arrow) until the window is restored. Maximise/restore is picked up from
 * `componentResized`, which AWT fires for both state transitions and for our own edge drags.
 */
@Composable
internal fun BoxScope.StudioWindowResizeHandles(window: AwtWindow, enabled: Boolean = true) {
    var resizable by remember(window) { mutableStateOf(!isFrameMaximized(window as? Frame)) }
    DisposableEffect(window) {
        val listener = object : ComponentAdapter() {
            override fun componentResized(event: ComponentEvent) {
                resizable = !isFrameMaximized(window as? Frame)
            }
        }
        window.addComponentListener(listener)
        onDispose { window.removeComponentListener(listener) }
    }
    if (!enabled || !resizable) return
    val border = StudioResizeBorder
    val corner = StudioResizeCorner
    // Edges are padded by the corner size so that no strip overlaps another one: Compose picks the
    // last drawn sibling on overlapping hit areas, and a guaranteed split keeps the corner cursor
    // stable instead of flickering between the corner and an edge cursor.
    StudioResizeStrip(
        window,
        StudioResizeEdge.TOP,
        Modifier.align(Alignment.TopCenter).fillMaxWidth().height(border).padding(horizontal = corner),
    )
    StudioResizeStrip(
        window,
        StudioResizeEdge.BOTTOM,
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(border).padding(horizontal = corner),
    )
    StudioResizeStrip(
        window,
        StudioResizeEdge.LEFT,
        Modifier.align(Alignment.CenterStart).width(border).fillMaxHeight().padding(vertical = corner),
    )
    StudioResizeStrip(
        window,
        StudioResizeEdge.RIGHT,
        Modifier.align(Alignment.CenterEnd).width(border).fillMaxHeight().padding(vertical = corner),
    )
    StudioResizeStrip(window, StudioResizeEdge.TOP_LEFT, Modifier.align(Alignment.TopStart).size(corner))
    StudioResizeStrip(window, StudioResizeEdge.TOP_RIGHT, Modifier.align(Alignment.TopEnd).size(corner))
    StudioResizeStrip(window, StudioResizeEdge.BOTTOM_LEFT, Modifier.align(Alignment.BottomStart).size(corner))
    StudioResizeStrip(window, StudioResizeEdge.BOTTOM_RIGHT, Modifier.align(Alignment.BottomEnd).size(corner))
}

@Composable
private fun StudioResizeStrip(window: AwtWindow, edge: StudioResizeEdge, modifier: Modifier) {
    Box(
        modifier
            .pointerHoverIcon(PointerIcon(edge.cursor))
            .pointerInput(window, edge) {
                // Screen-space anchors, captured at drag start: the window keeps moving under the
                // pointer, so a window-local delta would feed back into itself.
                var startBounds: Rectangle? = null
                var startPointer: Point? = null
                // Геометрия применяется не чаще кадра: иначе каждый пиксель движения рамки
                // пересобирал всё Compose-дерево и упирался в Skia-Present на EDT.
                val throttle = WindowGeometryThrottle(apply = { _, bounds ->
                    if (bounds != null && window.isDisplayable && bounds != window.bounds) window.bounds = bounds
                })
                detectDragGestures(
                    onDragStart = {
                        startBounds = null
                        startPointer = null
                        if (!isFrameMaximized(window as? Frame)) {
                            startBounds = window.bounds
                            startPointer = MouseInfo.getPointerInfo()?.location
                            WindowGestureState.begin(2)
                        }
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val bounds = startBounds ?: return@detectDragGestures
                        val anchor = startPointer ?: return@detectDragGestures
                        val pointer = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                        val next = resizedWindowBounds(
                            start = bounds,
                            edge = edge,
                            delta = Point(pointer.x - anchor.x, pointer.y - anchor.y),
                            minimum = effectiveMinimumSize(window.minimumSize),
                        )
                        throttle.submit(bounds = next)
                    },
                    onDragEnd = {
                        startBounds = null
                        startPointer = null
                        throttle.flush()
                        WindowGestureState.end()
                    },
                    onDragCancel = {
                        startBounds = null
                        startPointer = null
                        throttle.flush()
                        WindowGestureState.end()
                    },
                )
            },
    )
}
