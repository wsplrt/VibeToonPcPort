package com.vibetoon.desktop

import kotlin.math.ceil
import kotlin.math.max

/**
 * Спринт 29, блок 1: слоты таймлайна — одно место, два взаимоисключающих режима.
 *
 * До спринта режим `KEYFRAMES` **добавлял** полосу ключей над покадровой сеткой: сетка cel'ов
 * оставалась на экране, сверху висела «призрачная» вторая полоса, а нижняя вкладка `Curves`
 * была третьим независимым состоянием. Здесь у таймлайна ровно один слот: либо
 * [TimelineSlot.FRAME_BY_FRAME] (крупная панель кадров: мини-превью cel'ов, номера кадров,
 * добавить/дублировать/очистить, калькирование), либо [TimelineSlot.KEYFRAMES] (крупная панель
 * той же высоты: широкая дорожка в духе Blender, шкала времени, ключи с обводкой, оверлей
 * кривой). Переключение — `settings.mode`, другого состояния у слота нет, поэтому «оба сразу»
 * невозможно по построению, а не по договорённости.
 *
 * Заимствования из мобильного VibeToon (`hochykvasik/VibeToon_app`, ветка `main`):
 *  * `app/src/main/java/com/vibetoon/domain/anim/TimelineModes.kt` — `KeyMode.rows/frames/step`:
 *    в режиме ключей на экране только то, что относится к ключам; переход «◀ Ключ / Ключ ▶»
 *    идёт по кадрам с ключами ([TimelineSlotPlan.prevKeyFrame]/[nextKeyFrame] повторяют `KeyMode.step`);
 *  * `app/src/main/java/com/vibetoon/ui/timeline/TimelinePanel.kt` + `TimelineMath.kt` — дорожка
 *    и шкала времени считаются в одном месте (`TimeRuler`/`KeyTrackLayout`), а не в каждой
 *    ячейке по-своему.
 *
 * Всё здесь — чистые функции: их проверяют тесты без окна и без Compose.
 */

/** Какой ровно панелью занят слот таймлайна. */
internal enum class TimelineSlot(val label: String, val mode: TimelineMode) {
    /** Крупная панель кадров: мини-превью слоёв/cel'ов и покадровые операции. */
    FRAME_BY_FRAME("Кадры", TimelineMode.FRAME_BY_FRAME),

    /** Крупная панель ключей: широкая дорожка, шкала времени, оверлей кривой. */
    KEYFRAMES("Ключи", TimelineMode.KEYFRAMES),
    ;

    companion object {
        fun of(mode: TimelineMode): TimelineSlot = entries.firstOrNull { it.mode == mode } ?: FRAME_BY_FRAME
    }
}

/**
 * План слота на текущем кадре.
 *
 * `frameByFrameVisible` и `keyframesVisible` взаимоисключающие — это и есть инвариант блока 1.
 * [panelHeightDp] никогда не опускается ниже [MIN_PANEL_HEIGHT_DP] и никогда не равна нулю:
 * «холст `0×0`» из sprint 28 начинался именно с панели нулевой высоты.
 */
internal data class TimelineSlotPlan(
    val slot: TimelineSlot,
    val frameByFrameVisible: Boolean,
    val keyframesVisible: Boolean,
    val panelHeightDp: Float,
    val frameCount: Int,
) {
    /** Ровно одна панель: значение проверяется и тестом, и ассертом в UI. */
    val exclusive: Boolean get() = frameByFrameVisible.xor(keyframesVisible)

    /** Полоса кадров не пустая: есть хотя бы один кадр и ненулевая высота. */
    val hasDrawableStrip: Boolean get() = frameCount >= 1 && panelHeightDp >= MIN_PANEL_HEIGHT_DP

    companion object {
        /** Минимальная высота слота: уже — и содержимое не читается, а холст рядом схлопывается. */
        const val MIN_PANEL_HEIGHT_DP = 72f

        /** Высота панели по умолчанию (было у сетки cel'ов до спринта). */
        const val DEFAULT_PANEL_HEIGHT_DP = 168f

        /**
         * План слота: ровно одна панель, высота из [tracksHeightDp] с нижней границей.
         *
         * @param mode режим таймлайна (`settings.mode`) — единственный источник истины слота
         * @param frameCount кадров в проекте; 0 трактуется как «один пустой кадр», чтобы не
         *   получить полосу нулевой длины
         */
        fun of(mode: TimelineMode, frameCount: Int, tracksHeightDp: Float = DEFAULT_PANEL_HEIGHT_DP): TimelineSlotPlan {
            val slot = TimelineSlot.of(mode)
            val height = if (tracksHeightDp.isFinite() && tracksHeightDp > 0f) tracksHeightDp else DEFAULT_PANEL_HEIGHT_DP
            return TimelineSlotPlan(
                slot = slot,
                frameByFrameVisible = slot == TimelineSlot.FRAME_BY_FRAME,
                keyframesVisible = slot == TimelineSlot.KEYFRAMES,
                panelHeightDp = max(MIN_PANEL_HEIGHT_DP, height),
                frameCount = max(1, frameCount),
            )
        }
    }
}

/**
 * Шкала времени широкой дорожки: шаг подписей и пиксель кадра.
 *
 * Заимствовано из мобильного `ui/timeline/TimelineMath.kt` (правило «подпись не чаще, чем
 * влезает текст») и `domain/anim/TimelineNavigation.kt` (переход по кадрам не выходит за
 * границы проекта).
 */
internal object TimeRuler {

    /** Минимум пикселей на подпись шкалы — мельче подписи сливаются в кашу. */
    const val MIN_LABEL_PX = 26f

    /** Кандидаты шага: 1, 2, 5, 10, 20, 50, 100 … */
    private val STEPS = intArrayOf(1, 2, 5, 10, 20, 25, 50, 100, 200, 500, 1000)

    /** Сколько кадров между подписями при данной ширине дорожки. */
    fun tickStep(frames: Int, widthPx: Float): Int {
        val total = max(1, frames)
        val width = if (widthPx.isFinite() && widthPx > 0f) widthPx else 1f
        val pxPerFrame = width / total
        for (step in STEPS) if (step * pxPerFrame >= MIN_LABEL_PX) return step
        return STEPS.last()
    }

    /** Кадры, у которых есть подпись: 0, step, 2·step … и всегда последний кадр. */
    fun ticks(frames: Int, step: Int): List<Int> {
        val total = max(1, frames)
        val safeStep = step.coerceAtLeast(1)
        val out = ArrayList<Int>(total / safeStep + 2)
        var frame = 0
        while (frame < total) {
            out += frame
            frame += safeStep
        }
        if (out.lastOrNull() != total - 1) out += total - 1
        return out
    }

    /** Центр кадра на дорожке (пиксели компонента): ключи стоят по центрам, а не по границам. */
    fun xOf(frame: Int, frames: Int, widthPx: Float): Float {
        val total = max(1, frames)
        val step = if (widthPx.isFinite() && widthPx > 0f) widthPx / total else 0f
        return step * (frame.coerceIn(0, total - 1) + 0.5f)
    }

    /** Обратный переход: клик по дорожке → номер кадра. */
    fun frameAt(x: Float, frames: Int, widthPx: Float): Int {
        val total = max(1, frames)
        if (!widthPx.isFinite() || widthPx <= 0f) return 0
        val step = widthPx / total
        if (step <= 0f) return 0
        return (x / step).toInt().coerceIn(0, total - 1)
    }

    /** Ширина дорожки под все кадры: минимум [MIN_LABEL_PX] на кадр только когда кадров мало. */
    fun contentWidthDp(frames: Int, minCellDp: Float = 12f): Float = max(1, frames) * minCellDp
}

/**
 * Раскладка широкой дорожки ключей.
 *
 * Ключи рисуются по строкам типов (`TRANSFORM`, `MESH`, `WARP`), чтобы форма и цвет читались без
 * легенды: ромб/квадрат/треугольник уже различаются формой, а строка добавляет «где чей ключ».
 * Порядок строк зафиксирован — иначе переключение кадра меняло бы высоту дорожки.
 */
internal object KeyTrackLayout {

    /** Строки дорожки в порядке отрисовки: 0 — сверху. */
    val ROWS: List<KeyKind> = listOf(KeyKind.TRANSFORM, KeyKind.MESH, KeyKind.WARP)

    /** Высота строки в dp: читаемо при любом DPI, дорожка целиком — [trackHeightDp]. */
    const val ROW_HEIGHT_DP = 18f

    /** Радиус маркера: 4.5dp — «читаемые ключи» без увеличения дорожки. */
    const val MARKER_RADIUS_DP = 4.5f

    /** Строка типа ключа; незнакомые типы складываются в последнюю строку. */
    fun rowOf(kind: KeyKind): Int = ROWS.indexOf(kind).let { if (it >= 0) it else ROWS.size - 1 }

    /** Сколько строк нужно для набора типов (минимум одна — дорожка не бывает пустой высотой). */
    fun rowsFor(kinds: Collection<KeyKind>): Int {
        if (kinds.isEmpty()) return 1
        return max(1, kinds.maxOf { rowOf(it) } + 1)
    }

    /** Высота дорожки под набор типов ключей. */
    fun trackHeightDp(kinds: Collection<KeyKind>): Float = max(1, rowsFor(kinds)) * ROW_HEIGHT_DP

    /** Центр строки по вертикали — там стоит маркер. */
    fun yOf(row: Int, rows: Int, heightPx: Float): Float {
        val total = max(1, rows)
        val rowHeight = if (heightPx.isFinite() && heightPx > 0f) heightPx / total else 0f
        return rowHeight * (row.coerceIn(0, total - 1) + 0.5f)
    }

    /**
     * Ключи, попавшие в дорожку: только существующие кадры, без дублей (`sortedKeys` уже
     * схлопывает одинаковые пары кадр/тип — это то же правило, что пишет sidecar).
     */
    fun visibleKeys(settings: TimelineSettings, frames: Int): List<TimelineKey> {
        val total = max(1, frames)
        return settings.sortedKeys.filter { it.frame in 0 until total }
    }

    /** Подпись дорожки: «4 ключа · 2 Mesh · 1 Warp» — то же, что видно глазами. */
    fun summary(settings: TimelineSettings, frames: Int): String {
        val keys = visibleKeys(settings, frames)
        if (keys.isEmpty()) return "нет ключей"
        val counts = keys.groupingBy { it.kind }.eachCount()
        val parts = ROWS.mapNotNull { kind -> counts[kind]?.let { "${it} ${kind.label}" } }
        return "${keys.size} кл. · " + parts.joinToString(" · ")
    }

    /**
     * Следующий/предыдущий кадр с ключом в пределах проекта — порт `KeyMode.step` из мобильного
     * `domain/anim/TimelineModes.kt`: навигация идёт по ключам всех типов сразу.
     */
    fun step(settings: TimelineSettings, from: Int, forward: Boolean, frames: Int): Int? {
        val total = max(1, frames)
        val keyFrames = visibleKeys(settings, total).map { it.frame }.toSortedSet()
        return if (forward) keyFrames.firstOrNull { it > from && it < total }
        else keyFrames.lastOrNull { it < from && it >= 0 }
    }
}

/**
 * Покадровая панель: размеры колонки и мини-превью.
 *
 * Мини-превью cel'ов рисуются тем же `CelThumb`, что и раньше; здесь только арифметика, чтобы
 * ширина колонки не зависела от количества кадров и панель не уезжала в «один пиксель на кадр»
 * (это и было ощущение «призрачной панели»).
 */
internal object FrameStripLayout {

    /** Минимальная ширина колонки кадра в dp. */
    const val MIN_COLUMN_DP = 26f

    /** Максимальная ширина колонки кадра в dp: дальше мини-превью не растёт. */
    const val MAX_COLUMN_DP = 44f

    /** Ширина колонки: растягивается на свободное место, но остаётся в [MIN_COLUMN_DP]..[MAX_COLUMN_DP]. */
    fun columnWidthDp(frames: Int, availableWidthDp: Float): Float {
        val total = max(1, frames)
        val available = if (availableWidthDp.isFinite() && availableWidthDp > 0f) availableWidthDp else MIN_COLUMN_DP
        return (available / total).coerceIn(MIN_COLUMN_DP, MAX_COLUMN_DP)
    }

    /** Сторона мини-превью внутри ячейки: квадрат с полями 4dp. */
    fun thumbSizeDp(columnWidthDp: Float, rowHeightDp: Float): Float {
        val side = minOf(columnWidthDp, rowHeightDp) - 4f
        return max(8f, side)
    }

    /** Сколько кадров видно без прокрутки при данной ширине — для подсказки «+N кадров». */
    fun visibleFrames(frames: Int, availableWidthDp: Float, columnWidthDp: Float): Int {
        val total = max(1, frames)
        val width = if (availableWidthDp.isFinite() && availableWidthDp > 0f) availableWidthDp else columnWidthDp
        if (columnWidthDp <= 0f) return total
        return ceil(width / columnWidthDp).toInt().coerceIn(1, total)
    }
}
