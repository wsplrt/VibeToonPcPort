package com.vibetoon.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import com.vibetoon.domain.project.LayerFrameTimeline
import com.vibetoon.desktop.export.ExportFormat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

@Composable
internal fun TablerIcon(path: String, description: String? = null) {
    Image(painterResource(path), contentDescription = description, modifier = Modifier.size(16.dp),
        colorFilter = ColorFilter.tint(MaterialTheme.colors.onSurface))
}

@Composable
internal fun EditorToolbar(tool: StrokeTool, enabled: Boolean, metadataEnabled: Boolean, canUndoTool: Boolean, canRedoTool: Boolean,
                           canUndoStroke: Boolean, canRedoStroke: Boolean,
                           onUndoTool: () -> Unit, onRedoTool: () -> Unit, onSaveMetadata: () -> Unit,
                           onLoadMetadata: () -> Unit, onUndoStroke: () -> Unit, onRedoStroke: () -> Unit, onTool: (StrokeTool) -> Unit) {
    Surface(color = MaterialTheme.colors.surface) {
        Column(Modifier.width(145.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(4.dp)) {
            Text("Tools · preview")
            Text("Experimental · fixed presets")
            listOf(StrokeTool.BRUSH to EditorIcons.BRUSH, StrokeTool.ERASER to EditorIcons.ERASER, StrokeTool.MARKER to EditorIcons.BRUSH).forEach { (choice, icon) ->
                val selected = tool == choice
                val background = if (selected) MaterialTheme.colors.primary else MaterialTheme.colors.surface
                val foreground = if (selected) MaterialTheme.colors.onPrimary else MaterialTheme.colors.onSurface
                Row(Modifier.fillMaxWidth().background(background).clickable(enabled = enabled) { onTool(choice) }.padding(4.dp)) {
                    Image(painterResource(icon), contentDescription = null, modifier = Modifier.size(16.dp), colorFilter = ColorFilter.tint(foreground))
                    Spacer(Modifier.width(5.dp)); Text(when (choice) { StrokeTool.BRUSH -> "Brush"; StrokeTool.ERASER -> "Eraser"; StrokeTool.MARKER -> "Marker" }, color = foreground)
                }
            }
            Button(onClick = onUndoStroke, enabled = enabled && canUndoStroke) { Text("Undo stroke") }
            Button(onClick = onRedoStroke, enabled = enabled && canRedoStroke) { Text("Redo stroke") }
            Button(onClick = onUndoTool, enabled = enabled && canUndoTool) { TablerIcon(EditorIcons.UNDO); Text("Undo tool") }
            Button(onClick = onRedoTool, enabled = enabled && canRedoTool) { TablerIcon(EditorIcons.REDO); Text("Redo tool") }
            Button(onClick = onSaveMetadata, enabled = metadataEnabled) { TablerIcon(EditorIcons.SAVE); Text("Save metadata") }
            Button(onClick = onLoadMetadata, enabled = metadataEnabled) { Text("Load metadata") }
            Text("Metadata includes document path · private trusted folder · no strokes")
        }
    }
}

@Composable
internal fun LayerPanel(panel: LayerPanelState, hasPsd: Boolean, enabled: Boolean, onSelect: (Int) -> Unit) {
    Surface(color = MaterialTheme.colors.surface) {
        Column(Modifier.width(195.dp).fillMaxHeight().padding(6.dp)) {
            Row { TablerIcon(EditorIcons.LAYERS); Spacer(Modifier.width(5.dp)); Text("Layers · isolated") }
            Text("Visibility shown, not editable")
            when (layerPanelMessage(hasPsd, panel)) {
                LayerPanelMessage.NO_PSD -> Text("Open with --psd=<path>")
                LayerPanelMessage.LOADING -> Text("Loading layers…")
                LayerPanelMessage.EMPTY -> Text("No PSD layer records")
                LayerPanelMessage.NO_PREVIEWABLE -> Text("No previewable pixel layers")
                LayerPanelMessage.INVALID_SELECTION -> Text("Invalid selection; choose a layer")
                LayerPanelMessage.UNAVAILABLE -> Text("Layer preview unavailable")
                LayerPanelMessage.READY -> Unit
            }
            if (panel.selecting) Text("Loading selection…")
            panel.error?.let { Text("Layer error: $it", color = MaterialTheme.colors.error) }
            val previous = panelNavigationTarget(hasPsd, panel, -1)
            val next = panelNavigationTarget(hasPsd, panel, 1)
            Row {
                Button(onClick = { previous?.let(onSelect) }, enabled = enabled && hasPsd && !panel.unavailable && previous != null && !panel.selecting) { Text("Previous") }
                Button(onClick = { next?.let(onSelect) }, enabled = enabled && hasPsd && !panel.unavailable && next != null && !panel.selecting) { Text("Next") }
            }
            if (hasPsd) selectedLayerMetadata(panel).forEach { Text(it) }
            val selectedIndex = if (hasPsd) selectedLayerRecord(panel)?.index else null
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                panel.layers.forEachIndexed { index, layer ->
                    val selected = selectedIndex == index
                    val rowEnabled = enabled && hasPsd && panel.loaded && !panel.unavailable && isPreviewable(layer) && !panel.selecting && !selected
                    val background = if (selected) MaterialTheme.colors.primary else MaterialTheme.colors.surface
                    val foreground = if (selected) MaterialTheme.colors.onPrimary else MaterialTheme.colors.onSurface
                    Row(Modifier.fillMaxWidth().background(background).clickable(enabled = rowEnabled) { onSelect(index) }.padding(4.dp)) {
                        Image(painterResource(if (layer.isVisible) EditorIcons.VISIBLE else EditorIcons.HIDDEN),
                            contentDescription = if (layer.isVisible) "Visible in PSD" else "Hidden in PSD",
                            modifier = Modifier.size(16.dp), colorFilter = ColorFilter.tint(foreground))
                        Spacer(Modifier.width(5.dp))
                        Text("${index}: ${layer.name}${if (isPreviewable(layer)) "" else " · not previewable"}", color = foreground)
                    }
                }
            }
        }
    }
}

@Composable
internal fun TimelinePanel(triangle: Boolean, playing: Boolean, hasPsd: Boolean, panel: LayerPanelState,
                           frame: LayerFrameTimeline.Snapshot?, enabled: Boolean, canUndo: Boolean, canRedo: Boolean,
                           onAction: (EditorTimelineController.Action) -> Unit, onSeek: (Int) -> Unit, onExport: (ExportFormat) -> Unit,
                           onToggle: () -> Unit) {
    Surface(color = MaterialTheme.colors.surface) {
        Column(Modifier.fillMaxWidth().padding(6.dp)) {
            if (triangle) Button(onClick = onToggle) {
                Image(painterResource(if (playing) EditorIcons.PAUSE else EditorIcons.PLAY), contentDescription = null,
                    modifier = Modifier.size(16.dp), colorFilter = ColorFilter.tint(MaterialTheme.colors.onPrimary))
                Text(if (playing) "Pause preview" else "Resume preview")
            } else {
                Text(if (frame == null) isolatedTimelineCaption(hasPsd, panel) else
                    "Frames ${frame.position + 1}/${frame.frames.size} · original isolated layers · no playback or preview strokes in export")
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    fun usable(condition: Boolean) = enabled && frame != null && condition
                    Button(onClick = { onAction(EditorTimelineController.Action.PREVIOUS) }, enabled = usable(frame != null && frame.position > 0)) { Text("Previous frame") }
                    Button(onClick = { onAction(EditorTimelineController.Action.NEXT) }, enabled = usable(frame != null && frame.position < frame.frames.lastIndex)) { Text("Next frame") }
                    Button(onClick = { onAction(EditorTimelineController.Action.ADD) }, enabled = usable(frame != null && frame.frames.size < 300)) { Text("Add frame") }
                    Button(onClick = { onAction(EditorTimelineController.Action.DUPLICATE) }, enabled = usable(frame != null && frame.frames.size < 300)) { Text("Duplicate") }
                    Button(onClick = { onAction(EditorTimelineController.Action.DELETE) }, enabled = usable(frame != null && frame.frames.size > 1)) { Text("Delete") }
                    Button(onClick = { onAction(EditorTimelineController.Action.UNDO) }, enabled = usable(canUndo)) { Text("Undo frame") }
                    Button(onClick = { onAction(EditorTimelineController.Action.REDO) }, enabled = usable(canRedo)) { Text("Redo frame") }
                    for (format in listOf(ExportFormat.ZIP, ExportFormat.GIF, ExportFormat.MOV)) {
                        Button(onClick = { onExport(format) }, enabled = usable(true)) { Text("Export ${format.name}") }
                    }
                }
                if (frame != null) LazyRow {
                    itemsIndexed(frame.frames) { index, _ ->
                        Button(onClick = { onSeek(index) }, enabled = enabled && index != frame.position) { Text("${index + 1}") }
                    }
                }
            }
        }
    }
}
