package com.vibetoon.desktop

import com.vibetoon.domain.project.LayerSelectionController
import com.vibetoon.domain.project.LayerSelectionSnapshot
import com.vibetoon.domain.project.LayerSummary
import com.vibetoon.domain.project.ProjectSelection
import com.vibetoon.domain.project.StaticPreviewTimelineMarker
import com.vibetoon.nativebridge.LayerInfo
import java.util.Collections

/** Single-worker snapshot only: it owns no PSD/native handle or GPU resources. */
internal class DesktopLayerState {
    enum class Error { INVALID_PROJECT, DUPLICATE_IDS, NO_OPEN_PROJECT, UNKNOWN_INDEX }
    private val controller = LayerSelectionController()
    private var records: List<LayerInfo> = emptyList()
    var error: Error? = null
        private set

    val isOpen: Boolean get() = controller.selection is ProjectSelection.Open
    val layers: List<LayerInfo> get() = records
    val selectedIndex: Int?
        get() {
            val id = (controller.selection as? ProjectSelection.Open)?.selectedLayerId ?: return null
            return records.indexOfFirst { it.id == id }.takeIf { it >= 0 }
        }
    val selectedLayer: LayerInfo? get() = selectedIndex?.let { records[it] }
    val timelineMarker: StaticPreviewTimelineMarker? get() = StaticPreviewTimelineMarker.from(controller.selection)

    /** Records must be in physical PSD index order. Failed opens leave the previous snapshot intact. */
    fun open(projectId: String, layers: List<LayerInfo>): Boolean {
        val copy = Collections.unmodifiableList(ArrayList(layers))
        if (!controller.open(projectId, copy.map { LayerSummary(it.id, it.name) })) {
            error = when (controller.error) {
                LayerSelectionController.Error.INVALID_PROJECT -> Error.INVALID_PROJECT
                LayerSelectionController.Error.DUPLICATE_LAYERS -> Error.DUPLICATE_IDS
                else -> error("Unexpected controller open error: ${controller.error}")
            }
            return false
        }
        records = copy
        error = null
        return true
    }

    /** PSD decode takes a physical record index, not an assumed layer id. */
    fun selectPhysicalIndex(index: Int?): Boolean {
        if (controller.selection !is ProjectSelection.Open) { error = Error.NO_OPEN_PROJECT; return false }
        val layer = if (index == null) null else records.getOrNull(index) ?: run { error = Error.UNKNOWN_INDEX; return false }
        check(controller.select(layer?.id)) { "Desktop/controller layer snapshots diverged" }
        error = null
        return true
    }

    /** Returns bytes only for an open state. The caller controls any persistence and privacy. */
    fun snapshot(): ByteArray? = (controller.selection as? ProjectSelection.Open)?.let(LayerSelectionSnapshot::encode)

    /** Restore only into the same open project and existing id/name; failure leaves state untouched. */
    fun restore(bytes: ByteArray): Boolean {
        val open = controller.selection as? ProjectSelection.Open ?: return false
        val saved = LayerSelectionSnapshot.decode(bytes) ?: return false
        if (saved.projectId != open.projectId) return false
        val target = saved.selected
        if (target != null && records.none { it.id == target.id && it.name == target.name }) return false
        check(controller.select(target?.id)) { "Desktop/controller layer snapshots diverged" }
        error = null
        return true
    }

    fun close() { controller.close(); records = emptyList(); error = null }
}
