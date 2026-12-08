package com.vibetoon.desktop

import java.awt.Color as AwtColor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pure HSV / RGB / HEX color model and curated Krita-style studio swatch palette. */
internal data class StudioColor(
    val hue: Float,        // 0..360
    val saturation: Float, // 0..1
    val value: Float,      // 0..1
) {
    val rgb: Triple<Int, Int, Int>
        get() = hsvToRgb(hue, saturation, value)

    val red: Int get() = rgb.first
    val green: Int get() = rgb.second
    val blue: Int get() = rgb.third

    val redFloat: Float get() = red / 255f
    val greenFloat: Float get() = green / 255f
    val blueFloat: Float get() = blue / 255f

    val argbInt: Int get() = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue

    fun toHex(withHash: Boolean = true): String {
        val hex = "%02X%02X%02X".format(red, green, blue)
        return if (withHash) "#$hex" else hex
    }

    fun toAwtColor(): AwtColor = AwtColor(red, green, blue)

    /**
     * HSV has no hue for achromatic colours (grey, white, black), so any RGB round trip would report
     * 0° (red) and snap the picker there. Keep the previously selected hue instead, so dragging
     * saturation/value to zero and back does not change the chosen hue.
     */
    fun withHueFallback(previousHue: Float): StudioColor =
        if (saturation <= ACHROMATIC_SATURATION) copy(hue = previousHue.coerceIn(0f, 360f)) else this

    companion object {
        /** Below this saturation a colour carries no meaningful hue. */
        const val ACHROMATIC_SATURATION = 1e-4f

        val DEFAULT_INK = fromRgb(24, 24, 28)
        val DEFAULT_ACCENT = fromRgb(230, 52, 52)

        fun fromRgb(r: Int, g: Int, b: Int): StudioColor {
            val cr = r.coerceIn(0, 255) / 255f
            val cg = g.coerceIn(0, 255) / 255f
            val cb = b.coerceIn(0, 255) / 255f
            val maxC = max(cr, max(cg, cb))
            val minC = min(cr, min(cg, cb))
            val delta = maxC - minC
            val h = when {
                delta <= 1e-5f -> 0f
                maxC == cr -> 60f * (((cg - cb) / delta) % 6f)
                maxC == cg -> 60f * (((cb - cr) / delta) + 2f)
                else -> 60f * (((cr - cg) / delta) + 4f)
            }.let { if (it < 0f) it + 360f else it }
            val s = if (maxC <= 1e-5f) 0f else (delta / maxC).coerceIn(0f, 1f)
            return StudioColor(h.coerceIn(0f, 360f), s, maxC.coerceIn(0f, 1f))
        }

        /**
         * Converts an ARGB colour, keeping [previousHue] when the result is achromatic. Used by the
         * eyedropper, the swatches and the hex field so a grey sample never resets the chosen hue.
         */
        fun fromArgb(argb: Int, previousHue: Float = 0f): StudioColor = fromRgb(
            (argb ushr 16) and 255,
            (argb ushr 8) and 255,
            argb and 255,
        ).withHueFallback(previousHue)

        fun parseHex(input: String): StudioColor? {
            val cleaned = input.trim().removePrefix("#")
            return when (cleaned.length) {
                3 -> {
                    val v = cleaned.toIntOrNull(16) ?: return null
                    val r = ((v ushr 8) and 0xF) * 17
                    val g = ((v ushr 4) and 0xF) * 17
                    val b = (v and 0xF) * 17
                    fromRgb(r, g, b)
                }
                6 -> {
                    val v = cleaned.toIntOrNull(16) ?: return null
                    fromRgb((v ushr 16) and 255, (v ushr 8) and 255, v and 255)
                }
                else -> null
            }
        }

        fun hsvToRgb(h: Float, s: Float, v: Float): Triple<Int, Int, Int> {
            val hh = (((h % 360f) + 360f) % 360f)
            val ss = s.coerceIn(0f, 1f)
            val vv = v.coerceIn(0f, 1f)
            val c = vv * ss
            val x = c * (1f - abs((hh / 60f) % 2f - 1f))
            val m = vv - c
            val (r1, g1, b1) = when {
                hh < 60f -> Triple(c, x, 0f)
                hh < 120f -> Triple(x, c, 0f)
                hh < 180f -> Triple(0f, c, x)
                hh < 240f -> Triple(0f, x, c)
                hh < 300f -> Triple(x, 0f, c)
                else -> Triple(c, 0f, x)
            }
            return Triple(
                ((r1 + m) * 255f).roundToInt().coerceIn(0, 255),
                ((g1 + m) * 255f).roundToInt().coerceIn(0, 255),
                ((b1 + m) * 255f).roundToInt().coerceIn(0, 255),
            )
        }

        /** Krita-inspired Default studio palette (grayscale ramp + warm/cool tonal rows). */
        val DEFAULT_SWATCHES: List<Pair<String, Int>> = listOf(
            // Row 1: Grayscale ramp
            "White" to 0xFFFFFF, "Gray 90" to 0xE6E6E6, "Gray 78" to 0xC8C8C8, "Gray 65" to 0xA6A6A6,
            "Gray 52" to 0x858585, "Gray 40" to 0x666666, "Gray 28" to 0x474747, "Gray 18" to 0x2E2E2E,
            "Charcoal" to 0x1A1A1A, "Black" to 0x000000,
            // Row 2: Reds & Oranges
            "Crimson" to 0x8F1D21, "Scarlet" to 0xD7262E, "Coral" to 0xF25C54, "Apricot" to 0xF7B267,
            "Amber" to 0xF48C06, "Tangerine" to 0xE85D04, "Rust" to 0x9D4EDD, "Plum" to 0x5A189A,
            "Magenta" to 0xE01E84, "Rose" to 0xFF70A6,
            // Row 3: Yellows & Greens
            "Lemon" to 0xFFF36D, "Gold" to 0xFFD166, "Sand" to 0xE9C46A, "Lime" to 0x80ED99,
            "Emerald" to 0x2EC4B6, "Forest" to 0x2A9D8F, "Moss" to 0x4F772D, "Olive" to 0x606C38,
            "Mint" to 0xA8DADC, "Seafoam" to 0x52B788,
            // Row 4: Cyans, Blues & Skin/Earth tones
            "Sky" to 0x4CC9F0, "Cerulean" to 0x0096C7, "Cobalt" to 0x0077B6, "Navy" to 0x1D3557,
            "Indigo" to 0x3A0CA3, "Lavender" to 0xB8B8FF, "Peach" to 0xFFD6BA, "Warm Skin" to 0xE6A17E,
            "Sienna" to 0x9C6644, "Umber" to 0x582F0E,
        )
    }
}
