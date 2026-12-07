package com.vibetoon.desktop

import com.vibetoon.desktop.composite.FlatRgbaCompositor
import com.vibetoon.nativebridge.LayerInfo
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import kotlin.math.roundToInt

/** Working editable session model for multi-layer, multi-frame interactive desktop drawing.
 * Pure CPU/JVM logic; GPU textures are synchronized by the GL worker on RendererPreview. */
internal class EditableSessionModel(
    val documentId: String,
    val canvasWidth: Int,
    val canvasHeight: Int,
    val compositeCanvas: Boolean,
    initialLayers: List<LayerEntry>,
) {
    data class LayerEntry(
        val info: LayerInfo,
        val visible: Boolean = info.isVisible,
        val previewable: Boolean = isPreviewable(info),
    )

    data class FrameCell(
        val id: Int,
        val label: String,
        /** Per-layer working RGBA8 buffers (premultiplied top-down) keyed by LayerInfo.id. */
        val layerBuffers: MutableMap<Int, ByteArray> = linkedMapOf(),
    )

    sealed interface EditAction {
        data class Stroke(
            val frameId: Int,
            val layerId: Int,
            val before: StrokePatchHistory.Patch,
            val after: StrokePatchHistory.Patch,
        ) : EditAction
        data class ToggleVisibility(val layerId: Int, val before: Boolean, val after: Boolean) : EditAction
        data class ReorderLayers(val beforeOrder: List<Int>, val afterOrder: List<Int>) : EditAction
    }

    data class TimelineSnapshot(
        val frameCount: Int,
        val activeIndex: Int,
        val labels: List<String>,
        val canUndoTimeline: Boolean,
        val canRedoTimeline: Boolean,
    )

    private data class TimelineSnapshotInternal(
        val frames: List<FrameSnapshot>,
        val activeIndex: Int,
        val nextFrameId: Int,
    ) {
        fun estimatedBytes(): Long {
            var sum = 0L
            for (f in frames) for (b in f.layerBuffers.values) sum += b.size
            return sum
        }
    }

    private data class FrameSnapshot(
        val id: Int,
        val label: String,
        val layerBuffers: Map<Int, ByteArray>,
    )

    companion object {
        const val MAX_LAYERS = 128
        const val MAX_FRAMES = 300
        const val MAX_HISTORY_ENTRIES = 128
        const val MAX_PATCH_HISTORY_BYTES = 32 * 1024 * 1024 // 32 MiB bounded stroke undo/redo
        const val MAX_WORKING_PIXEL_BYTES = 96L * 1024 * 1024 // 96 MiB bounded CPU layer/frame pixels
        const val MAX_TIMELINE_HISTORY_BYTES = 32L * 1024 * 1024 // 32 MiB bounded timeline frame snapshots
        const val MAX_TIMELINE_HISTORY_ENTRIES = 32
        const val STARTER_DOCUMENT_ID = "starter://canvas"
        const val STARTER_WIDTH = 1024
        const val STARTER_HEIGHT = 768

        fun starter(width: Int = STARTER_WIDTH, height: Int = STARTER_HEIGHT): EditableSessionModel {
            require(width in 1..4096 && height in 1..4096 && width.toLong() * height <= MAX_PREVIEW_PIXELS)
            val layers = listOf(
                LayerInfo(1, "Layer 1", 0, 0, width, height, 1f, true, 0, -1, "norm", false, true),
                LayerInfo(2, "Layer 2", 0, 0, width, height, 1f, true, 0, -1, "norm", false, true),
            )
            val model = EditableSessionModel(
                documentId = STARTER_DOCUMENT_ID,
                canvasWidth = width,
                canvasHeight = height,
                compositeCanvas = true,
                initialLayers = layers.map { LayerEntry(it, visible = true, previewable = true) },
            )
            val byteSize = Math.multiplyExact(Math.multiplyExact(width, height), 4)
            for (l in layers) {
                model.putInitialLayerPixels(l.id, ByteArray(byteSize))
            }
            model.selectLayerById(1)
            return model
        }

        fun blendCodeForPsd(mode: String): Int = when (mode) {
            "mul " -> 1
            "scrn" -> 2
            "over" -> 3
            "pass" -> 4
            "sLit" -> 5
            "lddg" -> 6
            "dark" -> 7
            "lite" -> 8
            "div " -> 9
            "idiv" -> 10
            else -> 0 // norm and fallback
        }

        private fun mul8(a: Int, b: Int): Int = (a * b + 127) / 255

        /** CPU premultiplied RGBA8 blend matching vt::Renderer's Blend.frag (codes 0..10) + optional clipping to base alpha. */
        private fun blendChannel(dc: Int, da: Int, sc: Int, sa: Int, code: Int): Int {
            if (sa <= 0) return dc
            if (code == 0 || code == 4 || da <= 0) {
                return (sc + mul8(dc, 255 - sa)).coerceIn(0, 255)
            }
            val df = dc / da.toFloat()
            val sf = sc / sa.toFloat()
            val bf = when (code) {
                1 -> df * sf // Multiply
                2 -> df + sf - df * sf // Screen
                3 -> if (df <= 0.5f) 2f * df * sf else 1f - 2f * (1f - df) * (1f - sf) // Overlay
                5 -> if (sf <= 0.5f) df - (1f - 2f * sf) * df * (1f - df) else { // SoftLight
                    val d = if (df <= 0.25f) ((16f * df - 12f) * df + 4f) * df else kotlin.math.sqrt(df.coerceAtLeast(0f))
                    df + (2f * sf - 1f) * (d - df)
                }
                6 -> (df + sf).coerceIn(0f, 1f) // LinearDodge (Add)
                7 -> minOf(df, sf) // Darken
                8 -> maxOf(df, sf) // Lighten
                9 -> if (sf >= 1f) 1f else (df / (1f - sf)).coerceIn(0f, 1f) // ColorDodge
                10 -> if (sf <= 0f) 0f else (1f - (1f - df) / sf).coerceIn(0f, 1f) // ColorBurn
                else -> sf
            }.coerceIn(0f, 1f)
            // Porter-Duff source-over with non-separable/separable blend:
            // C_out = (1 - sa) * dc + (1 - da) * sc + sa * da * B(Cb, Cs)
            val daf = da / 255f
            val saf = sa / 255f
            val out = (1f - saf) * dc + (1f - daf) * sc + saf * daf * bf * 255f
            return out.roundToInt().coerceIn(0, 255)
        }

        fun applyPatchToRgba(buffer: ByteArray, layerWidth: Int, layerHeight: Int, patch: StrokePatchHistory.Patch) {
            require(layerWidth > 0 && layerHeight > 0 && buffer.size.toLong() == layerWidth.toLong() * layerHeight * 4L)
            require(patch.x >= 0 && patch.y >= 0 && patch.width > 0 && patch.height > 0 &&
                patch.x.toLong() + patch.width <= layerWidth && patch.y.toLong() + patch.height <= layerHeight)
            val rowBytes = patch.width * 4
            for (row in 0 until patch.height) {
                val srcOffset = row * rowBytes
                val dstOffset = ((patch.y + row) * layerWidth + patch.x) * 4
                System.arraycopy(patch.rgba, srcOffset, buffer, dstOffset, rowBytes)
            }
        }

        private fun patchPairBytes(before: StrokePatchHistory.Patch, after: StrokePatchHistory.Patch): Int {
            if (before.x < 0 || before.y < 0 || before.width <= 0 || before.height <= 0) return -1
            if (before.x != after.x || before.y != after.y || before.width != after.width || before.height != after.height) return -1
            if (before.rgba.size != after.rgba.size || before.rgba.size % 4 != 0) return -1
            if (before.width.toLong() * before.height * 4L != before.rgba.size.toLong()) return -1
            val total = before.rgba.size.toLong() + after.rgba.size.toLong()
            return if (total in 1L..Int.MAX_VALUE.toLong()) total.toInt() else -1
        }
    }

    init {
        require(documentId.isNotBlank()) { "Blank documentId" }
        require(canvasWidth in 1..16384 && canvasHeight in 1..16384) { "Invalid canvas dimensions" }
        val ids = initialLayers.map { it.info.id }
        require(ids.toSet().size == ids.size && ids.all { it >= 0 }) { "Duplicate or negative layer IDs" }
    }

    private val layerEntries = ArrayList(initialLayers)
    private var selectedLayerId: Int? = initialLayers.firstOrNull { it.previewable }?.info?.id
    private val baseLayerPixels = linkedMapOf<Int, ByteArray>()
    private var nextFrameId = 2
    private val frames = mutableListOf(FrameCell(1, "Frame 1"))
    private var activeFrameIndex = 0

    private val undoStack = ArrayDeque<EditAction>()
    private val redoStack = ArrayDeque<EditAction>()
    private var patchBytesUsed = 0

    private val timelineUndo = ArrayDeque<TimelineSnapshotInternal>()
    private val timelineRedo = ArrayDeque<TimelineSnapshotInternal>()
    private var timelineBytesUsed = 0L

    val layers: List<LayerEntry> get() = layerEntries.toList()
    val currentLayerInfos: List<LayerInfo> get() = layerEntries.map { it.info.copy(isVisible = it.visible) }
    val selectedIndex: Int? get() = selectedLayerId?.let { id -> layerEntries.indexOfFirst { it.info.id == id }.takeIf { it >= 0 } }
    val selectedEntry: LayerEntry? get() = selectedIndex?.let { layerEntries[it] }
    val activeFrame: FrameCell get() = frames[activeFrameIndex]
    val activeFramePosition: Int get() = activeFrameIndex
    val frameCount: Int get() = frames.size
    val retainedPatchBytes: Int get() = patchBytesUsed
    val retainedTimelineBytes: Long get() = timelineBytesUsed

    fun currentLayerPanelState(error: String? = null, unavailable: Boolean = false): LayerPanelState {
        val state = DesktopLayerState()
        val infos = currentLayerInfos
        if (infos.isNotEmpty() && state.open(documentId, infos)) {
            selectedIndex?.let { state.selectPhysicalIndex(it) }
            return LayerPanelState.from(state, error = error, unavailable = unavailable)
        }
        return LayerPanelState(
            layers = infos,
            selectedIndex = selectedIndex,
            error = error,
            loaded = true,
            unavailable = unavailable,
        )
    }

    val canUndoEdit: Boolean get() = undoStack.isNotEmpty()
    val canRedoEdit: Boolean get() = redoStack.isNotEmpty()
    val canUndoTimeline: Boolean get() = timelineUndo.isNotEmpty()
    val canRedoTimeline: Boolean get() = timelineRedo.isNotEmpty()

    fun workingBytesUsed(): Long {
        var sum = 0L
        val seen = java.util.IdentityHashMap<ByteArray, Boolean>()
        for (b in baseLayerPixels.values) if (seen.put(b, true) == null) sum += b.size
        for (f in frames) for (b in f.layerBuffers.values) if (seen.put(b, true) == null) sum += b.size
        return sum
    }

    fun putInitialLayerPixels(layerId: Int, rgba: ByteArray): Boolean {
        val entry = layerEntries.firstOrNull { it.info.id == layerId && it.previewable } ?: return false
        val expected = entry.info.width.toLong() * entry.info.height * 4L
        if (rgba.size.toLong() != expected) return false
        var additionalBytes = expected
        for (frame in frames) {
            if (!frame.layerBuffers.containsKey(layerId)) additionalBytes += expected
        }
        val existingBase = baseLayerPixels[layerId]?.size ?: 0
        if (workingBytesUsed() - existingBase + additionalBytes > MAX_WORKING_PIXEL_BYTES) return false
        val copy = rgba.copyOf()
        baseLayerPixels[layerId] = copy
        for (frame in frames) {
            if (!frame.layerBuffers.containsKey(layerId)) {
                frame.layerBuffers[layerId] = copy.copyOf()
            }
        }
        return true
    }

    fun hasLayerPixels(layerId: Int, frameIndex: Int = activeFrameIndex): Boolean {
        if (frameIndex !in frames.indices) return false
        return frames[frameIndex].layerBuffers.containsKey(layerId) || baseLayerPixels.containsKey(layerId)
    }

    fun layerPixelsForFrame(layerId: Int, frameIndex: Int = activeFrameIndex): ByteArray? {
        if (frameIndex !in frames.indices) return null
        val frame = frames[frameIndex]
        frame.layerBuffers[layerId]?.let { return it }
        val base = baseLayerPixels[layerId] ?: return null
        val copy = base.copyOf()
        if (workingBytesUsed() + copy.size <= MAX_WORKING_PIXEL_BYTES) {
            frame.layerBuffers[layerId] = copy
            return copy
        }
        return base
    }

    fun selectLayerIndex(index: Int): Boolean {
        val entry = layerEntries.getOrNull(index) ?: return false
        if (!entry.previewable) return false
        selectedLayerId = entry.info.id
        return true
    }

    fun selectLayerById(layerId: Int): Boolean {
        val index = layerEntries.indexOfFirst { it.info.id == layerId }
        return if (index >= 0) selectLayerIndex(index) else false
    }

    fun toggleVisibility(index: Int): Boolean {
        val entry = layerEntries.getOrNull(index) ?: return false
        val before = entry.visible
        val after = !before
        layerEntries[index] = entry.copy(visible = after)
        pushEdit(EditAction.ToggleVisibility(entry.info.id, before, after))
        return true
    }

    fun moveLayer(index: Int, delta: Int): Boolean {
        require(delta == -1 || delta == 1)
        val target = index + delta
        if (index !in layerEntries.indices || target !in layerEntries.indices) return false
        val beforeOrder = layerEntries.map { it.info.id }
        val item = layerEntries.removeAt(index)
        layerEntries.add(target, item)
        val afterOrder = layerEntries.map { it.info.id }
        pushEdit(EditAction.ReorderLayers(beforeOrder, afterOrder))
        return true
    }

    fun recordStroke(layerId: Int, before: StrokePatchHistory.Patch, after: StrokePatchHistory.Patch): Boolean {
        val entry = layerEntries.firstOrNull { it.info.id == layerId && it.previewable } ?: return false
        val cost = patchPairBytes(before, after)
        if (cost <= 0 || cost > MAX_PATCH_HISTORY_BYTES) return false
        if (before.x.toLong() + before.width > entry.info.width || before.y.toLong() + before.height > entry.info.height) return false
        val pixels = ensureMutableFrameLayerBuffer(activeFrameIndex, entry.info) ?: return false
        val beforeCopy = StrokePatchHistory.Patch(before.x, before.y, before.width, before.height, before.rgba.copyOf())
        val afterCopy = StrokePatchHistory.Patch(after.x, after.y, after.width, after.height, after.rgba.copyOf())
        applyPatchToRgba(pixels, entry.info.width, entry.info.height, afterCopy)
        pushEdit(EditAction.Stroke(activeFrame.id, layerId, beforeCopy, afterCopy))
        return true
    }

    private fun ensureMutableFrameLayerBuffer(frameIndex: Int, info: LayerInfo): ByteArray? {
        val frame = frames.getOrNull(frameIndex) ?: return null
        val existing = frame.layerBuffers[info.id]
        if (existing != null) return existing
        val size = Math.multiplyExact(Math.multiplyExact(info.width, info.height), 4)
        val fresh = baseLayerPixels[info.id]?.copyOf() ?: ByteArray(size)
        if (workingBytesUsed() + fresh.size > MAX_WORKING_PIXEL_BYTES) return null
        frame.layerBuffers[info.id] = fresh
        return fresh
    }

    private fun actionBytes(action: EditAction): Int = when (action) {
        is EditAction.Stroke -> patchPairBytes(action.before, action.after).coerceAtLeast(0)
        else -> 0
    }

    private fun clearRedoStack() {
        while (redoStack.isNotEmpty()) {
            patchBytesUsed -= actionBytes(redoStack.removeLast())
        }
    }

    private fun pushEdit(action: EditAction) {
        clearRedoStack()
        val cost = actionBytes(action)
        while (undoStack.isNotEmpty() &&
            (undoStack.size >= MAX_HISTORY_ENTRIES || patchBytesUsed + cost > MAX_PATCH_HISTORY_BYTES)) {
            patchBytesUsed -= actionBytes(undoStack.removeFirst())
        }
        undoStack.addLast(action)
        patchBytesUsed += cost
    }

    data class AppliedEdit(
        val action: EditAction,
        val redo: Boolean,
        val switchedFrame: Boolean,
    )

    fun undoEdit(): AppliedEdit? {
        while (undoStack.isNotEmpty()) {
            val action = undoStack.removeLast()
            val outcome = applyEdit(action, redo = false)
            if (!outcome.applied) {
                patchBytesUsed -= actionBytes(action)
                continue
            }
            redoStack.addLast(action)
            return AppliedEdit(action, redo = false, switchedFrame = outcome.switchedFrame)
        }
        return null
    }

    fun redoEdit(): AppliedEdit? {
        while (redoStack.isNotEmpty()) {
            val action = redoStack.removeLast()
            val outcome = applyEdit(action, redo = true)
            if (!outcome.applied) {
                patchBytesUsed -= actionBytes(action)
                continue
            }
            undoStack.addLast(action)
            return AppliedEdit(action, redo = true, switchedFrame = outcome.switchedFrame)
        }
        return null
    }

    private data class EditOutcome(val applied: Boolean, val switchedFrame: Boolean)

    private fun applyEdit(action: EditAction, redo: Boolean): EditOutcome = when (action) {
        is EditAction.ToggleVisibility -> {
            val idx = layerEntries.indexOfFirst { it.info.id == action.layerId }
            if (idx >= 0) {
                layerEntries[idx] = layerEntries[idx].copy(visible = if (redo) action.after else action.before)
                EditOutcome(applied = true, switchedFrame = false)
            } else EditOutcome(applied = false, switchedFrame = false)
        }
        is EditAction.ReorderLayers -> {
            val order = if (redo) action.afterOrder else action.beforeOrder
            val byId = layerEntries.associateBy { it.info.id }
            if (order.size == layerEntries.size && order.all { byId.containsKey(it) }) {
                layerEntries.clear()
                order.forEach { layerEntries.add(checkNotNull(byId[it])) }
                EditOutcome(applied = true, switchedFrame = false)
            } else EditOutcome(applied = false, switchedFrame = false)
        }
        is EditAction.Stroke -> {
            val frameIdx = frames.indexOfFirst { it.id == action.frameId }
            val entry = layerEntries.firstOrNull { it.info.id == action.layerId }
            if (frameIdx < 0 || entry == null) {
                EditOutcome(applied = false, switchedFrame = false)
            } else {
                val buf = ensureMutableFrameLayerBuffer(frameIdx, entry.info)
                if (buf == null) {
                    EditOutcome(applied = false, switchedFrame = false)
                } else {
                    val switched = activeFrameIndex != frameIdx
                    activeFrameIndex = frameIdx
                    val patch = if (redo) action.after else action.before
                    applyPatchToRgba(buf, entry.info.width, entry.info.height, patch)
                    selectedLayerId = action.layerId
                    EditOutcome(applied = true, switchedFrame = switched)
                }
            }
        }
    }

    // --- Timeline operations ---

    fun timelineSnapshot(): TimelineSnapshot = TimelineSnapshot(
        frameCount = frames.size,
        activeIndex = activeFrameIndex,
        labels = frames.map { it.label },
        canUndoTimeline = timelineUndo.isNotEmpty(),
        canRedoTimeline = timelineRedo.isNotEmpty(),
    )

    private fun captureTimeline(): TimelineSnapshotInternal = TimelineSnapshotInternal(
        frames = frames.map { cell ->
            FrameSnapshot(
                id = cell.id,
                label = cell.label,
                layerBuffers = cell.layerBuffers.mapValues { (_, bytes) -> bytes.copyOf() },
            )
        },
        activeIndex = activeFrameIndex,
        nextFrameId = nextFrameId,
    )

    private fun clearTimelineRedo() {
        while (timelineRedo.isNotEmpty()) {
            timelineBytesUsed -= timelineRedo.removeLast().estimatedBytes()
        }
    }

    private fun pruneEvictedFrameEdits() {
        val liveFrameIds = frames.mapTo(hashSetOf()) { it.id }
        val retainedUndo = ArrayList<EditAction>(undoStack.size)
        for (act in undoStack) {
            if (act is EditAction.Stroke && act.frameId !in liveFrameIds) {
                patchBytesUsed -= actionBytes(act)
            } else retainedUndo.add(act)
        }
        undoStack.clear()
        undoStack.addAll(retainedUndo)

        val retainedRedo = ArrayList<EditAction>(redoStack.size)
        for (act in redoStack) {
            if (act is EditAction.Stroke && act.frameId !in liveFrameIds) {
                patchBytesUsed -= actionBytes(act)
            } else retainedRedo.add(act)
        }
        redoStack.clear()
        redoStack.addAll(retainedRedo)
    }

    private fun pushTimelineUndo() {
        clearTimelineRedo()
        val snap = captureTimeline()
        val cost = snap.estimatedBytes()
        if (cost > MAX_TIMELINE_HISTORY_BYTES) {
            while (timelineUndo.isNotEmpty()) {
                timelineBytesUsed -= timelineUndo.removeFirst().estimatedBytes()
            }
            return
        }
        while (timelineUndo.isNotEmpty() &&
            (timelineUndo.size >= MAX_TIMELINE_HISTORY_ENTRIES || timelineBytesUsed + cost > MAX_TIMELINE_HISTORY_BYTES)) {
            timelineBytesUsed -= timelineUndo.removeFirst().estimatedBytes()
        }
        timelineUndo.addLast(snap)
        timelineBytesUsed += cost
    }

    fun seekFrame(index: Int): Boolean {
        if (index !in frames.indices || index == activeFrameIndex) return false
        activeFrameIndex = index
        return true
    }

    fun stepFrame(delta: Int, wrap: Boolean = false): Boolean {
        if (frames.size <= 1) return false
        val raw = activeFrameIndex + delta
        val next = if (wrap) ((raw % frames.size) + frames.size) % frames.size else raw
        if (next !in frames.indices || next == activeFrameIndex) return false
        activeFrameIndex = next
        return true
    }

    /** Adds a blank frame after the active frame (transparent pixel buffers for all previewable layers). */
    fun addBlankFrame(): Boolean {
        if (frames.size >= MAX_FRAMES) return false
        val newBuffers = linkedMapOf<Int, ByteArray>()
        var extraBytes = 0L
        for (entry in layerEntries) {
            if (!entry.previewable) continue
            if (!baseLayerPixels.containsKey(entry.info.id) && !activeFrame.layerBuffers.containsKey(entry.info.id)) continue
            val len = Math.multiplyExact(Math.multiplyExact(entry.info.width, entry.info.height), 4)
            extraBytes += len
        }
        if (workingBytesUsed() + extraBytes > MAX_WORKING_PIXEL_BYTES) return false
        pushTimelineUndo()
        for (entry in layerEntries) {
            if (!entry.previewable) continue
            if (!baseLayerPixels.containsKey(entry.info.id) && !activeFrame.layerBuffers.containsKey(entry.info.id)) continue
            val len = entry.info.width * entry.info.height * 4
            newBuffers[entry.info.id] = ByteArray(len) // clean transparent blank frame
        }
        val id = nextFrameId++
        val insertAt = activeFrameIndex + 1
        frames.add(insertAt, FrameCell(id, "Frame $id", newBuffers))
        activeFrameIndex = insertAt
        return true
    }

    /** Duplicates the active frame (including all drawn layer strokes on it). */
    fun duplicateActiveFrame(): Boolean {
        if (frames.size >= MAX_FRAMES) return false
        val source = activeFrame
        var extraBytes = 0L
        for (entry in layerEntries) {
            if (!entry.previewable) continue
            val srcBytes = source.layerBuffers[entry.info.id] ?: baseLayerPixels[entry.info.id] ?: continue
            extraBytes += srcBytes.size
        }
        if (workingBytesUsed() + extraBytes > MAX_WORKING_PIXEL_BYTES) return false
        pushTimelineUndo()
        val copied = linkedMapOf<Int, ByteArray>()
        for (entry in layerEntries) {
            if (!entry.previewable) continue
            val srcBytes = source.layerBuffers[entry.info.id] ?: baseLayerPixels[entry.info.id] ?: continue
            copied[entry.info.id] = srcBytes.copyOf()
        }
        val id = nextFrameId++
        val insertAt = activeFrameIndex + 1
        frames.add(insertAt, FrameCell(id, "Frame $id", copied))
        activeFrameIndex = insertAt
        return true
    }

    fun deleteActiveFrame(): Boolean {
        if (frames.size <= 1) return false
        pushTimelineUndo()
        frames.removeAt(activeFrameIndex)
        if (activeFrameIndex >= frames.size) activeFrameIndex = frames.lastIndex
        // If timeline undo could not retain this snapshot (e.g. >32 MiB), prune stale stroke edits immediately.
        if (timelineUndo.isEmpty()) pruneEvictedFrameEdits()
        return true
    }

    fun undoTimeline(): Boolean {
        val snap = timelineUndo.removeLastOrNull() ?: return false
        timelineBytesUsed -= snap.estimatedBytes()
        val current = captureTimeline()
        val currentCost = current.estimatedBytes()
        var targetBytes = 0L
        for (f in snap.frames) for (b in f.layerBuffers.values) targetBytes += b.size
        var baseOnlyBytes = 0L
        for (b in baseLayerPixels.values) baseOnlyBytes += b.size
        if (baseOnlyBytes + targetBytes > MAX_WORKING_PIXEL_BYTES) {
            timelineUndo.addLast(snap)
            timelineBytesUsed += snap.estimatedBytes()
            return false
        }
        if (currentCost <= MAX_TIMELINE_HISTORY_BYTES) {
            while (timelineUndo.isNotEmpty() && timelineBytesUsed + currentCost > MAX_TIMELINE_HISTORY_BYTES) {
                timelineBytesUsed -= timelineUndo.removeFirst().estimatedBytes()
            }
            timelineRedo.addLast(current)
            timelineBytesUsed += currentCost
        }
        restoreTimeline(snap)
        return true
    }

    fun redoTimeline(): Boolean {
        val snap = timelineRedo.removeLastOrNull() ?: return false
        timelineBytesUsed -= snap.estimatedBytes()
        val current = captureTimeline()
        val currentCost = current.estimatedBytes()
        var targetBytes = 0L
        for (f in snap.frames) for (b in f.layerBuffers.values) targetBytes += b.size
        var baseOnlyBytes = 0L
        for (b in baseLayerPixels.values) baseOnlyBytes += b.size
        if (baseOnlyBytes + targetBytes > MAX_WORKING_PIXEL_BYTES) {
            timelineRedo.addLast(snap)
            timelineBytesUsed += snap.estimatedBytes()
            return false
        }
        if (currentCost <= MAX_TIMELINE_HISTORY_BYTES) {
            while (timelineRedo.isNotEmpty() && timelineBytesUsed + currentCost > MAX_TIMELINE_HISTORY_BYTES) {
                timelineBytesUsed -= timelineRedo.removeFirst().estimatedBytes()
            }
            timelineUndo.addLast(current)
            timelineBytesUsed += currentCost
        }
        restoreTimeline(snap)
        return true
    }

    private fun restoreTimeline(snap: TimelineSnapshotInternal) {
        frames.clear()
        for (f in snap.frames) {
            val map = linkedMapOf<Int, ByteArray>()
            f.layerBuffers.forEach { (k, v) -> map[k] = v.copyOf() }
            frames.add(FrameCell(f.id, f.label, map))
        }
        activeFrameIndex = snap.activeIndex.coerceIn(frames.indices)
        nextFrameId = snap.nextFrameId
    }

    // --- Scene & Export Composition ---

    data class SceneSpec(
        val canvasWidth: Int,
        val canvasHeight: Int,
        val ops: IntArray,
        val params: FloatArray,
        val itemCount: Int,
        val activeLayerId: Int,
        val activeWidth: Int,
        val activeHeight: Int,
        val activeOffsetX: Int,
        val activeOffsetY: Int,
    )

    /** Builds the Renderer::setScene stream for the current layer stack and active selection.
     * In compositeCanvas mode, all visible loaded layers are composited bottom-to-top;
     * in isolated fallback mode (e.g. giant >4096 PSD canvas), only the selected layer is shown at (0,0) if visible. */
    fun buildSceneSpec(uploadedLayerIds: Set<Int>): SceneSpec {
        val active = selectedEntry?.takeIf { it.previewable && uploadedLayerIds.contains(it.info.id) }
        if (!compositeCanvas) {
            val info = active?.info
            if (info == null) {
                return SceneSpec(
                    canvasWidth.coerceIn(1, 4096), canvasHeight.coerceIn(1, 4096),
                    IntArray(0), FloatArray(0), 0, -1, 0, 0, 0, 0,
                )
            }
            val visible = active.visible && info.opacity > 0f
            val ops = if (visible) intArrayOf(0, info.id, 0, 0) else IntArray(0)
            val opacity = if (info.opacity.isFinite()) info.opacity.coerceIn(0f, 1f) else 1f
            val params = if (visible) floatArrayOf(info.width.toFloat(), 0f, 0f, info.height.toFloat(), 0f, 0f, opacity, 0f) else FloatArray(0)
            return SceneSpec(
                info.width, info.height, ops, params, if (visible) 1 else 0,
                info.id, info.width, info.height, 0, 0,
            )
        }
        val visibleEntries = layerEntries.filter {
            it.previewable && it.visible && uploadedLayerIds.contains(it.info.id) &&
                (!it.info.opacity.isFinite() || it.info.opacity > 0f)
        }
        val count = visibleEntries.size
        val ops = IntArray(count * 4)
        val params = FloatArray(count * 8)
        visibleEntries.forEachIndexed { idx, entry ->
            val info = entry.info
            ops[idx * 4] = 0 // kLayer
            ops[idx * 4 + 1] = info.id
            ops[idx * 4 + 2] = blendCodeForPsd(info.blendMode)
            ops[idx * 4 + 3] = if (info.isClipped) 1 else 0
            params[idx * 8] = info.width.toFloat()
            params[idx * 8 + 1] = 0f
            params[idx * 8 + 2] = 0f
            params[idx * 8 + 3] = info.height.toFloat()
            params[idx * 8 + 4] = info.x.toFloat()
            params[idx * 8 + 5] = info.y.toFloat()
            params[idx * 8 + 6] = if (info.opacity.isFinite()) info.opacity.coerceIn(0f, 1f) else 1f
            params[idx * 8 + 7] = 0f
        }
        return SceneSpec(
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            ops = ops,
            params = params,
            itemCount = count,
            activeLayerId = active?.info?.id ?: -1,
            activeWidth = active?.info?.width ?: 0,
            activeHeight = active?.info?.height ?: 0,
            activeOffsetX = active?.info?.x ?: 0,
            activeOffsetY = active?.info?.y ?: 0,
        )
    }

    /** Renders a frame (with all working layer buffers, strokes, visibility, and layer order) into a BufferedImage
     * suitable for FrameExporter (PNG, ZIP, GIF, MOV). */
    fun renderExportFrame(frameIndex: Int): BufferedImage {
        require(frameIndex in frames.indices) { "Frame index out of bounds: $frameIndex" }
        if (!compositeCanvas) {
            val active = selectedEntry?.takeIf { it.previewable }
                ?: layerEntries.firstOrNull { it.previewable && hasLayerPixels(it.info.id, frameIndex) }
                ?: error("No exportable layer in isolated session")
            val w = active.info.width
            val h = active.info.height
            require(w in 1..4096 && h in 1..4096) { "Export dimensions exceed 4096" }
            val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE)
            if (active.visible) {
                val rgba = layerPixelsForFrame(active.info.id, frameIndex)
                if (rgba != null) {
                    val opacity = if (active.info.opacity.isFinite()) (active.info.opacity.coerceIn(0f, 1f) * 255f).roundToInt() else 255
                    val composed = FlatRgbaCompositor.compose(
                        w, h,
                        listOf(FlatRgbaCompositor.Layer(0, 0, w, h, opacity, true, sanitizePremultiplied(rgba))),
                    )
                    writePremultipliedToImage(composed, image)
                }
            }
            return image
        }
        require(canvasWidth in 1..4096 && canvasHeight in 1..4096 && canvasWidth.toLong() * canvasHeight <= 16_000_000L) {
            "Canvas dimensions ${canvasWidth}x${canvasHeight} exceed interactive export limit"
        }
        val visibleEntries = ArrayList<Triple<LayerEntry, ByteArray, Int>>()
        var allNormalUnclipped = true
        for (entry in layerEntries) {
            if (!entry.previewable || !entry.visible) continue
            val rgba = layerPixelsForFrame(entry.info.id, frameIndex) ?: continue
            val opacity = if (entry.info.opacity.isFinite()) (entry.info.opacity.coerceIn(0f, 1f) * 255f).roundToInt() else 255
            if (opacity <= 0) continue
            val sanitized = sanitizePremultiplied(rgba)
            visibleEntries.add(Triple(entry, sanitized, opacity))
            val code = blendCodeForPsd(entry.info.blendMode)
            if ((code != 0 && code != 4) || entry.info.isClipped) allNormalUnclipped = false
        }
        val composed = if (allNormalUnclipped) {
            val compLayers = visibleEntries.map { (entry, sanitized, opacity) ->
                FlatRgbaCompositor.Layer(
                    x = entry.info.x,
                    y = entry.info.y,
                    width = entry.info.width,
                    height = entry.info.height,
                    opacity = opacity,
                    visible = true,
                    rgba = sanitized,
                )
            }
            FlatRgbaCompositor.compose(canvasWidth, canvasHeight, compLayers)
        } else {
            val budget = FlatRgbaCompositor.Budget(canvasWidth, canvasHeight)
            for ((entry, sanitized, opacity) in visibleEntries) {
                budget.addLayer(entry.info.width, entry.info.height, sanitized.size.toLong(), opacity)
            }
            val out = ByteArray(budget.canvasBytes.toInt())
            var clipBaseAlpha: ByteArray? = null
            for ((entry, srcRgba, opacity) in visibleEntries) {
                val info = entry.info
                val code = blendCodeForPsd(info.blendMode)
                if (!info.isClipped) {
                    // Record potential clip base alpha lazily only if next visible layer is clipped, or clear previous clip base
                    clipBaseAlpha = null
                }
                // Check if any subsequent visible layer is clipped to this unclipped base
                val idxInVisible = visibleEntries.indexOfFirst { it.first.info.id == info.id }
                val needsClipCapture = !info.isClipped && idxInVisible + 1 < visibleEntries.size && visibleEntries[idxInVisible + 1].first.info.isClipped
                val baseAlphaForThisClip = if (info.isClipped) clipBaseAlpha else null
                if (info.isClipped && baseAlphaForThisClip == null) {
                    // Clipped layer without a visible base contributes nothing
                    continue
                }
                val capturedAlpha = if (needsClipCapture) ByteArray(canvasWidth * canvasHeight) else null
                val x0 = maxOf(0L, info.x.toLong())
                val y0 = maxOf(0L, info.y.toLong())
                val x1 = minOf(canvasWidth.toLong(), info.x.toLong() + info.width)
                val y1 = minOf(canvasHeight.toLong(), info.y.toLong() + info.height)
                if (x1 > x0 && y1 > y0) {
                    for (y in y0 until y1) {
                        val cy = y.toInt()
                        for (x in x0 until x1) {
                            val cx = x.toInt()
                            val src = (((y - info.y) * info.width + (x - info.x)) * 4).toInt()
                            val pixelIdx = cy * canvasWidth + cx
                            val dst = pixelIdx * 4
                            val maskA = baseAlphaForThisClip?.let { it[pixelIdx].toInt() and 255 } ?: 255
                            if (maskA <= 0) continue
                            val effWeight = mul8(opacity, maskA)
                            if (effWeight <= 0) continue
                            val sr = mul8(srcRgba[src].toInt() and 255, effWeight)
                            val sg = mul8(srcRgba[src + 1].toInt() and 255, effWeight)
                            val sb = mul8(srcRgba[src + 2].toInt() and 255, effWeight)
                            val sa = mul8(srcRgba[src + 3].toInt() and 255, effWeight)
                            if (capturedAlpha != null) {
                                capturedAlpha[pixelIdx] = mul8(srcRgba[src + 3].toInt() and 255, opacity).toByte()
                            }
                            if (sa <= 0) continue
                            val dr = out[dst].toInt() and 255
                            val dg = out[dst + 1].toInt() and 255
                            val db = out[dst + 2].toInt() and 255
                            val da = out[dst + 3].toInt() and 255
                            val outA = (sa + mul8(da, 255 - sa)).coerceIn(0, 255)
                            out[dst] = blendChannel(dr, da, sr, sa, code).coerceAtMost(outA).toByte()
                            out[dst + 1] = blendChannel(dg, da, sg, sa, code).coerceAtMost(outA).toByte()
                            out[dst + 2] = blendChannel(db, da, sb, sa, code).coerceAtMost(outA).toByte()
                            out[dst + 3] = outA.toByte()
                        }
                    }
                }
                if (needsClipCapture) clipBaseAlpha = capturedAlpha
            }
            out
        }
        val image = BufferedImage(canvasWidth, canvasHeight, BufferedImage.TYPE_INT_ARGB_PRE)
        writePremultipliedToImage(composed, image)
        return image
    }

    fun renderAllExportFrames(singleActiveOnly: Boolean = false): List<BufferedImage> =
        if (singleActiveOnly) listOf(renderExportFrame(activeFrameIndex))
        else frames.indices.map { renderExportFrame(it) }

    private fun sanitizePremultiplied(rgba: ByteArray): ByteArray {
        var needsClamp = false
        var i = 0
        while (i + 3 < rgba.size) {
            val a = rgba[i + 3].toInt() and 255
            if ((rgba[i].toInt() and 255) > a || (rgba[i + 1].toInt() and 255) > a || (rgba[i + 2].toInt() and 255) > a) {
                needsClamp = true
                break
            }
            i += 4
        }
        if (!needsClamp) return rgba
        val copy = rgba.copyOf()
        i = 0
        while (i + 3 < copy.size) {
            val a = copy[i + 3].toInt() and 255
            if ((copy[i].toInt() and 255) > a) copy[i] = a.toByte()
            if ((copy[i + 1].toInt() and 255) > a) copy[i + 1] = a.toByte()
            if ((copy[i + 2].toInt() and 255) > a) copy[i + 2] = a.toByte()
            i += 4
        }
        return copy
    }

    private fun writePremultipliedToImage(rgba: ByteArray, image: BufferedImage) {
        val dst = (image.raster.dataBuffer as DataBufferInt).data
        for (i in dst.indices) {
            val at = i * 4
            val r = rgba[at].toInt() and 255
            val g = rgba[at + 1].toInt() and 255
            val b = rgba[at + 2].toInt() and 255
            val a = rgba[at + 3].toInt() and 255
            dst[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
