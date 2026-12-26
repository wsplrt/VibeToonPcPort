package com.vibetoon.desktop

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Режимы таймлайна, формы ключей, заполнение промежутков и их сериализация (sprint 26).
 *
 * Кривая математика не дублируется: значения считает существующий [CurveMath], тест проверяет
 * только то, что новый слой настроек действительно переключает его поведение.
 */
internal class TimelineModesTest {

    private fun settings(
        mode: TimelineMode = TimelineMode.KEYFRAMES,
        gap: GapFillMode = GapFillMode.HOLD,
        curve: CurvePreset = CurvePreset.LINEAR,
        keys: List<TimelineKey> = listOf(TimelineKey(0, KeyKind.TRANSFORM), TimelineKey(10, KeyKind.TRANSFORM)),
    ) = TimelineSettings(mode, gap, curve, keys)

    @Test
    fun fiveKeyShapesAreMappedToDistinctKinds() {
        // Пять типов ключей — пять разных фигур и пять разных цветов: форма не заменяется цветом.
        val shapes = KeyKind.entries.map { it.shape }
        assertEquals(5, shapes.size)
        assertEquals(KeyShape.entries.size, shapes.toSet().size, "формы не должны повторяться: $shapes")
        assertEquals(5, KeyKind.entries.map { it.argb }.toSet().size, "цвета не должны повторяться")
        // Маппинг зафиксирован: его изменение — осознанное решение, а не случайность.
        assertEquals(KeyShape.DIAMOND, KeyKind.TRANSFORM.shape)
        assertEquals(KeyShape.SQUARE, KeyKind.MESH.shape)
        assertEquals(KeyShape.CIRCLE, KeyKind.OPACITY.shape)
        assertEquals(KeyShape.TRIANGLE, KeyKind.WARP.shape)
        assertEquals(KeyShape.HEXAGON, KeyKind.VISIBILITY.shape)
    }

    @Test
    fun gapFillChangesTheSampledValue() {
        val values = mapOf(0 to 0f, 10 to 1f)
        val hold = settings(gap = GapFillMode.HOLD).valueAt(KeyKind.TRANSFORM, 5, values)
        val linear = settings(gap = GapFillMode.LINEAR).valueAt(KeyKind.TRANSFORM, 5, values)
        val curved = settings(gap = GapFillMode.CURVE, curve = CurvePreset.EASE_IN).valueAt(KeyKind.TRANSFORM, 5, values)
        assertEquals(0f, hold, "hold держит значение предыдущего ключа")
        assertEquals(0.5f, linear!!, 0.001f, "линейный переход ровно посередине")
        assertTrue(curved!! < 0.5f, "Ease In медленнее в начале: $curved")
    }

    @Test
    fun frameByFrameHasNoKeyValues() {
        // В покадровом режиме ключи свойств не считаются: значение берётся из кадров/cel'ов.
        val frameMode = settings(mode = TimelineMode.FRAME_BY_FRAME, keys = emptyList())
        assertNull(frameMode.valueAt(KeyKind.TRANSFORM, 3, emptyMap()))
        assertEquals(TimelineMode.FRAME_BY_FRAME, TimelineMode.entries.first())
        assertEquals(2, TimelineMode.entries.size, "режимов ровно два: покадровый и ключевые кадры")
    }

    @Test
    fun keysAreDeduplicatedAndOrdered() {
        val messy = TimelineSettings(
            keys = listOf(
                TimelineKey(5, KeyKind.OPACITY),
                TimelineKey(5, KeyKind.OPACITY),
                TimelineKey(1, KeyKind.MESH),
                TimelineKey(5, KeyKind.TRANSFORM),
            ),
        )
        assertEquals(3, messy.sortedKeys.size)
        assertEquals(listOf(1, 5, 5), messy.sortedKeys.map { it.frame })
        assertEquals(KeyKind.TRANSFORM, messy.sortedKeys[1].kind, "в одном кадре ключи упорядочены по типу")
        val added = messy.withKey(TimelineKey(7, KeyKind.WARP))
        assertEquals(1, added.keysAt(7).size, "новый ключ добавляется один раз")
        assertEquals(4, added.keys.size)
        // Повторное добавление того же ключа ничего не добавляет: список не «пухнет».
        assertEquals(4, added.withKey(TimelineKey(7, KeyKind.WARP)).keys.size)
        assertEquals(1, messy.withoutKeysAt(5).keys.size, "удаление кадра убирает все ключи этого кадра")
        assertEquals(listOf(1), messy.withoutKeysAt(5).keys.map { it.frame })
    }

    @Test
    fun settingsRoundTripThroughTheSidecarCodec() {
        val original = settings(
            mode = TimelineMode.KEYFRAMES,
            gap = GapFillMode.CURVE,
            curve = CurvePreset.EASE_IN_OUT,
            keys = listOf(
                TimelineKey(0, KeyKind.TRANSFORM),
                TimelineKey(3, KeyKind.MESH),
                TimelineKey(12, KeyKind.WARP),
            ),
        )
        val decoded = TimelineSettingsCodec.decode(TimelineSettingsCodec.encode(original))
        assertEquals(original.sortedKeys, decoded.sortedKeys)
        assertEquals(TimelineMode.KEYFRAMES, decoded.mode)
        assertEquals(GapFillMode.CURVE, decoded.gapFill)
        assertEquals(CurvePreset.EASE_IN_OUT, decoded.curve)
    }

    @Test
    fun emptySettingsRoundTrip() {
        val decoded = TimelineSettingsCodec.decode(TimelineSettingsCodec.encode(TimelineSettings()))
        assertEquals(TimelineSettings(), decoded, "пустые настройки читаются как значения по умолчанию")
    }

    @Test
    fun corruptedSidecarIsRejectedNotCrashing() {
        assertFailsWith<IOException> { TimelineSettingsCodec.decode(ByteArray(0)) }
        assertFailsWith<IOException> { TimelineSettingsCodec.decode(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)) }
        val good = TimelineSettingsCodec.encode(settings())
        assertFailsWith<IOException> { TimelineSettingsCodec.decode(good + byteArrayOf(0)) }
        // Неизвестный режим/тип ключа — тоже IOException, а не «молча первый попавшийся».
        val broken = good.copyOf()
        broken[8] = 9 // байт режима
        assertFailsWith<IOException> { TimelineSettingsCodec.decode(broken) }
        assertTrue(TimelineSettingsCodec.MAX_BYTES >= good.size)
    }

    @Test
    fun deltaBeforeAndAfterFollowsTheCurvePreset() {
        // «Плавно доводить» и «по кривой» дают одинаковый результат при профиле LINEAR —
        // это важно: режимы не конфликтуют, а профиль лишь уточняет форму.
        val values = mapOf(0 to 0f, 20 to 1f)
        val linear = settings(gap = GapFillMode.LINEAR, keys = listOf(TimelineKey(0, KeyKind.TRANSFORM), TimelineKey(20, KeyKind.TRANSFORM)))
            .valueAt(KeyKind.TRANSFORM, 10, values)
        val curveLinear = settings(
            gap = GapFillMode.CURVE,
            curve = CurvePreset.LINEAR,
            keys = listOf(TimelineKey(0, KeyKind.TRANSFORM), TimelineKey(20, KeyKind.TRANSFORM)),
        ).valueAt(KeyKind.TRANSFORM, 10, values)
        assertEquals(linear!!, curveLinear!!, 0.0001f)
    }
}
