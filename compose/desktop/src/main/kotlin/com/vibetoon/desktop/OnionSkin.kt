package com.vibetoon.desktop

import java.awt.image.BufferedImage
import kotlin.math.roundToInt

/**
 * Onion-skin compositing helpers. The previous/next frame is rendered by the working session on the
 * render worker, tinted here and alpha-blended over the live frame by RendererPreview.paintPreview.
 * No layer data is modified: onion references are display-only.
 */
internal const val ONION_PREV_TINT = 0xE0563C // warm red for the previous frame
internal const val ONION_NEXT_TINT = 0x3E8ED8 // steel blue for the next frame
internal const val ONION_ALPHA = 0.38f

/** Пресеты тинта прошлых кадров: пара «цвет, подпись» для панели настроек кальки. */
internal val ONION_PREV_TINTS = listOf(
    ONION_PREV_TINT to "Red",
    0xD8438F to "Magenta",
    0xE0A03C to "Amber",
)

/** Пресеты тинта будущих кадров: пара «цвет, подпись». */
internal val ONION_NEXT_TINTS = listOf(
    ONION_NEXT_TINT to "Blue",
    0x3EC7C0 to "Teal",
    0x59C46A to "Green",
)

/** Сколько кадров до/после показывает расширенная калька (совпадает с vt::core::kMaxOnionDistance). */
internal const val ONION_MAX_DISTANCE = 5
/** Номер слота в рендерере: 0..4 — «до», 5..9 — «после» (vt::core::kMaxOnionSlots). */
internal const val ONION_MAX_SLOTS = ONION_MAX_DISTANCE * 2
/** Затухание прозрачности по умолчанию: каждый следующий кадр вдвое бледнее. */
internal const val ONION_FALLOFF = 0.5f

/**
 * Настройки расширенной кальки: число кадров до/после, общая непрозрачность, затухание по
 * удалённости и разные тинты для прошлых и будущих кадров. Считаются на CPU и уходят в
 * D3D11-шейдер уже готовыми слот-парами (слот, смещение, альфа).
 */
internal data class OnionSkinSettings(
    val enabled: Boolean = false,
    val before: Int = 1,
    val after: Int = 1,
    val opacity: Float = ONION_ALPHA,
    val falloff: Float = ONION_FALLOFF,
    val previousTint: Int = ONION_PREV_TINT,
    val nextTint: Int = ONION_NEXT_TINT,
    val keyframesOnly: Boolean = false,
) {
    /** Настройки в допустимых пределах: их видит и рендерер, и UI. */
    val clamped: OnionSkinSettings
        get() = copy(
            before = before.coerceIn(0, ONION_MAX_DISTANCE),
            after = after.coerceIn(0, ONION_MAX_DISTANCE),
            opacity = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else ONION_ALPHA,
            falloff = if (falloff.isFinite()) falloff.coerceIn(0f, 1f) else ONION_FALLOFF,
        )

    /** Готовые слоты кальки в порядке отрисовки: сначала прошлые кадры, затем будущие. */
    val slots: List<OnionSlotPlan>
        get() = onionSlotPlan(before, after, opacity, falloff, previousTint, nextTint)
}

/** Один слот кальки: номер в рендерере, смещение в кадрах, итоговая альфа и тинт. */
internal data class OnionSlotPlan(val slot: Int, val offset: Int, val alpha: Float, val tint: Int)

/**
 * Прозрачность кальки на расстоянии [distance] (1..[ONION_MAX_DISTANCE]) от текущего кадра:
 * базовая непрозрачность, убывающая на [falloff] на каждый следующий кадр. Значения ниже
 * одного шага квантования (1/255) не рисуются — так же считает vt::core::onionSlotAlpha().
 */
internal fun onionSlotAlpha(baseAlpha: Float, distance: Int, falloff: Float): Float {
    if (distance < 1 || distance > ONION_MAX_DISTANCE) return 0f
    if (!(baseAlpha > 0f)) return 0f
    val base = baseAlpha.coerceAtMost(1f)
    val decay = falloff.coerceIn(0f, 1f)
    var alpha = base
    for (step in 1 until distance) alpha *= (1f - decay)
    return if (alpha >= 1f / 255f) alpha else 0f
}

/** Раскладка слотов кальки; совпадает с vt::core::onionSlots() из портируемого ядра. */
internal fun onionSlotPlan(
    before: Int,
    after: Int,
    baseAlpha: Float,
    falloff: Float,
    previousTint: Int = ONION_PREV_TINT,
    nextTint: Int = ONION_NEXT_TINT,
): List<OnionSlotPlan> {
    val back = before.coerceIn(0, ONION_MAX_DISTANCE)
    val forward = after.coerceIn(0, ONION_MAX_DISTANCE)
    val slots = ArrayList<OnionSlotPlan>(back + forward)
    for (distance in 1..back) {
        val alpha = onionSlotAlpha(baseAlpha, distance, falloff)
        if (alpha <= 0f) continue
        slots.add(OnionSlotPlan(distance - 1, -distance, alpha, previousTint))
    }
    for (distance in 1..forward) {
        val alpha = onionSlotAlpha(baseAlpha, distance, falloff)
        if (alpha <= 0f) continue
        slots.add(OnionSlotPlan(ONION_MAX_DISTANCE + distance - 1, distance, alpha, nextTint))
    }
    return slots
}

// Two onion images are cached at a time, so the source canvas stays small enough for a few MiB.
internal const val ONION_MAX_PIXELS = 4L * 1024 * 1024

/**
 * Returns an ARGB copy of [src] where every visible pixel is repainted with [tintRgb] and its alpha
 * scaled by [alpha]. Fully transparent pixels stay transparent, and an empty source yields an empty
 * image so callers can skip drawing it. Pixels are written non-premultiplied; [BufferedImage.setRGB]
 * premultiplies them for the ARGB_PRE buffer.
 */
internal fun tintOnionFrame(src: BufferedImage, tintRgb: Int, alpha: Float): BufferedImage {
    val strength = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 0f
    val width = src.width
    val height = src.height
    val out = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE)
    if (width <= 0 || height <= 0) return out
    val source = src.getRGB(0, 0, width, height, null, 0, width)
    val target = IntArray(source.size)
    val red = (tintRgb ushr 16) and 0xFF
    val green = (tintRgb ushr 8) and 0xFF
    val blue = tintRgb and 0xFF
    for (index in source.indices) {
        val sourceAlpha = (source[index] ushr 24) and 0xFF
        if (sourceAlpha == 0) continue
        val outAlpha = (sourceAlpha * strength).roundToInt().coerceIn(0, 255)
        if (outAlpha == 0) continue
        target[index] = (outAlpha shl 24) or (red shl 16) or (green shl 8) or blue
    }
    out.setRGB(0, 0, width, height, target, 0, width)
    return out
}

/** True when the canvas is small enough to keep two extra frame images around for onion skin. */
internal fun onionFrameFits(width: Int, height: Int): Boolean =
    width in 1..4096 && height in 1..4096 && width.toLong() * height.toLong() <= ONION_MAX_PIXELS
