package com.vibetoon.desktop

import kotlin.math.max

/**
 * Звено входной цепочки штриха. По этому перечислению видно, **что именно** стоит между
 * пером и `StrokeInputPipeline` — а значит, и откуда берётся задержка «перо отстаёт».
 */
internal enum class StrokeInputStage(val label: String) {
    /** EMA-стабилизатор координат ([StrokeStabilizer]). */
    EMA("стабилизатор"),

    /** Достройка дуг между событиями пера ([StrokeInterpolation]). */
    INTERPOLATION("интерполяция"),

    /** Придержанный хвост мазка для выходного Taper (`StrokeEngine.flushTail`). */
    TAPER_TAIL("хвост Taper"),
}

/**
 * Разложение входной цепочки штриха на звенья и её бюджет задержки.
 *
 * Зачем это нужно. Признак «стабилизатор = Off» относится только к EMA, а до
 * `StrokeInputPipeline` стоят ещё два звена: интерполяция пресета и придержанный хвост
 * для выходного Taper. Если о них молчать, пользователь выключает стабилизатор, продолжает
 * чувствовать запаздывание и не понимает, откуда оно. Поэтому режим `Off` описан явно:
 * EMA выключен (нулевой вклад), а остальные звенья перечислены с их вкладом в пикселях.
 *
 * Инварианты (проверяются тестом [StrokeInputSmoothingTest]):
 * 1. `Off` (или сила ≤ [StrokeInputSmoothing.MIN_STRENGTH]) даёт **нулевой** вклад EMA —
 *    ни одного пикселя задержки, ни одного дополнительного буфера;
 * 2. [raw] истинно только когда все три звена выключены: тогда цепочка «перо → пайплайн»
 *    не содержит ни сглаживания, ни буфера;
 * 3. [addedLatencyPx] — аддитивная оценка в пикселях пути; `raw` ⇒ ровно 0.
 *
 * Класс портируемый и не зависит ни от AWT, ни от нативной части — поэтому бюджет
 * задержки проверяется обычным unit-тестом.
 */
internal data class StrokeInputPlan(
    val stabilizer: Boolean,
    val stabilizerStrength: Float,
    val interpolation: StrokeInterpolation,
    val tipRetentionPx: Float,
) {
    /** EMA действительно работает: включён и сила выше порога. */
    val ema: Boolean
        get() = stabilizer && stabilizerStrength.isFinite() &&
            stabilizerStrength > StrokeInputSmoothing.MIN_STRENGTH

    /** Сколько пикселей пути придержано ради выходного Taper (0 — хвост не держится). */
    val retentionPx: Float
        get() = if (tipRetentionPx.isFinite()) max(tipRetentionPx, 0f) else 0f

    /** Цепочка полностью «сырая»: ни EMA, ни дуг, ни придержанного хвоста. */
    val raw: Boolean
        get() = !ema && interpolation == StrokeInterpolation.OFF && retentionPx <= 0.01f

    /** Активные звенья в порядке прохождения сэмпла: перо → EMA → дуги → хвост → пайплайн. */
    val stages: List<StrokeInputStage>
        get() = buildList {
            if (ema) add(StrokeInputStage.EMA)
            if (interpolation != StrokeInterpolation.OFF) add(StrokeInputStage.INTERPOLATION)
            if (retentionPx > 0.01f) add(StrokeInputStage.TAPER_TAIL)
        }

    /**
     * Оценка добавленного запаздывания в пикселях пути (0 у `raw`).
     *
     * Это не замер времени, а бюджет: EMA тянет мазок на `strength * 24 px`, дуги дают
     * половину своего шага, придержанный хвост — ровно свою длину. Больше звеньев —
     * больше сумма; сравнение «Off против включённого» стабильно на любом раннере.
     */
    val addedLatencyPx: Float
        get() {
            var total = 0f
            if (ema) total += StrokeInputSmoothing.emaLatencyPx(stabilizerStrength)
            total += StrokeInputSmoothing.interpolationLatencyPx(interpolation)
            total += retentionPx
            return total
        }

    /** Строка для журнала: по ней в логе видно, чем именно сглажен текущий штрих. */
    fun describe(): String {
        if (raw) return "ввод: raw (без EMA, без дуг, без хвоста)"
        val parts = stages.joinToString(" + ") { stage ->
            when (stage) {
                StrokeInputStage.EMA -> "EMA ${(stabilizerStrength * 100f).toInt()}%"
                StrokeInputStage.INTERPOLATION -> "дуги ${interpolation.label}"
                StrokeInputStage.TAPER_TAIL -> "хвост ${retentionPx.toInt()} px"
            }
        }
        return "ввод: $parts, бюджет задержки ${addedLatencyPx.toInt()} px"
    }
}

/**
 * Троттлинг журнала режима ввода (`[input] ввод: ...`).
 *
 * Строка о бюджете ввода пишется **по смене режима**, а не по каждому сеттеру настроек:
 * иначе на быстром пере и при перетаскивании окна журнал получал запись каждые 4–6 мс прямо
 * из EDT — лишняя работа на UI-потоке и запись на диск во время рисования.
 *
 * Правила:
 * 1. тот же ключ (режим) второй раз не пишется;
 * 2. смена ключа пишется сразу, если с прошлой записи прошёл [intervalNanos];
 * 3. если интервал не прошёл, ключ становится отложенным — и досылается один раз в начале
 *    следующего штриха ([takePending]), чтобы в журнале остался режим, с которым рисовали.
 *
 * Класс портируемый (никакого AWT/нативного кода), поэтому поведение проверяется обычным
 * unit-тестом [InputPlanLogThrottleTest] с подставными часами.
 */
internal class InputPlanLogThrottle(private val intervalNanos: Long = DEFAULT_INTERVAL_NANOS) {

    private var lastKey: String? = null
    private var lastLogNanos = 0L
    /** Была ли уже запись: ноль на часах — валидное время, поэтому нужен отдельный флаг. */
    private var logged = false
    private var pendingKey: String? = null

    /** Ключ режима, отложенный из-за интервала (для журнала и проверок). */
    fun pending(): String? = pendingKey

    /** Ключ последнего записанного режима (null — ещё ничего не писали). */
    fun recorded(): String? = lastKey

    /**
     * Решение по ключу в момент [nowNanos].
     *
     * @return true, если строку нужно записать прямо сейчас.
     */
    fun submit(key: String, nowNanos: Long): Boolean {
        if (key == lastKey && pendingKey == null) return false
        if (logged && nowNanos - lastLogNanos < intervalNanos) {
            pendingKey = key
            return false
        }
        record(key, nowNanos)
        return true
    }

    /**
     * Забирает отложенный ключ (или null): вызывается на старте штриха, то есть не чаще
     * одного раза на штрих, а не на каждый сэмпл пера.
     */
    fun takePending(nowNanos: Long): String? {
        val key = pendingKey ?: return null
        record(key, nowNanos)
        return key
    }

    private fun record(key: String, nowNanos: Long) {
        lastKey = key
        lastLogNanos = nowNanos
        logged = true
        pendingKey = null
    }

    companion object {
        /** Не чаще ~6 строк в секунду: протяжка слайдера больше не заливает журнал. */
        const val DEFAULT_INTERVAL_NANOS = 150_000_000L
    }
}

/** Разрешение входной цепочки штриха из настроек пера и пресета кисти. */
internal object StrokeInputSmoothing {
    /** Порог силы: ниже него EMA не работает (и не должен ничего добавлять). */
    const val MIN_STRENGTH = 0.01f

    /** Предельный вклад EMA в пикселях пути при силе 1.0. */
    const val MAX_EMA_LATENCY_PX = 24f

    /** Половина шага цепочки: столько дуга отстаёт от последней сырой точки. */
    const val SOFT_LATENCY_PX = 0.75f
    const val STRONG_LATENCY_PX = 1.5f

    /** Вклад EMA: линейно по силе, ноль при выключенном стабилизаторе. */
    fun emaLatencyPx(strength: Float): Float {
        if (!strength.isFinite() || strength <= MIN_STRENGTH) return 0f
        return MAX_EMA_LATENCY_PX * strength.coerceIn(0f, 1f)
    }

    fun interpolationLatencyPx(mode: StrokeInterpolation): Float = when (mode) {
        StrokeInterpolation.OFF -> 0f
        StrokeInterpolation.SOFT -> SOFT_LATENCY_PX
        StrokeInterpolation.STRONG -> STRONG_LATENCY_PX
    }

    /**
     * Сколько пикселей пути придерживает движок ради выходного Taper.
     *
     * Если Taper выключен, хвост не держится вовсе: штрих доходит до пера сразу.
     */
    fun tipRetentionPx(taper: StrokeTaper): Float {
        if (!taper.enabled || !taper.exitLength.isFinite()) return 0f
        val strength = if (taper.strength.isFinite()) taper.strength.coerceIn(0f, 1f) else 0f
        if (strength <= 0f) return 0f
        return taper.exitLength.coerceIn(0f, StrokeTaper.MAX_LENGTH)
    }

    fun resolve(
        stabilizerEnabled: Boolean,
        strength: Float,
        interpolation: StrokeInterpolation,
        taper: StrokeTaper,
    ): StrokeInputPlan = StrokeInputPlan(
        stabilizer = stabilizerEnabled,
        stabilizerStrength = if (strength.isFinite()) strength.coerceIn(0f, 1f) else 0f,
        interpolation = interpolation,
        tipRetentionPx = tipRetentionPx(taper),
    )

    /** Пресет кисти целиком: совместимость с [BrushPreset] без изменения его полей. */
    fun resolve(stabilizerEnabled: Boolean, strength: Float, preset: BrushPreset): StrokeInputPlan =
        resolve(stabilizerEnabled, strength, preset.interpolation, preset.taper.sanitized())
}
