package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Вкладка «Curves» таймлайна: интерактивный график кривой непрозрачности выбранного слоя.
 *
 * График показывает значение свойства по кадрам с учётом Loop Curve (повтор, пинг-понг, смещение
 * цикла). Ключевые точки перетаскиваются мышью по кадрам и значению, у пользовательской кривой
 * (Custom) можно тянуть касательную; пресеты и режим цикла — обычными чипсами. Любая правка
 * уходит в модель одной записью Undo, поэтому `Ctrl+Z` возвращает кривую целиком.
 */
@Composable
internal fun CurveEditorPanel(
    curve: AnimationCurve?,
    frameCount: Int,
    activeIndex: Int,
    layerName: String,
    enabled: Boolean,
    onChange: (AnimationCurve?) -> Unit,
) {
    var draft by remember(curve) { mutableStateOf(curve) }
    var selection by remember { mutableStateOf<Int?>(null) }
    // Касательную тянем отдельно от ключа: ручка живёт правее точки на той же высоте.
    var tangentFrame by remember { mutableStateOf<Int?>(null) }
    val frames = frameCount.coerceAtLeast(1)
    val lastFrame = (frames - 1).coerceAtLeast(1)
    Column(
        Modifier.fillMaxWidth().background(StudioPalette.Panel).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Curves", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = StudioPalette.Text)
            Text(layerName, fontSize = 10.sp, color = StudioPalette.TextDim)
            Spacer(Modifier.width(8.dp))
            if (draft == null) {
                StudioChip("Animate layer", false, enabled) {
                    onChange(CurveMath.defaultCurve(0, lastFrame, 1f))
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "Нет кривой: непрозрачность слоя постоянная",
                    fontSize = 10.sp,
                    color = StudioPalette.TextDisabled,
                )
            } else {
                val active = checkNotNull(draft)
                for (preset in CurvePreset.entries) {
                    StudioChip(preset.label, active.preset == preset, enabled) {
                        onChange(draft?.copy(preset = preset))
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text("Loop", fontSize = 10.sp, color = StudioPalette.TextDisabled)
                for (loop in CurveLoop.entries) {
                    StudioChip(loop.label, active.loop == loop, enabled) {
                        onChange(draft?.copy(loop = loop))
                    }
                }
                Spacer(Modifier.weight(1f))
                StudioChip("Clear", false, enabled) { onChange(null) }
            }
        }
        // Инструкция всегда на виду: раньше вкладка Curves открывалась в пустое место
        // и было непонятно, что вообще делать.
        var helpOpen by remember { mutableStateOf(true) }
        StudioChip(if (helpOpen) "Hide help" else "How it works", helpOpen, true) { helpOpen = !helpOpen }
        if (helpOpen) CurvesHelpBlock()
        if (draft != null) {
            val active = checkNotNull(draft)
            val density = LocalDensity.current
            val keyRadius = with(density) { 5.dp.toPx() }
            Box(
                Modifier.fillMaxWidth().height(112.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(StudioPalette.Sunken)
                    .border(1.dp, StudioPalette.Border)
                    .pointerInput(active, frames, enabled) {
                        if (!enabled) return@pointerInput
                        detectDragGestures(
                            onDragStart = { position ->
                                val width = size.width.toFloat()
                                val height = size.height.toFloat()
                                // Приоритет у касательной (только Custom), затем у ключа под курсором.
                                val tangent = if (active.preset == CurvePreset.CUSTOM) {
                                    tangentKeyAt(active, position.x, position.y, width, height, frames, keyRadius)
                                } else {
                                    null
                                }
                                val hit = nearestKeyAt(active, position.x, position.y, width, height, frames, keyRadius)
                                tangentFrame = tangent?.frame
                                selection = tangent?.frame ?: hit?.frame
                            },
                            onDrag = { change, _ ->
                                val width = size.width.toFloat().coerceAtLeast(1f)
                                val height = size.height.toFloat().coerceAtLeast(1f)
                                val current = draft ?: return@detectDragGestures
                                val tangent = tangentFrame
                                if (tangent != null) {
                                    // Тянем вертикальную ручку Безье: outTangent 0..1.
                                    val key = current.keys.firstOrNull { it.frame == tangent }
                                        ?: return@detectDragGestures
                                    val keyX = width * key.frame.coerceIn(0, lastFrame) / lastFrame.toFloat()
                                    val arm = (width / frames.toFloat()) * 1.6f
                                    val value = ((change.position.x - keyX) / arm).coerceIn(0f, 1f)
                                    draft = CurveMath.withKey(current, key.copy(outTangent = value))
                                    return@detectDragGestures
                                }
                                val selected = selection ?: return@detectDragGestures
                                val frame = ((change.position.x / width) * lastFrame).roundToInt().coerceIn(0, lastFrame)
                                val value = (1f - change.position.y / height).coerceIn(0f, 1f)
                                val key = current.keys.firstOrNull { it.frame == selected } ?: return@detectDragGestures
                                val moved = key.copy(frame = frame, value = value)
                                draft = CurveMath.withKey(CurveMath.withoutKey(current, selected), moved)
                                selection = frame
                            },
                            onDragEnd = {
                                tangentFrame = null
                                onChange(draft)
                            },
                            onDragCancel = {
                                tangentFrame = null
                                onChange(draft)
                            },
                        )
                    }
                    .pointerInput(active, frames, enabled) {
                        if (!enabled) return@pointerInput
                        detectTapGestures(
                            onDoubleTap = { position ->
                                val current = draft ?: return@detectTapGestures
                                val width = size.width.toFloat().coerceAtLeast(1f)
                                val height = size.height.toFloat().coerceAtLeast(1f)
                                val frame = ((position.x / width) * lastFrame).roundToInt().coerceIn(0, lastFrame)
                                val value = (1f - position.y / height).coerceIn(0f, 1f)
                                val next = CurveMath.withKey(current, CurveKey(frame, value))
                                draft = next
                                onChange(next)
                            },
                            onLongPress = { position ->
                                // Долгое нажатие удаляет ключ под курсором (последний ключ остаётся).
                                val current = draft ?: return@detectTapGestures
                                val hit = nearestKeyAt(
                                    current, position.x, position.y,
                                    size.width.toFloat(), size.height.toFloat(), frames, keyRadius,
                                ) ?: return@detectTapGestures
                                val trimmed = CurveMath.withoutKey(current, hit.frame)
                                if (trimmed != current) {
                                    draft = trimmed
                                    onChange(trimmed)
                                }
                            },
                        )
                    },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val width = size.width
                    val height = size.height
                    if (width <= 0f || height <= 0f) return@Canvas
                    // Сетка по кадрам и по значению: 4 горизонтали и до 12 вертикалей.
                    for (step in 0..4) {
                        val y = height * step / 4f
                        drawLine(StudioPalette.BorderSoft, Offset(0f, y), Offset(width, y), 1f)
                    }
                    val frameStep = (frames / 12).coerceAtLeast(1)
                    var frameTick = 0
                    while (frameTick < frames) {
                        val x = width * frameTick / lastFrame.toFloat()
                        drawLine(StudioPalette.BorderSoft, Offset(x, 0f), Offset(x, height), 1f)
                        frameTick += frameStep
                    }
                    // Кривая сэмплируется по кадрам — так видно и Loop Curve (repeat/ping-pong/offset).
                    val path = Path()
                    var started = false
                    for (frame in 0 until frames) {
                        val value = CurveMath.sample(active, frame).coerceIn(0f, 1f)
                        val x = width * frame / lastFrame.toFloat()
                        val y = height * (1f - value)
                        if (!started) {
                            path.moveTo(x, y)
                            started = true
                        } else {
                            path.lineTo(x, y)
                        }
                    }
                    drawPath(path, StudioPalette.Accent, style = Stroke(1.6.dp.toPx()))
                    // Плейхед текущего кадра.
                    val playX = width * activeIndex.coerceIn(0, lastFrame) / lastFrame.toFloat()
                    drawLine(Color(0x66FFFFFF), Offset(playX, 0f), Offset(playX, height), 1f)
                    // Касательные пользовательской кривой: ручка справа от ключа.
                    if (active.preset == CurvePreset.CUSTOM) {
                        for (key in active.keys) {
                            val x = width * key.frame.coerceIn(0, lastFrame) / lastFrame.toFloat()
                            val y = height * (1f - key.value.coerceIn(0f, 1f))
                            val tangentX = x + (width / frames.toFloat()) * (key.outTangent.coerceIn(0f, 1f) * 1.6f)
                            drawLine(StudioPalette.Accent.copy(alpha = 0.7f), Offset(x, y), Offset(tangentX, y), 1f)
                            drawCircle(StudioPalette.AccentCel, radius = 2.5.dp.toPx(), center = Offset(tangentX, y))
                        }
                    }
                    // Ключевые точки.
                    for (key in active.keys) {
                        val x = width * key.frame.coerceIn(0, lastFrame) / lastFrame.toFloat()
                        val y = height * (1f - key.value.coerceIn(0f, 1f))
                        val selected = key.frame == selection
                        drawCircle(
                            if (selected) StudioPalette.AccentCel else StudioPalette.Text,
                            radius = if (selected) 4.5.dp.toPx() else 3.5.dp.toPx(),
                            center = Offset(x, y),
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Двойной клик — ключ, долгое нажатие — удалить, перетаскивание — кадр/значение",
                    fontSize = 10.sp,
                    color = StudioPalette.TextDisabled,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "ключи: ${active.sortedKeys.joinToString(" ") { "${it.frame}:${"%.2f".format(it.value)}" }}",
                    fontSize = 10.sp,
                    color = StudioPalette.TextDim,
                )
            }
        }
    }
}

/** Ключ, чья касательная-ручка попала под курсор, или null. */
private fun tangentKeyAt(
    curve: AnimationCurve,
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    frames: Int,
    radius: Float,
): CurveKey? {
    if (width <= 0f || height <= 0f) return null
    val lastFrame = (frames - 1).coerceAtLeast(1)
    val arm = (width / frames.toFloat()) * 1.6f
    var best: CurveKey? = null
    var bestDistance = Float.MAX_VALUE
    for (key in curve.keys) {
        val keyX = width * key.frame.coerceIn(0, lastFrame) / lastFrame.toFloat()
        val keyY = height * (1f - key.value.coerceIn(0f, 1f))
        val handleX = keyX + arm * key.outTangent.coerceIn(0f, 1f)
        val distance = abs(handleX - x) + abs(keyY - y)
        if (distance < bestDistance) {
            bestDistance = distance
            best = key
        }
    }
    return if (bestDistance <= radius * 2f) best else null
}

/** Ключ под точкой (в пикселях графика) или null, если рядом ничего нет. */
private fun nearestKeyAt(
    curve: AnimationCurve,
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    frames: Int,
    radius: Float,
): CurveKey? {
    if (width <= 0f || height <= 0f) return null
    val lastFrame = (frames - 1).coerceAtLeast(1)
    var best: CurveKey? = null
    var bestDistance = Float.MAX_VALUE
    for (key in curve.keys) {
        val keyX = width * key.frame.coerceIn(0, lastFrame) / lastFrame.toFloat()
        val keyY = height * (1f - key.value.coerceIn(0f, 1f))
        val distance = abs(keyX - x) + abs(keyY - y)
        if (distance < bestDistance) {
            bestDistance = distance
            best = key
        }
    }
    return if (bestDistance <= radius * 3f) best else null
}
