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
    fun mixedEncodingLogIsDetectedAndNotAppendedTo() {
        // Первопричина «кракозябр после [warmup]»: в файл, начатый в CP1251 (или с дописанными
        // нативными строками), продолжали писать UTF-8 — файл становился нечитаемым целиком.
        val cyrillic = "открытие документа: холст=1024x768"
        val utf8 = cyrillic.toByteArray(Charsets.UTF_8)
        assertTrue(VtLog.looksLikeUtf8(utf8), "честный UTF-8 распознаётся")
        assertTrue(VtLog.looksLikeUtf8(VtLog.FILE_BOM + utf8, from = 3), "BOM (3 байта) не мешает проверке")

        val cp1251 = cyrillic.toByteArray(Charset.forName("windows-1251"))
        assertTrue(!VtLog.looksLikeUtf8(cp1251), "CP1251-байты кириллицы не являются валидным UTF-8")

        // Файл, в котором UTF-8-начало и CP1251-хвост, считается испорченным целиком:
        // лучше отложить его в prev-лог, чем дописывать дальше.
        val mixed = utf8 + "\n".toByteArray() + cp1251
        assertTrue(!VtLog.looksLikeUtf8(mixed), "смешанная кодировка — это порча, а не «частично ок»")
    }

    @Test
    fun utf8LogFileOnDiskIsRecognised() {
        val dir = java.nio.file.Files.createTempDirectory("vibetoon-log")
        try {
            val file = dir.resolve("vibetoon.log")
            java.nio.file.Files.write(file, VtLog.FILE_BOM + VtLog.encodeRecord("кадр 12: калька обновлена"))
            assertTrue(VtLog.isUtf8File(file), "наш собственный лог с BOM — валидный UTF-8")
            assertTrue(VtLog.encodeRecord("кадр 12").toList().take(2) == "к".toByteArray().toList(),
                "запись начинается с UTF-8 байтов кириллицы, а не с CP1251")

            val broken = dir.resolve("broken.log")
            java.nio.file.Files.write(broken, "кадр 12".toByteArray(Charset.forName("windows-1251")))
            assertTrue(!VtLog.isUtf8File(broken), "лог в CP1251 распознаётся как испорченный")
        } finally {
            java.nio.file.Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { java.nio.file.Files.deleteIfExists(it) }
        }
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
    fun mirrorIsUtf8OnceNativeConfirmsTheConsoleSwitch() {
        // Sprint 25: кодовую страницу консоли теперь переключает нативный слой ДО создания
        // System.err. Если он подтвердил переключение — зеркало печатается в UTF-8, как и файл,
        // поэтому строки после `[warmup]` больше не расходятся с консолью.
        val cp866 = Charset.forName("IBM866")
        assertEquals(Charsets.UTF_8, VtLog.mirrorCharset(utf8Console = true, console = cp866))
        assertEquals(cp866, VtLog.mirrorCharset(utf8Console = false, console = cp866))
        // Консоли нет вовсе (вывод перенаправлен в файл) — UTF-8 тоже верен.
        assertEquals(Charsets.UTF_8, VtLog.mirrorCharset(utf8Console = true, console = Charsets.UTF_8))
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
