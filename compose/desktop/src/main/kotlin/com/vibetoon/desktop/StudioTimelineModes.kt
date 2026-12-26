package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette

/**
 * Панель режимов таймлайна (sprint 26): режим, заполнение промежутков и профиль кривой.
 *
 * Панель отдельная и компактная намеренно: она не вмешивается в существующие операции с
 * кадрами (`Clear Layer`, `Dup Cel`, `+ Frame`, `◀ Key` / `Key ▶`, `Loop`), поэтому поведение и
 * `Undo`/`Redo` остаются byte-for-byte прежними.
 */
@Composable
internal fun StudioTimelineModeBar(
    settings: TimelineSettings,
    enabled: Boolean,
    onMode: (TimelineMode) -> Unit,
    onGapFill: (GapFillMode) -> Unit,
    onCurve: (CurvePreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Режим", fontSize = 10.sp, color = StudioPalette.TextDim)
            for (mode in TimelineMode.entries) {
                StudioChip(mode.label, mode == settings.mode, enabled) { onMode(mode) }
            }
            Spacer(Modifier.width(10.dp))
            Text("Промежутки", fontSize = 10.sp, color = StudioPalette.TextDim)
            for (gap in GapFillMode.entries) {
                StudioChip(gap.label, gap == settings.gapFill, enabled && settings.mode == TimelineMode.KEYFRAMES) {
                    onGapFill(gap)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Кривая", fontSize = 10.sp, color = StudioPalette.TextDim)
            for (preset in CurvePreset.entries) {
                StudioChip(preset.label, preset == settings.curve, enabled) { onCurve(preset) }
            }
            Spacer(Modifier.weight(1f))
            // Мини-график профиля: видно, что именно означает выбранная кривая, ещё до
            // проигрывания. По клику — переключение на следующий профиль (быстрый выбор).
            CurvePreview(
                preset = settings.curve,
                modifier = Modifier.width(96.dp).height(26.dp),
                onClick = { onCurve(nextCurve(settings.curve)) },
            )
        }
    }
}

/** Следующий профиль по кругу — быстрый выбор «прямо на таймлайне». */
internal fun nextCurve(current: CurvePreset): CurvePreset {
    val all = CurvePreset.entries
    return all[(all.indexOf(current) + 1).mod(all.size)]
}

/** Мини-график кривой: 0..1 по вертикали, слева направо — время. */
@Composable
internal fun CurvePreview(preset: CurvePreset, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val accent = StudioPalette.AccentCel
    val border = StudioPalette.BorderSoft
    val tap = if (onClick != null) {
        Modifier.pointerInput(preset) { detectTapGestures { onClick() } }
    } else {
        Modifier
    }
    Box(
        modifier
            .clip(RoundedCornerShape(4.dp))
            .background(StudioPalette.Sunken)
            .border(1.dp, border, RoundedCornerShape(4.dp))
            .then(tap),
    ) {
        Canvas(Modifier.fillMaxWidth().height(26.dp).padding(2.dp)) {
            val steps = 24
            val points = FloatArray(steps + 1) { i ->
                val t = i.toFloat() / steps
                CurveMath.bezierEase(t, preset)
            }
            // Базовая линия: видно, что график — значение по времени, а не декор.
            drawLine(border, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1f)
            val path = Path()
            for (i in 0..steps) {
                val x = size.width * i.toFloat() / steps
                val y = size.height * (1f - points[i])
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, accent, style = Stroke(width = 1.6f))
        }
    }
}

/** Значение easing-профиля по [CurvePreset] (тот же движок кривых, что у анимации). */
internal fun CurveMath.bezierEase(t: Float, preset: CurvePreset): Float {
    val p = controlPoints(preset)
    return bezierEase(t, p[0], p[1], p[2], p[3])
}

/**
 * Полоса ключей (sprint 26): фигуры с контрастной обводкой и цветом по типу ключа.
 *
 * Форма рисуется двумя проходами — тёмная обводка и светлая внутренняя линия — по тому же
 * приёму, что у курсоров: ключ виден и на светлом, и на тёмном фоне дорожки, при любом зуме.
 */
@Composable
internal fun TimelineKeyStrip(
    settings: TimelineSettings,
    frameCount: Int,
    activeIndex: Int,
    enabled: Boolean,
    onClickFrame: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val frames = frameCount.coerceAtLeast(1)
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (settings.mode == TimelineMode.KEYFRAMES) {
                    "Ключи · ${settings.sortedKeys.size} · промежутки: ${settings.gapFill.label}"
                } else {
                    "Покадровая · ключи свойств доступны в режиме «Ключевые кадры»"
                },
                fontSize = 10.sp,
                color = StudioPalette.TextDim,
            )
            Spacer(Modifier.weight(1f))
            for (kind in KeyKind.entries) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    KeyGlyph(kind.shape, kind.argb, size = 10)
                    Spacer(Modifier.width(3.dp))
                    Text(kind.label, fontSize = 9.sp, color = StudioPalette.TextDisabled)
                    Spacer(Modifier.width(8.dp))
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier.fillMaxWidth()
                .height(28.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(StudioPalette.Sunken)
                .border(1.dp, StudioPalette.BorderSoft, RoundedCornerShape(4.dp))
                .then(
                    if (enabled) {
                        Modifier.pointerInput(frames) {
                            detectTapGestures { offset ->
                                val step = size.width.toFloat() / frames
                                val frame = (offset.x / step).toInt().coerceIn(0, frames - 1)
                                onClickFrame(frame)
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            Canvas(Modifier.fillMaxWidth().height(28.dp)) {
                val step = size.width / frames
                // Активный кадр — тонкая вертикальная линия, чтобы попадать по ключу точно.
                val activeX = step * (activeIndex + 0.5f)
                drawLine(
                    StudioPalette.Accent.copy(alpha = 0.35f),
                    Offset(activeX, 0f),
                    Offset(activeX, size.height),
                    strokeWidth = 1.5f,
                )
                if (settings.mode == TimelineMode.FRAME_BY_FRAME) return@Canvas
                // Оверлей кривой: непрерывная линия по формуле заполнения промежутков.
                val keys = settings.sortedKeys
                if (keys.size >= 2) {
                    val path = Path()
                    var started = false
                    val samples = (frames * 2).coerceIn(8, 512)
                    for (i in 0..samples) {
                        val frame = (i.toFloat() / samples * (frames - 1))
                        val value = settings.valueAt(KeyKind.TRANSFORM, frame.toInt(), transformValues(keys)) ?: 0f
                        val p = Offset(size.width * i / samples, size.height * (1f - value.coerceIn(0f, 1f)) * 0.8f + 2f)
                        if (!started) { path.moveTo(p.x, p.y); started = true } else path.lineTo(p.x, p.y)
                    }
                    drawPath(path, StudioPalette.AccentCel.copy(alpha = 0.55f), style = Stroke(width = 1.2f))
                }
                for (key in keys) {
                    val x = step * (key.frame + 0.5f)
                    val y = size.height / 2f
                    drawKeyShape(key.kind.shape, x, y, radius = 5f, argb = key.kind.argb)
                }
            }
        }
    }
}

/** Значения ключей трансформа для оверлея: шаг 0 → 1 на последнем ключе. */
internal fun transformValues(keys: List<TimelineKey>): Map<Int, Float> {
    val transform = keys.filter { it.kind == KeyKind.TRANSFORM }.sortedBy { it.frame }
    if (transform.isEmpty()) return emptyMap()
    val last = transform.last().frame
    val first = transform.first().frame
    return transform.associate { key ->
        key.frame to if (last == first) 1f else (key.frame - first).toFloat() / (last - first)
    }
}

/** Фигура ключа в [Color] по типу: цвет и форма закреплены за [KeyKind]. */
internal fun keyColor(argb: Int): Color = Color(0xFF000000.toInt() or argb)

@Composable
internal fun KeyGlyph(shape: KeyShape, argb: Int, size: Int) {
    Canvas(Modifier.width(size.dp).height(size.dp)) {
        drawKeyShape(shape, this.size.width / 2f, this.size.height / 2f, radius = this.size.minDimension / 2f - 1f, argb = argb)
    }
}

/**
 * Рисует фигуру ключа с контрастной обводкой.
 *
 * Порядок слоёв: тёмная обводка → цветная заливка → светлая внутренняя линия. Так форма
 * остаётся читаемой и на тёмной дорожке, и на светлом выделении диапазона.
 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawKeyShape(
    shape: KeyShape,
    cx: Float,
    cy: Float,
    radius: Float,
    argb: Int,
) {
    val outline = Color(0xFF111111)
    val fill = keyColor(argb)
    val inner = Color(0xFFF3F3F3)
    val path = Path()
    when (shape) {
        KeyShape.DIAMOND -> {
            path.moveTo(cx, cy - radius)
            path.lineTo(cx + radius, cy)
            path.lineTo(cx, cy + radius)
            path.lineTo(cx - radius, cy)
            path.close()
        }
        KeyShape.SQUARE -> {
            val s = radius * 0.85f
            path.moveTo(cx - s, cy - s); path.lineTo(cx + s, cy - s)
            path.lineTo(cx + s, cy + s); path.lineTo(cx - s, cy + s); path.close()
        }
        KeyShape.CIRCLE -> {
            drawCircle(outline, radius = radius + 1.2f, center = Offset(cx, cy))
            drawCircle(fill, radius = radius, center = Offset(cx, cy))
            drawCircle(inner, radius = radius * 0.45f, center = Offset(cx, cy))
            return
        }
        KeyShape.TRIANGLE -> {
            path.moveTo(cx, cy - radius)
            path.lineTo(cx + radius, cy + radius * 0.8f)
            path.lineTo(cx - radius, cy + radius * 0.8f)
            path.close()
        }
        KeyShape.HEXAGON -> {
            for (i in 0 until 6) {
                val angle = Math.PI / 3.0 * i - Math.PI / 2.0
                val x = cx + (radius * Math.cos(angle)).toFloat()
                val y = cy + (radius * Math.sin(angle)).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
        }
    }
    drawPath(path, fill)
    drawPath(path, outline, style = Stroke(width = 1.2f))
    drawPath(path, inner, style = Stroke(width = 0.6f))
}
