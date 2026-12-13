package com.vibetoon.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** `.vtbrush`: сериализация, десериализация, валидация и понятные ошибки. */
internal class BrushPresetTest {
    private val sample = BrushPreset(
        name = "G-pen",
        tool = StudioTool.BRUSH,
        diameter = 12.5f,
        opacity = 0.85f,
        hardness = 0.7f,
        spacing = 0.1f,
        stabilizer = true,
        stabilizerStrength = 0.5f,
        interpolation = StrokeInterpolation.SOFT,
        taper = StrokeTaper(enabled = true, entryLength = 14f, exitLength = 22f, strength = 0.6f),
        pressureSize = 0.6f,
        pressureOpacity = 0.3f,
        tiltSize = 0.15f,
    )

    @Test
    fun roundTripKeepsEveryField() {
        val text = BrushPresetFormat.encode(sample)
        assertTrue(text.startsWith("vtbrush 1"), "заголовок формата обязателен")
        val decoded = BrushPresetFormat.decode(text)
        assertTrue(decoded is BrushPresetResult.Ok, "валидный пресет должен читаться")
        assertEquals(sample.sanitized(), (decoded as BrushPresetResult.Ok).preset)
    }

    @Test
    fun defaultsAreFilledForMissingKeys() {
        val text = "vtbrush 1\nname=Mini\n"
        val decoded = BrushPresetFormat.decode(text)
        assertTrue(decoded is BrushPresetResult.Ok)
        val preset = (decoded as BrushPresetResult.Ok).preset
        assertEquals("Mini", preset.name)
        assertEquals(BrushPreset().diameter, preset.diameter)
        assertEquals(StrokeInterpolation.SOFT, preset.interpolation)
        assertTrue(preset.taper.enabled)
    }

    @Test
    fun unknownKeysAreIgnoredForForwardCompatibility() {
        val text = BrushPresetFormat.encode(sample) + "future_option=42\n"
        val decoded = BrushPresetFormat.decode(text)
        assertTrue(decoded is BrushPresetResult.Ok)
        assertEquals(sample.sanitized(), (decoded as BrushPresetResult.Ok).preset)
    }

    @Test
    fun outOfRangeValuesAreClampedWithWarnings() {
        val text = "vtbrush 1\nname=Wild\ndiameter=5000\nopacity=-3\nhardness=7\n"
        val decoded = BrushPresetFormat.decode(text)
        assertTrue(decoded is BrushPresetResult.Ok)
        val result = decoded as BrushPresetResult.Ok
        assertEquals(MAX_BRUSH_DIAMETER, result.preset.diameter)
        assertEquals(BrushPreset.MIN_OPACITY, result.preset.opacity)
        assertEquals(1f, result.preset.hardness)
    }

    @Test
    fun brokenNumbersFallBackWithWarning() {
        val text = "vtbrush 1\nname=Broken\ndiameter=abc\n"
        val decoded = BrushPresetFormat.decode(text)
        assertTrue(decoded is BrushPresetResult.Ok)
        val result = decoded as BrushPresetResult.Ok
        assertEquals(18f, result.preset.diameter)
        assertTrue(result.warnings.any { it.contains("diameter") }, "предупреждение должно называть поле")
    }

    @Test
    fun errorsAreUnderstandable() {
        fun message(text: String): String = when (val result = BrushPresetFormat.decode(text)) {
            is BrushPresetResult.Error -> result.message
            is BrushPresetResult.Ok -> fail("ожидалась ошибка для: $text")
        }
        assertTrue(message("") .contains("пуст"), message(""))
        assertTrue(message("hello\n").contains("не пресет"), message("hello"))
        assertTrue(message("vtbrush 99\n").contains("новее"), message("vtbrush 99"))
        assertTrue(message("vtbrush 1\ntool=airbrush").contains("инструмент"), "неизвестный инструмент")
        assertTrue(message("vtbrush 1\ninterpolation=cubic").contains("интерполяция"), "неизвестная интерполяция")
        assertTrue(message("vtbrush 1\nname Broken").contains("="), "строка без =")
    }

    @Test
    fun filesRoundTripThroughDisk() {
        val dir = Files.createTempDirectory("vtbrush")
        try {
            val path = dir.resolve("preset.vtbrush")
            assertTrue(BrushPresetFormat.write(path, sample) is BrushPresetResult.Ok)
            val restored = BrushPresetFormat.read(path)
            assertTrue(restored is BrushPresetResult.Ok)
            assertEquals(sample.sanitized(), (restored as BrushPresetResult.Ok).preset)

            val missing = BrushPresetFormat.read(dir.resolve("nope.vtbrush"))
            assertTrue(missing is BrushPresetResult.Error)
            assertTrue((missing as BrushPresetResult.Error).message.contains("не найден"))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun fileNameIsSafeForDisk() {
        val name = BrushPresetFormat.fileNameFor(BrushPreset(name = "My/Brush: v2?"))
        assertTrue(name.endsWith(".vtbrush"))
        assertTrue(name.none { it == '/' || it == ':' || it == '?' }, name)
    }

    @Test
    fun compactCodecRoundTripsThroughQuantization() {
        val text = BrushPresetCodec.encodeCompact(sample)
        assertTrue(text.startsWith("vtbrush1:"), text)
        assertTrue(text.length < 160, "компактная строка должна влезать в QR: ${text.length} байт")
        val decoded = BrushPresetCodec.decodeCompact(text)
        assertTrue(decoded is BrushPresetResult.Ok, "компактный пресет должен читаться")
        assertEquals(sample.quantized(), (decoded as BrushPresetResult.Ok).preset)
    }

    @Test
    fun compactCodecRejectsForeignText() {
        val decoded = BrushPresetCodec.decodeCompact("https://example.com/brush")
        assertTrue(decoded is BrushPresetResult.Error)
        assertTrue((decoded as BrushPresetResult.Error).message.contains("префикс"))
    }

    /** Блокнот сохраняет UTF-8 с BOM и CRLF: такой файл обязан открываться. */
    @Test
    fun presetSavedWithBomAndCrLfIsAccepted() {
        val body = BrushPresetFormat.encode(sample).replace("\n", "\r\n")
        val decoded = BrushPresetFormat.decode("\uFEFF" + body)
        assertTrue(decoded is BrushPresetResult.Ok, "пресет с BOM: $decoded")
        assertEquals(sample.sanitized(), (decoded as BrushPresetResult.Ok).preset)
    }

    /** Запись атомарная: временного файла не остаётся, перезапись сохраняет новый пресет. */
    @Test
    fun writeIsAtomicAndLeavesNoTempFile() {
        val dir = Files.createTempDirectory("vtbrush-atomic")
        try {
            val file = dir.resolve("pen.vtbrush")
            assertTrue(BrushPresetFormat.write(file, sample) is BrushPresetResult.Ok)
            assertTrue(
                Files.list(dir).use { stream -> stream.noneMatch { it.fileName.toString().endsWith(".tmp") } },
                "временный файл должен исчезнуть",
            )
            assertTrue(BrushPresetFormat.write(file, sample.copy(name = "G-pen 2")) is BrushPresetResult.Ok)
            val reread = BrushPresetFormat.read(file)
            assertTrue(reread is BrushPresetResult.Ok)
            assertEquals("G-pen 2", (reread as BrushPresetResult.Ok).preset.name)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    /** Имена устройств Win32 запрещены даже с расширением: `CON.vtbrush` создать нельзя. */
    @Test
    fun fileNameAvoidsWindowsDeviceNames() {
        assertEquals("CON_.vtbrush", BrushPresetFormat.fileNameFor(BrushPreset(name = "CON")))
        assertEquals("nul_.vtbrush", BrushPresetFormat.fileNameFor(BrushPreset(name = "nul")))
        assertEquals("com7_.vtbrush", BrushPresetFormat.fileNameFor(BrushPreset(name = "com7")))
        assertEquals("brush.vtbrush", BrushPresetFormat.fileNameFor(BrushPreset(name = "   ")))
        assertEquals("Ink_pen.vtbrush", BrushPresetFormat.fileNameFor(BrushPreset(name = "Ink pen")))
        assertTrue(BrushPresetFormat.fileNameFor(BrushPreset(name = "y".repeat(80))).length <= 48)
        assertTrue(BrushPresetFormat.isWindowsDeviceName("LPT1"), "LPT1 — устройство")
        assertTrue(!BrushPresetFormat.isWindowsDeviceName("COM10"), "COM10 — обычное имя")
    }
}
