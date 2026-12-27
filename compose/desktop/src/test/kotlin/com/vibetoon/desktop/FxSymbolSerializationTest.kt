package com.vibetoon.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Спринт 31: сериализация эффектов и символов в sidecar проекта.
 *
 * Требование — обратная совместимость: файл версии 1 (sprint 26) и версии 2 (sprint 27) обязан
 * читаться как раньше, а состояние без эффектов/символов обязано писаться прежней версией,
 * чтобы старые сборки не отвергали проект.
 */
internal class FxSymbolSerializationTest {

    private fun versionOf(bytes: ByteArray): Int {
        fun byte(i: Int) = bytes[i].toInt() and 0xFF
        return (byte(4) shl 24) or (byte(5) shl 16) or (byte(6) shl 8) or byte(7)
    }

    @Test
    fun fxAndSymbolsRoundTripThroughCodec() {
        val settings = TimelineSettings()
        val fx = listOf(
            FxLayerSpec(1, "Свечение", FxKind.GLOW, enabled = true, opacity = 0.6f, radiusPx = 24f, colorArgb = 0x40FFFFFF),
            FxLayerSpec(2, "Blur", FxKind.BLUR, enabled = false, opacity = 1f, radiusPx = 8f),
        )
        val symbols = listOf(
            SymbolSpec(1, "walk", startFrame = 4, lengthFrames = 6, loop = true),
            SymbolSpec(2, "boom", startFrame = 20, lengthFrames = 3, loop = false),
        )
        val bytes = TimelineSettingsCodec.encode(settings, EditPayloads.EMPTY, fx, symbols)
        assertEquals(3, versionOf(bytes), "эффекты и символы пишутся версией 3")
        val file = TimelineSettingsCodec.decodeFile(bytes)
        assertEquals(fx.map { it.id to it.kind }, file.fx.map { it.id to it.kind })
        assertEquals(0.6f, file.fx[0].opacity)
        assertEquals(24f, file.fx[0].radiusPx)
        assertEquals(0x40FFFFFF, file.fx[0].colorArgb)
        assertEquals(false, file.fx[1].enabled)
        assertEquals(symbols, file.symbols)
        // Настройки и ключи не пострадали.
        assertEquals(settings.mode, file.settings.mode)
    }

    @Test
    fun legacyFilesStillOpenWithEmptyFxAndSymbols() {
        // Версия 1 — как писал sprint 26: без данных правок и без новых списков.
        val legacy = TimelineSettingsCodec.encode(TimelineSettings(), EditPayloads.EMPTY)
        assertEquals(1, versionOf(legacy))
        val legacyFile = TimelineSettingsCodec.decodeFile(legacy)
        assertTrue(legacyFile.fx.isEmpty() && legacyFile.symbols.isEmpty())
        // Версия 2 — sprint 27: ключи есть, списков ещё нет.
        val v2 = TimelineSettingsCodec.encode(
            TimelineSettings(),
            EditPayloads.EMPTY.withTransform(0, TransformState(translateX = 5f)),
        )
        assertEquals(2, versionOf(v2))
        val v2File = TimelineSettingsCodec.decodeFile(v2)
        assertEquals(5f, v2File.payloads.transformAt(0)?.translateX)
        assertTrue(v2File.fx.isEmpty() && v2File.symbols.isEmpty())
    }

    @Test
    fun emptyListsKeepOldFileFormat() {
        // Один и тот же вход должен давать байт в байт прежний файл — иначе старые сборки
        // перестанут читать проекты, где эффектов нет.
        val withoutNew = TimelineSettingsCodec.encode(TimelineSettings(), EditPayloads.EMPTY)
        val withEmpty = TimelineSettingsCodec.encode(TimelineSettings(), EditPayloads.EMPTY, emptyList(), emptyList())
        assertEquals(withoutNew.toList(), withEmpty.toList())
        assertEquals(1, versionOf(withEmpty))
    }

    @Test
    fun invalidEntriesAreDroppedOnWriteAndRead() {
        val fx = listOf(
            FxLayerSpec(1, "ok", FxKind.GLOW, opacity = 5f, radiusPx = 10_000f),
            FxLayerSpec(-7, "bad", FxKind.BLUR),
        )
        val symbols = listOf(
            SymbolSpec(1, "ok", startFrame = 0, lengthFrames = 4),
            SymbolSpec(2, " ", startFrame = 0, lengthFrames = 4),
            SymbolSpec(3, "zero", startFrame = 0, lengthFrames = 0),
        )
        val file = TimelineSettingsCodec.decodeFile(
            TimelineSettingsCodec.encode(TimelineSettings(), EditPayloads.EMPTY, fx, symbols),
        )
        assertEquals(listOf(1), file.fx.map { it.id }, "невалидный эффект отброшен")
        assertEquals(1f, file.fx[0].opacity, "прозрачность зажата")
        assertEquals(FxStackPolicy.MAX_RADIUS_PX, file.fx[0].radiusPx)
        assertEquals(listOf(1), file.symbols.map { it.id }, "символы без имени/кадров отброшены")
    }

    @Test
    fun corruptUnknownEffectCodeIsRejectedNotSilentlyAccepted() {
        val bytes = TimelineSettingsCodec.encode(
            TimelineSettings(),
            EditPayloads.EMPTY,
            listOf(FxLayerSpec(1, "glow", FxKind.GLOW)),
            emptyList(),
        )
        // Ищем имя "glow" в UTF-записи: 2 байта длины, 4 байта текста, затем байт типа эффекта.
        val nameStart = (0 until bytes.size - 6).firstOrNull { i ->
            bytes[i + 2] == 'g'.code.toByte() && bytes[i + 3] == 'l'.code.toByte() &&
                bytes[i + 4] == 'o'.code.toByte() && bytes[i + 5] == 'w'.code.toByte()
        }
        assertTrue(nameStart != null, "имя эффекта найдено в файле")
        val kindIndex = nameStart!! + 6
        val corrupt = bytes.copyOf()
        corrupt[kindIndex] = 0xF1.toByte()
        assertTrue(
            runCatching { TimelineSettingsCodec.decodeFile(corrupt) }.isFailure,
            "неизвестный тип эффекта — это порча файла, а не «молча пусто»",
        )
    }

    @Test
    fun storeWritesAndReadsFxAndSymbolsThroughSidecar() {
        val dir = Files.createTempDirectory("vibetoon-sidecar-fx")
        val project = dir.resolve("demo.vtproj")
        val fx = listOf(FxLayerSpec(3, "Tone", FxKind.TONE, opacity = 0.4f))
        val symbols = listOf(SymbolSpec(5, "walk", startFrame = 2, lengthFrames = 8))
        assertTrue(TimelineSettingsStore.write(project, TimelineSettings(), EditPayloads.EMPTY, fx, symbols))
        val read = TimelineSettingsStore.readFile(project)
        assertEquals(fx.map { it.id }, read.fx.map { it.id })
        assertEquals(symbols, read.symbols)
        assertNotEquals(null, read.settings)
        // Повторная запись без эффектов снова даёт «старый» формат.
        assertTrue(TimelineSettingsStore.write(project, TimelineSettings(), EditPayloads.EMPTY))
        val cleared = TimelineSettingsStore.readFile(project)
        assertTrue(cleared.fx.isEmpty() && cleared.symbols.isEmpty())
        Files.deleteIfExists(TimelineSettingsStore.sidecarPath(project))
        Files.deleteIfExists(dir)
    }
}
