package com.vibetoon.desktop

/** In-memory active texture history; not persisted to metadata files.
 * A generation identifies one particular texture, not just a reusable layer ID. */
internal class StrokePatchHistory(private val maxBytes: Int = 16 * 1024 * 1024, private val maxEntries: Int = 128) {
    data class Target(val document: String, val layer: Int, val generation: Long, val width: Int, val height: Int)
    data class Patch(val x: Int, val y: Int, val width: Int, val height: Int, val rgba: ByteArray)
    private data class Entry(val x: Int, val y: Int, val width: Int, val height: Int, val before: ByteArray, val after: ByteArray) {
        val bytes: Int get() = before.size + after.size
    }
    private var target: Target? = null
    private val entries = mutableListOf<Entry>()
    private var cursor = 0
    var retainedBytes: Int = 0
        private set
    val canUndo get() = cursor > 0
    val canRedo get() = cursor < entries.size

    init { require(maxBytes >= 0 && maxEntries >= 0) }
    fun reset(next: Target?) {
        require(next == null || (next.document.isNotBlank() && next.width > 0 && next.height > 0))
        target = next
        clearEntries()
    }
    private fun clearEntries() { entries.clear(); cursor = 0; retainedBytes = 0 }

    /** Call only after a successful commit. Failure clears history to avoid a discontinuous chain. */
    fun record(expected: Target, before: Patch, after: Patch): Boolean {
        if (target != expected || !valid(expected, before) || !valid(expected, after) ||
            before.x != after.x || before.y != after.y || before.width != after.width || before.height != after.height ||
            before.rgba.size.toLong() * 2 > maxBytes || maxEntries == 0) {
            clearEntries(); return false
        }
        // Copy before altering the chain: the caller cannot later mutate retained pixels.
        val entry = try { Entry(before.x, before.y, before.width, before.height, before.rgba.copyOf(), after.rgba.copyOf()) }
        catch (e: Throwable) { clearEntries(); throw e }
        try {
            while (entries.size > cursor) retainedBytes -= entries.removeAt(entries.lastIndex).bytes
            while (entries.isNotEmpty() && (entries.size >= maxEntries || retainedBytes.toLong() + entry.bytes > maxBytes)) {
                retainedBytes -= entries.removeAt(0).bytes; cursor--
            }
            entries.add(entry); retainedBytes += entry.bytes; cursor++
            return true
        } catch (e: Throwable) { clearEntries(); throw e }
    }
    private fun valid(t: Target, p: Patch): Boolean = p.x >= 0 && p.y >= 0 && p.width > 0 && p.height > 0 &&
        p.x.toLong() + p.width <= t.width && p.y.toLong() + p.height <= t.height &&
        p.rgba.size % 4 == 0 && p.width.toLong() * p.height == p.rgba.size.toLong() / 4

    /** Advance only on confirmed restore. On failure the texture state is unknown, so discard the chain. */
    fun move(expected: Target, redo: Boolean, restore: (Patch) -> Boolean): Boolean {
        if (expected != target || if (redo) !canRedo else !canUndo) return false
        val entry = entries[if (redo) cursor else cursor - 1]
        val success = try {
            val patch = Patch(entry.x, entry.y, entry.width, entry.height, (if (redo) entry.after else entry.before).copyOf())
            restore(patch)
        } catch (e: Throwable) { clearEntries(); throw e }
        if (!success) { clearEntries(); return false }
        if (redo) cursor++ else cursor--
        return true
    }
}
