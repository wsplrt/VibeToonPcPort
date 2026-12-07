package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette
import com.vibetoon.nativebridge.LayerInfo
import kotlin.math.abs

/** One flattened, display-ordered row of the PSD layer tree. */
internal data class LayerRow(
    val index: Int,
    val layer: LayerInfo,
    val depth: Int,
    val isGroup: Boolean,
    val hasChildren: Boolean,
)

/**
 * Flattens physical PSD records into a display tree: topmost layer first, nested group children
 * indented by depth. Collapsed folders hide their whole subtree. Records are always addressed by
 * their physical index so selection/decode keep using the PSD order.
 */
internal fun flattenLayerRows(layers: List<LayerInfo>, collapsed: Set<Int>): List<LayerRow> {
    if (layers.isEmpty()) return emptyList()
    val ids = layers.mapTo(HashSet()) { it.id }
    val byParent = layers.groupBy { if (it.parentId >= 0 && it.parentId in ids) it.parentId else null }
    val rows = ArrayList<LayerRow>(layers.size)
    // Reachability ignores the collapse state: a folded folder still owns its children, so they
    // must not resurface as root-level rows in the orphan pass below.
    val reachable = HashSet<Int>()
    fun mark(parent: Int?) {
        val children = byParent[parent] ?: return
        for (layer in children) {
            reachable.add(layer.id)
            mark(layer.id)
        }
    }
    mark(null)
    fun walk(parent: Int?, depth: Int) {
        val children = byParent[parent] ?: return
        // Physical order is bottom-to-top, so the display stack is reversed.
        for (layer in children.asReversed()) {
            val index = layers.indexOfFirst { it.id == layer.id }
            if (index < 0) continue
            val kids = byParent[layer.id].orEmpty()
            val isGroup = kids.isNotEmpty()
            rows.add(LayerRow(index, layer, depth, isGroup, isGroup))
            if (isGroup && layer.id !in collapsed) walk(layer.id, depth + 1)
        }
    }
    walk(null, 0)
    // Records whose parent chain is broken (e.g. filtered by the PSD reader) stay reachable.
    for (layer in layers.asReversed()) {
        if (layer.id in reachable) continue
        val index = layers.indexOfFirst { it.id == layer.id }
        if (index >= 0) rows.add(LayerRow(index, layer, 0, false, false))
    }
    return rows
}

@Composable
private fun EyeGlyph(visible: Boolean, tint: Color) {
    Canvas(Modifier.size(14.dp)) {
        val stroke = 1.3.dp.toPx()
        if (visible) {
            val p = Path().apply {
                moveTo(0f, size.height / 2f)
                cubicTo(size.width * 0.25f, 0f, size.width * 0.75f, 0f, size.width, size.height / 2f)
                cubicTo(size.width * 0.75f, size.height, size.width * 0.25f, size.height, 0f, size.height / 2f)
                close()
            }
            drawPath(p, tint, style = Stroke(stroke))
            drawCircle(tint, radius = size.minDimension * 0.16f, center = Offset(size.width / 2f, size.height / 2f))
        } else {
            drawLine(tint, Offset(1f, 1f), Offset(size.width - 1f, size.height - 1f), stroke)
            drawLine(tint, Offset(size.width - 1f, 1f), Offset(1f, size.height - 1f), stroke)
        }
    }
}

@Composable
private fun Chevron(expanded: Boolean, tint: Color) {
    Canvas(Modifier.size(12.dp)) {
        val stroke = 1.4.dp.toPx()
        if (expanded) {
            drawLine(tint, Offset(1f, size.height * 0.35f), Offset(size.width / 2f, size.height * 0.72f), stroke)
            drawLine(tint, Offset(size.width / 2f, size.height * 0.72f), Offset(size.width - 1f, size.height * 0.35f), stroke)
        } else {
            drawLine(tint, Offset(size.width * 0.35f, 1f), Offset(size.width * 0.72f, size.height / 2f), stroke)
            drawLine(tint, Offset(size.width * 0.72f, size.height / 2f), Offset(size.width * 0.35f, size.height - 1f), stroke)
        }
    }
}

@Composable
private fun LayerRowView(
    row: LayerRow,
    selected: Boolean,
    enabled: Boolean,
    expanded: Boolean,
    passThrough: Boolean,
    onSelect: () -> Unit,
    onToggleVisibility: () -> Unit,
    onToggleGroup: () -> Unit,
    onDragStep: (Int) -> Unit,
) {
    var dragAccumulator by remember(row.layer.id) { mutableStateOf(0f) }
    val background = when {
        selected -> StudioPalette.Accent
        row.isGroup -> StudioPalette.PanelRaised
        else -> Color.Transparent
    }
    val foreground = when {
        !enabled -> StudioPalette.TextDisabled
        selected -> StudioPalette.TextOnAccent
        else -> StudioPalette.Text
    }
    Row(
        Modifier.fillMaxWidth().height(30.dp).background(background)
            .pointerInput(row.layer.id, enabled) {
                if (!enabled) return@pointerInput
                detectDragGestures(
                    onDragStart = { dragAccumulator = 0f },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragAccumulator += dragAmount.y
                        val step = 26f * density
                        if (abs(dragAccumulator) >= step) {
                            onDragStep(if (dragAccumulator < 0f) 1 else -1)
                            dragAccumulator = 0f
                        }
                    },
                )
            }
            .clickable(enabled = enabled) { onSelect() }
            .padding(start = 4.dp + (row.depth * 12).dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(18.dp).clickable(enabled = enabled) { onToggleVisibility() },
            contentAlignment = Alignment.Center,
        ) { EyeGlyph(row.layer.isVisible, foreground) }
        Spacer(Modifier.width(4.dp))
        if (row.isGroup) {
            Box(Modifier.size(14.dp).clickable(enabled = enabled) { onToggleGroup() }, contentAlignment = Alignment.Center) {
                Chevron(expanded, foreground)
            }
        } else {
            Spacer(Modifier.width(14.dp))
        }
        Spacer(Modifier.width(4.dp))
        Box(
            Modifier.size(24.dp, 20.dp).clip(RoundedCornerShape(2.dp))
                .background(if (selected) StudioPalette.AccentSoft else StudioPalette.Sunken)
                .border(1.dp, StudioPalette.Border, RoundedCornerShape(2.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                layerInitial(row.layer.name),
                fontSize = 9.sp,
                color = if (selected) StudioPalette.Text else StudioPalette.TextDim,
            )
        }
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(
                row.layer.name.ifBlank { "Layer ${row.layer.id}" },
                fontSize = 11.sp,
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                (if (row.isGroup) "folder" else "${row.layer.width}×${row.layer.height}") +
                    (if (isPreviewable(row.layer)) "" else if (row.isGroup) "" else " · metadata only") +
                    (if (passThrough) " · pass-through" else ""),
                fontSize = 9.sp,
                color = if (selected) StudioPalette.TextOnAccent else StudioPalette.TextDisabled,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (passThrough) {
            StudioBadge("PT", 1)
            Spacer(Modifier.width(3.dp))
        }
        if (!isPreviewable(row.layer) && !row.isGroup) StudioBadge("N/A")
        if (row.layer.isClipped) {
            Spacer(Modifier.width(3.dp))
            StudioBadge("clip", 1)
        }
        if (row.layer.blendMode.isNotBlank() && row.layer.blendMode != "norm" && row.layer.blendMode != "pass") {
            Spacer(Modifier.width(3.dp))
            StudioBadge(row.layer.blendMode, 2)
        }
    }
}

internal fun layerInitial(name: String): String {
    val cleaned = name.trim().removePrefix("[").removeSuffix("]")
    val first = cleaned.firstOrNull { it.isLetterOrDigit() } ?: return "•"
    return first.uppercaseChar().toString()
}

/** Right-hand Layers dock: nested PSD tree, selection, visibility, drag reorder and ordering. */
@Composable
internal fun StudioLayersDock(
    panel: LayerPanelState,
    hasSession: Boolean,
    compositeMode: Boolean,
    enabled: Boolean,
    collapsedGroups: Set<Int>,
    onToggleGroup: (Int) -> Unit,
    onSelect: (Int) -> Unit,
    onToggleVisibility: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onSetOpacity: (Int, Float) -> Unit,
    onAddLayer: () -> Unit,
    onAddGroup: () -> Unit,
    onGroupSelection: () -> Unit,
    onDeleteLayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = remember(panel.layers, collapsedGroups) { flattenLayerRows(panel.layers, collapsedGroups) }
    val selectedIndex = if (hasSession) selectedLayerRecord(panel)?.index else null
    val canInteract = enabled && hasSession && panel.loaded && !panel.unavailable && !panel.selecting
    val selectedLayer = selectedIndex?.let { panel.layers.getOrNull(it) }
    Column(modifier.width(268.dp).fillMaxHeight().background(StudioPalette.Panel).border(1.dp, StudioPalette.Border)) {
        StudioDockHeader(if (compositeMode) "Layers · composited" else "Layers") {
            Text("${panel.layers.size}", fontSize = 10.sp, color = StudioPalette.TextDisabled)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                selectedLayer?.blendMode?.takeIf { it.isNotBlank() } ?: "Normal",
                fontSize = 11.sp,
                color = StudioPalette.Text,
                modifier = Modifier.width(108.dp).clip(RoundedCornerShape(3.dp)).background(StudioPalette.Sunken)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
            Spacer(Modifier.width(8.dp))
            StudioSliderBar(
                "Opacity",
                "${((selectedLayer?.opacity ?: 1f).coerceIn(0f, 1f) * 100f).toInt()}%",
                (selectedLayer?.opacity ?: 1f).coerceIn(0f, 1f),
                canInteract && selectedIndex != null,
                { value -> selectedIndex?.let { onSetOpacity(it, value) } },
            )
        }
        when (val message = layerPanelMessage(hasSession, panel)) {
            LayerPanelMessage.READY -> Unit
            LayerPanelMessage.NO_PSD -> StudioCaption("Open a PSD or create a project", Modifier.padding(8.dp))
            LayerPanelMessage.LOADING -> StudioCaption("Loading layers…", Modifier.padding(8.dp))
            LayerPanelMessage.EMPTY -> StudioCaption("No layer records", Modifier.padding(8.dp))
            LayerPanelMessage.NO_PREVIEWABLE -> StudioCaption("No previewable pixel layers", Modifier.padding(8.dp))
            LayerPanelMessage.INVALID_SELECTION -> StudioCaption("Invalid selection; choose a layer", Modifier.padding(8.dp))
            LayerPanelMessage.UNAVAILABLE -> StudioCaption("Layer preview unavailable", Modifier.padding(8.dp))
        }
        if (panel.selecting) StudioCaption("Loading selection…", Modifier.padding(horizontal = 8.dp))
        panel.error?.let {
            Text("Layer error: $it", fontSize = 10.sp, color = StudioPalette.Danger, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Column(Modifier.weight(1f).fillMaxWidth().background(StudioPalette.Sunken).verticalScroll(rememberScrollState())) {
            if (rows.isEmpty() && hasSession && panel.loaded) {
                StudioCaption("No layers", Modifier.padding(8.dp))
            }
            for (row in rows) {
                LayerRowView(
                    row = row,
                    selected = row.index == selectedIndex,
                    enabled = canInteract,
                    expanded = row.layer.id !in collapsedGroups,
                    passThrough = row.layer.id in panel.passThrough,
                    onSelect = { onSelect(row.index) },
                    onToggleVisibility = { onToggleVisibility(row.index) },
                    onToggleGroup = { onToggleGroup(row.layer.id) },
                    onDragStep = { direction -> onMove(row.index, direction) },
                )
            }
        }
        StudioHairline()
        Row(
            Modifier.fillMaxWidth().height(28.dp).background(StudioPalette.Panel).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            StudioChip("+", false, canInteract && panel.layers.size < EditableSessionModel.MAX_LAYERS) { onAddLayer() }
            StudioChip("Group", false, canInteract && panel.layers.size < EditableSessionModel.MAX_LAYERS) { onAddGroup() }
            StudioChip("Grp Sel", false, canInteract && selectedIndex != null) { onGroupSelection() }
            StudioChip("Del", false, canInteract && selectedIndex != null && panel.layers.size > 1) { onDeleteLayer() }
            Spacer(Modifier.weight(1f))
            StudioChip("Down", false, canInteract && selectedIndex != null && selectedIndex > 0) {
                selectedIndex?.let { onMove(it, -1) }
            }
            StudioChip("Up", false, canInteract && selectedIndex != null && selectedIndex < panel.layers.lastIndex) {
                selectedIndex?.let { onMove(it, 1) }
            }
        }
    }
}
