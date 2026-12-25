package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.TextStyle
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette
import com.vibetoon.nativebridge.LayerInfo

/** One flattened, display-ordered row of the PSD layer tree. */
internal data class LayerRow(
    val index: Int,
    val layer: LayerInfo,
    val depth: Int,
    val isGroup: Boolean,
    val hasChildren: Boolean,
    val expanded: Boolean = true,
)

/** A drag destination in physical tree terms; Before/After mean explicit sibling separators. */
internal sealed interface LayerDropTarget {
    val targetId: Int
    data class Before(override val targetId: Int) : LayerDropTarget
    data class After(override val targetId: Int) : LayerDropTarget
    data class Inside(override val targetId: Int) : LayerDropTarget
}

/** Resolve a row-local vertical hit into a distinct separator or group-interior drop affordance. */
internal fun resolveLayerDropTarget(row: LayerRow, fractionY: Float): LayerDropTarget {
    val fraction = fractionY.coerceIn(0f, 1f)
    // Средняя полоса любой строки = «сделать эту строку родителем». Раньше так работали
    // только папки, и перетащить слой «в» обычный слой было нельзя.
    return when {
        fraction in 0.3f..0.7f -> LayerDropTarget.Inside(row.layer.id)
        fraction < 0.5f -> LayerDropTarget.Before(row.layer.id)
        else -> LayerDropTarget.After(row.layer.id)
    }
}

/**
 * Flattens physical PSD records into a display tree: topmost layer first, nested group children
 * indented by depth. Collapsed folders hide their whole subtree. Records are always addressed by
 * their physical index so selection/decode keep using the PSD order.
 */
internal fun flattenLayerRows(layers: List<LayerInfo>, collapsed: Set<Int>): List<LayerRow> {
    if (layers.isEmpty()) return emptyList()
    val ids = layers.mapTo(HashSet(), { it.id })
    // Индекс по id строится один раз: раньше layers.indexOfFirst вызывался внутри обхода
    // дерева, и на PSD с тысячами слоёв панель слоёв перестраивалась квадратично.
    val indexById = HashMap<Int, Int>(layers.size * 2)
    layers.forEachIndexed { index, layer -> indexById.putIfAbsent(layer.id, index) }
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
            val index = indexById[layer.id] ?: continue
            val kids = byParent[layer.id].orEmpty()
            val hasChildren = kids.isNotEmpty()
            val isGroup = layer.kindCode in 1..2 || hasChildren
            rows.add(LayerRow(index, layer, depth, isGroup, hasChildren, layer.id !in collapsed))
            if (hasChildren && layer.id !in collapsed) walk(layer.id, depth + 1)
        }
    }
    walk(null, 0)
    // Records whose parent chain is broken (e.g. filtered by the PSD reader) stay reachable.
    for (layer in layers.asReversed()) {
        if (layer.id in reachable) continue
        val index = indexById[layer.id]
        if (index != null) rows.add(LayerRow(index, layer, 0, false, false))
    }
    return rows
}

/**
 * The row that should paint the drop feedback. A separator below a folder belongs under its whole
 * visible block, so an expanded folder hands the line to its last visible descendant while the model
 * still receives [LayerDropTarget.After] for the folder itself.
 */
internal fun resolveDropIndicator(rows: List<LayerRow>, target: LayerDropTarget?): LayerDropTarget? {
    if (target !is LayerDropTarget.After) return target
    val at = rows.indexOfFirst { it.layer.id == target.targetId }
    if (at < 0) return target
    val tail = rows.drop(at + 1).takeWhile { it.depth > rows[at].depth }.lastOrNull() ?: return target
    return LayerDropTarget.After(tail.layer.id)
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
            // Невидимый слой: тот же глаз, но приглушённый и перечёркнутый — читается как
            // «скрыто», а не как «удалить» (крестик раньше путал).
            val faded = tint.copy(alpha = 0.45f)
            val p = Path().apply {
                moveTo(0f, size.height / 2f)
                cubicTo(size.width * 0.25f, 0f, size.width * 0.75f, 0f, size.width, size.height / 2f)
                cubicTo(size.width * 0.75f, size.height, size.width * 0.25f, size.height, 0f, size.height / 2f)
                close()
            }
            drawPath(p, faded, style = Stroke(stroke))
            drawCircle(faded, radius = size.minDimension * 0.14f, center = Offset(size.width / 2f, size.height / 2f))
            drawLine(tint, Offset(0f, size.height), Offset(size.width, 0f), stroke)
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
    multiSelected: Boolean,
    enabled: Boolean,
    expanded: Boolean,
    passThrough: Boolean,
    locked: Boolean,
    dropTarget: LayerDropTarget?,
    onSelect: () -> Unit,
    onToggleVisibility: () -> Unit,
    onToggleGroup: () -> Unit,
    onToggleLock: () -> Unit,
    onBounds: (Offset, Int) -> Unit,
    onDragStart: (Int) -> Unit,
    onDragOver: (Offset) -> Unit,
    onDragFinish: (Boolean) -> Unit,
    onMoveOut: () -> Unit,
    renaming: Boolean,
    onRenameStart: () -> Unit,
    onRenameCommit: (String) -> Unit,
    onRenameCancel: () -> Unit,
) {
    val latestStart by rememberUpdatedState(onDragStart)
    val latestRenameStart by rememberUpdatedState(onRenameStart)
    // Двойной клик по названию — переименование. Отдельный detectTapGestures на тексте нельзя:
    // он съедает down и ломает перетаскивание слоя, поэтому считаем время между тапами здесь.
    var lastTapAt by remember(row.layer.id) { mutableStateOf(0L) }
    val latestOver by rememberUpdatedState(onDragOver)
    val latestFinish by rememberUpdatedState(onDragFinish)
    val latestSelect by rememberUpdatedState(onSelect)
    val selectedBackground = when {
        dropTarget is LayerDropTarget.Inside && dropTarget.targetId == row.layer.id -> StudioPalette.AccentCelSoft
        selected -> StudioPalette.Accent
        multiSelected -> StudioPalette.AccentSoft
        row.isGroup -> StudioPalette.PanelRaised
        else -> Color.Transparent
    }
    val foreground = when {
        !enabled -> StudioPalette.TextDisabled
        selected -> StudioPalette.TextOnAccent
        else -> StudioPalette.Text
    }
    Box(
        Modifier.fillMaxWidth().height(30.dp).background(selectedBackground)
            .onGloballyPositioned { coordinates ->
                onBounds(coordinates.positionInRoot(), coordinates.size.height)
            }
            // One gesture recognizer owns the row: a press that stays put selects it, a press that
            // moves drags it. Splitting tap handling into a separate clickable would let the inner
            // detector consume the down event and silently cancel every drag.
            .pointerInput(row.layer.id, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed) return@awaitEachGesture // eye, chevron, lock or move-out handled it
                    val slop = awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                    if (slop == null) {
                        if (currentEvent.changes.any { it.id == down.id && it.previousPressed && !it.pressed && !it.isConsumed }) {
                            val now = System.currentTimeMillis()
                            if (now - lastTapAt < 420L) {
                                lastTapAt = 0L
                                latestRenameStart()
                            } else {
                                lastTapAt = now
                                latestSelect()
                            }
                        }
                        return@awaitEachGesture
                    }
                    latestStart(row.layer.id)
                    var dropped = false
                    try {
                        latestOver(slop.position)
                        dropped = drag(slop.id) { change ->
                            change.consume()
                            latestOver(change.position)
                        }
                    } finally {
                        latestFinish(dropped)
                    }
                }
            },
    ) {
        Row(
            Modifier.fillMaxSize().padding(start = 4.dp + (row.depth * 12).dp, end = 6.dp),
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
            if (multiSelected) {
                Box(Modifier.size(16.dp).clip(RoundedCornerShape(2.dp)).background(StudioPalette.Accent), contentAlignment = Alignment.Center) {
                    Text("✓", fontSize = 10.sp, color = StudioPalette.TextOnAccent)
                }
            } else {
                Box(
                    Modifier.size(24.dp, 20.dp).clip(RoundedCornerShape(2.dp))
                        .background(if (selected) StudioPalette.AccentSoft else StudioPalette.Sunken)
                        .border(1.dp, StudioPalette.Border, RoundedCornerShape(2.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(layerInitial(row.layer.name), fontSize = 9.sp,
                        color = if (selected) StudioPalette.Text else StudioPalette.TextDim)
                }
            }
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                if (renaming) {
                    val focusRequester = remember { FocusRequester() }
                    var draft by remember(row.layer.id) { mutableStateOf(row.layer.name) }
                    LaunchedEffect(Unit) {
                        focusRequester.requestFocus()
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it.take(80) },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, color = StudioPalette.Text),
                        cursorBrush = SolidColor(StudioPalette.Accent),
                        modifier = Modifier.fillMaxWidth().height(20.dp)
                            .focusRequester(focusRequester)
                            // onPreviewKeyEvent, а не onKeyEvent: обычное поле ввода забирает
                            // Enter себе первым, и имя не применялось (работал только Shift+Enter).
                            .onPreviewKeyEvent { key ->
                                if (key.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (key.key) {
                                    Key.Enter, Key.NumPadEnter -> { onRenameCommit(draft); true }
                                    Key.Escape -> { onRenameCancel(); true }
                                    else -> false
                                }
                            }
                            .clip(RoundedCornerShape(2.dp)).background(StudioPalette.Sunken)
                            .padding(horizontal = 3.dp, vertical = 2.dp),
                    )
                } else {
                    Text(row.layer.name.ifBlank { "Layer ${row.layer.id}" }, fontSize = 11.sp, color = foreground,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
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
            if (passThrough) { StudioBadge("PT", 1); Spacer(Modifier.width(3.dp)) }
            if (!isPreviewable(row.layer) && !row.isGroup) StudioBadge("N/A")
            if (row.layer.isClipped) { Spacer(Modifier.width(3.dp)); StudioBadge("clip", 1) }
            if (row.layer.blendMode.isNotBlank() && row.layer.blendMode != "norm" && row.layer.blendMode != "pass") {
                Spacer(Modifier.width(3.dp)); StudioBadge(row.layer.blendMode, 2)
            }
            StudioLockIcon(
                locked = locked,
                tint = if (locked) StudioPalette.AccentCel else foreground,
                modifier = Modifier.clickable(enabled = enabled) { onToggleLock() }.padding(start = 3.dp),
            )
            if (row.layer.parentId >= 0) {
                Text("↗", fontSize = 12.sp, color = foreground,
                    modifier = Modifier.clickable(enabled = enabled) { onMoveOut() }.padding(start = 4.dp))
            }
        }
        when (dropTarget) {
            is LayerDropTarget.Before -> if (dropTarget.targetId == row.layer.id) Box(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().height(2.dp).background(StudioPalette.AccentCel))
            is LayerDropTarget.After -> if (dropTarget.targetId == row.layer.id) Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp).background(StudioPalette.AccentCel))
            is LayerDropTarget.Inside -> if (dropTarget.targetId == row.layer.id) Box(
                Modifier.align(Alignment.Center).fillMaxSize().border(2.dp, StudioPalette.AccentCel, RoundedCornerShape(2.dp)))
            null -> Unit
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
    onToggleLock: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onDrop: (Int, LayerDropTarget) -> Unit,
    onMoveOut: (Int) -> Unit,
    onSetOpacity: (Int, Float) -> Unit,
    onAddLayer: () -> Unit,
    onAddGroup: () -> Unit,
    onGroupSelection: (Set<Int>) -> Unit,
    onDeleteLayer: (Int) -> Unit,
    onRename: (layerId: Int, name: String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val rows = remember(panel.layers, collapsedGroups) { flattenLayerRows(panel.layers, collapsedGroups) }
    val selectedIndex = if (hasSession) selectedLayerRecord(panel)?.index else null
    val canInteract = enabled && hasSession && panel.loaded && !panel.unavailable && !panel.selecting
    val selectedLayer = selectedIndex?.let { panel.layers.getOrNull(it) }
    var focusedFolderId by remember(selectedLayer?.id) { mutableStateOf<Int?>(null) }
    val focusedIndex = panel.layers.indexOfFirst { it.id == focusedFolderId }.takeIf { it >= 0 } ?: selectedIndex
    val focusedLayer = focusedIndex?.let { panel.layers[it] }
    var multiSelectMode by remember { mutableStateOf(false) }
    var multiSelectedIds by remember { mutableStateOf(emptySet<Int>()) }
    val groupedIds = if (multiSelectMode) multiSelectedIds.intersect(panel.layers.map { it.id }.toSet())
        else setOfNotNull(focusedLayer?.id)
    val rowBounds = remember { HashMap<Int, Pair<Offset, Int>>() }
    var listBounds by remember { mutableStateOf(Rect.Zero) }
    var draggingLayerId by remember { mutableStateOf<Int?>(null) }
    var renamingLayerId by remember { mutableStateOf<Int?>(null) }
    var dropTarget by remember { mutableStateOf<LayerDropTarget?>(null) }
    val byId = remember(panel.layers) { panel.layers.associateBy { it.id } }
    val indicator = resolveDropIndicator(rows, dropTarget)
    val siblings = panel.layers.filter { it.parentId == focusedLayer?.parentId }
    val siblingIndex = siblings.indexOfFirst { it.id == focusedLayer?.id }

    fun updateDropTarget(sourceId: Int, localPosition: Offset) {
        val sourcePosition = rowBounds[sourceId]?.first ?: return
        val point = sourcePosition + localPosition
        dropTarget = if (!listBounds.contains(point)) null else rows.firstNotNullOfOrNull { row ->
            val (origin, height) = rowBounds[row.layer.id] ?: return@firstNotNullOfOrNull null
            if (point.y < origin.y || point.y >= origin.y + height || height <= 0) return@firstNotNullOfOrNull null
            if (row.layer.id == sourceId) return@firstNotNullOfOrNull null
            var parent = byId[row.layer.id]?.parentId ?: -1
            var remaining = byId.size
            while (parent >= 0 && remaining-- > 0) {
                if (parent == sourceId) return@firstNotNullOfOrNull null
                parent = byId[parent]?.parentId ?: -1
            }
            resolveLayerDropTarget(row, (point.y - origin.y) / height)
        }
    }

    Column(modifier.fillMaxWidth().fillMaxHeight().background(StudioPalette.Panel).border(1.dp, StudioPalette.Border)) {
        StudioDockHeader(if (compositeMode) "Layers · composited" else "Layers") {
            Text("${panel.layers.size}", fontSize = 10.sp, color = StudioPalette.TextDisabled)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            // Раньше здесь был Text, стилизованный под кнопку-поле: клик ничего не делал.
            // Нативный слой не умеет менять режим наложения, поэтому это просто подпись.
            Text(
                "ƒ " + when (focusedLayer?.blendMode) {
                    "pass" -> "Pass-through"
                    null, "", "norm" -> "Normal"
                    else -> focusedLayer.blendMode
                },
                fontSize = 10.sp,
                color = StudioPalette.TextDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 96.dp),
            )
            Spacer(Modifier.width(8.dp))
            StudioSliderBar(
                "Opacity",
                "${((focusedLayer?.opacity ?: 1f).coerceIn(0f, 1f) * 100f).toInt()}%",
                (focusedLayer?.opacity ?: 1f).coerceIn(0f, 1f),
                canInteract && focusedIndex != null,
                { value -> focusedIndex?.let { onSetOpacity(it, value) } },
                modifier = Modifier.weight(1f),
                number = StudioSliderNumber(0f..100f, (focusedLayer?.opacity ?: 1f).coerceIn(0f, 1f) * 100f, "%", 0) {
                    focusedIndex?.let { index -> onSetOpacity(index, (it / 100f).coerceIn(0f, 1f)) }
                },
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
        Column(Modifier.weight(1f).fillMaxWidth().background(StudioPalette.Sunken)
            .onGloballyPositioned { listBounds = it.boundsInRoot() }
            .verticalScroll(rememberScrollState())) {
            if (rows.isEmpty() && hasSession && panel.loaded) {
                StudioCaption("No layers", Modifier.padding(8.dp))
            }
            for (row in rows) key(row.layer.id) {
                val id = row.layer.id
                LayerRowView(
                    row = row,
                    selected = !multiSelectMode && row.index == focusedIndex,
                    multiSelected = multiSelectMode && id in groupedIds,
                    enabled = canInteract,
                    expanded = row.expanded,
                    passThrough = id in panel.passThrough || row.layer.blendMode == "pass",
                    locked = id in panel.locked,
                    dropTarget = indicator?.takeIf { it.targetId == id },
                    onSelect = {
                        if (multiSelectMode) {
                            multiSelectedIds = if (id in groupedIds) groupedIds - id else groupedIds + id
                        } else if (row.isGroup) {
                            focusedFolderId = id
                        } else if (isPreviewable(row.layer)) {
                            focusedFolderId = null
                            onSelect(row.index)
                        }
                    },
                    onToggleVisibility = { onToggleVisibility(row.index) },
                    onToggleGroup = { onToggleGroup(id) },
                    onToggleLock = { onToggleLock(id) },
                    onBounds = { origin, height -> rowBounds[id] = origin to height },
                    onDragStart = { source -> draggingLayerId = source; dropTarget = null },
                    onDragOver = { local -> draggingLayerId?.let { updateDropTarget(it, local) } },
                    onDragFinish = { commit ->
                        val source = draggingLayerId
                        val destination = dropTarget
                        draggingLayerId = null
                        dropTarget = null
                        if (commit && source != null && destination != null) onDrop(source, destination)
                    },
                    onMoveOut = { onMoveOut(id) },
                    renaming = renamingLayerId == id,
                    onRenameStart = { renamingLayerId = id; focusedFolderId = null },
                    onRenameCommit = { text -> renamingLayerId = null; onRename(id, text) },
                    onRenameCancel = { renamingLayerId = null },
                )
            }
        }
        StudioHairline()
        // Управление слоями: две короткие строки с воздухом вместо одной слипшейся.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp).background(StudioPalette.Panel),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StudioChip("+ Layer", false, canInteract && panel.layers.size < EditableSessionModel.MAX_LAYERS) { onAddLayer() }
            StudioChip("+ Group", false, canInteract && panel.layers.size < EditableSessionModel.MAX_LAYERS) { onAddGroup() }
            Spacer(Modifier.weight(1f))
            StudioChip("\u2191", false, canInteract && siblingIndex in 0 until siblings.lastIndex) {
                focusedIndex?.let { onMove(it, 1) }
            }
            StudioChip("\u2193", false, canInteract && siblingIndex > 0) {
                focusedIndex?.let { onMove(it, -1) }
            }
            StudioChip("Del", false, canInteract && focusedIndex != null && panel.layers.size > 1) {
                focusedIndex?.let(onDeleteLayer)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).background(StudioPalette.Panel),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StudioChip("Multi", multiSelectMode, canInteract) {
                multiSelectMode = !multiSelectMode
                multiSelectedIds = setOfNotNull(focusedLayer?.id)
            }
            StudioChip("Group Sel", false, canInteract && groupedIds.isNotEmpty() && panel.layers.size < EditableSessionModel.MAX_LAYERS) {
                onGroupSelection(groupedIds)
                multiSelectMode = false
            }
            StudioChip("Ungroup", false, canInteract && focusedLayer != null && focusedLayer.parentId >= 0) {
                focusedLayer?.let { onMoveOut(it.id) }
            }
        }
    }
}
