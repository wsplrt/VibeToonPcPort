package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vibetoon.desktop.theme.StudioPalette
import kotlin.math.abs

/**
 * Спринт 29, блок 2: три полноценных инструмента правки в основной панели инструментов.
 *
 * До спринта `Transform` / `+Mesh` / `+Warp` были служебными кнопками в строке правки кадра:
 * они не показывали, что инструмент выбран, не попадали в `Undo` как жест и не объясняли, к какому
 * ключу привяжется результат. Здесь инструменты подняты на уровень кистей — в панель `Tools`, с
 * иконкой, хоткеем, курсором и статусом; состояние инструмента одно и то же, что видит холст
 * (`EditTool`), поэтому «кнопка нажата, а рисует другое» невозможно.
 *
 * Что взято из мобильного VibeToon (`hochykvasik/VibeToon_app`, `main`):
 *  * `domain/anim/MeshMath.kt` — сетка `Mesh` = вершины в долях холста + топология; смещение
 *    вершины хранится как обычный узел анимации, поэтому ключи/Undo/сохранение — общие;
 *  * `domain/anim/WarpMath.kt` — `Warp` = 16 контрольных точек (4×4, 3×3 ячейки) на слое,
 *    положение точки `k`: `(k % 4) / 3`, `(k / 4) / 3` ⇒ [WARP_LATTICE_STEPS] и
 *    [DeformGrid.template] канонного размера;
 *  * `domain/anim/DeformAutoKey.kt` — правила авто-ключей `[DeformAutoKeyPolicy]`;
 *  * `domain/raster/DeformBrush.kt` — спад деформации `1 − d²/r²` `[WarpInfluence]`.
 */

/** Инструмент верхнего уровня: то, что видно в панели `Tools`. */
internal enum class EditToolSlot(
    val label: String,
    /** Хоткей — та же буква, что у `EditTool.fromLetter`, одна раскладка на все три инструмента. */
    val hotkey: Char,
    val glyph: CursorGlyph,
    /** Подрежимы инструмента. У `Transform` их три, у `Mesh`/`Warp` — по одному. */
    val tools: List<EditTool>,
) {
    TRANSFORM("Transform", 'v', CursorGlyph.MOVE, listOf(EditTool.MOVE, EditTool.SCALE, EditTool.ROTATE)),
    MESH("Mesh", 'g', CursorGlyph.NODE, listOf(EditTool.MESH)),
    WARP("Warp", 'f', CursorGlyph.NODE, listOf(EditTool.WARP)),
    ;

    /** Инструмент по умолчанию: `Transform` открывается как `Move`, как в мобильном. */
    val defaultTool: EditTool get() = tools.first()

    companion object {
        fun of(tool: EditTool?): EditToolSlot? = when (tool) {
            null -> null
            EditTool.MOVE, EditTool.SCALE, EditTool.ROTATE -> TRANSFORM
            EditTool.MESH -> MESH
            EditTool.WARP -> WARP
            EditTool.SELECT_RECT, EditTool.SELECT_LASSO -> null
        }
    }
}

/** Канон `WarpMath`: 4×4 контрольных точек (3×3 ячейки). */
internal const val WARP_LATTICE_STEPS = 4

/**
 * Единственное состояние инструментов правки.
 *
 * Все переходы — чистые функции: тест проверяет их без окна, а панель и хоткеи зовут одно и то же,
 * поэтому «кнопка включила, хоткей выключил» не даёт расхождения.
 */
internal object EditToolRack {

    /**
     * Клик по кнопке инструмента: повторный клик по активному инструменту его выключает
     * (как `Esc`), клик по другому — переключает (инструменты взаимоисключающие).
     */
    fun toggle(current: EditTool?, slot: EditToolSlot): EditTool? {
        val activeSlot = EditToolSlot.of(current)
        if (activeSlot == slot) return null
        return slot.defaultTool
    }

    /** Выбор подрежима `Transform` (Move/Scale/Rotate) без включения/выключения инструмента. */
    fun subMode(current: EditTool?, tool: EditTool): EditTool? {
        if (tool !in EditToolSlot.TRANSFORM.tools) return current
        val slot = EditToolSlot.of(current)
        // Подрежим включает Transform, но не выключает его: это переключатель внутри инструмента.
        return if (slot == EditToolSlot.TRANSFORM || slot == null) tool else current
    }

    /** `Esc` и смена кисти: сброс инструмента правки целиком (жест отменяется вызывающим). */
    fun escape(@Suppress("UNUSED_PARAMETER") current: EditTool?): EditTool? = null

    /** Инструмент, который включает эта буква (порт `EditTool.fromLetter`, плюс `Transform`). */
    fun forLetter(letter: Char): EditTool? {
        val tool = EditTool.fromLetter(letter) ?: return null
        return if (EditToolSlot.of(tool) == null) null else tool
    }

    /** Курсор активного инструмента: та же политика DPI/зума, что у кистей. */
    fun cursor(tool: EditTool?, zoom: Float = 1f, dpiScale: Float = 1f): java.awt.Cursor? {
        val active = tool ?: return null
        return EditToolCursors.cursor(active, zoom, dpiScale)
    }

    /** Строка статуса под кнопками: что делает инструмент и куда уйдёт результат. */
    fun status(tool: EditTool?, pivot: TransformPivot, frame: Int): String {
        val active = tool ?: return "Инструменты правки выключены · V / G / F"
        val slot = EditToolSlot.of(active) ?: return active.label
        return when (slot) {
            EditToolSlot.TRANSFORM ->
                "Transform · ${active.label} · pivot: ${pivot.label} · ключ TRANSFORM @ $frame"
            EditToolSlot.MESH -> "Mesh · узлы сетки · ключ MESH @ $frame"
            EditToolSlot.WARP -> "Warp · радиус влияния · ключ WARP @ $frame"
        }
    }

    /** Сетка канонного шаблона для инструмента: у `Warp` — 4×4 (`WarpMath.POINTS`). */
    fun templateFor(tool: EditTool?): DeformGrid = when (tool) {
        EditTool.WARP -> DeformGrid.template(WARP_LATTICE_STEPS, WARP_LATTICE_STEPS)
        else -> DeformGrid.template()
    }
}

/**
 * Опорная точка трансформации: вокруг чего вращается и масштабируется рамка.
 *
 * В мобильном VibeToon `TransformState` считается вокруг центра рамки; в порте матрица уже
 * принимает `pivot` (`TransformState.matrix(pivot)`), но состояние ключа хранит только
 * `translate/scale/rotation`. Поэтому поворот вокруг выбранной точки **запекается** в сдвиг
 * ([TransformPivotPolicy.bake]): ключ остаётся теми же пятью числами, а форма на холсте — ровно
 * та, что показало превью (это и проверяет тест на совпадение матриц).
 */
internal enum class TransformPivot(val label: String, val u: Float, val v: Float) {
    CENTER("центр", 0.5f, 0.5f),
    TOP_LEFT("верх-лево", 0f, 0f),
    TOP_RIGHT("верх-право", 1f, 0f),
    BOTTOM_LEFT("низ-лево", 0f, 1f),
    BOTTOM_RIGHT("низ-право", 1f, 1f),
    ;

    /** Следующая опорная точка по кругу — одна кнопка вместо списка. */
    fun next(): TransformPivot = entries[(ordinal + 1) % entries.size]
}

internal object TransformPivotPolicy {

    /** Точка рамы — доля рамки выделения. */
    fun pivotOf(choice: TransformPivot, bounds: SelectionBounds): ImagePoint = ImagePoint(
        bounds.left + (bounds.right - bounds.left) * choice.u,
        bounds.top + (bounds.bottom - bounds.top) * choice.v,
    )

    /**
     * Запечь поворот вокруг [pivot] в состояние, считающееся вокруг [center].
     *
     * Матрица `2×3` от поворота вокруг `p` совпадает с матрицей от поворота вокруг `c` плюс сдвиг:
     * `tx' = e + a·cx + c2·cy − cx`, `ty' = f + b·cx + d·cy − cy`. Тест сверяет обе матрицы
     * поэлементно, поэтому «запекли и потеряли полпикселя» не пройдёт.
     */
    fun bake(state: TransformState, pivot: ImagePoint, center: ImagePoint): TransformState {
        val m = state.matrix(pivot)
        val a = m[0]
        val b = m[1]
        val c = m[2]
        val d = m[3]
        val e = m[4]
        val f = m[5]
        val tx = e + a * center.x + c * center.y - center.x
        val ty = f + b * center.x + d * center.y - center.y
        return state.copy(translateX = tx, translateY = ty)
    }

    /** Нужно ли запекание: для центра рамки матрицы совпадают и без него. */
    fun bakeIfNeeded(state: TransformState, choice: TransformPivot, bounds: SelectionBounds): TransformState {
        if (choice == TransformPivot.CENTER) return state
        val pivot = pivotOf(choice, bounds)
        val baked = bake(state, pivot, bounds.center)
        return if (abs(baked.translateX - state.translateX) < 1e-3f &&
            abs(baked.translateY - state.translateY) < 1e-3f
        ) {
            state
        } else {
            baked
        }
    }
}

/**
 * Панель трёх инструментов правки (в доке `Tools`).
 *
 * Кнопки рисуют ту же иконку, что и курсор (`CursorGlyph`), поэтому «выбрал ромб — курсор ромб»
 * видно сразу. Подрежимы `Transform` — отдельная строка, они не включают и не выключают инструмент.
 */
@Composable
internal fun EditToolRackPanel(
    active: EditTool?,
    pivot: TransformPivot,
    frame: Int,
    enabled: Boolean,
    onTool: (EditTool?) -> Unit,
    onPivot: (TransformPivot) -> Unit,
    modifier: Modifier = Modifier,
) {
    val slot = EditToolSlot.of(active)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (entry in EditToolSlot.entries) {
                EditToolSlotButton(
                    slot = entry,
                    selected = slot == entry,
                    enabled = enabled,
                    onClick = { if (enabled) onTool(EditToolRack.toggle(active, entry)) },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (tool in EditToolSlot.TRANSFORM.tools) {
                StudioChip(tool.label, slot == EditToolSlot.TRANSFORM && active == tool, enabled) {
                    onTool(EditToolRack.subMode(active, tool))
                }
            }
            Spacer(Modifier.width(2.dp))
            StudioChip("pivot: ${pivot.label}", pivot != TransformPivot.CENTER, enabled) { onPivot(pivot.next()) }
            Spacer(Modifier.weight(1f))
            StudioChip("Off", false, enabled && active != null) { onTool(null) }
        }
        Text(
            EditToolRack.status(active, pivot, frame),
            fontSize = 9.sp,
            color = if (active != null) StudioPalette.Accent else StudioPalette.TextDisabled,
            maxLines = 1,
        )
    }
}

/** Кнопка инструмента: иконка-глиф + подпись горячей клавиши. */
@Composable
private fun EditToolSlotButton(
    slot: EditToolSlot,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val accent = if (selected) StudioPalette.Accent else StudioPalette.TextDim
    Box(
        Modifier
            .size(width = 62.dp, height = 40.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(if (selected) StudioPalette.PanelRaised else StudioPalette.Sunken)
            .border(1.dp, if (selected) StudioPalette.Accent else StudioPalette.BorderSoft, RoundedCornerShape(5.dp))
            .clickable(enabled = enabled) { onClick() }
            .semantics {
                contentDescription = "Инструмент ${slot.label}, клавиша ${slot.hotkey.uppercaseChar()}"
                this.selected = selected
            },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ToolGlyph(slot.glyph, accent)
            Text(slot.label, fontSize = 9.sp, color = accent, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            Text(slot.hotkey.uppercaseChar().toString(), fontSize = 8.sp, color = StudioPalette.TextDisabled)
        }
    }
}

/** Мини-иконка глифа инструмента — та же форма, что у курсора. */
@Composable
private fun ToolGlyph(glyph: CursorGlyph, tint: Color) {
    Canvas(Modifier.size(width = 16.dp, height = 14.dp)) {
        val stroke = Stroke(width = 1.4f)
        val w = size.width
        val h = size.height
        val path = Path()
        when (glyph) {
            CursorGlyph.MOVE -> {
                path.moveTo(w / 2f, 0f); path.lineTo(w / 2f, h)
                path.moveTo(0f, h / 2f); path.lineTo(w, h / 2f)
                drawPath(path, tint, style = stroke)
                drawCircle(tint, radius = 2f, center = Offset(w / 2f, h / 2f))
            }
            CursorGlyph.NODE -> {
                for (row in 0..1) for (col in 0..1) {
                    drawCircle(tint, radius = 1.8f, center = Offset(2f + col * (w - 4f), 2f + row * (h - 4f)))
                }
                path.moveTo(2f, 2f); path.lineTo(w - 2f, 2f)
                path.moveTo(2f, 2f); path.lineTo(2f, h - 2f)
                drawPath(path, tint, style = Stroke(width = 1f))
            }
            CursorGlyph.SCALE -> {
                path.moveTo(1f, h - 1f); path.lineTo(w - 1f, 1f)
                drawPath(path, tint, style = stroke)
                drawRect(tint, topLeft = Offset(0f, h - 4f), size = androidx.compose.ui.geometry.Size(4f, 4f), style = stroke)
                drawRect(tint, topLeft = Offset(w - 4f, 0f), size = androidx.compose.ui.geometry.Size(4f, 4f), style = stroke)
            }
            CursorGlyph.ROTATE -> {
                drawArc(
                    color = tint,
                    startAngle = 40f,
                    sweepAngle = 280f,
                    useCenter = false,
                    topLeft = Offset(1f, 1f),
                    size = androidx.compose.ui.geometry.Size(w - 2f, h - 2f),
                    style = stroke,
                )
            }
            else -> {
                path.moveTo(2f, h - 2f); path.lineTo(w - 2f, h - 2f)
                drawPath(path, tint, style = stroke)
            }
        }
    }
}
