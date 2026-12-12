package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * QR-код пресетов: структура (RS-синдромы, служебные поля), полный цикл
 * пресет → компактная строка → QR → картинка → декод → `.vtbrush` и обработка ошибок.
 */
internal class QrCodecTest {
    private fun matrixOf(text: String): QrMatrix = when (val result = QrEncoder.encodeText(text)) {
        is QrEncodeResult.Ok -> result.matrix
        is QrEncodeResult.Error -> fail("QR не собрался: ${result.message}")
    }

    @Test
    fun versionGrowsWithPayload() {
        val cases = mapOf(
            "hi" to 1,
            "vtbrush1:d=18;o=100" to 2,
            "x".repeat(60) to 4,
            "y".repeat(150) to 8,
            "z".repeat(210) to 10,
        )
        for ((payload, expectedVersion) in cases) {
            val matrix = matrixOf(payload)
            assertEquals(expectedVersion, matrix.version, "версия для ${payload.length} байт")
            assertEquals(17 + 4 * expectedVersion, matrix.size)
        }
    }

    @Test
    fun payloadRoundTripsThroughMatrix() {
        val payloads = listOf("hi", "vtbrush1:n=Ink,d=180", "q".repeat(120), "w".repeat(200))
        for (payload in payloads) {
            val matrix = matrixOf(payload)
            val decoded = QrDecoder.decode(matrix)
            assertTrue(decoded is QrDecodeResult.Ok, "декод $payload: $decoded")
            assertEquals(payload, String((decoded as QrDecodeResult.Ok).payload, Charsets.UTF_8))
        }
    }

    @Test
    fun errorCorrectionBlockIsValid() {
        // Синдромы служебного блока Рида–Соломона должны быть нулевыми: иначе QR нечитаем сканером.
        val data = intArrayOf(32, 91, 11, 120, 209, 114, 220, 77, 67, 64, 236, 17, 236, 17, 236, 17)
        val ecc = QrImageSamples.remainder(data, 10)
        val syndromes = QrImageSamples.syndromes(data + ecc, 10)
        assertTrue(syndromes.all { it == 0 }, "ненулевые синдромы: ${syndromes.toList()}")
    }

    @Test
    fun formatBitsMatchSpecification() {
        // Уровень M, маска 0 — 101010000010010 (0x5412).
        assertEquals(0x5412, QrEncoder.formatBits(0))
        // Уровень M, маска 1 — 101000100100101 (0x5125).
        assertEquals(0x5125, QrEncoder.formatBits(1))
        // Версия 7: 000111110010010100.
        assertEquals(0x07C94, QrEncoder.versionBits(7))
    }

    @Test
    fun oversizedPayloadIsReported() {
        val result = QrEncoder.encodeText("x".repeat(QrEncoder.maxPayloadBytes + 1))
        assertTrue(result is QrEncodeResult.Error)
        assertTrue((result as QrEncodeResult.Error).message.contains("слишком велик"))
    }

    @Test
    fun imageRoundTripReadsBackTheSamePayload() {
        val payload = "vtbrush1:n=G-pen,t=b,d=125,o=85,h=70,s=10,st=1,ss=50,i=s,te=1,tl=140,tx=220,ts=60,ps=60,po=30,ti=15"
        val matrix = matrixOf(payload)
        val bitmap = matrix.toBitmap(scale = 5, quietZone = 4)
        val decoded = QrImage.sample(bitmap)
        assertTrue(
            decoded is QrDecodeResult.Ok,
            "image read failed: " + (decoded as? QrDecodeResult.Error)?.message,
        )
        assertEquals(payload, String((decoded as QrDecodeResult.Ok).payload, Charsets.UTF_8))
    }

    @Test
    fun fullBrushCyclePresetToBrushFile() {
        val preset = BrushPreset(
            name = "QR pen",
            diameter = 22f,
            opacity = 0.9f,
            hardness = 0.75f,
            interpolation = StrokeInterpolation.STRONG,
            taper = StrokeTaper(enabled = true, entryLength = 16f, exitLength = 24f, strength = 0.65f),
            pressureSize = 0.5f,
            pressureOpacity = 0.4f,
            tiltSize = 0.2f,
        ).quantized()

        // Пресет → компактная строка → QR → картинка → обратно в пресет.
        val compact = BrushPresetCodec.encodeCompact(preset)
        val matrix = when (val encoded = BrushPresetCodec.encodeQr(preset)) {
            is QrEncodeResult.Ok -> encoded.matrix
            is QrEncodeResult.Error -> fail("QR пресета не собрался: ${encoded.message}")
        }
        val fromMatrix = BrushPresetCodec.decodeQr(matrix)
        assertTrue(fromMatrix is BrushPresetResult.Ok, "QR пресета должен читаться: $fromMatrix")
        assertEquals(preset, (fromMatrix as BrushPresetResult.Ok).preset)

        val bitmap = matrix.toBitmap(scale = 4)
        val fromImage = BrushPresetCodec.decodeQr(bitmap)
        assertTrue(
            fromImage is BrushPresetResult.Ok,
            "image read failed: " + (fromImage as? BrushPresetResult.Error)?.message,
        )
        assertEquals(preset, (fromImage as BrushPresetResult.Ok).preset)

        // И финальная сверка с файлом .vtbrush.
        val text = BrushPresetFormat.encode((fromImage as BrushPresetResult.Ok).preset)
        val fromFile = BrushPresetFormat.decode(text)
        assertTrue(fromFile is BrushPresetResult.Ok)
        assertEquals(preset, (fromFile as BrushPresetResult.Ok).preset)
        assertEquals(compact, BrushPresetCodec.encodeCompact((fromFile as BrushPresetResult.Ok).preset))
    }

    /**
     * Компактная строка — это ровно `quantizedForShare`: диаметр хранится в десятых долях,
     * имя влезает в бюджет `n=`, а разделители полей экранированы. Раньше компакт резал
     * диаметр до десятых, а `quantized()` округлял до сотых, поэтому пресет «менялся» после
     * шаринга, а запятая в имени тихо превращалась в пробел.
     */
    @Test
    fun compactStringMatchesShareQuantization() {
        val preset = BrushPreset(
            name = "Ink, pen=2;",
            diameter = 18.27f,
            spacing = 0.137f,
            taper = StrokeTaper(enabled = true, entryLength = 18.44f, exitLength = 26.26f, strength = 0.712f),
        )
        val compact = BrushPresetCodec.encodeCompact(preset)
        assertTrue(compact.length < 128, "компактная строка остаётся короткой: ${compact.length}")
        val decoded = BrushPresetCodec.decodeCompact(compact)
        assertTrue(decoded is BrushPresetResult.Ok, "компакт не прочитался: $decoded")
        assertEquals(preset.quantizedForShare(), (decoded as BrushPresetResult.Ok).preset)
        assertEquals(18.3f, decoded.preset.diameter)
    }

    /** Длинное имя обрезается один раз и одинаково с обеих сторон, а не «при декоде». */
    @Test
    fun longNameIsTruncatedConsistently() {
        val long = BrushPreset(name = "Очень длинное имя кисти для QR-шаринга", diameter = 20f)
        val decoded = BrushPresetCodec.decodeCompact(BrushPresetCodec.encodeCompact(long))
        assertTrue(decoded is BrushPresetResult.Ok)
        val preset = (decoded as BrushPresetResult.Ok).preset
        assertTrue(preset.name.length <= BrushPreset.MAX_QR_NAME, "имя в бюджете QR: ${preset.name.length}")
        assertTrue(preset.name.length < long.name.length, "длинное имя должно обрезаться")
        assertEquals(long.quantizedForShare().name, preset.name)
        assertEquals(long.quantizedForShare(), preset)
    }

    /** BOM перед префиксом (строка пресета скопирована из чата) не должен ломать импорт. */
    @Test
    fun compactStringWithBomIsAccepted() {
        val preset = BrushPreset(name = "BOM pen", diameter = 20f)
        val decoded = BrushPresetCodec.decodeCompact("\uFEFF" + BrushPresetCodec.encodeCompact(preset))
        assertTrue(decoded is BrushPresetResult.Ok, "$decoded")
        assertEquals(preset.quantizedForShare(), (decoded as BrushPresetResult.Ok).preset)
    }

    @Test
    fun finderPatternsIdentifyTheVersion() {
        val matrix = matrixOf("x".repeat(120))   // версия 7
        assertTrue(QrDecoder.hasFinderPatterns(matrix), "настоящий символ обязан иметь три узора")

        // Подсетка того же символа (меньшая «версия») не должна выдавать себя за другой код:
        // правый верхний и левый нижний узоры там отсутствуют.
        val small = 25
        val cells = BooleanArray(small * small)
        for (row in 0 until small) {
            for (col in 0 until small) cells[row * small + col] = matrix.isDark(row, col)
        }
        assertTrue(!QrDecoder.hasFinderPatterns(QrMatrix(2, small, cells)), "подсетка не должна проходить проверку")
    }

    @Test
    fun qrSurvivesPngRoundTrip() {
        val preset = BrushPreset(name = "PNG pen", diameter = 26f, interpolation = StrokeInterpolation.SOFT).quantized()
        val dir = java.nio.file.Files.createTempDirectory("qr-png")
        try {
            val path = dir.resolve("qr.png")
            val written = QrPng.writePresetQr(preset, path)
            assertTrue(written == null, "PNG должен записаться: $written")
            assertTrue(java.nio.file.Files.size(path) > 0)
            val loaded = QrPng.readPreset(path)
            assertTrue(
                loaded is BrushPresetResult.Ok,
                "png read failed: " + (loaded as? BrushPresetResult.Error)?.message,
            )
            assertEquals(preset, (loaded as BrushPresetResult.Ok).preset)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun missingPngIsReported() {
        val result = QrPng.readPreset(java.nio.file.Path.of("/nonexistent/brush-qr.png"))
        assertTrue(result is BrushPresetResult.Error)
        assertTrue((result as BrushPresetResult.Error).message.contains("картинку"))
    }

    @Test
    fun blankImageIsRejectedWithMessage() {
        val blank = QrBitmap(40, 40, IntArray(40 * 40) { -0x1 })
        val result = QrImage.sample(blank)
        assertTrue(result is QrDecodeResult.Error)
        assertTrue((result as QrDecodeResult.Error).message.contains("нет тёмных модулей"))
    }
}

/** Мостик к внутренним функциям коррекции: тесты не должны дублировать арифметику GF(256). */
internal object QrImageSamples {
    fun remainder(data: IntArray, eccLength: Int): IntArray = QrEncoder.eccRemainder(data, eccLength)

    fun syndromes(codeword: IntArray, eccLength: Int): IntArray = QrEncoder.eccSyndromes(codeword, eccLength)
}
