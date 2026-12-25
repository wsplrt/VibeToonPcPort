package com.vibetoon.desktop

/**
 * Частота пере-презентации прицела кисти (кольца).
 *
 * В оконном режиме (`presentMode`) кольцо рисует D3D в back buffer, и каждое движение пера
 * заказывало отдельный `redrawCursorRing()`: задача рабочего потока с циклом до 64 Present'ов.
 * На быстром движении (250–1000 Гц) рабочий поток был занят почти только кольцом, а оттиски
 * штриха ждали в очереди — со стороны это «кисть отстаёт от пера».
 *
 * Здесь — правило, по которому кольцо обновляется не чаще [RING_MIN_PRESENT_NANOS], а
 * пропущенный кадр не теряется: остаток интервала дожидается одноразовым таймером.
 */
internal const val RING_MIN_PRESENT_NANOS = 8_000_000L // ~125 Гц: чаще кольцо не видно

/** Сколько Present'ов кольца разрешено в одной задаче рабочего потока. */
internal const val RING_PRESENTS_PER_TASK = 2

/**
 * Можно ли сейчас же презентовать кольцо.
 *
 * @param idleNanos сколько прошло с предыдущего Present'а кольца
 */
internal fun ringPresentAllowed(
    idleNanos: Long,
    minIntervalNanos: Long = RING_MIN_PRESENT_NANOS,
): Boolean {
    if (minIntervalNanos <= 0) return true
    // Часы ушли назад (перескок времени в системе) — не залипаем навсегда.
    if (idleNanos < 0) return true
    return idleNanos >= minIntervalNanos
}

/**
 * Через сколько миллисекунд повторить кольцо, чтобы уложиться в интервал.
 *
 * @return 1..50 мс для таймера; 0 — можно презентовать прямо сейчас
 */
internal fun ringRetryDelayMillis(
    idleNanos: Long,
    minIntervalNanos: Long = RING_MIN_PRESENT_NANOS,
): Int {
    if (minIntervalNanos <= 0 || idleNanos < 0) return 0
    val remaining = minIntervalNanos - idleNanos
    if (remaining <= 0) return 0
    val millis = (remaining + 999_999L) / 1_000_000L
    return millis.coerceIn(1L, 50L).toInt()
}
