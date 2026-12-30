package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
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
            // «Первый кадр» и «последний кадр»: полоска-упор + треугольник. Раньше обе
            // кнопки рисовались одинаковыми «двумя палочками» и не читались.
            "first" -> {
                drawLine(tint, Offset(size.width * 0.16f, size.height * 0.14f), Offset(size.width * 0.16f, size.height * 0.86f), stroke * 1.4f)
                val p = Path().apply {
                    moveTo(size.width * 0.86f, size.height * 0.16f)
                    lineTo(size.width * 0.34f, size.height * 0.5f)
                    lineTo(size.width * 0.86f, size.height * 0.84f)
                    close()
                }
                drawPath(p, tint)
            }
            "last" -> {
                drawLine(tint, Offset(size.width * 0.84f, size.height * 0.14f), Offset(size.width * 0.84f, size.height * 0.86f), stroke * 1.4f)
                val p = Path().apply {
                    moveTo(size.width * 0.14f, size.height * 0.16f)
                    lineTo(size.width * 0.66f, size.height * 0.5f)
                    lineTo(size.width * 0.14f, size.height * 0.84f)
                    close()
                }
                drawPath(p, tint)
            }
            else -> {
                drawLine(tint, Offset(1f, size.height * 0.5f), Offset(size.width - 1f, size.height * 0.5f), stroke)
            }
        }
    }
}

@Composable
private fun TransportButton(kind: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(26.dp).clip(RoundedCornerShape(3.dp)).background(StudioPalette.PanelRaised)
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

/**
 * Цельный спан группы рисунков (cel) на дорожке: одна плитка на всю длительность, превью первого
 * кадра и ручка правой границы. Перетаскивание ручки меняет длительность группы; модель выполняет
 * автоподтяжку следующих кадров этой дорожки одной записью Undo, поэтому соседи не расходятся.
 */
@Composable
private fun CelSpanCell(
    span: EditableSessionModel.CelSpan,
    selected: Boolean,
    active: Boolean,
    images: CelThumbImageCache,
    thumb: CelThumb?,
    enabled: Boolean,
    maxLength: Int,
    onSeek: (Int) -> Unit,
    onResize: (Int) -> Unit,
    onResizeStart: (Int) -> Unit = {},
) {
    val density = LocalDensity.current
    val celWidthPx = with(density) { CEL_WIDTH.dp.toPx() }.coerceAtLeast(1f)
    // Накопленное смещение ручки в кадрах: применяется одним вызовом при отпускании.
    var dragFrames by remember(span) { mutableStateOf(0) }
    var dragStartX by remember(span) { mutableStateOf(0f) }
    // Левый край: сколько кадров «отъехали» вправо (положительное) или влево (отрицательное).
    var dragLeftFrames by remember(span) { mutableStateOf(0) }
    var dragLeftStartX by remember(span) { mutableStateOf(0f) }
    val previewLength = (span.length + dragFrames).coerceAtLeast(1)
    // Спан занимает ровно length ячеек: ручка лежит поверх правой границы, поэтому сетка кадров
    // соседних дорожек и линейка остаются выровненными.
    val previewLeft = (span.start + dragLeftFrames)
    Box(
        Modifier.width((CEL_WIDTH * previewLength).dp).height(CEL_HEIGHT.dp)
            .border(
                width = if (active) 2.dp else 1.dp,
                color = if (active) StudioPalette.AccentCel else StudioPalette.Border,
            )
            .padding(2.dp)
            .clickable(enabled = enabled) { onSeek(span.start) },
    ) {
        CelThumb(activeCel = selected && active, images = images, hold = false, thumb = thumb)
        if (previewLength > 1) {
            Text(
                "${previewLength}f",
                fontSize = 9.sp,
                color = StudioPalette.Text,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 3.dp, bottom = 1.dp),
            )
        }
        // Ручка левой границы: тянем cel за левый край — тот же hold frame, только рисунок
        // переезжает по времени, а правый край остаётся на месте.
        Box(
            Modifier.align(Alignment.CenterStart).width(7.dp).fillMaxHeight()
                .background(if (active) StudioPalette.AccentCelSoft else StudioPalette.PanelRaised)
                .pointerInput(span, enabled, previewLeft) {
                    if (!enabled) return@pointerInput
                    detectDragGestures(
                        onDragStart = { position ->
                            dragLeftFrames = 0
                            dragLeftStartX = position.x
                        },
                        onDragEnd = {
                            val committed = span.start + dragLeftFrames
                            dragLeftFrames = 0
                            if (committed != span.start) onResizeStart(committed)
                        },
                        onDragCancel = { dragLeftFrames = 0 },
                    ) { change, _ ->
                        val deltaFrames = ((change.position.x - dragLeftStartX) / celWidthPx).roundToInt()
                        // Нельзя уехать за начало дорожки и нельзя «съесть» последний кадр.
                        dragLeftFrames = deltaFrames.coerceIn(-span.start, span.length - 1)
                    }
                },
        )
        // Ручка правой границы спана: тянется по кадрам и применяет длину на отпускании.
        Box(
            Modifier.align(Alignment.CenterEnd).width(7.dp).fillMaxHeight()
                .background(if (active) StudioPalette.AccentCelSoft else StudioPalette.PanelRaised)
                .pointerInput(span, enabled, maxLength) {
                    if (!enabled) return@pointerInput
                    detectDragGestures(
                        onDragStart = { position ->
                            dragFrames = 0
                            dragStartX = position.x
                        },
                        onDragEnd = {
                            val committed = span.length + dragFrames
                            dragFrames = 0
                            if (committed != span.length) onResize(committed)
                        },
                        onDragCancel = { dragFrames = 0 },
                    ) { change, _ ->
                        // Один кадр = ширина одной ячейки: ручка двигается дискретно по кадрам.
                        val deltaFrames = ((change.position.x - dragStartX) / celWidthPx).roundToInt()
                        dragFrames = deltaFrames.coerceIn(1 - span.length, (maxLength - span.length).coerceAtLeast(0))
                    }
                },
        )
    }
}

@Composable
private fun TrackHeader(
    layer: LayerInfo,
    depth: Int = 0,
    isGroup: Boolean = false,
    expandable: Boolean = false,
    expanded: Boolean = true,
    selected: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit = {},
    onClick: () -> Unit,
) {
    Row(
        Modifier.width(TRACK_HEADER_WIDTH.dp).height(CEL_HEIGHT.dp)
            .background(if (selected) StudioPalette.AccentCelSoft else StudioPalette.Panel)
            .border(1.dp, StudioPalette.Border)
            .clickable(enabled = enabled) { onClick() }
            .padding(start = (6 + depth * 10).dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isGroup || expandable) {
            // ▾/▸ сворачивает дорожки группы: у папки с десятком слоёв это половина экрана.
            Text(
                if (expanded) "\u25BE" else "\u25B8",
                fontSize = 10.sp,
                color = StudioPalette.TextDim,
                modifier = Modifier.clickable(enabled = enabled) { onToggle() }.padding(end = 4.dp),
            )
        }
        if (depth > 0 && isGroup) {
            Text("\u25A4 ", fontSize = 10.sp, color = StudioPalette.AccentCel, maxLines = 1)
        }
        Text(
            layer.name.ifBlank { if (isGroup) "Group ${layer.id}" else "Layer ${layer.id}" },
            fontSize = 10.sp,
            fontWeight = if (isGroup) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) StudioPalette.Text else StudioPalette.TextDim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Строка группы в ленте кадров: одна полоса на весь диапазон, который занимают рисунки
 * слоёв папки. Тянется по кадрам, при отпускании сдвигает всю группу одной записью истории.
 */
@Composable
private fun GroupTrackCell(
    label: String,
    range: IntRange,
    frameCount: Int,
    selected: Boolean,
    enabled: Boolean,
    activeFrame: Int,
    onSeek: (Int) -> Unit,
    onShift: (Int) -> Unit,
) {
    val celWidthPx = with(LocalDensity.current) { CEL_WIDTH.dp.toPx() }
    var dragFrames by remember(range) { mutableStateOf(0) }
    var dragStartX by remember(range) { mutableStateOf(0f) }
    var dragTotal by remember(range) { mutableStateOf(0f) }
    val count = (range.last - range.first + 1).coerceAtMost(frameCount - range.first).coerceAtLeast(1)
    Row(Modifier.height(CEL_HEIGHT.dp)) {
        Spacer(Modifier.width(CEL_WIDTH.dp * range.first))
        Box(
            Modifier.width(CEL_WIDTH.dp * count).height(CEL_HEIGHT.dp)
                .padding(horizontal = 1.dp, vertical = 3.dp)
                .offset { IntOffset((dragFrames * celWidthPx).roundToInt(), 0) }
                .clip(RoundedCornerShape(3.dp))
                .background(if (selected) StudioPalette.AccentCelSoft else StudioPalette.PanelRaised)
                .border(1.dp, StudioPalette.AccentCel, RoundedCornerShape(3.dp))
                .pointerInput(range, enabled) {
                    if (!enabled) return@pointerInput
                    detectDragGestures(
                        onDragStart = { position ->
                            dragStartX = position.x
                            dragTotal = 0f
                            dragFrames = 0
                        },
                        onDragEnd = {
                            val committed = dragFrames
                            dragFrames = 0
                            dragTotal = 0f
                            if (committed != 0) onShift(committed)
                        },
                        onDragCancel = {
                            dragFrames = 0
                            dragTotal = 0f
                        },
                    ) { change, dragAmount ->
                        dragTotal += dragAmount.x
                        val deltaFrames = (dragTotal / celWidthPx).roundToInt()
                        dragFrames = deltaFrames.coerceIn(-range.first, (frameCount - range.last - 1).coerceAtLeast(0))
                    }
                }
                .clickable(enabled = enabled) { onSeek(activeFrame.coerceIn(range.first, range.last)) },
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                "\u25A4 $label",
                fontSize = 9.sp,
                color = if (selected) StudioPalette.Text else StudioPalette.TextDim,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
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
    actualFps: Float = 0f,
    loopIn: Int = 0,
    loopOut: Int = 0,
    onMarkIn: () -> Unit = {},
    onMarkOut: () -> Unit = {},
    onRippleDelete: (Set<Int>) -> Boolean = { false },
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
    /** Sprint 23: очистить рисунок активного слоя кадра (cel остаётся на месте). */
    onClearLayer: () -> Unit = {},
    /** Sprint 23: переход по ключевым кадрам — навигация без правок истории. */
    onPrevKey: () -> Unit = {},
    onNextKey: () -> Unit = {},
    onUndoTimeline: () -> Unit,
    onRedoTimeline: () -> Unit,
    onion: OnionSkinSettings = OnionSkinSettings(),
    playResolution: PlayResolution = PlayResolution.AUTO,
    curve: AnimationCurve? = null,
    curveLayerName: String = "Layer",
    onOnionSettings: (OnionSkinSettings) -> Unit = {},
    onSelectPlayResolution: (PlayResolution) -> Unit = {},
    onChangeCurve: (AnimationCurve?) -> Unit = {},
    tracksHeight: Dp = TIMELINE_TRACKS_HEIGHT.dp,
    onResizeCel: (layerId: Int, frameIndex: Int, newLength: Int) -> Unit = { _, _, _ -> },
    onResizeCelStart: (layerId: Int, frameIndex: Int, newStart: Int) -> Unit = { _, _, _ -> },
    onStepCelLength: (layerId: Int, frameIndex: Int, delta: Int) -> Unit = { _, _, _ -> },
    onShiftCelGroup: (groupId: Int, delta: Int) -> Unit = { _, _ -> },
    /** Sprint 26: режим таймлайна, заполнение промежутков, профиль кривой и ключи. */
    settings: TimelineSettings = TimelineSettings(),
    onSettings: (TimelineSettings) -> Unit = {},
    /** Клик по кадру в полосе ключей: добавить/убрать ключ трансформа на этом кадре. */
    onToggleKeyAt: (Int) -> Unit = {},
    /** Sprint 27: данные ключей (параметры трансформа и сетки Mesh/Warp). */
    payloads: EditPayloads = EditPayloads.EMPTY,
    onPayloads: (EditPayloads) -> Unit = {},
) {
    val frameCount = timeline?.frameCount ?: 0
    val activeIndex = timeline?.activeIndex ?: 0
    val canEdit = enabled && timeline != null && !panel.unavailable
    val selectedLayerId = selectedLayerRecord(panel)?.layer?.id
    val cels = timeline?.cels ?: emptyMap()
    val celThumbs = timeline?.thumbnails ?: emptyMap()
    val thumbImages = remember { CelThumbImageCache() }
    var fpsMenuOpen by remember { mutableStateOf(false) }
    var onionMenuOpen by remember { mutableStateOf(false) }
    var selectedFrames by remember(frameCount) { mutableStateOf(emptySet<Int>()) }
    // Sprint 29, блок 1: у таймлайна один слот — либо панель кадров, либо панель ключей.
    // Второго состояния («вкладка Curves») больше нет: и то и другое — `settings.mode`.
    val slotPlan = TimelineSlotPlan.of(settings.mode, frameCount, tracksHeight.value)
    // Дорожки повторяют дерево слоёв: папка — своя строка, её дети — с отступом.
    // Свернуть группу можно (▾/▸), тогда её дорожки в таймлайне скрыты.
    var collapsedTracks by remember { mutableStateOf(setOf<Int>()) }
    val trackRows = remember(panel.layers, collapsedTracks) {
        // В дорожках слои с детьми больше не считаются «группами»: у слоя-родителя своя
        // дорожка с превью кадров, а папка (kind 1..2) — полоса группы без превью.
        // Родитель, у которого нет своих пикселей, остаётся в дереве ради видимых детей.
        val rows = flattenLayerRows(panel.layers, collapsedTracks)
        val byId = panel.layers.associateBy { it.id }
        val keep = HashSet<Int>()
        for (row in rows) {
            val layer = row.layer
            if (!isPreviewable(layer) && layer.kindCode !in 1..2) continue
            var id = layer.id
            var guard = 0
            while (guard++ < 64) {
                if (!keep.add(id)) break
                val parent = byId[id]?.parentId ?: -1
                if (parent < 0 || byId[parent] == null) break
                id = parent
            }
        }
        rows.filter { it.layer.id in keep }
    }
    val childrenByParent = remember(panel.layers) { panel.layers.groupBy { it.parentId } }
    fun descendantIdsOf(id: Int): Set<Int> {
        val out = LinkedHashSet<Int>()
        val queue = ArrayDeque<Int>()
        queue.addLast(id)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!out.add(current)) continue
            childrenByParent[current].orEmpty().forEach { queue.addLast(it.id) }
        }
        return out
    }
    fun groupRange(id: Int): IntRange? {
        var first = Int.MAX_VALUE
        var last = -1
        for (child in descendantIdsOf(id)) {
            for (span in cels[child].orEmpty()) {
                first = minOf(first, span.start)
                last = maxOf(last, span.start + span.length - 1)
            }
        }
        return if (last >= first) first..last else null
    }
    val horizontal = rememberScrollState()
    val vertical = rememberScrollState()
    val frameWidthPx = with(LocalDensity.current) { CEL_WIDTH.dp.toPx() }.coerceAtLeast(1f)
    var scrubIndex by remember(frameCount) { mutableStateOf(-1) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    // Sprint 29, блок 4: раскладка верхней панели зависит от ширины дока (полные или
    // компактные подписи, нужна ли прокрутка). Само правило — чистая функция `AdaptiveHeader`.
    val headerLayout = AdaptiveHeader.layout(maxWidth.value)
    Column(Modifier.fillMaxWidth().background(StudioPalette.Sunken).border(1.dp, StudioPalette.Border)) {
        Row(
            // heightIn, а не height: при 125–150 % DPI и крупном системном шрифте строка
            // 28 dp обрезала текст кнопок сверху и снизу.
            Modifier.fillMaxWidth().heightIn(min = 32.dp).background(StudioPalette.Panel)
                .padding(horizontal = 6.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TransportButton("prev", canEdit && activeIndex > 0) { onStep(-1) }
            StudioChip("Onion", onionSkin, canEdit) { onToggleOnion() }
            Box {
                StudioChip("Onion ▾", onionMenuOpen, canEdit) { onionMenuOpen = true }
                StudioDropdown(
                    expanded = onionMenuOpen,
                    onDismissRequest = { onionMenuOpen = false },
                    width = 260.dp,
                    maxHeight = 520.dp,
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Text("Onion skin · ${onion.before} before / ${onion.after} after", fontSize = 11.sp, color = StudioPalette.Text)
                        // Быстрые пресеты: один клик вместо четырёх слайдеров. Чип не включает и не
                        // выключает кальку — включённость остаётся на отдельном тумблере.
                        val activePreset = onion.matchingPreset()
                        Text(
                            if (activePreset != null) {
                                "Presets · ${activePreset.hint}"
                            } else {
                                "Presets · настройки собраны вручную"
                            },
                            fontSize = 10.sp,
                            color = StudioPalette.TextDisabled,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (preset in ONION_PRESETS) {
                                StudioChip(preset.label, activePreset?.id == preset.id, canEdit) {
                                    onOnionSettings(onion.applyPreset(preset))
                                }
                            }
                        }
                        Text("Before", fontSize = 10.sp, color = StudioPalette.TextDisabled)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (choice in 1..ONION_MAX_DISTANCE) {
                                StudioChip("$choice", onion.before == choice, canEdit) {
                                    onOnionSettings(onion.copy(enabled = true, before = choice))
                                }
                            }
                        }
                        StudioChip("Keyframes only", onion.keyframesOnly, canEdit) {
                            onOnionSettings(onion.copy(keyframesOnly = !onion.keyframesOnly))
                        }
                        Text("After", fontSize = 10.sp, color = StudioPalette.TextDisabled)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (choice in 1..ONION_MAX_DISTANCE) {
                                StudioChip("$choice", onion.after == choice, canEdit) {
                                    onOnionSettings(onion.copy(enabled = true, after = choice))
                                }
                            }
                        }
                        Text(
                            "Opacity ${"%.2f".format(onion.opacity)} · Falloff ${"%.2f".format(onion.falloff)}",
                            fontSize = 10.sp,
                            color = StudioPalette.TextDisabled,
                        )
                        Slider(
                            value = onion.opacity.coerceIn(0f, 1f),
                            onValueChange = { onOnionSettings(onion.copy(opacity = it)) },
                            valueRange = 0f..1f,
                            enabled = canEdit,
                            colors = SliderDefaults.colors(thumbColor = StudioPalette.Accent, activeTrackColor = StudioPalette.Accent),
                        )
                        Slider(
                            value = onion.falloff.coerceIn(0f, 1f),
                            onValueChange = { onOnionSettings(onion.copy(falloff = it)) },
                            valueRange = 0f..1f,
                            enabled = canEdit,
                            colors = SliderDefaults.colors(thumbColor = StudioPalette.AccentCel, activeTrackColor = StudioPalette.AccentCel),
                        )
                        // Тинты прошлых и будущих кадров настраиваются независимо.
                        Text("Previous tint", fontSize = 10.sp, color = StudioPalette.TextDisabled)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (tint in ONION_PREV_TINTS) {
                                StudioChip(tint.second, onion.previousTint == tint.first, canEdit) {
                                    onOnionSettings(onion.copy(previousTint = tint.first))
                                }
                            }
                        }
                        Text("Next tint", fontSize = 10.sp, color = StudioPalette.TextDisabled)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (tint in ONION_NEXT_TINTS) {
                                StudioChip(tint.second, onion.nextTint == tint.first, canEdit) {
                                    onOnionSettings(onion.copy(nextTint = tint.first))
                                }
                            }
                        }
                    }
                }
            }
            StudioChip("Loop", loop, canEdit) { onToggleLoop() }
            TransportButton("first", canEdit && activeIndex > 0) { onSeek(0) }
            TransportButton(if (playing) "pause" else "play", playing || (canEdit && frameCount > 1)) { onTogglePlay() }
            TransportButton("last", canEdit && activeIndex < frameCount - 1) { onSeek(frameCount - 1) }
            TransportButton("next", canEdit && activeIndex < frameCount - 1) { onStep(1) }
            Spacer(Modifier.width(6.dp))
            Text(sceneName, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = StudioPalette.Text)
            // Sprint 24: индикатор воспроизведения — текущий кадр и FPS. Значения уже
            // посчитаны превью (активный кадр из снимка таймлайна, FPS из счётчика кадров),
            // поэтому индикатор не делает ни одного readLayer/flush на EDT.
            Text(
                "кадр ${activeIndex + 1}/$frameCount · ${"%.1f".format(actualFps)} / $fps fps",
                fontSize = 10.sp,
                color = if (playing) StudioPalette.Accent else StudioPalette.TextDim,
            )
            Spacer(Modifier.width(8.dp))
            Box {
                StudioChip("$fps fps ▾", fpsMenuOpen, canEdit) { fpsMenuOpen = true }
                StudioDropdown(expanded = fpsMenuOpen, onDismissRequest = { fpsMenuOpen = false }, width = 236.dp) {
                    Column(Modifier.fillMaxWidth()) {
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
        // Sprint 29, блок 4: индикатор прокрутки — видно, что справа есть ещё элементы.
        HeaderScrollHint(headerLayout.scrollRequired)
        // Sprint 26: режим таймлайна, заполнение промежутков и профиль кривой.
        // Sprint 29: строка прокручивается по горизонтали, чтобы на узком доке
        // «Cells/Curve/режим» оставались достижимыми мышью.
        Row(
            Modifier.fillMaxWidth().background(StudioPalette.Panel)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            StudioTimelineModeBar(
                settings = settings,
                enabled = enabled,
                onMode = { mode -> onSettings(settings.copy(mode = mode)) },
                onGapFill = { gap -> onSettings(settings.copy(gapFill = gap)) },
                onCurve = { preset -> onSettings(settings.copy(curve = preset)) },
            )
        }
        // Sprint 29, блок 1: отдельной полосы ключей над покадровой сеткой больше нет —
        // ключи живут в панели ключей (`KeyframeSlotPanel`), которая занимает это же место.
        // Sprint 29, блок 2: `Transform`/`+Mesh`/`+Warp` больше не кнопки этой строки —
        // они подняты в основную панель инструментов (`EditToolRack`).
        // Управление кадрами и cel'ами: две группы, без дублей. Всё, что касается длины
        // рисунка, делается мышью за края cel'а, поэтому кнопок «Hold» больше нет.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .background(StudioPalette.Panel).padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StudioChip("+ Frame", false, canEdit && frameCount < EditableSessionModel.MAX_FRAMES) { onAddBlank() }
            StudioChip("Dup", false, canEdit && frameCount < EditableSessionModel.MAX_FRAMES) { onDuplicate() }
            StudioChip("Del", false, canEdit && frameCount > 1) { onDelete() }
            StudioHairlineVertical()
            StudioChip("In", false, canEdit) { onMarkIn() }
            StudioChip("Out", false, canEdit) { onMarkOut() }
            StudioChip("Select In..Out", selectedFrames.isNotEmpty(), canEdit && loopIn <= loopOut) {
                selectedFrames = (loopIn.coerceAtLeast(0)..loopOut.coerceAtMost(frameCount - 1)).toSet()
            }
            StudioChip("Ripple delete ${selectedFrames.size}", false, canEdit && selectedFrames.isNotEmpty() && selectedFrames.size < frameCount) {
                if (onRippleDelete(selectedFrames)) selectedFrames = emptySet()
            }
            StudioHairlineVertical()
            StudioChip("+ Cel", false, canEdit && selectedLayerId != null) { onAddCel() }
            StudioChip("Dup Cel", false, canEdit && selectedLayerId != null && frameCount < EditableSessionModel.MAX_FRAMES) { onDuplicateCel() }
            StudioChip("Del Cel", false, canEdit && selectedLayerId != null) { onDeleteCel() }
            // Sprint 23: быстрые действия над кадрами. «Clear Layer» стирает рисунок, но
            // оставляет cel (экспозиция не меняется); переходы по ключам — чистая навигация.
            val activeHasArt = selectedLayerId?.let { id ->
                timeline?.cels?.get(id)?.any { activeIndex == it.start } == true
            } == true
            StudioChip("Clear Layer", false, canEdit && activeHasArt) { onClearLayer() }
            StudioChip("\u25C0 Key", false, canEdit && frameCount > 1) { onPrevKey() }
            StudioChip("Key \u25B6", false, canEdit && frameCount > 1) { onNextKey() }
            StudioHairlineVertical()
            val activeSpan = selectedLayerId?.let { id ->
                cels[id].orEmpty().firstOrNull { activeIndex >= it.start && activeIndex < it.start + it.length }
            }
            Text(
                if (activeSpan != null) "cel ${activeSpan.length}f" else "cel —",
                fontSize = 10.sp,
                color = StudioPalette.TextDim,
                maxLines = 1,
            )
            // Длину cel'а можно менять и кнопками (не только мышью за края).
            val spanLayer = selectedLayerId
            val spanStart = activeSpan?.start
            val spanLen = activeSpan?.length
            val canShorten = canEdit && spanLayer != null && spanStart != null && spanLen != null && spanLen > 1
            val canLengthen = canEdit && spanLayer != null && spanStart != null && spanLen != null &&
                spanLen < EditableSessionModel.MAX_FRAMES
            StudioChip("Cel −1f", false, canShorten) {
                if (spanLayer != null && spanStart != null) onStepCelLength(spanLayer, spanStart, -1)
            }
            StudioChip("Cel +1f", false, canLengthen) {
                if (spanLayer != null && spanStart != null) onStepCelLength(spanLayer, spanStart, 1)
            }
            StudioHairlineVertical()
            StudioChip("\u21B6", false, canEdit && timeline?.canUndoTimeline == true) { onUndoTimeline() }
            StudioChip("\u21B7", false, canEdit && timeline?.canRedoTimeline == true) { onRedoTimeline() }
            Spacer(Modifier.weight(1f))
            // Качество воспроизведения — один циклический чип вместо трёх.
            StudioChip(
                if (headerLayout.compact) playResolution.label else "Play: ${playResolution.label}",
                playResolution != PlayResolution.AUTO,
                canEdit,
            ) {
                val next = PlayResolution.entries[(PlayResolution.entries.indexOf(playResolution) + 1) % PlayResolution.entries.size]
                onSelectPlayResolution(next)
            }
            // Вкладки должны быть кликабельными всегда: раньше enabled=false отключал
            // clickable, и до раздела Curves было невозможно добраться.
            // Sprint 29, блок 1: это не вкладки, а переключатель слота — тот же
            // `settings.mode`, который читает `TimelineSlotPlan`, поэтому «две панели сразу»
            // невозможно. Подписи сжимаются по ширине дока (`AdaptiveHeader`).
            StudioChip(
                AdaptiveHeader.labelOf(headerLayout, HeaderItemId.CELS),
                slotPlan.frameByFrameVisible,
                true,
            ) { onSettings(settings.copy(mode = TimelineMode.FRAME_BY_FRAME)) }
            StudioChip(
                AdaptiveHeader.labelOf(headerLayout, HeaderItemId.KEYS),
                slotPlan.keyframesVisible,
                true,
            ) { onSettings(settings.copy(mode = TimelineMode.KEYFRAMES)) }
        }
        if (slotPlan.frameByFrameVisible) {
        // Панель кадров — крупная: ту же высоту получает панель ключей, поэтому переключение
        // режима не прыгает по высоте и не схлопывает холст рядом (инвариант «холст не 0×0»).
        Column(
            Modifier.fillMaxWidth().height(slotPlan.panelHeightDp.dp).verticalScroll(vertical),
        ) {
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.width(TRACK_HEADER_WIDTH.dp)) {
                    Box(
                        Modifier.fillMaxWidth().height(22.dp).background(StudioPalette.Panel),
                        contentAlignment = Alignment.CenterStart,
                    ) { Text("  Layers / cels", fontSize = 10.sp, color = StudioPalette.TextDisabled) }
                    for (row in trackRows) {
                        val layer = row.layer
                        // row.index — позиция в модели (порядок PSD), без indexOfFirst по всему списку.
                        val physicalIndex = row.index
                        TrackHeader(
                            layer = layer,
                            depth = row.depth,
                            isGroup = layer.kindCode in 1..2,
                            expandable = row.hasChildren,
                            expanded = row.expanded,
                            selected = layer.id == selectedLayerId,
                            enabled = canEdit && physicalIndex >= 0,
                            onToggle = {
                                collapsedTracks = if (layer.id in collapsedTracks) collapsedTracks - layer.id
                                else collapsedTracks + layer.id
                            },
                            onClick = { if (physicalIndex >= 0) onSelectLayer(physicalIndex) },
                        )
                    }
                }
                Column(Modifier.horizontalScroll(horizontal)) {
                    Row(
                        Modifier.pointerInput(canEdit, frameCount, horizontal.value, onSeek) {
                            if (!canEdit) return@pointerInput
                            fun seekAt(x: Float) {
                                val index = ((x + horizontal.value) / frameWidthPx).toInt().coerceIn(0, frameCount - 1)
                                if (index != scrubIndex) { scrubIndex = index; onSeek(index) }
                            }
                            detectDragGestures(
                                onDragStart = { scrubIndex = -1; seekAt(it.x) },
                                onDragEnd = { if (scrubIndex >= 0) onSeek(scrubIndex); scrubIndex = -1 },
                                onDragCancel = { scrubIndex = -1 },
                            ) { change, _ -> seekAt(change.position.x) }
                        },
                    ) {
                        for (index in 0 until frameCount) {
                            val active = index == activeIndex
                            Box(
                                Modifier.width(CEL_WIDTH.dp).height(22.dp)
                                    .padding(horizontal = 1.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(when {
                                        active -> StudioPalette.AccentCel
                                        index in selectedFrames -> StudioPalette.AccentCelSoft
                                        index == loopIn.coerceIn(0, frameCount - 1) || index == loopOut.coerceIn(0, frameCount - 1) -> StudioPalette.PanelRaised
                                        else -> Color.Transparent
                                    })
                                    .clickable(enabled = canEdit) {
                                        selectedFrames = if (index in selectedFrames) selectedFrames - index else selectedFrames + index
                                        onSeek(index)
                                    },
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
                    for (row in trackRows) {
                        val layer = row.layer
                        val selected = layer.id == selectedLayerId
                        if (layer.kindCode in 1..2) {
                            // Строка группы: одна полоса на весь занимаемый ею диапазон.
                            // Тянется мышью по кадрам и двигает все слои группы разом.
                            val range = groupRange(layer.id)
                            if (range == null) {
                                Row {
                                    for (index in 0 until frameCount) {
                                        Box(
                                            Modifier.width(CEL_WIDTH.dp).height(CEL_HEIGHT.dp)
                                                .border(width = 1.dp, color = StudioPalette.Border)
                                                .clickable(enabled = canEdit) { onSeek(index) },
                                        ) { Box(Modifier.fillMaxSize().background(StudioPalette.Panel)) }
                                    }
                                }
                            } else {
                                GroupTrackCell(
                                    label = layer.name.ifBlank { "Group ${layer.id}" },
                                    range = range,
                                    frameCount = frameCount,
                                    selected = selected,
                                    enabled = canEdit,
                                    activeFrame = activeIndex,
                                    onSeek = onSeek,
                                    onShift = { delta -> onShiftCelGroup(layer.id, delta) },
                                )
                            }
                            continue
                        }
                        val spans = cels[layer.id].orEmpty().sortedBy { it.start }
                        Row {
                            var cursor = 0
                            var nextSpan = 0
                            while (cursor < frameCount) {
                                while (nextSpan < spans.size && spans[nextSpan].start + spans[nextSpan].length <= cursor) nextSpan++
                                val span = spans.getOrNull(nextSpan)?.takeIf { cursor >= it.start }
                                if (span == null) {
                                    // Пустая колонка: на этой дорожке кадр не нарисован.
                                    Box(
                                        Modifier.width(CEL_WIDTH.dp).height(CEL_HEIGHT.dp)
                                            .border(width = 1.dp, color = StudioPalette.Border)
                                            .padding(2.dp)
                                            .clickable(enabled = canEdit) { onSeek(cursor) },
                                    ) { Box(Modifier.fillMaxSize().background(StudioPalette.Sunken)) }
                                    cursor++
                                } else {
                                    // Спан рисуется одной плиткой на всю длительность группы рисунков,
                                    // поэтому ручка правой границы двигает длительность, а не кадр.
                                    CelSpanCell(
                                        span = span,
                                        selected = selected,
                                        active = cursor <= activeIndex && activeIndex < span.start + span.length,
                                        images = thumbImages,
                                        thumb = celThumbs[layer.id]?.get(span.start),
                                        enabled = canEdit,
                                        maxLength = (frameCount - span.start).coerceAtLeast(1),
                                        onSeek = onSeek,
                                        onResize = { length -> onResizeCel(layer.id, span.start, length) },
                                        onResizeStart = { newStart -> onResizeCelStart(layer.id, span.start, newStart) },
                                    )
                                    cursor = span.start + span.length
                                }
                            }
                        }
                    }
                    if (trackRows.isEmpty()) StudioCaption("No layer tracks", Modifier.padding(8.dp))
                }
            }
        }
        } else {
            // Панель ключей: широкая дорожка, шкала времени, читаемые ключи и редактор кривой.
            KeyframeSlotPanel(
                settings = settings,
                frameCount = frameCount,
                activeIndex = activeIndex,
                enabled = canEdit,
                height = slotPlan.panelHeightDp.dp,
                onSeek = onSeek,
                onToggleKey = onToggleKeyAt,
                onPrevKey = onPrevKey,
                onNextKey = onNextKey,
                curve = curve,
                curveLayerName = curveLayerName,
                onChangeCurve = onChangeCurve,
                payloads = payloads,
            )
        }
    }
    }
}
