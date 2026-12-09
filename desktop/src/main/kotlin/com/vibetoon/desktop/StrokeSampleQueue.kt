package com.vibetoon.desktop

/**
 * Очередь сэмплов указателя между EDT и рабочим потоком рендера.
 *
 * Раньше каждый сэмпл (250–1000 Гц на стилусе) порождал отдельную задачу воркера и отдельный
 * `SwingUtilities.invokeLater`, то есть два межпоточных перехода и по объекту на сэмпл. Здесь
 * сэмплы складываются в кольцевой буфер фиксированного размера (аллокаций нет), а воркер
 * забирает их пачкой: одна задача на дренаж и один вызов нативного батча оттисков.
 *
 * Потоки: `offer` вызывает EDT, `poll` — воркер. Доступ сериализуется короткой блокировкой;
 * никаких блокирующих операций под ней нет.
 */
internal class StrokeSampleQueue(private val capacity: Int = DEFAULT_CAPACITY) {
    /** Поля одного сэмпла: x, y, давление, наклон по X, наклон по Y. */
    private val fields = FloatArray(capacity * WIDTH)
    private val phases = ByteArray(capacity)
    private var head = 0
    private var count = 0
    private val lock = Any()

    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    /** Кладёт сэмпл в очередь. false — очередь переполнена, вызывающий решает, что делать. */
    fun offer(phase: PenPhase, x: Float, y: Float, pressure: Float, tiltX: Float = 0f, tiltY: Float = 0f): Boolean =
        synchronized(lock) {
            if (count == capacity) return false
            val index = (head + count) % capacity
            val base = index * WIDTH
            fields[base] = x
            fields[base + 1] = y
            fields[base + 2] = pressure
            fields[base + 3] = tiltX
            fields[base + 4] = tiltY
            phases[index] = phase.wire.toByte()
            count++
            true
        }

    /**
     * Забирает самый старый сэмпл в [out] (5 float) и возвращает проводную фазу,
     * либо -1, если очередь пуста.
     */
    fun poll(out: FloatArray): Int = synchronized(lock) {
        if (count == 0) return -1
        val index = head
        val base = index * WIDTH
        System.arraycopy(fields, base, out, 0, WIDTH)
        head = (head + 1) % capacity
        count--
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

    companion object {
        const val WIDTH = 5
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
    val data = FloatArray(capacity * 3)
    var count = 0
        private set

    val isEmpty: Boolean get() = count == 0
    val isFull: Boolean get() = count >= capacity

    fun add(x: Float, y: Float, pressure: Float) {
        if (isFull) return
        val base = count * 3
        data[base] = x
        data[base + 1] = y
        data[base + 2] = pressure
        count++
    }

    fun reset() {
        count = 0
    }

    companion object {
        /** 1024 сэмпла на вызов: JNI-переход окупается, а буфер остаётся маленьким. */
        const val DEFAULT_CAPACITY = 1024
    }
}
