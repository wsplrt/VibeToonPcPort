package com.vibetoon.desktop

/** Wire contract for the experimental Windows pointer and mouse adapters. */
internal enum class PenPhase(val wire: Int) { DOWN(0), MOVE(1), UP(2), CANCEL(3) }
internal enum class PointerKind(val wire: Int) { PEN(0), MOUSE(1), TOUCH(2) }

/**
 * Инструменты штриха. Коды — проводной контракт с нативным хостом:
 * 0 кисть, 1 ластик, 2 маркер, 3 смоук (перенос пигмента без чтения слоя с GPU).
 */
internal enum class StrokeTool(val wire: Int) { BRUSH(0), ERASER(1), MARKER(2), SMUDGE(3) }

/** Reject malformed native callbacks before mutating EDT stroke state. */
internal fun validPointerSample(phase: Int, id: Int, pressure: Float, tiltX: Float, tiltY: Float, eraser: Int = 0): Boolean =
    phase in 0..3 && id >= 0 && eraser in 0..1 && pressure.isFinite() && pressure in 0f..1f &&
        tiltX.isFinite() && tiltX in -90f..90f && tiltY.isFinite() && tiltY in -90f..90f

/** A bad sample can cancel only its own active pointer, never another pointer's stroke. */
internal fun shouldCancelMalformedPointer(active: Boolean, activeId: Int, activeKind: PointerKind,
                                          sampleId: Int, sampleKind: PointerKind): Boolean =
    active && activeId == sampleId && activeKind == sampleKind

/** Loss of the native pointer adapter cancels its pen/touch transaction, not an unrelated AWT mouse stroke. */
internal fun shouldCancelOnPointerAdapterLoss(active: Boolean, kind: PointerKind): Boolean =
    active && kind != PointerKind.MOUSE

/** Coordinates are layer pixels (not screen/DIP); tilt is signed degrees, pressure is normalized. */
internal data class PenEvent(
    val phase: PenPhase, val pointerId: Int, val kind: PointerKind, val tool: StrokeTool,
    val x: Float, val y: Float, val pressure: Float, val tiltX: Float, val tiltY: Float, val radius: Float,
) {
    init {
        require(pointerId >= 0)
        require(x.isFinite() && y.isFinite() && x in -1_000_000f..1_000_000f && y in -1_000_000f..1_000_000f)
        require(pressure.isFinite() && pressure in 0f..1f)
        require(tiltX.isFinite() && tiltY.isFinite() && tiltX in -90f..90f && tiltY in -90f..90f)
        require(radius.isFinite() && radius > 0f && radius <= 2048f)
    }
    /** Must be dispatched serially on the owning render thread; native validates again. */
    fun send(host: Long) = NativeSmoke.penEvent(host, phase.wire, pointerId, kind.wire, tool.wire, x, y, pressure, tiltX, tiltY, radius)
}
