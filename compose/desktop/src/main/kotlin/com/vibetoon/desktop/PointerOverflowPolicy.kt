package com.vibetoon.desktop

/**
 * Что делать с пришедшим событием пера, когда очередь отложенных обработчиков переполнена.
 *
 * Раньше переполнение очереди (больше 128 необработанных `invokeLater`) **отменяло штрих**:
 * `pointerOverflow` → `cancelMouseStroke()` → CANCEL → нативная отмена возвращала пиксели
 * «до нажатия». Если рабочий поток в этот момент отставал (а он отстаёт именно на длинном
 * штрихе, когда событий больше всего), вся линия исчезала с холста. Со стороны это выглядело
 * как «длинные линии пропадают целиком».
 *
 * Правило вместо отмены:
 *  * промежуточные MOVE/HOVER при переполнении **коалесцируются** (выбрасываются) — следующее
 *    событие всё равно несёт более свежие координаты, а нативный путь интерполирует отрезок
 *    между соседними точками, поэтому линия не рвётся;
 *  * DOWN/UP/CANCEL проходят **всегда**: конец штриха терять нельзя, иначе штрих «залипнет».
 */
internal enum class PointerOverflowAction {
    /** Очередь не переполнена — событие обрабатывается как обычно. */
    DISPATCH,

    /** Переполнение и промежуточная фаза: событие выбрасывается (коалесирование). */
    COALESCE,

    /** Переполнение, но фаза важная: событие обрабатывается, даже если очередь полна. */
    FORCE_DISPATCH,
}

/**
 * Решение по переполнению очереди событий пера.
 *
 * @param pending сколько обработчиков ещё стоит в очереди EDT
 * @param phase фаза события пера (0 — down, 1 — move, 2 — up, 3 — cancel, 4 — hover)
 * @param limit порог очереди (по умолчанию [POINTER_PENDING_LIMIT])
 */
internal fun pointerOverflowAction(
    pending: Int,
    phase: Int,
    limit: Int = POINTER_PENDING_LIMIT,
): PointerOverflowAction {
    val effectiveLimit = if (limit > 0) limit else POINTER_PENDING_LIMIT
    if (pending <= effectiveLimit) return PointerOverflowAction.DISPATCH
    // Down/up/cancel: границы штриха. Терять их нельзя ни при каком отставании.
    if (phase == POINTER_PHASE_DOWN || phase == POINTER_PHASE_UP || phase == POINTER_PHASE_CANCEL) {
        return PointerOverflowAction.FORCE_DISPATCH
    }
    // Остальное (move/hover и любые неизвестные фазы) — коалесцируется.
    return PointerOverflowAction.COALESCE
}

/** Порог очереди необработанных событий пера: выше него промежуточные события коалесцируются. */
internal const val POINTER_PENDING_LIMIT = 128

/** Фазы события пера так, как их присылает нативный слой. */
internal const val POINTER_PHASE_DOWN = 0
internal const val POINTER_PHASE_MOVE = 1
internal const val POINTER_PHASE_UP = 2
internal const val POINTER_PHASE_CANCEL = 3
internal const val POINTER_PHASE_HOVER = 4

/**
 * Что делать со «залипшим» штрихом: перо/кнопка числятся нажатыми, а событий нет дольше
 * [STUCK_STROKE_NANOS].
 *
 * Сторож раньше отменял штрих — и вся нарисованная линия стиралась. Для длинного, аккуратно
 * выводимого штриха пауза «подумать» над холстом абсолютно нормальна, поэтому теперь штрих
 * **завершается обычным UP** (как при потере фокуса): пиксели остаются, шаг Undo пишется.
 * Отмена остаётся только явной (Esc/жест отмены).
 */
internal enum class StuckStrokeAction {
    /** Ничего не делаем: событий ещё не было или штриха нет. */
    NONE,

    /** Завершить штрих обычным UP в последней известной точке. */
    FINISH,
}

internal const val STUCK_STROKE_NANOS = 4_000_000_000L

/**
 * @param strokeDown штрих активен с точки зрения превью
 * @param idleNanos сколько наносекунд прошло с последнего события штриха (0 — не было событий)
 */
internal fun stuckStrokeAction(
    strokeDown: Boolean,
    idleNanos: Long,
    limitNanos: Long = STUCK_STROKE_NANOS,
): StuckStrokeAction {
    if (!strokeDown) return StuckStrokeAction.NONE
    val limit = if (limitNanos > 0) limitNanos else STUCK_STROKE_NANOS
    if (idleNanos < limit) return StuckStrokeAction.NONE
    return StuckStrokeAction.FINISH
}
