package com.vibetoon.desktop

/**
 * Учёт обращений к нативному D3D11-хосту по потокам.
 *
 * Инвариант единого нативного хоста: swapchain, ResizeBuffers и Present принадлежат
 * **одному** рендер-потоку (`vibetoon-render`). EDT только складывает намерения (размер,
 * кольцо курсора, «пере-презентуй готовый кадр») и никогда не ждёт GPU: синхронный
 * `flush`/`Map` с EDT — это и есть `vibetoon-edt-watchdog: EDT занят >1.5 c` при
 * перетаскивании окна.
 *
 * Класс ничего не делает с GPU — это чистая политика, которую можно проверить тестом:
 * серия из сотен move/resize событий, пришедших «с EDT», не должна дать ни одного
 * обращения к D3D с EDT, а реальное нарушение должно быть видно в счётчике и логе.
 */
internal class RenderThreadAccessGuard(private val renderThreadName: String = RENDER_THREAD_NAME) {
    private var allowed = 0L
    private var violations = 0L
    private var lastViolation: String? = null
    /**
     * Момент последнего лога. Начальное значение — «очень давно»: первое же нарушение
     * должно попасть в лог, а не потеряться из-за нулевой метки времени.
     */
    private var lastLogNanos = Long.MIN_VALUE / 2

    /** Сколько обращений пришло с рендер-потока (норма). */
    val renderThreadCalls: Long get() = allowed

    /** Сколько обращений пришло не с рендер-потока (нарушение инварианта). */
    val offThreadCalls: Long get() = violations

    /** Имя последнего «чужого» вызова: попадает в лог и статусную строку. */
    val lastOffender: String? get() = lastViolation

    /**
     * Регистрирует обращение к D3D-хосту.
     *
     * @param call короткое имя операции (например, `present`, `resize`, `ring`)
     * @param threadName имя вызывающего потока (по умолчанию — текущего)
     * @return true — обращение с рендер-потока; false — нарушение (вызывать натив нельзя)
     */
    fun record(call: String, threadName: String = Thread.currentThread().name): Boolean {
        if (threadName == renderThreadName) {
            allowed++
            return true
        }
        violations++
        lastViolation = "$call@$threadName"
        return false
    }

    /** Стоит ли писать предупреждение в лог (не чаще раза в секунду на поток). */
    fun shouldLog(nowNanos: Long): Boolean {
        if (nowNanos - lastLogNanos < LOG_INTERVAL_NANOS) return false
        lastLogNanos = nowNanos
        return true
    }

    /** Диагностическая строка для статуса и лога кадра. */
    fun diagnostics(): String =
        "рендер-поток=$allowed чужой-поток=$violations" + (lastViolation?.let { " (последний: $it)" } ?: "")

    companion object {
        /** Имя потока, которому принадлежит D3D11-устройство и swapchain. */
        const val RENDER_THREAD_NAME = "vibetoon-render"
        private const val LOG_INTERVAL_NANOS = 1_000_000_000L
    }
}
