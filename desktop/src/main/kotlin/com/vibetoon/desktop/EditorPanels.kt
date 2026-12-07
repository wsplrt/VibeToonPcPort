package com.vibetoon.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Button
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.vibetoon.desktop.export.ExportFormat

@Composable
internal fun TablerIcon(path: String, description: String? = null) {
    Image(painterResource(path), contentDescription = description, modifier = Modifier.size(16.dp),
        colorFilter = ColorFilter.tint(MaterialTheme.colors.onSurface))
}

@Composable
internal fun EditorToolbar(
    tool: StrokeTool,
    enabled: Boolean,
    workspaceEnabled: Boolean,
    metadataEnabled: Boolean,
    canUndoTool: Boolean,
    canRedoTool: Boolean,
    canUndoStroke: Boolean,
    canRedoStroke: Boolean,
    onOpenPsd: () -> Unit,
    onNewCanvas: () -> Unit,
    onUndoTool: () -> Unit,
    onRedoTool: () -> Unit,
    onSaveMetadata: () -> Unit,
    onLoadMetadata: () -> Unit,
    onUndoStroke: () -> Unit,
    onRedoStroke: () -> Unit,
    onTool: (StrokeTool) -> Unit,
) {
    Surface(color = MaterialTheme.colors.surface) {
        Column(Modifier.width(155.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(4.dp)) {
            Text("Tools · workspace")
            Button(onClick = onOpenPsd, enabled = workspaceEnabled) { Text("Open PSD…") }
            Button(onClick = onNewCanvas, enabled = workspaceEnabled) { Text("New canvas") }
            Spacer(Modifier.height(4.dp))
            listOf(
                StrokeTool.BRUSH to EditorIcons.BRUSH,
                StrokeTool.ERASER to EditorIcons.ERASER,
                StrokeTool.MARKER to EditorIcons.BRUSH,
            ).forEach { (choice, icon) ->
                val selected = tool == choice
                val background = if (selected) MaterialTheme.colors.primary else MaterialTheme.colors.surface
                val foreground = if (selected) MaterialTheme.colors.onPrimary else MaterialTheme.colors.onSurface
                Row(
                    Modifier.fillMaxWidth().background(background).clickable(enabled = enabled) { onTool(choice) }.padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(painterResource(icon), contentDescription = null, modifier = Modifier.size(16.dp), colorFilter = ColorFilter.tint(foreground))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        when (choice) {
                            StrokeTool.BRUSH -> "Brush"
                            StrokeTool.ERASER -> "Eraser"
                            StrokeTool.MARKER -> "Marker"
                        },
                        color = foreground,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Button(onClick = onUndoStroke, enabled = enabled && canUndoStroke) {
                TablerIcon(EditorIcons.UNDO); Spacer(Modifier.width(4.dp)); Text("Undo edit")
            }
            Button(onClick = onRedoStroke, enabled = enabled && canRedoStroke) {
                TablerIcon(EditorIcons.REDO); Spacer(Modifier.width(4.dp)); Text("Redo edit")
            }
            Button(onClick = onUndoTool, enabled = enabled && canUndoTool) { TablerIcon(EditorIcons.UNDO); Spacer(Modifier.width(4.dp)); Text("Undo tool") }
            Button(onClick = onRedoTool, enabled = enabled && canRedoTool) { TablerIcon(EditorIcons.REDO); Spacer(Modifier.width(4.dp)); Text("Redo tool") }
            Button(onClick = onSaveMetadata, enabled = metadataEnabled) { TablerIcon(EditorIcons.SAVE); Spacer(Modifier.width(4.dp)); Text("Save metadata") }
            Button(onClick = onLoadMetadata, enabled = metadataEnabled) { Text("Load metadata") }
        }
    }
}

@Composable
internal fun LayerPanel(
    panel: LayerPanelState,
    hasSession: Boolean,
    compositeMode: Boolean,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    onToggleVisibility: (Int) -> Unit,
    onMoveLayer: (Int, Int) -> Unit,
) {
    Surface(color = MaterialTheme.colors.surface) {
        Column(Modifier.width(215.dp).fillMaxHeight().padding(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TablerIcon(EditorIcons.LAYERS)
                Spacer(Modifier.width(5.dp))
                Text(if (compositeMode) "Layers · composited" else "Layers · isolated")
            }
            when (layerPanelMessage(hasSession, panel)) {
                LayerPanelMessage.NO_PSD -> Text("Open a PSD or starter canvas")
                LayerPanelMessage.LOADING -> Text("Loading layers…")
                LayerPanelMessage.EMPTY -> Text("No layer records")
                LayerPanelMessage.NO_PREVIEWABLE -> Text("No previewable pixel layers")
                LayerPanelMessage.INVALID_SELECTION -> Text("Invalid selection; choose a layer")
                LayerPanelMessage.UNAVAILABLE -> Text("Layer preview unavailable")
                LayerPanelMessage.READY -> Unit
            }
            if (panel.selecting) Text("Loading selection…")
            panel.error?.let { Text("Layer error: $it", color = MaterialTheme.colors.error) }
            val previous = panelNavigationTarget(hasSession, panel, -1)
            val next = panelNavigationTarget(hasSession, panel, 1)
            val selectedIndex = if (hasSession) selectedLayerRecord(panel)?.index else null
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { previous?.let(onSelect) }, enabled = enabled && hasSession && !panel.unavailable && previous != null && !panel.selecting) { Text("Prev") }
                Button(onClick = { next?.let(onSelect) }, enabled = enabled && hasSession && !panel.unavailable && next != null && !panel.selecting) { Text("Next") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val canMoveDown = enabled && hasSession && !panel.unavailable && !panel.selecting && selectedIndex != null && selectedIndex > 0
                val canMoveUp = enabled && hasSession && !panel.unavailable && !panel.selecting && selectedIndex != null && selectedIndex < panel.layers.lastIndex
                Button(onClick = { selectedIndex?.let { onMoveLayer(it, -1) } }, enabled = canMoveDown) { Text("Down") }
                Button(onClick = { selectedIndex?.let { onMoveLayer(it, 1) } }, enabled = canMoveUp) { Text("Up") }
            }
            if (hasSession) selectedLayerMetadata(panel).take(3).forEach { Text(it) }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                // Render physical bottom-to-top or top-to-bottom clearly with index badge
                panel.layers.forEachIndexed { index, layer ->
                    val selected = selectedIndex == index
                    val canInteract = enabled && hasSession && panel.loaded && !panel.unavailable && !panel.selecting
                    val rowEnabled = canInteract && isPreviewable(layer) && !selected
                    val background = if (selected) MaterialTheme.colors.primary else MaterialTheme.colors.surface
                    val foreground = if (selected) MaterialTheme.colors.onPrimary else MaterialTheme.colors.onSurface
                    Row(
                        Modifier.fillMaxWidth().background(background).padding(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.clickable(enabled = canInteract) { onToggleVisibility(index) }.padding(2.dp),
                        ) {
                            Image(
                                painterResource(if (layer.isVisible) EditorIcons.VISIBLE else EditorIcons.HIDDEN),
                                contentDescription = if (layer.isVisible) "Hide layer" else "Show layer",
                                modifier = Modifier.size(16.dp),
                                colorFilter = ColorFilter.tint(foreground),
                            )
                        }
                        Spacer(Modifier.width(5.dp))
                        Text(
                            "${index}: ${layer.name}${if (isPreviewable(layer)) "" else " · N/A"}",
                            color = foreground,
                            modifier = Modifier.weight(1f).clickable(enabled = rowEnabled) { onSelect(index) },
                        )
                    }
                }
            }
        }
    }
}

internal val INTERACTIVE_FPS_PRESETS = listOf(2, 5, 10, 20, 25)

@Composable
internal fun TimelinePanel(
    triangle: Boolean,
    playing: Boolean,
    timelinePlaying: Boolean,
    fps: Int,
    hasSession: Boolean,
    panel: LayerPanelState,
    timeline: EditableSessionModel.TimelineSnapshot?,
    enabled: Boolean,
    onAction: (RendererPreview.WorkingTimelineAction) -> Unit,
    onSeek: (Int) -> Unit,
    onToggleTimelinePlay: () -> Unit,
    onSelectFps: (Int) -> Unit,
    onExport: (ExportFormat) -> Unit,
    onToggleTriangle: () -> Unit,
) {
    Surface(color = MaterialTheme.colors.surface) {
        Column(Modifier.fillMaxWidth().padding(6.dp)) {
            if (triangle) {
                Button(onClick = onToggleTriangle) {
                    Image(painterResource(if (playing) EditorIcons.PAUSE else EditorIcons.PLAY), contentDescription = null,
                        modifier = Modifier.size(16.dp), colorFilter = ColorFilter.tint(MaterialTheme.colors.onPrimary))
                    Spacer(Modifier.width(4.dp))
                    Text(if (playing) "Pause preview" else "Resume preview")
                }
            } else {
                Text(
                    if (timeline == null) isolatedTimelineCaption(hasSession, panel)
                    else "Timeline ${timeline.activeIndex + 1}/${timeline.frameCount} · ${fps} FPS · exports include active layer strokes & visibility"
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    fun usable(condition: Boolean) = enabled && timeline != null && condition
                    Button(
                        onClick = onToggleTimelinePlay,
                        enabled = timelinePlaying || (enabled && timeline != null && timeline.frameCount > 1),
                    ) {
                        Image(
                            painterResource(if (timelinePlaying) EditorIcons.PAUSE else EditorIcons.PLAY),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            colorFilter = ColorFilter.tint(MaterialTheme.colors.onPrimary),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (timelinePlaying) "Pause" else "Play")
                    }
                    for (choice in INTERACTIVE_FPS_PRESETS) {
                        Button(
                            onClick = { onSelectFps(choice) },
                            enabled = timeline != null && fps != choice && !panel.unavailable,
                        ) { Text("${choice}fps") }
                    }
                    Button(onClick = { onAction(RendererPreview.WorkingTimelineAction.PREVIOUS) }, enabled = usable(timeline != null && timeline.activeIndex > 0)) { Text("Prev") }
                    Button(onClick = { onAction(RendererPreview.WorkingTimelineAction.NEXT) }, enabled = usable(timeline != null && timeline.activeIndex < timeline.frameCount - 1)) { Text("Next") }
                    Button(onClick = { onAction(RendererPreview.WorkingTimelineAction.ADD_BLANK) }, enabled = usable(timeline != null && timeline.frameCount < EditableSessionModel.MAX_FRAMES)) { Text("Add blank") }
                    Button(onClick = { onAction(RendererPreview.WorkingTimelineAction.DUPLICATE) }, enabled = usable(timeline != null && timeline.frameCount < EditableSessionModel.MAX_FRAMES)) { Text("Duplicate") }
                    Button(onClick = { onAction(RendererPreview.WorkingTimelineAction.DELETE) }, enabled = usable(timeline != null && timeline.frameCount > 1)) { Text("Delete") }
                    Button(onClick = { onAction(RendererPreview.WorkingTimelineAction.UNDO) }, enabled = usable(timeline?.canUndoTimeline == true)) { Text("Undo frame") }
                    Button(onClick = { onAction(RendererPreview.WorkingTimelineAction.REDO) }, enabled = usable(timeline?.canRedoTimeline == true)) { Text("Redo frame") }
                    for (format in listOf(ExportFormat.PNG, ExportFormat.ZIP, ExportFormat.GIF, ExportFormat.MOV)) {
                        Button(onClick = { onExport(format) }, enabled = usable(true)) { Text("Export ${format.name}") }
                    }
                }
                if (timeline != null) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        itemsIndexed(timeline.labels) { index, label ->
                            Button(
                                onClick = { onSeek(index) },
                                enabled = enabled && index != timeline.activeIndex,
                            ) { Text("${index + 1}: $label") }
                        }
                    }
                }
            }
        }
    }
}
