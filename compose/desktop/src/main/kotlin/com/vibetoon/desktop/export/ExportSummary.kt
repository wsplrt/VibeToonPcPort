package com.vibetoon.desktop.export

/**
 * Пресеты диапазона экспорта (sprint 25).
 *
 * Диапазон `от`/`до` в диалоге задавать неудобно, если нужен типовой случай: «весь ролик»
 * или «с текущего кадра до конца». Пресеты живут в одном месте, чтобы диалог только
 * подставлял результат в поля, а не считал границы сам: тогда подпись, подсветка чипа и
 * реальный экспорт не могут разойтись.
 */
internal enum class ExportRangePreset(val label: String) {
    FULL("Весь ролик"),
    FROM_ACTIVE("От текущего кадра"),
    SINGLE("1 кадр"),
}

internal object ExportRangePresets {

    /** Диапазон для пресета: всегда зажат по таймлайну, пустым не бывает. */
    fun resolve(preset: ExportRangePreset, frameCount: Int, activeIndex: Int): ExportFrameRange {
        val last = (frameCount - 1).coerceAtLeast(0)
        val active = activeIndex.coerceIn(0, last)
        return when (preset) {
            ExportRangePreset.FULL -> ExportFrameRange.full(frameCount)
            ExportRangePreset.FROM_ACTIVE -> ExportFrameRange(active, last).clampedTo(frameCount)
            ExportRangePreset.SINGLE -> ExportFrameRange(active, active).clampedTo(frameCount)
        }
    }

    /**
     * Какой пресет сейчас активен (для подсветки чипа) или `null`, если диапазон задан
     * вручную. Сравнение идёт по зажатому диапазону: «весь ролик» может быть задан руками.
     */
    fun active(range: ExportFrameRange?, frameCount: Int, activeIndex: Int): ExportRangePreset? {
        val resolved = ExportFrameRange.resolve(range, frameCount)
        return ExportRangePreset.entries.firstOrNull { resolve(it, frameCount, activeIndex) == resolved }
    }
}

/**
 * Сводка перед экспортом (sprint 25): формат, разрешение, диапазон, число кадров и
 * расчётная длительность.
 *
 * Длительность для GIF считается по [GifTiming]: задержки квантованы в сантисекунды, поэтому
 * «кадры / fps» и фактическая длительность ролика отличаются — сводка показывает то, что
 * действительно попадёт в файл.
 */
internal data class ExportSummary(
    val format: ExportFormat,
    val frames: Int,
    val range: ExportFrameRange,
    val timelineFrames: Int,
    val fps: Int,
    val canvas: Pair<Int, Int>?,
    val durationSeconds: Double,
    val gifNote: String?,
) {
    /** Подпись формата для пользователя: MOV-контейнер QuickTime — это и есть «MP4». */
    val formatLabel: String get() = exportFormatLabel(format)

    val resolutionText: String
        get() = canvas?.let { (w, h) -> "${w}×$h px" } ?: "разрешение неизвестно"

    val durationText: String get() = "%.2f сек".format(durationSeconds)

    /** Одна строка для журнала и заголовка сводки. */
    fun headline(): String =
        "$formatLabel · $resolutionText · ${range.summary(timelineFrames)} · $frames кадр(ов) · $durationText"

    /** Строки сводки для диалога: ровно те же данные, что уходят в журнал `[export]`. */
    fun lines(): List<String> = listOf(
        "Формат: $formatLabel",
        "Разрешение: $resolutionText",
        "Диапазон: ${range.summary(timelineFrames)}",
        "Кадров: $frames",
        "Длительность: $durationText при $fps FPS",
    )
}

internal object ExportSummaryBuilder {

    /**
     * @param range запрошенный диапазон (null — весь ролик)
     * @param frameCount реальное число кадров таймлайна
     * @param canvas размер холста (`RendererPreview.canvasSize()`), может быть неизвестен
     */
    fun build(
        format: ExportFormat,
        fps: Int,
        range: ExportFrameRange?,
        frameCount: Int,
        canvas: Pair<Int, Int>?,
    ): ExportSummary {
        val resolved = ExportFrameRange.resolve(range, frameCount)
        val frames = resolved.count
        return ExportSummary(
            format = format,
            frames = frames,
            range = resolved,
            timelineFrames = frameCount.coerceAtLeast(1),
            fps = fps,
            canvas = canvas,
            durationSeconds = durationSeconds(format, fps, frames),
            gifNote = if (format == ExportFormat.GIF) GifTiming.note(frames, fps) else null,
        )
    }

    /**
     * Длительность ролика в секундах.
     *
     * GIF: сумма квантованных задержек / 100 (это и есть фактическая длительность файла).
     * Остальные форматы: `кадры / fps` — их тайминг задаётся ровно.
     */
    fun durationSeconds(format: ExportFormat, fps: Int, frames: Int): Double {
        val safeFrames = frames.coerceAtLeast(1)
        val safeFps = fps.coerceAtLeast(1)
        if (format == ExportFormat.GIF) {
            return GifTiming.delaysCs(safeFrames, safeFps).sum().toDouble() / 100.0
        }
        return safeFrames.toDouble() / safeFps.toDouble()
    }
}

/** Подпись формата для пользователя: MOV-контейнер QuickTime — это и есть «MP4» из приёмки. */
internal fun exportFormatLabel(format: ExportFormat): String = when (format) {
    ExportFormat.PNG -> "PNG"
    ExportFormat.ZIP -> "ZIP"
    ExportFormat.GIF -> "GIF"
    ExportFormat.MOV -> "MP4"
}

/** Форматы в диалоге: MOV — это MP4-контейнер QuickTime, который уже умеет jcodec. */
internal val EXPORT_FORMATS = listOf(ExportFormat.PNG, ExportFormat.ZIP, ExportFormat.GIF, ExportFormat.MOV)

/** Сетка FPS: привычные значения анимации плюс «неделимые» 12/24/30/60 — они больше не запрещены. */
internal val EXPORT_FPS_PRESETS = listOf(2, 5, 10, 12, 15, 20, 24, 25, 30, 48, 50, 60)
