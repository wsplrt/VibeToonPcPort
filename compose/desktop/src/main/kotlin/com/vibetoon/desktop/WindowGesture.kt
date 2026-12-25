package com.vibetoon.desktop

import java.awt.Point
import java.awt.Rectangle

/**
 * Единое состояние «окно сейчас перетаскивают/растягивают».
 *
 * В открытом проекте перетаскивание окна не перерисовывает Compose-слой: холст живёт на своём
 * нативном Present. На стартовом экране кадры рисует Skiko, и каждый шаг жеста приводил к
 * синхронному `Direct3DContextHandler.flush` на EDT (в журнале «vibetoon-edt-watchdog»).
 *
 * Флаг заполняется из двух источников:
 *  * нативный перехватчик сообщений (`WM_ENTERSIZEMOVE`/`WM_EXITSIZEMOVE`) — приходит и на
 *    стартовом экране, где холст закрыт заставкой;
 *  * собственная шапка/полосы ресайза (`detectDragGestures`), которые пишут геометрию окна.
 *
 * Пока жест идёт, приложение не публикует обновления, требующие перерисовки окна.
 */
internal object WindowGestureState {
    @Volatile
    var active: Boolean = false
        private set

    @Volatile
    var lastKind: Int = 0
        private set

    /** Начало жеста (перемещение/ресайз). Повторный вызов безопасен. */
    fun begin(kind: Int = 1) {
        lastKind = kind
        active = true
    }

    /** Конец жеста: обновления интерфейса снова разрешены. */
    fun end() {
        active = false
    }

    /** Для тестов: вернуть нейтральное состояние. */
    fun resetForTest() {
        active = false
        lastKind = 0
    }
}

/**
 * Минимальный интервал между записями геометрии окна.
 *
 * 8 мс — примерно кадр на 125 Гц: чаще окно всё равно не перерисуется, а каждая запись
 * `window.bounds`/`window.location` — это relayout Compose и Skia-Present на EDT.
 */
internal const val WINDOW_GEOMETRY_MIN_INTERVAL_NANOS = 8_000_000L

/** Пора ли применять новую геометрию окна. */
internal fun windowGeometryDue(
    idleNanos: Long,
    minIntervalNanos: Long = WINDOW_GEOMETRY_MIN_INTERVAL_NANOS,
): Boolean {
    if (minIntervalNanos <= 0) return true
    if (idleNanos < 0) return true   // часы ушли назад — не залипаем
    return idleNanos >= minIntervalNanos
}

/** Через сколько миллисекунд применить отложенную геометрию (0 — можно сразу). */
internal fun windowGeometryRetryMillis(
    idleNanos: Long,
    minIntervalNanos: Long = WINDOW_GEOMETRY_MIN_INTERVAL_NANOS,
): Int {
    if (minIntervalNanos <= 0 || idleNanos < 0) return 0
    val remaining = minIntervalNanos - idleNanos
    if (remaining <= 0) return 0
    return ((remaining + 999_999L) / 1_000_000L).coerceIn(1L, 50L).toInt()
}

/**
 * Применяет геометрию окна не чаще [minIntervalNanos], не теряя последнее значение.
 *
 * Пока пользователь тянет рамку, `detectDragGestures` успевает прислать десятки событий:
 * каждое `window.bounds = …` — relayout всего Compose-дерева и Skia-Present на EDT. Из-за
 * этого жест на стартовом экране стоял «EDT занят >1.5 c». Здесь последнее значение
 * запоминается и применяется таймером через остаток интервала — окно продолжает идти за
 * курсором, но перерисовок становится в разы меньше.
 */
internal class WindowGeometryThrottle(
    private val apply: (Point?, Rectangle?) -> Unit,
    private val minIntervalNanos: Long = WINDOW_GEOMETRY_MIN_INTERVAL_NANOS,
    private val clock: () -> Long = { System.nanoTime() },
    private val schedule: (delayMillis: Int, action: () -> Unit) -> Unit = ::scheduleSwingOnce,
) {
    private var lastAppliedNanos = 0L
    // Первое событие применяется всегда: окно обязано сдвинуться без задержки, иначе начало
    // жеста «отстаёт» от курсора на интервал (часы в момент старта могут быть любыми).
    private var appliedOnce = false
    private var pendingLocation: Point? = null
    private var pendingBounds: Rectangle? = null
    private var retryScheduled = false

    /** Сколько раз геометрия реально записана (диагностика для журнала/тестов). */
    var applied: Int = 0
        private set

    /** Сколько событий свернуто в отложенное значение. */
    var coalesced: Int = 0
        private set

    fun submit(location: Point? = null, bounds: Rectangle? = null) {
        if (location != null) pendingLocation = location
        if (bounds != null) pendingBounds = bounds
        val idle = clock() - lastAppliedNanos
        if (!appliedOnce || windowGeometryDue(idle, minIntervalNanos)) {
            applyPending()
            return
        }
        coalesced++
        scheduleRetry(idle)
    }

    /** Применить отложенное немедленно (конец жеста). */
    fun flush() {
        if (pendingLocation == null && pendingBounds == null) return
        applyPending()
    }

    private fun scheduleRetry(idle: Long) {
        if (retryScheduled) return
        val delay = windowGeometryRetryMillis(idle, minIntervalNanos)
        if (delay <= 0) {
            applyPending()
            return
        }
        retryScheduled = true
        schedule(delay) {
            retryScheduled = false
            if (pendingLocation != null || pendingBounds != null) applyPending()
        }
    }

    private fun applyPending() {
        val location = pendingLocation
        val bounds = pendingBounds
        pendingLocation = null
        pendingBounds = null
        lastAppliedNanos = clock()
        appliedOnce = true
        applied++
        apply(location, bounds)
    }

}

/** Один отложенный запуск на EDT (не повторяющийся таймер). */
private fun scheduleSwingOnce(delayMillis: Int, action: () -> Unit) {
    val timer = javax.swing.Timer(delayMillis) { event ->
        (event.source as? javax.swing.Timer)?.stop()
        action()
    }
    timer.isRepeats = false
    timer.isCoalesce = true
    timer.start()
}
