package com.vibetoon.desktop

import java.nio.charset.Charset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Кодировка лога: **файл** обязан быть строго UTF-8 (иначе кириллица и имена слоёв PSD
 * превращаются в «?Обычный слой»), а консоль — в кодировке самой консоли (иначе кириллица
 * выглядит как «╨╕╨╖ ╨║╤Н╤И╨░», а тире — как «тАФ»). Обе части проверяются ниже.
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

/**
 * Консоль Windows: раньше сюда принудительно ставился UTF-8, и CP866-консоль показывала
 * «╨╖╨░╨┐╨╕╤Б╨░╨╜», а длинное тире — «тАФ». Файл при этом был правильным, поэтому баг
 * выглядел «странно»: часть лога читается, часть — нет. Тесты ниже фиксируют правило:
 * файл — всегда UTF-8 (+BOM), консоль — в её собственной кодировке.
 */
internal class VtLogConsoleEncodingTest {
    private val cp866: Charset = Charset.forName("IBM866")

    @Test
    fun cyrillicSurvivesConsoleEncodingWithoutMojibake() {
        val line = "2026-12-07 21:14:02.417 [render] I vibetoon-render: слой «Обычный слой» открыт"
        val console = VtLog.consoleLine(line, cp866)
        val roundTrip = String(console.toByteArray(cp866), cp866)
        assertTrue(roundTrip.contains("слой"), "кириллица должна кодироваться в CP866 без потерь")
        assertTrue(roundTrip.contains("\"Обычный слой\""), "кавычки-ёлочки заменяются на ASCII-кавычки")
    }

    @Test
    fun emDashBecomesAsciiDashInsteadOfTaF() {
        // «тАФ» — это байты UTF-8 (E2 80 94), показанные в CP866. В консоль тире должно
        // уходить как обычный дефис: так строка читается на любой кодовой странице.
        assertEquals("кадр упал - повтор", VtLog.consoleLine("кадр упал — повтор", cp866))
        assertTrue(!VtLog.consoleLine("—", cp866).contains('\u2014'))
    }

    @Test
    fun unimplementableCharactersBecomeQuestionMarks() {
        val ascii = Charset.forName("US-ASCII")
        val line = "слойヲ"
        val console = VtLog.consoleLine(line, ascii)
        assertEquals("?????", console, "в ASCII-консоли каждый непереводимый символ — «?»")
    }

    @Test
    fun consoleCharsetIsUsable() {
        val charset = VtLog.consoleCharset()
        assertTrue(charset.canEncode(), "кодировка консоли должна поддерживать вывод")
    }

    @Test
    fun fileStartsWithUtf8BomSoWindowsToolsDetectIt() {
        assertEquals(3, VtLog.FILE_BOM.size)
        assertEquals(0xEF, VtLog.FILE_BOM[0].toInt() and 0xFF)
        assertEquals(0xBB, VtLog.FILE_BOM[1].toInt() and 0xFF)
        assertEquals(0xBF, VtLog.FILE_BOM[2].toInt() and 0xFF)
        // BOM — только заголовок файла: сами записи остаются чистыми (их проверяют выше).
        assertEquals("I", String(VtLog.encodeRecord("I"), Charsets.UTF_8).first().toString())
    }
}
