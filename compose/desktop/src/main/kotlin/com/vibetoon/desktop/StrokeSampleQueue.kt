package com.vibetoon.desktop

/**
 * Очередь сэмплов указателя между EDT и рабочим потоком рендера.
 *
 * Раньше каждый сэмпл (250–1000 Гц на стилусе) порождал отдельную задачу воркера и отдельный
 * `SwingUtilities.invokeLater`, то есть два межпоточных перехода и по объекту на сэмпл. Здесь
 * сэмплы складываются в кольцевой буфер фиксированного размера (аллокаций нет), а воркер
 * забирает их пачкой: одна задача на дренаж и один вызов нативного батча оттисков.
 *
 * Переполнение больше не отменяет штрих. Когда буфер заполнен, [coalesceMoves] вытесняет
 * промежуточные MOVE-сэмплы (каждый второй), сохраняя DOWN/UP/CANCEL и самую новую точку:
 * путь мазка остаётся непрерывным, задержка за пером ограниченной, а штрих — целым.
 *
 * Потоки: `offer`/`coalesceMoves` вызываются с EDT, `poll` — с воркера. Доступ сериализуется
 * короткой блокировкой; никаких блокирующих операций под ней нет.
 */
internal class StrokeSampleQueue(private val capacity: Int = DEFAULT_CAPACITY) {
    /** Поля одного сэмпла: x, y, давление, наклон по X, наклон по Y, радиус оттиска. */
    private val fields = FloatArray(capacity * WIDTH)
    private val phases = ByteArray(capacity)
    private val enqueuedNanos = LongArray(capacity)
    /** Только для единственного потребителя, сразу после успешного poll. */
    var lastPolledAtNanos = 0L
        private set
    /** Метка «оставить сэмпл» для коалесинга: выделяется один раз, в горячем пути не растёт. */
    private val keep = ByteArray(capacity)
    private var head = 0
    private var count = 0
    private val lock = Any()

    /** Диагностика: сколько сэмплов вытеснено коалесингом (не потеряно молча). */
    var coalescedSamples: Long = 0L
        private set

    /** Диагностика: сколько раз буфер был полон при постановке сэмпла. */
    var overflowEvents: Long = 0L
        private set

    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    /** Кладёт сэмпл в очередь. false — очередь переполнена, вызывающий решает, что делать. */
    fun offer(
        phase: PenPhase,
        x: Float,
        y: Float,
        pressure: Float,
        tiltX: Float = 0f,
        tiltY: Float = 0f,
        radius: Float = 0f,
    ): Boolean = synchronized(lock) {
        if (count == capacity) {
            overflowEvents++
            return false
        }
        appendLocked(phase, x, y, pressure, tiltX, tiltY, radius)
        true
    }

    /**
     * Освобождает место, вытесняя промежуточные MOVE-сэмплы.
     *
     * Правило: DOWN/UP/CANCEL сохраняются всегда (иначе штрих разорвётся), из подряд идущих
     * MOVE остаётся каждый второй и обязательно самый новый (перо не должно отставать).
     *
     * @return сколько сэмплов вытеснено (0 — вытеснять нечего).
     */
    fun coalesceMoves(): Int = synchronized(lock) {
        if (count < 3) return 0
        var moves = 0
        var lastMove = -1
        var keepEveryOther = false
        for (index in 0 until count) {
            val slot = (head + index) % capacity
            if (phases[slot] != PenPhase.MOVE.wire.toByte()) {
                keep[index] = 1
                continue
            }
            moves++
            lastMove = index
            keepEveryOther = !keepEveryOther
            keep[index] = if (keepEveryOther) 0 else 1
        }
        if (moves == 0) return 0
        // Самый свежий MOVE остаётся всегда: мазок обязан доходить до пера.
        keep[lastMove] = 1
        var write = 0
        var dropped = 0
        for (index in 0 until count) {
            val slot = (head + index) % capacity
            if (keep[index] == 0.toByte()) {
                dropped++
                continue
            }
            if (write != index) {
                val from = slot
                val to = (head + write) % capacity
                System.arraycopy(fields, from * WIDTH, fields, to * WIDTH, WIDTH)
                phases[to] = phases[from]
                enqueuedNanos[to] = enqueuedNanos[from]
            }
            write++
        }
        count = write
        coalescedSamples += dropped
        dropped
    }

    /**
     * Принудительное вытеснение самого старого сэмпла — последний рубеж backpressure.
     * Нужен только если очередь целиком состоит из DOWN/UP/CANCEL (в норме невозможно):
     * штрих всё равно не отменяется.
     *
     * @return 1, если сэмпл вытеснен, иначе 0.
     */
    fun dropOldest(): Int = synchronized(lock) {
        if (count == 0) return 0
        head = (head + 1) % capacity
        count--
        if (count == 0) head = 0
        1
    }

    /**
     * Забирает самый старый сэмпл в [out] (6 float) и возвращает проводную фазу,
     * либо -1, если очередь пуста.
     */
    fun poll(out: FloatArray): Int = synchronized(lock) {
        if (count == 0) return -1
        val index = head
        val base = index * WIDTH
        System.arraycopy(fields, base, out, 0, WIDTH)
        head = (head + 1) % capacity
        count--
        if (count == 0) head = 0
        lastPolledAtNanos = enqueuedNanos[index]
        return phases[index].toInt()
    }

    fun clear(): Int = synchronized(lock) {
        val dropped = count
        head = 0
        count = 0
        dropped
    }

    val size: Int get() = synchronized(lock) { count }
    val isFull: Boolean get() = synchronized(lock) { count == capacity }
    val isEmpty: Boolean get() = synchronized(lock) { count == 0 }
    val capacityLimit: Int get() = capacity

    private fun appendLocked(
        phase: PenPhase,
        x: Float,
        y: Float,
        pressure: Float,
        tiltX: Float,
        tiltY: Float,
        radius: Float,
    ) {
        val index = (head + count) % capacity
        val base = index * WIDTH
        fields[base] = x
        fields[base + 1] = y
        fields[base + 2] = pressure
        fields[base + 3] = tiltX
        fields[base + 4] = tiltY
        fields[base + 5] = radius
        phases[index] = phase.wire.toByte()
        enqueuedNanos[index] = System.nanoTime()
        count++
    }

    companion object {
        const val WIDTH = 6
        /** 4096 сэмплов — это ~4 секунды стилуса на 1000 Гц без единой аллокации. */
        const val DEFAULT_CAPACITY = 4096
    }
}

/**
 * Собирает MOVE-сэмплы в буфер одного нативного вызова.
 *
 * Буфер фиксированный: переполнение означает, что пачку пора отправить, поэтому в горячем
 * пути нет ни копирования через коллекции, ни роста массивов.
 */
internal class StrokeBatchBuffer(val capacity: Int = DEFAULT_CAPACITY) {
    /** Сэмпл пачки: x, y, давление, абсолютный радиус оттиска (Taper уже применён). */
    val data = FloatArray(capacity * STRIDE)
    var count = 0
        private set

    val isEmpty: Boolean get() = count == 0
    val isFull: Boolean get() = count >= capacity

    fun add(x: Float, y: Float, pressure: Float, radius: Float = 0f) {
        if (isFull) return
        val base = count * STRIDE
        data[base] = x
        data[base + 1] = y
        data[base + 2] = pressure
        data[base + 3] = radius
        count++
    }

    fun reset() {
        count = 0
    }

    companion object {
        /** x, y, давление, радиус. */
        const val STRIDE = 4

        /** 1024 сэмпла на вызов: JNI-переход окупается, а буфер остаётся маленьким. */
        const val DEFAULT_CAPACITY = 1024
    }
}
