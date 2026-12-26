package com.vibetoon.desktop

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ключи `TRANSFORM`/`MESH`/`WARP` (sprint 27): сериализация в sidecar и интерполяция через
 * существующие [GapFillMode] + [CurveMath.sample].
 */
internal class EditKeysTest {

    private fun settings(
        gap: GapFillMode = GapFillMode.LINEAR,
        curve: CurvePreset = CurvePreset.LINEAR,
        keys: List<TimelineKey> = listOf(TimelineKey(0, KeyKind.TRANSFORM), TimelineKey(10, KeyKind.TRANSFORM)),
    ) = TimelineSettings(TimelineMode.KEYFRAMES, gap, curve, keys)

    @Test
    fun payloadsRoundTripThroughSidecar() {
        val payloads = EditPayloads()
            .withTransform(0, TransformState.IDENTITY)
            .withTransform(10, TransformState(translateX = 25.5f, translateY = -8f, scaleX = 2f, scaleY = 2f, rotationDeg = 15f))
            .withMesh(0, DeformGrid.template().withNode(0, 0, 0.1f, 0.05f))
            .withWarp(10, DeformGrid.template(4, 4).withNode(3, 3, -0.2f, 0f))

        val settings = settings()
        val bytes = TimelineSettingsCodec.encode(settings, payloads)
        // Версия 2 — только когда есть данные ключей (старые сборки просто отвергнут файл).
        assertEquals(2, bytes[7].toInt() and 0xFF, "версия sidecar с данными правок")

        val file = TimelineSettingsCodec.decodeFile(bytes)
        assertEquals(settings, file.settings)
        assertEquals(payloads, file.payloads)
        // Повторная запись даёт те же байты: формат детерминирован (на этом стоит Undo).
        assertContentEqualsSafe(bytes, TimelineSettingsCodec.encode(file.settings, file.payloads))
    }

    @Test
    fun legacySidecarWithoutPayloadsStaysVersionOne() {
        val settings = settings()
        val bytes = TimelineSettingsCodec.encode(settings)
        assertEquals(1, bytes[7].toInt() and 0xFF, "без данных правок формат sprint 26 не меняется")
        // Старый файл читается и как настройки, и как полное содержимое (данных просто нет).
        assertEquals(settings, TimelineSettingsCodec.decode(bytes))
        assertTrue(TimelineSettingsCodec.decodeFile(bytes).payloads.isEmpty)
    }

    @Test
    fun corruptPayloadsAreRejectedNotGuessed() {
        val payloads = EditPayloads().withTransform(3, TransformState(translateX = 4f))
        val bytes = TimelineSettingsCodec.encode(settings(keys = emptyList()), payloads)
        // Обрезанный файл: блок данных не дочитан.
        assertFailsWith<IOException> { TimelineSettingsCodec.decodeFile(bytes.copyOf(bytes.size - 3)) }
        // Неизвестная (будущая) версия — ошибка, а не «наполовину прочитанные» настройки.
        val future = bytes.copyOf()
        future[7] = 9
        assertFailsWith<IOException> { TimelineSettingsCodec.decodeFile(future) }
        // Мусор вместо заголовка.
        assertFailsWith<IOException> { TimelineSettingsCodec.decodeFile(ByteArray(16)) }
    }

    @Test
    fun bindingCreatesAndUpdatesKeysThroughExistingUpsert() {
        val empty = TimelineSettings()
        val (withKey, payloads) = EditKeyBinding.bindTransform(
            empty, 5, EditPayloads.EMPTY, TransformState(translateX = 7f),
        )
        assertEquals(listOf(TimelineKey(5, KeyKind.TRANSFORM)), withKey.sortedKeys)
        assertEquals(TransformState(translateX = 7f), payloads.transformAt(5))

        // Повторная привязка на том же кадре обновляет, а не дублирует ключ.
        val (updated, updatedPayloads) = EditKeyBinding.bindTransform(
            withKey, 5, payloads, TransformState(translateX = 9f),
        )
        assertEquals(1, updated.sortedKeys.size)
        assertEquals(9f, updatedPayloads.transformAt(5)?.translateX)

        // Сетка привязывается к MESH/WARP, остальные типы — ошибка (иначе ключ «без данных»).
        val (meshSettings, meshPayloads) = EditKeyBinding.bindGrid(
            updated, 5, updatedPayloads, KeyKind.MESH, DeformGrid.template().withNode(1, 1, 0.3f, 0f),
        )
        assertEquals(2, meshSettings.sortedKeys.size)
        assertEquals(0.3f, meshPayloads.meshAt(5)?.node(1, 1)?.dx)
        assertFailsWith<IllegalArgumentException> {
            EditKeyBinding.bindGrid(updated, 5, updatedPayloads, KeyKind.OPACITY, DeformGrid.template())
        }

        // Удаление ключа кадра убирает и данные своего типа: «ключ пропал, значение осталось»
        // невозможно. Данные другого типа не задеваются — их ключ ещё жив.
        val (cleared, clearedPayloads) = EditKeyBinding.unbind(meshSettings, 5, meshPayloads, KeyKind.MESH)
        assertTrue(cleared.sortedKeys.none { it.frame == 5 })
        assertNull(clearedPayloads.meshAt(5))
        assertEquals(9f, clearedPayloads.transformAt(5)?.translateX)
        val (_, fullyCleared) = EditKeyBinding.unbind(cleared, 5, clearedPayloads, KeyKind.TRANSFORM)
        assertNull(fullyCleared.transformAt(5))
        assertTrue(fullyCleared.isEmpty)
    }

    @Test
    fun transformInterpolatesThroughExistingCurveMath() {
        val payloads = EditPayloads()
            .withTransform(0, TransformState(translateX = 0f, scaleX = 1f))
            .withTransform(10, TransformState(translateX = 100f, scaleX = 3f))

        val hold = assertNotNull(EditKeyBinding.transformAt(settings(gap = GapFillMode.HOLD), 5, payloads))
        assertEquals(0f, hold.translateX, 1e-3f, "hold держит значение предыдущего ключа")

        val linear = assertNotNull(EditKeyBinding.transformAt(settings(gap = GapFillMode.LINEAR), 5, payloads))
        assertEquals(50f, linear.translateX, 1e-3f, "линейно — половина пути")
        assertEquals(2f, linear.scaleX, 1e-3f)

        val eased = EditKeyBinding.transformAt(
            settings(gap = GapFillMode.CURVE, curve = CurvePreset.EASE_IN), 5, payloads,
        )
        assertTrue(eased!!.translateX < 50f, "Ease In медленнее в начале: ${eased.translateX}")
        assertTrue(eased.translateX >= 0f)

        // Нет ключей трансформа — значения нет (и никакой «единичной» подстановки).
        assertNull(EditKeyBinding.transformAt(settings(keys = emptyList()), 5, payloads))
    }

    @Test
    fun meshInterpolatesAndHolds() {
        val start = DeformGrid.template()
        val end = DeformGrid.template().withNode(1, 1, 0.4f, 0f)
        val keys = listOf(TimelineKey(0, KeyKind.MESH), TimelineKey(10, KeyKind.MESH))
        val payloads = EditPayloads().withMesh(0, start).withMesh(10, end)

        val linear = EditKeyBinding.gridAt(settings(gap = GapFillMode.LINEAR, keys = keys), 5, payloads, KeyKind.MESH)
        assertEquals(0.2f, linear!!.node(1, 1).dx, 1e-3f, "смесь двух сеток на середине")

        val hold = EditKeyBinding.gridAt(settings(gap = GapFillMode.HOLD, keys = keys), 5, payloads, KeyKind.MESH)
        assertEquals(0f, hold!!.node(1, 1).dx, 1e-4f, "hold — сетка предыдущего ключа")

        val eased = EditKeyBinding.gridAt(
            settings(gap = GapFillMode.CURVE, curve = CurvePreset.EASE_IN, keys = keys), 5, payloads, KeyKind.MESH,
        )
        assertTrue(eased!!.node(1, 1).dx < 0.2f, "по кривой Ease In узел отстаёт: ${eased.node(1, 1).dx}")

        // За пределами ключей берётся ближайшая сетка, а не «пусто».
        val beforeFirst = EditKeyBinding.gridAt(settings(gap = GapFillMode.LINEAR, keys = keys), -5, payloads, KeyKind.MESH)
        assertNotNull(beforeFirst)
        assertEquals(0f, beforeFirst.node(1, 1).dx, 1e-4f)
        val afterLast = EditKeyBinding.gridAt(settings(gap = GapFillMode.LINEAR, keys = keys), 99, payloads, KeyKind.MESH)
        assertEquals(0.4f, afterLast!!.node(1, 1).dx, 1e-3f)

        // Ключей MESH нет — сетки нет (панель покажет шаблон, но ключ не выдумывается).
        assertNull(EditKeyBinding.gridAt(settings(keys = emptyList()), 5, payloads, KeyKind.MESH))
        assertFalse(EditKeyBinding.easedT(settings(), 10, 10, 10) > 1f)
    }

    @Test
    fun gridIsPersistedOnlyThroughItsOwnKind() {
        val grid = DeformGrid.template().withNode(2, 2, -0.15f, 0.15f)
        val payloads = EditPayloads().withMesh(4, grid)
        assertNull(payloads.warpAt(4), "MESH и WARP не смешиваются")
        assertEquals(grid, payloads.gridAt(KeyKind.MESH, 4))
        val withWarp = payloads.withGrid(KeyKind.WARP, 4, DeformGrid.template(4, 4))
        assertEquals(4, withWarp.warpAt(4)?.cols)
        // Сериализация сохраняет оба независимо.
        val restored = EditPayloadsCodec.decode(EditPayloadsCodec.encode(withWarp))
        assertEquals(grid, restored.meshAt(4))
        assertEquals(4, restored.warpAt(4)?.rows)
        assertEquals(setOf(4), restored.frames())
    }

    private fun assertContentEqualsSafe(expected: ByteArray, actual: ByteArray) {
        assertTrue(expected.contentEquals(actual), "байты должны совпадать: ${expected.size} vs ${actual.size}")
    }
}
