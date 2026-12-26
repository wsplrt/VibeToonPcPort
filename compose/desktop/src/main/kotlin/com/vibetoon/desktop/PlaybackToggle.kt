package com.vibetoon.desktop

/**
 * Решение «что делать по Space / кнопке Play» — одна точка правды для клавиши и UI.
 *
 * **Первопричина бага sprint 24.** Space *доходил* до обработчика (`[keys] Space → …`
 * в журнале был), но воспроизведение не включалось, потому что решение принималось в двух
 * разных местах и по разным условиям:
 *  * обработчик клавиши сначала проверял `textFocus.editing` (флаг «ввод текста») и молча
 *    выходил, если флаг «залип» после закрытия дока/диалога — в журнале не оставалось даже
 *    строки;
 *  * `toggleTimelinePlay()` требовал `editorReady()` (в него входит `metadataBusy` — любая
 *    фоновая операция с документом) и брал число кадров только из
 *    `preview.latestTimelineSnapshot`, который на старте ещё `null` — то есть Space отклонялся
 *    по причине, которую не было видно;
 *  * цикл воспроизведения мог погасить уже включённое проигрывание в первом же тике
 *    (`latestLayerPanel.unavailable` — состояние *панели слоёв*, а не таймлайна) и ничего об
 *    этом не писал. Снаружи это выглядело как «Space не переключает воспроизведение».
 *
 * Теперь решение — чистая функция с явными причинами: её проверяют тесты, её же пишет
 * журнал, и она не зависит от порядка появления снапшотов.
 */
internal enum class PlaybackIntent {
    /** Начать проигрывание. */
    START,

    /** Поставить на паузу. */
    STOP,

    /** Пробел — это текст в поле ввода: клавишу не трогаем, символ печатается как обычно. */
    TEXT_INPUT,

    /** Переключение невозможно: причина в [PlaybackDecision.reason]. */
    REJECT,
}

/** Что делать и почему. `reason == null` у START/STOP/TEXT_INPUT. */
internal data class PlaybackDecision(val intent: PlaybackIntent, val reason: String? = null) {

    /** Обработана ли клавиша нами (для TEXT_INPUT — нет, её забирает поле ввода). */
    val handled: Boolean get() = intent != PlaybackIntent.TEXT_INPUT

    /** Человеческое описание действия для журнала (без спама: пишется по одному разу). */
    fun actionText(): String = when (intent) {
        PlaybackIntent.START -> "старт"
        PlaybackIntent.STOP -> "пауза"
        PlaybackIntent.TEXT_INPUT -> "текст"
        PlaybackIntent.REJECT -> "отклонено: ${reason ?: "причина неизвестна"}"
    }
}

/**
 * Правила переключения воспроизведения.
 *
 * Порядок проверок важен и зафиксирован тестами:
 * 1. ввод текста — пробел принадлежит полю ввода;
 * 2. пауза работает **всегда** (в том числе на одном кадре и посреди штриха) — иначе
 *    проигрывание нельзя остановить;
 * 3. дальше — только причины, которые действительно мешают старту.
 */
internal object PlaybackToggle {

    /** Сколько кадров нужно, чтобы проигрывание имело смысл. */
    const val MIN_FRAMES = 2

    fun decide(
        playing: Boolean,
        textInput: Boolean,
        hasPreview: Boolean,
        interactive: Boolean,
        strokePending: Boolean,
        frameCount: Int,
    ): PlaybackDecision {
        if (textInput) return PlaybackDecision(PlaybackIntent.TEXT_INPUT)
        if (playing) return PlaybackDecision(PlaybackIntent.STOP)
        if (!hasPreview) return PlaybackDecision(PlaybackIntent.REJECT, "превью ещё не создано")
        if (!interactive) return PlaybackDecision(PlaybackIntent.REJECT, "нет открытого документа")
        if (strokePending) {
            return PlaybackDecision(PlaybackIntent.REJECT, "не завершён штрих — отпустите перо и повторите")
        }
        if (frameCount < MIN_FRAMES) {
            return PlaybackDecision(
                PlaybackIntent.REJECT,
                "в таймлайне $frameCount кадр(ов), нужно ≥ $MIN_FRAMES — добавьте кадр (+ Frame)",
            )
        }
        return PlaybackDecision(PlaybackIntent.START)
    }

    /**
     * Число кадров для решения: снапшот таймлайна — основной источник, но на старте он может
     * быть ещё не опубликован, поэтому берём максимум из известных источников. `1` — «кадров
     * не видно», а не «ролик из одного кадра»: причину всё равно пишет журнал.
     */
    fun frameCount(snapshot: Int?, panel: Int?, fallback: Int = 1): Int =
        maxOf(snapshot ?: 0, panel ?: 0, fallback).coerceAtLeast(1)
}

/**
 * Троттлинг строк «воспроизведение отклонено»: удержание Space не должно заливать журнал.
 * Ключ — причина + номер кадра, окно — [intervalMs].
 */
internal class PlaybackLogThrottle(private val intervalMs: Long = 1500L) {

    private var lastKey: String? = null
    private var lastAtMs = 0L

    fun allow(key: String, nowMs: Long): Boolean {
        val previous = lastKey
        if (previous == key && nowMs - lastAtMs < intervalMs) return false
        lastKey = key
        lastAtMs = nowMs
        return true
    }

    fun reset() {
        lastKey = null
        lastAtMs = 0L
    }
}
