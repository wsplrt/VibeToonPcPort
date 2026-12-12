package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Кодировка лога: файл и консоль обязаны быть в UTF-8, иначе кириллица и имена слоёв PSD
 * превращаются в «╨╕╨╖ ╨║╤Н╤И╨░» и «?Обычный слой» (именно это присылали в логе).
 */
internal class VtLogEncodingTest {
    @Test
    fun cyrillicAndLayerNameSurviveUtf8RoundTrip() {
        val line = "2026-12-12 11:50:53.122 [psd] I vibetoon-render: слой «Обычный слой 64» открыт"
        val bytes = VtLog.encodeRecord(line)
        assertEquals(line + "\n", String(bytes, Charsets.UTF_8))
    }

    @Test
    fun recordIsNotEncodedWithPlatformCharset() {
        // «О» в UTF-8 — два байта (0xD0 0x9E). В CP1251/CP866 было бы по одному байту,
        // и именно из-за этого появлялись кракозябры.
        val bytes = VtLog.encodeRecord("О")
        assertTrue(bytes.size >= 3, "запись с кириллицей должна быть многобайтной в UTF-8")
        assertEquals(0xD0.toByte(), bytes[bytes.size - 3])
    }

    @Test
    fun stackTraceIsAppendedAndAlsoUtf8() {
        val bytes = VtLog.encodeRecord("кадр упал", IllegalStateException("пустой буфер"))
        val text = String(bytes, Charsets.UTF_8)
        assertTrue(text.startsWith("кадр упал\n"))
        assertTrue(text.contains("IllegalStateException"))
        assertTrue(text.contains("пустой буфер"))
    }
}
