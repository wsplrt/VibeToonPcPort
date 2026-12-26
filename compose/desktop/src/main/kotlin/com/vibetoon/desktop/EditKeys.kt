package com.vibetoon.desktop

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * Данные правок, привязанные к ключам таймлайна (sprint 27).
 *
 * Ключи `TRANSFORM`/`MESH`/`WARP` из sprint 26 задают **где** стоит ключ и **как** между ними
 * интерполировать; этот файл хранит **что** именно стоит в ключе:
 *  * [TransformState] — сдвиг/масштаб/поворот рамки;
 *  * [DeformGrid] — сетка деформации `MESH` и `WARP`.
 *
 * Одна структура на всё, что «прицеплено» к кадрам: так её можно целиком сериализовать в
 * sidecar, целиком положить в `Undo` байтами и целиком же подставить при восстановлении.
 */
internal data class EditPayloads(
    val transforms: Map<Int, TransformState> = emptyMap(),
    val meshes: Map<Int, DeformGrid> = emptyMap(),
    val warps: Map<Int, DeformGrid> = emptyMap(),
) {
    val isEmpty: Boolean get() = transforms.isEmpty() && meshes.isEmpty() && warps.isEmpty()

    fun frames(): Set<Int> = transforms.keys + meshes.keys + warps.keys

    fun transformAt(frame: Int): TransformState? = transforms[frame]

    fun meshAt(frame: Int): DeformGrid? = meshes[frame]

    fun warpAt(frame: Int): DeformGrid? = warps[frame]

    fun gridAt(kind: KeyKind, frame: Int): DeformGrid? = when (kind) {
        KeyKind.MESH -> meshes[frame]
        KeyKind.WARP -> warps[frame]
        else -> null
    }

    fun withTransform(frame: Int, state: TransformState): EditPayloads =
        copy(transforms = transforms + (frame to state))

    fun withMesh(frame: Int, grid: DeformGrid): EditPayloads = copy(meshes = meshes + (frame to grid))

    fun withWarp(frame: Int, grid: DeformGrid): EditPayloads = copy(warps = warps + (frame to grid))

    fun withGrid(kind: KeyKind, frame: Int, grid: DeformGrid): EditPayloads = when (kind) {
        KeyKind.MESH -> withMesh(frame, grid)
        KeyKind.WARP -> withWarp(frame, grid)
        else -> this
    }

    /** Сброс ключа кадра: данные не должны переживать удалённый ключ. */
    fun withoutFrame(frame: Int, kind: KeyKind? = null): EditPayloads = when (kind) {
        null -> copy(
            transforms = transforms - frame,
            meshes = meshes - frame,
            warps = warps - frame,
        )
        KeyKind.TRANSFORM -> copy(transforms = transforms - frame)
        KeyKind.MESH -> copy(meshes = meshes - frame)
        KeyKind.WARP -> copy(warps = warps - frame)
        else -> this
    }

    companion object {
        val EMPTY = EditPayloads()
    }
}

/**
 * Кодек данных правок: блок внутри sidecar-файла таймлайна.
 *
 * Формат плоский и с границами — файл лежит рядом с проектом и может быть испорчен: любое
 * отклонение даёт [IOException], вызывающая сторона оставляет настройки по умолчанию.
 * Числа пишутся как `Float` **без округления**: одинаковое состояние обязано давать одинаковые
 * байты (на этом стоит byte-for-byte `Undo`).
 */
internal object EditPayloadsCodec {

    private const val MAX_ENTRIES = 4096
    private const val MAX_FRAME = 100_000
    private const val TRANSFORM_FLOATS = 5

    fun encode(payloads: EditPayloads): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out -> write(out, payloads) }
        return bytes.toByteArray()
    }

    fun write(out: DataOutputStream, payloads: EditPayloads) {
        out.writeInt(payloads.transforms.size)
        payloads.transforms.toSortedMap().forEach { (frame, state) ->
            out.writeInt(frame)
            out.writeFloat(state.translateX)
            out.writeFloat(state.translateY)
            out.writeFloat(state.scaleX)
            out.writeFloat(state.scaleY)
            out.writeFloat(state.rotationDeg)
        }
        writeGrids(out, payloads.meshes)
        writeGrids(out, payloads.warps)
    }

    fun decode(bytes: ByteArray): EditPayloads {
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val payloads = read(input)
            if (input.available() != 0) throw IOException("Лишние байты в данных правок")
            return payloads
        }
    }

    fun read(input: DataInputStream): EditPayloads {
        val transformCount = input.readInt()
        if (transformCount !in 0..MAX_ENTRIES) throw IOException("Неверное число трансформаций")
        val transforms = LinkedHashMap<Int, TransformState>(transformCount)
        repeat(transformCount) {
            val frame = readFrame(input)
            val values = FloatArray(TRANSFORM_FLOATS) { input.readFloat() }
            if (values.any { !it.isFinite() }) throw IOException("Нечисловые параметры трансформации")
            transforms[frame] = TransformState(
                translateX = values[0],
                translateY = values[1],
                scaleX = values[2],
                scaleY = values[3],
                rotationDeg = values[4],
            )
        }
        val meshes = readGrids(input)
        val warps = readGrids(input)
        return EditPayloads(transforms, meshes, warps)
    }

    private fun writeGrids(out: DataOutputStream, grids: Map<Int, DeformGrid>) {
        out.writeInt(grids.size)
        grids.toSortedMap().forEach { (frame, grid) ->
            out.writeInt(frame)
            out.writeByte(grid.cols)
            out.writeByte(grid.rows)
            for (node in grid.nodes) {
                out.writeFloat(node.dx)
                out.writeFloat(node.dy)
            }
        }
    }

    private fun readGrids(input: DataInputStream): Map<Int, DeformGrid> {
        val count = input.readInt()
        if (count !in 0..MAX_ENTRIES) throw IOException("Неверное число сеток")
        val grids = LinkedHashMap<Int, DeformGrid>(count)
        repeat(count) {
            val frame = readFrame(input)
            val cols = input.readUnsignedByte()
            val rows = input.readUnsignedByte()
            if (cols !in 2..DeformGrid.MAX_STEPS || rows !in 2..DeformGrid.MAX_STEPS) {
                throw IOException("Неверный размер сетки деформации")
            }
            val deltas = FloatArray(cols * rows * 2) { input.readFloat() }
            if (deltas.any { !it.isFinite() }) throw IOException("Нечисловые узлы сетки")
            grids[frame] = DeformGrid.fromDeltas(cols, rows, deltas)
        }
        return grids
    }

    private fun readFrame(input: DataInputStream): Int {
        val frame = input.readInt()
        if (frame !in 0..MAX_FRAME) throw IOException("Кадр ключа вне диапазона")
        return frame
    }
}

/**
 * Привязка правок к ключам таймлайна.
 *
 * Существующий upsert ([TimelineSettings.withKey]) не дублируется: создание/обновление ключа и
 * запись данных — одна операция, поэтому «ключ есть, а значения нет» (или наоборот) не
 * возникает. Значение на промежуточном кадре считается **существующей** математикой:
 * [TimelineSettings.valueAt] → [CurveMath.sample] с учётом [GapFillMode].
 */
internal object EditKeyBinding {

    /** Создаёт/обновляет ключ `TRANSFORM` и записывает в него параметры рамки. */
    fun bindTransform(
        settings: TimelineSettings,
        frame: Int,
        payloads: EditPayloads,
        state: TransformState,
    ): Pair<TimelineSettings, EditPayloads> =
        settings.withKey(TimelineKey(frame, KeyKind.TRANSFORM)) to payloads.withTransform(frame, state)

    /** Создаёт/обновляет ключ `MESH` (или `WARP`) и записывает в него сетку. */
    fun bindGrid(
        settings: TimelineSettings,
        frame: Int,
        payloads: EditPayloads,
        kind: KeyKind,
        grid: DeformGrid,
    ): Pair<TimelineSettings, EditPayloads> {
        require(kind == KeyKind.MESH || kind == KeyKind.WARP) { "сетка привязывается к MESH/WARP" }
        return settings.withKey(TimelineKey(frame, kind)) to payloads.withGrid(kind, frame, grid)
    }

    /** Удаляет ключ кадра и его данные — «ключ пропал, значения остались» недопустимо. */
    fun unbind(
        settings: TimelineSettings,
        frame: Int,
        payloads: EditPayloads,
        kind: KeyKind,
    ): Pair<TimelineSettings, EditPayloads> =
        settings.withoutKeysAt(frame) to payloads.withoutFrame(frame, kind)

    /**
     * Параметры трансформации на кадре [frame].
     *
     * Каждая компонента интерполируется отдельно через [TimelineSettings.valueAt], то есть
     * `HOLD` держит значение предыдущего ключа, `LINEAR` ведёт линейно, `CURVE` — по выбранному
     * профилю. Второй математики кривых нет: всё идёт через [CurveMath.sample].
     */
    fun transformAt(settings: TimelineSettings, frame: Int, payloads: EditPayloads): TransformState? {
        val keys = settings.sortedKeys.count { it.kind == KeyKind.TRANSFORM }
        if (keys == 0) return null
        fun valueAt(selector: (TransformState) -> Float, fallback: Float): Float {
            val values = payloads.transforms.mapValues { selector(it.value) }
            return settings.valueAt(KeyKind.TRANSFORM, frame, values) ?: fallback
        }
        return TransformState(
            translateX = valueAt({ it.translateX }, 0f),
            translateY = valueAt({ it.translateY }, 0f),
            scaleX = valueAt({ it.scaleX }, 1f),
            scaleY = valueAt({ it.scaleY }, 1f),
            rotationDeg = valueAt({ it.rotationDeg }, 0f),
        )
    }

    /**
     * Сетка на кадре [frame]: `HOLD` — сетка предыдущего ключа, иначе — смесь двух ближайших
     * ключей с коэффициентом из [easedT] (линейный или по профилю кривой).
     */
    fun gridAt(settings: TimelineSettings, frame: Int, payloads: EditPayloads, kind: KeyKind): DeformGrid? {
        val keyFrames = settings.sortedKeys.filter { it.kind == kind }.map { it.frame }
        if (keyFrames.isEmpty()) return null
        val grids = when (kind) {
            KeyKind.MESH -> payloads.meshes
            KeyKind.WARP -> payloads.warps
            else -> return null
        }
        if (settings.gapFill == GapFillMode.HOLD) {
            val holdFrame = keyFrames.lastOrNull { it <= frame } ?: keyFrames.first()
            return grids[holdFrame] ?: grids[keyFrames.first()] ?: DeformGrid.template()
        }
        val before = keyFrames.lastOrNull { it <= frame }
        val after = keyFrames.firstOrNull { it >= frame }
        if (before == null && after == null) return null
        if (before == null || after == null || before == after) {
            val single = grids[before ?: after!!] ?: grids.values.firstOrNull() ?: DeformGrid.template()
            return single
        }
        val start = grids[before] ?: DeformGrid.template()
        val end = grids[after] ?: start
        return start.blend(end, easedT(settings, before, after, frame))
    }

    /**
     * Коэффициент перехода между ключами [from] → [to] на кадре [frame].
     *
     * `LINEAR` — ровно доля пути, `CURVE` — та же доля, но пропущенная через выбранный профиль
     * существующим [CurveMath.sample] (кривая из двух ключей 0 → 1).
     */
    fun easedT(settings: TimelineSettings, from: Int, to: Int, frame: Int): Float {
        if (to <= from) return 1f
        val raw = ((frame - from).toFloat() / (to - from).toFloat()).coerceIn(0f, 1f)
        if (settings.gapFill != GapFillMode.CURVE) return raw
        val track = AnimationCurve(
            keys = listOf(CurveKey(from, 0f), CurveKey(to, 1f)),
            preset = settings.curve,
        )
        val sampled = CurveMath.sample(track, frame)
        return if (sampled.isFinite()) sampled.coerceIn(0f, 1f) else raw
    }
}
