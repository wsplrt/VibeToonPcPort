package com.vibetoon.desktop

/**
 * Качество рендера во время воспроизведения (Play Resolution).
 *
 * На паузе всегда 100 %: кадр рисуется в полном разрешении вьюпорта. Во время Play можно
 * понизить разрешение, чтобы стабильно держать 60–144 Гц на больших холстах — композитный
 * кадр растягивается на экран, а после остановки возвращается полное качество.
 */
internal enum class PlayResolution(val label: String, val scale: Float) {
    AUTO("Auto", 1.0f),
    P75("75%", 0.75f),
    P50("50%", 0.5f);

    companion object {
        fun fromLabel(label: String?): PlayResolution = entries.firstOrNull { it.label == label } ?: AUTO
    }
}

/**
 * Кэш подготовленных композитных кадров воспроизведения.
 *
 * Ключ кадра — (кадр, ревизия содержимого, размер вьюпорта): правка увеличивает ревизию, поэтому
 * устаревшие кадры не выдаются, а просмотр цикла не пересобирает уже посчитанные кадры. Кэш
 * ограничен по памяти и живёт только на время Play: на паузе он очищается и кадр снова
 * считается в 100 % качестве.
 */
internal class PlaybackFrameCache<T>(
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val bytesOf: (T) -> Long = { 0L },
) {
    /** Ключ кадра: номер, ревизия содержимого и размер буфера. */
    data class Key(val frame: Int, val revision: Long, val width: Int, val height: Int)

    private data class Entry<T>(val key: Key, val value: T, val bytes: Long, var stamp: Long)

    private val entries = LinkedHashMap<Key, Entry<T>>()
    private var stamp = 0L
    private var bytesUsed = 0L

    val size: Int get() = entries.size
    val retainedBytes: Long get() = bytesUsed

    private fun keyOf(frame: Int, revision: Long, width: Int, height: Int): Key =
        Key(frame, revision, width, height)

    fun get(frame: Int, revision: Long, width: Int, height: Int): T? {
        val key = keyOf(frame, revision, width, height)
        val entry = entries[key] ?: return null
        entry.stamp = ++stamp   // LRU: свежие кадры живут дольше
        return entry.value
    }

    fun put(frame: Int, revision: Long, width: Int, height: Int, value: T) {
        val key = keyOf(frame, revision, width, height)
        val bytes = bytesOf(value).coerceAtLeast(0L)
        if (bytes > maxBytes) return   // один кадр больше бюджета — не кэшируем его вовсе
        entries.remove(key)?.let { bytesUsed -= it.bytes }
        entries[key] = Entry(key, value, bytes, ++stamp)
        bytesUsed += bytes
        while (bytesUsed > maxBytes && entries.isNotEmpty()) {
            val oldest = entries.entries.minByOrNull { it.value.stamp } ?: break
            bytesUsed -= oldest.value.bytes
            entries.remove(oldest.key)
        }
    }

    /** Правка содержимого: кадр [frame] перестаёт быть действительным. */
    fun invalidate(frame: Int) {
        val stale = entries.keys.filter { it.frame == frame }
        for (key in stale) entries.remove(key)?.let { bytesUsed -= it.bytes }
    }

    /** Полный сброс: пауза, смена качества Play или закрытие сессии. */
    fun invalidateAll() {
        entries.clear()
        bytesUsed = 0
    }

    companion object {
        /** Бюджет кэша кадров воспроизведения: 64 MiB хватает на десятки кадров превью. */
        const val DEFAULT_MAX_BYTES: Long = 64L * 1024 * 1024
    }
}
