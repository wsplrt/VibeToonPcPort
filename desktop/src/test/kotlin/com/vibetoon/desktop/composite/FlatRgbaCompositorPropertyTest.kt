package com.vibetoon.desktop.composite

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals

/** Small seeded cases compared to a pixel-first reference, not a PSD compatibility test. */
class FlatRgbaCompositorPropertyTest {
    @Test fun seededNormalBlendMatchesReferenceAcrossOffsetsAndVisibility() {
        val random = Random(925811)
        fun mul(a: Int, b: Int) = (a * b + 127) / 255
        repeat(1000) { case ->
            val w = random.nextInt(1, 8); val h = random.nextInt(1, 8)
            val layers = List(random.nextInt(0, 7)) {
                val lw = random.nextInt(1, 6); val lh = random.nextInt(1, 6)
                val bytes = ByteArray(lw * lh * 4)
                for (i in bytes.indices step 4) {
                    val a = random.nextInt(256); bytes[i + 3] = a.toByte()
                    for (c in 0..2) bytes[i + c] = random.nextInt(a + 1).toByte()
                }
                val x = if (random.nextInt(40) == 0) Int.MAX_VALUE else random.nextInt(-7, 8)
                val y = if (random.nextInt(40) == 0) Int.MIN_VALUE else random.nextInt(-7, 8)
                FlatRgbaCompositor.Layer(x, y, lw, lh, random.nextInt(256), random.nextBoolean(), bytes)
            }
            val expected = ByteArray(w * h * 4)
            for (y in 0 until h) for (x in 0 until w) {
                val pixel = IntArray(4)
                for (layer in layers) {
                    val lx = x.toLong() - layer.x; val ly = y.toLong() - layer.y
                    if (!layer.visible || lx < 0 || ly < 0 || lx >= layer.width || ly >= layer.height) continue
                    val src = ((ly * layer.width + lx) * 4).toInt()
                    val alpha = mul(layer.rgba[src + 3].toInt() and 255, layer.opacity)
                    for (c in 0..2)
                        pixel[c] = (mul(layer.rgba[src + c].toInt() and 255, layer.opacity) + mul(pixel[c], 255 - alpha)).coerceAtMost(255)
                    pixel[3] = (alpha + mul(pixel[3], 255 - alpha)).coerceAtMost(255)
                }
                for (c in 0..3) expected[(y * w + x) * 4 + c] = pixel[c].toByte()
            }
            assertContentEquals(expected, FlatRgbaCompositor.compose(w, h, layers), "case $case")
        }
    }
}
