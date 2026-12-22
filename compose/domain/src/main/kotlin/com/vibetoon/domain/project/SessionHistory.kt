package com.vibetoon.domain.project

/** Single-owner, bounded undo/redo for session metadata only; does not contain GPU pixels or strokes.
 * The budget counts retained encoded arrays, not transient encodings, caller data or JVM overhead. */
class SessionHistory(initial: SessionState, private val byteBudget: Int = 2 * 1024 * 1024,
                     private val entryLimit: Int = 128) {
    private var current = SessionStateCodec.encode(initial)
    private val undo = ArrayDeque<ByteArray>()
    private val redo = ArrayDeque<ByteArray>()
    private var retained = current.size
    init { require(byteBudget in current.size..(64 * 1024 * 1024) && entryLimit in 1..1024) }

    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()
    val retainedBytes get() = retained
    fun state(): SessionState = SessionStateCodec.decode(current)

    /** All transitions stay within a document; starting another document needs a new history. */
    fun change(next: SessionState): Boolean {
        val encoded = SessionStateCodec.encode(next)
        require(next.documentId == state().documentId) { "Document change requires a new history" }
        require(encoded.size <= byteBudget) { "Session exceeds history budget" }
        if (encoded.contentEquals(current)) return false
        while (redo.isNotEmpty()) retained -= redo.removeLast().size
        undo.addLast(current)
        current = encoded
        retained += current.size
        while (retained > byteBudget || undo.size + redo.size > entryLimit) retained -= undo.removeFirst().size
        return true
    }
    fun undo(): Boolean {
        if (undo.isEmpty()) return false
        redo.addLast(current); current = undo.removeLast(); return true
    }
    fun redo(): Boolean {
        if (redo.isEmpty()) return false
        undo.addLast(current); current = redo.removeLast(); return true
    }
    /** Release history on document close or an error that invalidates the caller's session. */
    fun clearHistory() {
        undo.clear(); redo.clear(); retained = current.size
    }
}
