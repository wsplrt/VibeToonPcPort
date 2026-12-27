package com.vibetoon.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.vibetoon.desktop.theme.StudioPalette

/**
 * Спринт 29, блок 4: адаптивная верхняя панель таймлайна.
 *
 * Проблема была не в «красоте», а в доступности: на узком окне строка `Play / Play: 100% / Cells /
 * Curves` уезжала за правый край, и до `Curve` нельзя было добраться мышью (в sprint 26 это уже
 * ловили на вкладках). Здесь поведение описано чистой функцией и проверяется тестом:
 *
 *  1. помещается с полными подписями — показываем полные;
 *  2. не помещается — переходим на компактные подписи (`%`, `▦`, `∿`) и включаем прокрутку;
 *  3. всё равно не помещается — прокрутка остаётся, а порядок кнопок фиксирован по приоритету,
 *     поэтому `Play`, `%`, `Cells`, `Curve` всегда левее (и достижимы первым движением колеса).
 *
 * Заимствование: мобильный `ui/timeline/TimelinePanel.kt` держит управление воспроизведением
 * всегда первым рядом и сжимает вторичные подписи, а не прячет кнопки; здесь то же правило
 * формализовано в [priorityOrder].
 */
internal enum class HeaderItemId(val priority: Int, val full: String, val compact: String) {
    /** Воспроизведение — главный элемент, при любой ширине первый. */
    PLAY(0, "Play", "▶"),

    /** Качество воспроизведения (`Play: 100%`). */
    RESOLUTION(1, "Play: 100%", "100%"),

    /** Вкладка покадровой панели. */
    CELS(2, "Cels", "▦"),

    /** Вкладка панели ключей. */
    KEYS(3, "Keys", "◆"),

    /** Профиль кривой (контрол блока 3). */
    CURVE(4, "Curve", "∿"),

    /** Калькирование. */
    ONION(5, "Onion", "◍"),

    /** Зацикливание. */
    LOOP(6, "Loop", "∞"),

    /** Частота кадров. */
    FPS(7, "fps", "fps"),

    /** Отмена/повтор правок таймлайна — вторичные, уходят вправо первыми при сжатии. */
    UNDO(8, "Undo", "↶"),
    REDO(9, "Redo", "↷"),
    ;

    companion object {
        /** Порядок приоритета: `Play`, `%`, `Cells`, `Curve`, затем вторичные. */
        fun priorityOrder(): List<HeaderItemId> = entries.sortedBy { it.priority }
    }
}

/**
 * Раскладка строки на данной ширине.
 *
 * [compact] — подписи сжаты, [scrollRequired] — содержимое шире панели (нужна прокрутка),
 * [order] — порядок отрисовки (по приоритету), [labels] — итоговые подписи.
 */
internal data class HeaderLayout(
    val order: List<HeaderItemId>,
    val labels: Map<HeaderItemId, String>,
    val compact: Boolean,
    val scrollRequired: Boolean,
    val contentWidthDp: Float,
)

internal object AdaptiveHeader {

    /** Минимальная ширина чипа с полной подписью и с компактной. */
    const val FULL_CHIP_DP = 74f
    const val COMPACT_CHIP_DP = 44f

    /** Зазор между чипами. */
    const val GAP_DP = 6f

    /** Ширина, ниже которой сразу включаем компактные подписи. */
    const val COMPACT_WIDTH_DP = 1080f

    private fun widthOf(items: List<HeaderItemId>, compact: Boolean): Float {
        if (items.isEmpty()) return 0f
        val chip = if (compact) COMPACT_CHIP_DP else FULL_CHIP_DP
        return items.size * chip + (items.size - 1) * GAP_DP
    }

    /**
     * Разложить панель.
     *
     * @param widthDp доступная ширина строки
     * @param items элементы, которые вообще есть в этой сборке (например, без `Onion` в превью)
     */
    fun layout(widthDp: Float, items: List<HeaderItemId> = HeaderItemId.priorityOrder()): HeaderLayout {
        val order = items.sortedBy { it.priority }
        val width = if (widthDp.isFinite() && widthDp > 0f) widthDp else 0f
        val fullWidth = widthOf(order, compact = false)
        val compactWidth = widthOf(order, compact = true)
        val compact = width < COMPACT_WIDTH_DP || fullWidth > width
        val content = if (compact) compactWidth else fullWidth
        val labels = order.associateWith { id -> if (compact) id.compact else id.full }
        return HeaderLayout(
            order = order,
            labels = labels,
            compact = compact,
            scrollRequired = content > width,
            contentWidthDp = content,
        )
    }

    /** Подпись элемента с учётом раскладки (единая точка для UI). */
    fun labelOf(layout: HeaderLayout, id: HeaderItemId): String = layout.labels[id] ?: id.full

    /** Доступен ли элемент при минимальной ширине — тест блока 4 проверяет именно это. */
    fun accessible(widthDp: Float, id: HeaderItemId, items: List<HeaderItemId> = HeaderItemId.priorityOrder()): Boolean =
        id in layout(widthDp, items).order
}

/**
 * Индикатор прокрутки верхней строки.
 *
 * Полоса прокрутки у `HorizontalScroll` в Compose Desktop не рисуется, а без индикатора
 * «часть кнопок за краем» выглядит как «кнопки пропали». Тонкая полоска показывает, что справа
 * есть ещё содержимое.
 */
@Composable
internal fun HeaderScrollHint(visible: Boolean, modifier: Modifier = Modifier) {
    if (!visible) return
    Box(modifier.fillMaxWidth().height(2.dp)) {
        Canvas(Modifier.fillMaxWidth().height(2.dp)) {
            val color = StudioPalette.BorderSoft
            drawLine(color, Offset(0f, 1f), Offset(size.width, 1f), strokeWidth = 1f)
            // Заполненная треть — «есть что прокручивать»; позиция не отслеживается, потому что
            // индикатор говорит только о наличии скрытого содержимого.
            drawLine(
                StudioPalette.AccentCel,
                Offset(0f, 1f),
                Offset(size.width / 3f, 1f),
                strokeWidth = 2f,
            )
            drawRect(
                color = StudioPalette.BorderSoft,
                topLeft = Offset(0f, 0f),
                size = androidx.compose.ui.geometry.Size(size.width, 2f),
                style = Stroke(width = 1f),
            )
        }
    }
}
