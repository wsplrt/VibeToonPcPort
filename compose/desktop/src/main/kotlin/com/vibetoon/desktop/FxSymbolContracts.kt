package com.vibetoon.desktop

/**
 * Спринт 30, P1: контракты следующего блока паритета — эффекты (FX) и символы.
 *
 * Здесь намеренно **нет UI и нет рендера**: сначала фиксируются структуры и чистые правила,
 * чтобы панель эффектов и библиотека символов появились поверх уже проверенных контрактов, а
 * стабильность рендера не зависела от нового кода. Канон — мобильный VibeToon
 * (`domain/anim/EffectSpec.kt`, `domain/anim/SymbolRef.kt`): эффект — запись стека с типом,
 * прозрачностью и радиусом; символ — ссылка на диапазон кадров с признаком цикла.
 */

/** Тип эффекта слоя. Значения зафиксированы: они попадут в файл проекта. */
internal enum class FxKind(val code: Int, val label: String) {
    GLOW(1, "Свечение"),
    BLUR(2, "Размытие"),
    COLOR_OVERLAY(3, "Цветовой слой"),
    TONE(4, "Тон"),
    ;

    companion object {
        fun fromCode(code: Int): FxKind? = entries.firstOrNull { it.code == code }
    }
}

/** Один эффект в стеке слоя. */
internal data class FxLayerSpec(
    val id: Int,
    val name: String,
    val kind: FxKind,
    val enabled: Boolean = true,
    val opacity: Float = 1f,
    val radiusPx: Float = 0f,
    val colorArgb: Int = 0,
)

/** Ссылка на символ: диапазон кадров и зацикленность (канон `SymbolRef`). */
internal data class SymbolSpec(
    val id: Int,
    val name: String,
    val startFrame: Int,
    val lengthFrames: Int,
    val loop: Boolean = true,
) {
    val frames: IntRange get() = startFrame until (startFrame + lengthFrames.coerceAtLeast(1))

    fun frameAt(offset: Int): Int {
        val length = lengthFrames.coerceAtLeast(1)
        if (!loop) return (startFrame + offset).coerceAtMost(startFrame + length - 1)
        val wrapped = ((offset % length) + length) % length
        return startFrame + wrapped
    }
}

internal object FxStackPolicy {

    /** Сколько эффектов вообще держим: больше — уже не «быстрый» превью-стек. */
    const val MAX_STACK = 8

    /**
     * Нормализация стека: порядок сохраняется, невалидные (неизвестный тип/отрицательный id)
     * отбрасываются, значения зажимаются в допустимые границы. Один и тот же вход всегда даёт
     * один и тот же выход — это позволяет сравнивать состояние побайтово, как в `EditHistory`.
     */
    fun normalize(stack: List<FxLayerSpec>): List<FxLayerSpec> = stack
        .filter { it.id >= 0 }
        .take(MAX_STACK)
        .map {
            it.copy(
                opacity = it.opacity.coerceIn(0f, 1f),
                radiusPx = it.radiusPx.coerceIn(0f, MAX_RADIUS_PX),
            )
        }

    /** Включённые эффекты в порядке применения — то, что реально пойдёт в рендер. */
    fun active(stack: List<FxLayerSpec>): List<FxLayerSpec> =
        normalize(stack).filter { it.enabled && it.opacity > 0f }

    /** Суммарная «стоимость» стека 0..1 — по ней UI решает, показывать ли предупреждение. */
    fun cost(stack: List<FxLayerSpec>): Float {
        if (stack.isEmpty()) return 0f
        val total = active(stack).sumOf { (it.opacity * (1f + it.radiusPx / MAX_RADIUS_PX)).toDouble() }
        return (total / MAX_STACK).coerceIn(0.0, 1.0).toFloat()
    }

    const val MAX_RADIUS_PX = 128f
}

internal object SymbolLibraryPolicy {

    /**
     * Кадр символа для [offset] от начала размещения: цикл заворачивает, «один раз» упирается
     * в последний кадр. Та же арифметика, что у мобильного `SymbolRef.frameAt`.
     */
    fun frameFor(symbol: SymbolSpec, offset: Int): Int = symbol.frameAt(offset)

    /** Символы, чьи диапазоны пересекаются с [frame] — для подсветки на дорожке. */
    fun covering(symbols: List<SymbolSpec>, frame: Int): List<SymbolSpec> =
        symbols.filter { frame in it.frames }

    /** Следующий свободный id: id не переиспользуются после удаления. */
    fun nextId(symbols: List<SymbolSpec>): Int = (symbols.maxOfOrNull { it.id } ?: 0) + 1

    fun isValid(symbol: SymbolSpec): Boolean =
        symbol.id >= 0 && symbol.lengthFrames >= 1 && symbol.startFrame >= 0 && symbol.name.isNotBlank()
}
