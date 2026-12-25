package com.vibetoon.desktop

/**
 * Параметры инструмента «смоук» (Smudge) в терминах кисти студии.
 *
 * Перенос пигмента считается в нативной части (`render/SmudgePolicy.h`) по CPU-копии слоя,
 * поэтому инструмент не требует ни одного чтения слоя с GPU: `readback=0` на всём цикле
 * штриха. Здесь только значения и их санитизация — та же, что на нативной стороне.
 *
 * @param strength доля пигмента, оседающего за оттиск (0..1)
 * @param lengthPx длина переноса: дальше этого пигмент полностью истощается
 * @param spacingPx шаг оттисков; 0 — общее правило движка штриха (доля диаметра)
 * @param pressureInfluence влияние давления на силу переноса (0..1)
 */
internal data class SmudgeSettings(
    val strength: Float = 0.65f,
    val lengthPx: Float = 36f,
    val spacingPx: Float = 0f,
    val pressureInfluence: Float = 0.6f,
) {
    fun sanitized(): SmudgeSettings = SmudgeSettings(
        strength = if (strength.isFinite()) strength.coerceIn(MIN_STRENGTH, 1f) else 0.65f,
        lengthPx = if (lengthPx.isFinite()) lengthPx.coerceIn(MIN_LENGTH, MAX_LENGTH) else 36f,
        spacingPx = if (spacingPx.isFinite()) spacingPx.coerceIn(0f, MAX_SPACING) else 0f,
        pressureInfluence =
            if (pressureInfluence.isFinite()) pressureInfluence.coerceIn(0f, 1f) else 0.6f,
    )

    companion object {
        const val MIN_STRENGTH = 0.01f
        const val MIN_LENGTH = 1f
        const val MAX_LENGTH = 4096f
        const val MAX_SPACING = 128f

        /** Пресеты инструмента: «мягкий» тянет далеко, «резкий» — почти как кисть. */
        val SOFT = SmudgeSettings(strength = 0.55f, lengthPx = 64f, pressureInfluence = 0.7f)
        val SHARP = SmudgeSettings(strength = 0.85f, lengthPx = 18f, pressureInfluence = 0.4f)
    }
}
