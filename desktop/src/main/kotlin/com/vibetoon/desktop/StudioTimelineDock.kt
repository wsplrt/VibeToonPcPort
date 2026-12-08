package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.DropdownMenu
import androidx.compose.material.DropdownMenuItem
import androidx.compose.material.Slider
import androidx.compose.material.SliderDefaults
import androidx.compose.material.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette
import com.vibetoon.nativebridge.LayerInfo
import kotlin.math.roundToInt
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

internal const val CEL_WIDTH = 54
internal const val CEL_HEIGHT = 44
internal const val TRACK_HEADER_WIDTH = 156
internal const val TIMELINE_TRACKS_HEIGHT = 152

/** Shared FPS choices; the original interactive presets stay available. */
internal val STUDIO_FPS_PRESETS = listOf(2, 5, 10, 12, 20, 24, 25, 30)

/**
 * Keeps the skia images of the model's cel thumbnails across recompositions, keyed by the immutable
 * [CelThumb] instance: a new thumbnail is a new instance, so a drawing that did not change reuses its
 * uploaded image instead of being converted on every frame of the dock.
 */
internal class CelThumbImageCache(private val maxEntries: Int = 256) {
    private val images = LinkedHashMap<CelThumb, ImageBitmap>()

    fun image(thumb: CelThumb): ImageBitmap? {
        images[thumb]?.let { return it }
        val bitmap = runCatching {
            Image.makeRaster(
                ImageInfo(thumb.width, thumb.height, ColorType.RGBA_8888, ColorAlphaType.PREMUL),
                thumb.premultipliedRgba,
                thumb.width * 4,
            ).toComposeImageBitmap()
        }.getOrNull() ?: return null
        if (images.size >= maxEntries) images.clear()
        images[thumb] = bitmap
        return bitmap
    }

    internal fun cachedCount(): Int = images.size
}

@Composable
private fun TransportGlyph(kind: String, tint: Color) {
    Canvas(Modifier.size(12.dp)) {
        val stroke = 1.4.dp.toPx()
        when (kind) {
            "play" -> {
                val p = Path().apply {
                    moveTo(size.width * 0.22f, size.height * 0.12f)
                    lineTo(size.width * 0.86f, size.height * 0.5f)
                    lineTo(size.width * 0.22f, size.height * 0.88f)
                    close()
                }
                drawPath(p, tint)
            }
            "pause" -> {
                drawRect(tint, topLeft = Offset(size.width * 0.22f, size.height * 0.14f), size = Size(size.width * 0.18f, size.height * 0.72f))
                drawRect(tint, topLeft = Offset(size.width * 0.6f, size.height * 0.14f), size = Size(size.width * 0.18f, size.height * 0.72f))
            }
            "prev" -> {
                drawLine(tint, Offset(size.width * 0.7f, size.height * 0.16f), Offset(size.width * 0.28f, size.height * 0.5f), stroke)
                drawLine(tint, Offset(size.width * 0.28f, size.height * 0.5f), Offset(size.width * 0.7f, size.height * 0.84f), stroke)
            }
            "next" -> {
                drawLine(tint, Offset(size.width * 0.3f, size.height * 0.16f), Offset(size.width * 0.72f, size.height * 0.5f), stroke)
                drawLine(tint, Offset(size.width * 0.72f, size.height * 0.5f), Offset(size.width * 0.3f, size.height * 0.84f), stroke)
            }
            else -> {
                drawLine(tint, Offset(1f, size.height * 0.5f), Offset(size.width - 1f, size.height * 0.5f), stroke)
                drawLine(tint, Offset(size.width * 0.34f, size.height * 0.22f), Offset(size.width * 0.34f, size.height * 0.78f), stroke)
                drawLine(tint, Offset(size.width * 0.66f, size.height * 0.22f), Offset(size.width * 0.66f, size.height * 0.78f), stroke)
            }
        }
    }
}

@Composable
private fun TransportButton(kind: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(24.dp).clip(RoundedCornerShape(3.dp)).background(StudioPalette.PanelRaised)
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center,
    ) { TransportGlyph(kind, if (enabled) StudioPalette.Text else StudioPalette.TextDisabled) }
}

/**
 * Checkerboard cel preview for the frame that starts a cel; later frames of the same exposure draw a
 * flat hold bar, so a drawing that is held across frames reads as one cel instead of separate ones.
 * When the model has a cached thumbnail of the cel it is drawn over the checkerboard, so the sheet shows
 * the real drawing instead of a uniform placeholder. The active cel gets the cyan border from the design.
 */
@Composable
private fun CelThumb(
    activeCel: Boolean,
    images: CelThumbImageCache,
    hold: Boolean = false,
    thumb: CelThumb? = null,
) {
    Canvas(Modifier.fillMaxSize()) {
        if (hold) {
            drawRect(Color(0xFF3A3A3A))
            drawRect(Color(0xFF4A4A4A), topLeft = Offset(0f, size.height * 0.42f), size = Size(size.width, size.height * 0.16f))
            drawLine(StudioPalette.BorderSoft, Offset(0f, 0f), Offset(0f, size.height), 1.5f)
            if (activeCel) drawRect(StudioPalette.AccentCel, style = Stroke(2.dp.toPx()))
            return@Canvas
        }
        val cell = 8.dp.toPx()
        var y = 0f
        var rowIndex = 0
        while (y < size.height) {
            var x = 0f
            var columnIndex = 0
            while (x < size.width) {
                val light = (rowIndex + columnIndex) % 2 == 0
                drawRect(
                    if (light) Color(0xFF8E8E8E) else Color(0xFF767676),
                    topLeft = Offset(x, y),
                    size = Size(minOf(cell, size.width - x), minOf(cell, size.height - y)),
                )
                x += cell
                columnIndex++
            }
            y += cell
            rowIndex++
        }
        val image = thumb?.let(images::image)
        if (image != null) {
            // Fit the cel inside the cell without stretching: the drawing keeps its canvas aspect ratio.
            val scale = minOf(size.width / image.width, size.height / image.height)
            val drawWidth = image.width * scale
            val drawHeight = image.height * scale
            drawImage(
                image,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(image.width, image.height),
                dstOffset = IntOffset(((size.width - drawWidth) / 2f).roundToInt(), ((size.height - drawHeight) / 2f).roundToInt()),
                dstSize = IntSize(drawWidth.roundToInt().coerceAtLeast(1), drawHeight.roundToInt().coerceAtLeast(1)),
                filterQuality = FilterQuality.Low,
            )
        }
        if (activeCel) drawRect(StudioPalette.AccentCel, style = Stroke(2.dp.toPx()))
    }
}

@Composable
private fun TrackHeader(layer: LayerInfo, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.width(TRACK_HEADER_WIDTH.dp).height(CEL_HEIGHT.dp)
            .background(if (selected) StudioPalette.AccentCelSoft else StudioPalette.Panel)
            .border(1.dp, StudioPalette.Border)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            layer.name.ifBlank { "Layer ${layer.id}" },
            fontSize = 10.sp,
            color = if (selected) StudioPalette.Text else StudioPalette.TextDim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Multi-layer cel timeline: scene header, frame ruler, one track per layer and its cels.
 * Each layer owns independent cels with their own exposure length, so a track shows a drawing only
 * on the frames where that drawing is exposed; held frames render as a hold bar and gaps stay empty.
 */
@Composable
internal fun StudioTimelineDock(
    sceneName: String,
    timeline: EditableSessionModel.TimelineSnapshot?,
    panel: LayerPanelState,
    hasSession: Boolean,
    enabled: Boolean,
    playing: Boolean,
    onionSkin: Boolean,
    loop: Boolean,
    fps: Int,
    onSeek: (Int) -> Unit,
    onStep: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onToggleOnion: () -> Unit,
    onToggleLoop: () -> Unit,
    onSelectFps: (Int) -> Unit,
    onSelectLayer: (Int) -> Unit,
    onAddBlank: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onExtend: () -> Unit,
    onAddCel: () -> Unit,
    onDuplicateCel: () -> Unit,
    onExtendCel: () -> Unit,
    onDeleteCel: () -> Unit,
    onUndoTimeline: () -> Unit,
    onRedoTimeline: () -> Unit,
) {
    val frameCount = timeline?.frameCount ?: 0
    val activeIndex = timeline?.activeIndex ?: 0
    val canEdit = enabled && timeline != null && !panel.unavailable
    val selectedLayerId = selectedLayerRecord(panel)?.layer?.id
    val cels = timeline?.cels ?: emptyMap()
    val celThumbs = timeline?.thumbnails ?: emptyMap()
    val thumbImages = remember { CelThumbImageCache() }
    var fpsMenuOpen by remember { mutableStateOf(false) }
    // Folders own no cels of their own, so only drawable records get a track.
    val tracks = panel.layers.asReversed().filter { isPreviewable(it) }
    val horizontal = rememberScrollState()
    val vertical = rememberScrollState()
    Column(Modifier.fillMaxWidth().background(StudioPalette.Sunken).border(1.dp, StudioPalette.Border)) {
        Row(
            Modifier.fillMaxWidth().height(28.dp).background(StudioPalette.Panel).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TransportButton("prev", canEdit && activeIndex > 0) { onStep(-1) }
            StudioChip("Onion", onionSkin, canEdit) { onToggleOnion() }
            StudioChip("Loop", loop, canEdit) { onToggleLoop() }
            TransportButton("first", canEdit && activeIndex > 0) { onSeek(0) }
            TransportButton(if (playing) "pause" else "play", playing || (canEdit && frameCount > 1)) { onTogglePlay() }
            TransportButton("last", canEdit && activeIndex < frameCount - 1) { onSeek(frameCount - 1) }
            TransportButton("next", canEdit && activeIndex < frameCount - 1) { onStep(1) }
            Spacer(Modifier.width(6.dp))
            Text(sceneName, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = StudioPalette.Text)
            Spacer(Modifier.width(8.dp))
            Box {
                StudioChip("$fps fps ▾", fpsMenuOpen, canEdit) { fpsMenuOpen = true }
                DropdownMenu(expanded = fpsMenuOpen, onDismissRequest = { fpsMenuOpen = false }) {
                    Column(Modifier.width(236.dp).padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text("Project frame rate · $fps fps", fontSize = 11.sp, color = StudioPalette.Text)
                        Slider(
                            value = fps.toFloat().coerceIn(1f, 60f),
                            onValueChange = { onSelectFps(it.roundToInt().coerceIn(1, 60)) },
                            valueRange = 1f..60f,
                            steps = 58,
                            enabled = canEdit,
                            colors = SliderDefaults.colors(thumbColor = StudioPalette.Accent, activeTrackColor = StudioPalette.Accent),
                        )
                        // Presets wrap into rows so the menu keeps its width inside the dock.
                        for (row in STUDIO_FPS_PRESETS.chunked(4)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (choice in row) {
                                    StudioChip("$choice", fps == choice, canEdit) { onSelectFps(choice) }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            if (timeline == null) {
                Text(
                    isolatedTimelineCaption(hasSession, panel),
                    fontSize = 10.sp,
                    color = StudioPalette.TextDisabled,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(
                    "${activeIndex + 1} / $frameCount · ${timeline.labels.getOrNull(activeIndex) ?: ""}",
                    fontSize = 10.sp,
                    color = StudioPalette.TextDim,
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().height(30.dp).horizontalScroll(rememberScrollState())
                .background(StudioPalette.Panel).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            StudioChip("+ Frame", false, canEdit && frameCount < EditableSessionModel.MAX_FRAMES) { onAddBlank() }
            StudioChip("Dup Frame", false, canEdit && frameCount < EditableSessionModel.MAX_FRAMES) { onDuplicate() }
            StudioChip("Del Frame", false, canEdit && frameCount > 1) { onDelete() }
            StudioChip("Hold Frame", false, canEdit && frameCount < EditableSessionModel.MAX_FRAMES) { onExtend() }
            Spacer(Modifier.width(6.dp))
            StudioChip("+ Cel", false, canEdit && selectedLayerId != null) { onAddCel() }
            StudioChip("Dup Cel", false, canEdit && selectedLayerId != null && frameCount < EditableSessionModel.MAX_FRAMES) { onDuplicateCel() }
            StudioChip("Hold Cel", false, canEdit && selectedLayerId != null) { onExtendCel() }
            StudioChip("Del Cel", false, canEdit && selectedLayerId != null) { onDeleteCel() }
            Spacer(Modifier.width(8.dp))
            StudioChip("Undo", false, canEdit && timeline?.canUndoTimeline == true) { onUndoTimeline() }
            StudioChip("Redo", false, canEdit && timeline?.canRedoTimeline == true) { onRedoTimeline() }
        }
        Column(
            Modifier.fillMaxWidth().height(TIMELINE_TRACKS_HEIGHT.dp).verticalScroll(vertical),
        ) {
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.width(TRACK_HEADER_WIDTH.dp)) {
                    Box(
                        Modifier.fillMaxWidth().height(22.dp).background(StudioPalette.Panel),
                        contentAlignment = Alignment.CenterStart,
                    ) { Text("  Layers / cels", fontSize = 10.sp, color = StudioPalette.TextDisabled) }
                    for (layer in tracks) {
                        val physicalIndex = panel.layers.indexOfFirst { it.id == layer.id }
                        TrackHeader(layer, layer.id == selectedLayerId, canEdit && physicalIndex >= 0) {
                            if (physicalIndex >= 0) onSelectLayer(physicalIndex)
                        }
                    }
                }
                Column(Modifier.horizontalScroll(horizontal)) {
                    Row {
                        for (index in 0 until frameCount) {
                            val active = index == activeIndex
                            Box(
                                Modifier.width(CEL_WIDTH.dp).height(22.dp)
                                    .padding(horizontal = 1.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(if (active) StudioPalette.AccentCel else Color.Transparent)
                                    .clickable(enabled = canEdit) { onSeek(index) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "${index + 1}",
                                    fontSize = 10.sp,
                                    color = if (active) StudioPalette.Sunken else StudioPalette.TextDim,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                    for (layer in tracks) {
                        val selected = layer.id == selectedLayerId
                        val spans = cels[layer.id].orEmpty()
                        Row {
                            for (index in 0 until frameCount) {
                                val span = spans.firstOrNull { index >= it.start && index < it.start + it.length }
                                Box(
                                    Modifier.width(CEL_WIDTH.dp).height(CEL_HEIGHT.dp)
                                        .border(width = 1.dp, color = StudioPalette.Border)
                                        .padding(2.dp)
                                        .clickable(enabled = canEdit) { onSeek(index) },
                                ) {
                                    if (span == null) {
                                        Box(Modifier.fillMaxSize().background(StudioPalette.Sunken))
                                    } else {
                                        CelThumb(
                                            activeCel = selected && index == activeIndex,
                                            images = thumbImages,
                                            hold = index != span.start,
                                            thumb = if (index == span.start) celThumbs[layer.id]?.get(span.start) else null,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (tracks.isEmpty()) StudioCaption("No layer tracks", Modifier.padding(8.dp))
                }
            }
        }
    }
}
