package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.detectTapGestures
import com.vibetoon.desktop.theme.StudioPalette

/**
 * Спринт 29, блок 1: крупная панель ключей того же слота, что и панель кадров.
 *
 * До спринта полоса ключей была **отдельной строкой над** покадровой сеткой: две панели в одном
 * месте, обе полупустые, высота дока уезжала, а рядом с ней схлопывался холст (та самая
 * причина `0×0` из sprint 28). Здесь панель занимает ровно то же место, что панель кадров
 * (`TimelineSlotPlan`), и содержит всё, что нужно режиму ключей:
 *
 *  * шкала времени ([TimeRuler]) — подписи сгущаются/разрежаются по ширине;
 *  * широкая дорожка в духе Blender ([KeyTrackCanvas]): строки `TRANSFORM`/`MESH`/`WARP`,
 *    читаемые маркеры с контрастной обводкой, подсветка активного кадра и линейка проигрывателя;
 *  * переход `◀ Key` / `Key ▶` по ключам всех типов (порт `KeyMode.step` мобильного VibeToon);
 *  * оверлей кривой заполнения промежутков — та же математика `TimelineSettings.valueAt` →
 *    `CurveMath.sample`, что и при воспроизведении, поэтому линия оверлея не «примерно такая»;
 *  * редактор кривой кадра (`CurveEditorPanel`) под дорожкой — он больше не отдельная вкладка.
 *
 * Панель не рисует ничего, чего нет в модели: каждый маркер — существующий `TimelineKey`,
 * каждая линия шкалы — `TimeRuler.ticks`.
 */
@Composable
internal fun KeyframeSlotPanel(
    settings: TimelineSettings,
    frameCount: Int,
    activeIndex: Int,
    enabled: Boolean,
    height: Dp,
    onSeek: (Int) -> Unit,
    onToggleKey: (Int) -> Unit,
    onPrevKey: () -> Unit,
    onNextKey: () -> Unit,
    curve: AnimationCurve?,
    curveLayerName: String,
    onChangeCurve: (AnimationCurve?) -> Unit,
    modifier: Modifier = Modifier,
    payloads: EditPayloads = EditPayloads.EMPTY,
) {
    val frames = frameCount.coerceAtLeast(1)
    val keys = KeyTrackLayout.visibleKeys(settings, frames)
    val kinds = if (keys.isEmpty()) KeyTrackLayout.ROWS else keys.map { it.kind }.distinct()
    val rows = KeyTrackLayout.rowsFor(kinds)
    val trackHeight = KeyTrackLayout.trackHeightDp(kinds).coerceAtLeast(36f)
    val hasKeyAhead = KeyTrackLayout.step(settings, activeIndex, forward = true, frames = frames) != null
    val hasKeyBehind = KeyTrackLayout.step(settings, activeIndex, forward = false, frames = frames) != null
    Column(
        modifier
            .fillMaxWidth()
            .height(height)
            .background(StudioPalette.Panel)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("КЛЮЧИ", fontSize = 10.sp, color = StudioPalette.TextDim)
            Text(
                "${KeyTrackLayout.summary(settings, frames)} · промежутки: ${settings.gapFill.label}",
                fontSize = 10.sp,
                color = StudioPalette.TextDisabled,
            )
            Spacer(Modifier.weight(1f))
            StudioChip("◀ Key", false, enabled && hasKeyBehind) { onPrevKey() }
            StudioChip("Key ▶", false, enabled && hasKeyAhead) { onNextKey() }
        }
        KeyTrackRuler(
            frames = frames,
            activeIndex = activeIndex,
            enabled = enabled,
            onSeek = onSeek,
            onToggleKey = onToggleKey,
        )
        KeyTrackCanvas(
            settings = settings,
            payloads = payloads,
            frames = frames,
            activeIndex = activeIndex,
            rows = rows,
            heightDp = trackHeight.dp,
            enabled = enabled,
            onSeek = onSeek,
            onToggleKey = onToggleKey,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (kind in KeyTrackLayout.ROWS) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    KeyGlyph(kind.shape, kind.argb, size = 10)
                    Text(
                        "${kind.label}: ${keys.count { it.kind == kind }}",
                        fontSize = 9.sp,
                        color = StudioPalette.TextDisabled,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                "Авто-ключи: первая правка на кадре > 0 ставит исходную форму на кадр 0 " +
                    "(${if (DeformAutoKeyPolicy.animated(settings, payloads, KeyKind.WARP)) "Warp" else "—"})",
                fontSize = 9.sp,
                color = StudioPalette.TextDisabled,
                maxLines = 1,
            )
        }
        if (curve != null) {
            CurveEditorPanel(
                curve = curve,
                frameCount = frames,
                activeIndex = activeIndex,
                layerName = curveLayerName,
                enabled = enabled,
                onChange = onChangeCurve,
            )
        }
    }
}

/** Шкала времени: подписи кадров + полоса прокрутки/перетаскивания. */
@Composable
private fun KeyTrackRuler(
    frames: Int,
    activeIndex: Int,
    enabled: Boolean,
    onSeek: (Int) -> Unit,
    onToggleKey: (Int) -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(3.dp)).background(StudioPalette.Sunken),
    ) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(16.dp)
                .then(
                    if (enabled) {
                        Modifier.pointerInput(frames) {
                            detectTapGestures { offset ->
                                val frame = TimeRuler.frameAt(offset.x, frames, size.width.toFloat())
                                onSeek(frame)
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            val step = TimeRuler.tickStep(frames, size.width)
            for (frame in TimeRuler.ticks(frames, step)) {
                val x = TimeRuler.xOf(frame, frames, size.width)
                drawLine(
                    StudioPalette.BorderSoft,
                    Offset(x, size.height * 0.5f),
                    Offset(x, size.height),
                    strokeWidth = 1f,
                )
                // Подпись рисуется полоской: текст в Canvas недоступен без нативного painter,
                // поэтому «читаемость» обеспечивают длина штриха и подсветка активного кадра.
                drawLine(
                    StudioPalette.TextDisabled,
                    Offset(x - 3f, 2f),
                    Offset(x + 3f, 2f),
                    strokeWidth = 1f,
                )
            }
            val activeX = TimeRuler.xOf(activeIndex, frames, size.width)
            drawLine(StudioPalette.Accent, Offset(activeX, 0f), Offset(activeX, size.height), strokeWidth = 1.5f)
        }
        Text(
            "кадр ${activeIndex + 1}",
            fontSize = 8.sp,
            color = StudioPalette.TextDisabled,
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 4.dp),
        )
    }
}

/**
 * Широкая дорожка ключей.
 *
 * Маркеры: ромб (TRANSFORM), квадрат (MESH), треугольник (WARP) — та же форма, что у типа ключа
 * в `KeyKind`, поэтому легенда не нужна. У каждого маркера контрастная обводка: без неё ключи
 * сливались с оверлеем кривой.
 */
@Composable
private fun KeyTrackCanvas(
    settings: TimelineSettings,
    payloads: EditPayloads,
    frames: Int,
    activeIndex: Int,
    rows: Int,
    heightDp: Dp,
    enabled: Boolean,
    onSeek: (Int) -> Unit,
    onToggleKey: (Int) -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(heightDp)
            .clip(RoundedCornerShape(4.dp))
            .background(StudioPalette.Sunken)
            .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(4.dp)),
    ) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(heightDp)
                .then(
                    if (enabled) {
                        Modifier.pointerInput(settings, frames, payloads) {
                            detectTapGestures(
                                onTap = { offset ->
                                    val frame = TimeRuler.frameAt(offset.x, frames, size.width.toFloat())
                                    onSeek(frame)
                                    onToggleKey(frame)
                                },
                                onDoubleTap = { offset ->
                                    onSeek(TimeRuler.frameAt(offset.x, frames, size.width.toFloat()))
                                },
                            )
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            // Строки типов: тонкие направляющие, чтобы маркер читался как «свой ключ в своей строке».
            for (row in 0 until rows) {
                val y = KeyTrackLayout.yOf(row, rows, size.height)
                drawLine(
                    StudioPalette.Border.copy(alpha = 0.5f),
                    Offset(0f, y),
                    Offset(size.width, y),
                    strokeWidth = 1f,
                )
            }
            // Оверлей кривой заполнения промежутков: та же формула, что при воспроизведении.
            val keys = KeyTrackLayout.visibleKeys(settings, frames)
            val transformKeys = keys.filter { it.kind == KeyKind.TRANSFORM }
            if (transformKeys.size >= 2) {
                val values = HashMap<Int, Float>(transformKeys.size)
                for (key in transformKeys) {
                    val state = payloads.transforms[key.frame]
                    values[key.frame] = (state?.translateX?.plus(state.translateY * 0.01f)) ?: 0f
                }
                val path = Path()
                var started = false
                val samples = (frames * 2).coerceIn(8, 512)
                for (i in 0..samples) {
                    val frame = (i.toFloat() / samples * (frames - 1)).toInt()
                    val value = settings.valueAt(KeyKind.TRANSFORM, frame, values) ?: continue
                    val x = TimeRuler.xOf(frame, frames, size.width)
                    val normalized = value.coerceIn(-1f, 1f)
                    val y = size.height * (0.5f - normalized * 0.35f)
                    if (!started) {
                        path.moveTo(x, y)
                        started = true
                    } else {
                        path.lineTo(x, y)
                    }
                }
                if (started) drawPath(path, StudioPalette.AccentCel.copy(alpha = 0.8f), style = Stroke(width = 1.2f))
            }
            // Маркеры ключей: форма по типу, контрастная обводка, активный кадр — акцентом.
            val radius = KeyTrackLayout.MARKER_RADIUS_DP
            for (key in keys) {
                val x = TimeRuler.xOf(key.frame, frames, size.width)
                val y = KeyTrackLayout.yOf(KeyTrackLayout.rowOf(key.kind), rows, size.height)
                val fill = keyColor(key.kind.argb)
                val outline = if (key.frame == activeIndex) StudioPalette.Accent else Color.White.copy(alpha = 0.85f)
                drawKeyMarker(x, y, radius, key.kind.shape, fill, outline)
            }
            // Активный кадр — вертикальная линия на всю дорожку.
            val activeX = TimeRuler.xOf(activeIndex, frames, size.width)
            drawLine(
                StudioPalette.Accent.copy(alpha = 0.55f),
                Offset(activeX, 0f),
                Offset(activeX, size.height),
                strokeWidth = 1.5f,
            )
        }
    }
}

/** Маркер ключа: та же геометрия, что у `KeyGlyph`, но внутри `Canvas`. */
private fun DrawScope.drawKeyMarker(
    x: Float,
    y: Float,
    radius: Float,
    shape: KeyShape,
    fill: Color,
    outline: Color,
) {
    val outlineStroke = Stroke(width = 1.4f)
    when (shape) {
        KeyShape.DIAMOND -> {
            val path = Path()
            path.moveTo(x, y - radius)
            path.lineTo(x + radius, y)
            path.lineTo(x, y + radius)
            path.lineTo(x - radius, y)
            path.close()
            drawPath(path, fill)
            drawPath(path, outline, style = outlineStroke)
        }
        KeyShape.SQUARE -> {
            drawRect(fill, topLeft = Offset(x - radius, y - radius), size = Size(radius * 2, radius * 2))
            drawRect(outline, topLeft = Offset(x - radius, y - radius), size = Size(radius * 2, radius * 2), style = outlineStroke)
        }
        KeyShape.CIRCLE -> {
            drawCircle(fill, radius = radius, center = Offset(x, y))
            drawCircle(outline, radius = radius, center = Offset(x, y), style = outlineStroke)
        }
        KeyShape.TRIANGLE -> {
            val path = Path()
            path.moveTo(x, y - radius)
            path.lineTo(x + radius, y + radius)
            path.lineTo(x - radius, y + radius)
            path.close()
            drawPath(path, fill)
            drawPath(path, outline, style = outlineStroke)
        }
        KeyShape.HEXAGON -> {
            val path = Path()
            for (i in 0 until 6) {
                val angle = Math.toRadians((60.0 * i - 90.0))
                val px = x + (radius * kotlin.math.cos(angle)).toFloat()
                val py = y + (radius * kotlin.math.sin(angle)).toFloat()
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            path.close()
            drawPath(path, fill)
            drawPath(path, outline, style = outlineStroke)
        }
    }
}
