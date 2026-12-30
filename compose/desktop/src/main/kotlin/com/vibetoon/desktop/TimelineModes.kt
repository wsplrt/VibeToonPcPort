package com.vibetoon.desktop

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/**
 * Режимы таймлайна, формы ключей и заполнение промежутков (sprint 26).
 *
 * Перед реализацией сверены существующие контракты, чтобы не дублировать готовое:
 *  * кривые и их таймингу уже есть — [AnimationCurve], [CurveKey], [CurvePreset], [CurveMath]
 *    (сэмплирование, зацикливание, добавление/удаление ключей). Здесь **не** вводится вторая
 *    математика: режим заполнения промежутков выражается через [CurveMath.sample];
 *  * операции с кадрами (`TimelineFrameOps`), `Undo`/`Redo` (`StrokePatchHistory`,
 *    `HistoryCommandQueue`) и `PlaybackToggle` не меняются — sprint 26 добавляет только
 *    отображение и настройки, поэтому byte-for-byte совместимость истории сохраняется;
 *  * сохранение проекта формата `.vtproj` пишет нативный слой, его формат не меняется:
 *    настройки таймлайна едут отдельным sidecar-файлом (`<проект>.timeline`), отсутствие
 *    которого означает «всё по умолчанию» — старые проекты открываются как раньше.
 */

/** Режим таймлайна: покадровая анимация или анимация кейфреймами. */
internal enum class TimelineMode(val label: String, val hint: String) {
    FRAME_BY_FRAME("Покадровая", "Кадр = рисунок: cel'ы и калька, как в классической анимации"),
    KEYFRAMES("Ключевые кадры", "Свойства слоя меняются между ключами по кривой"),
}

/**
 * Тип ключа. Форма и цвет закреплены за типом: их нельзя выбирать свободно, иначе один и тот
 * же тип выглядел бы по-разному в разных проектах и читаемость терялась.
 */
internal enum class KeyKind(val label: String, val shape: KeyShape, val argb: Int) {
    /** Положение/масштаб/поворот слоя. */
    TRANSFORM("Трансформ", KeyShape.DIAMOND, 0xE0B050),
    /** Прозрачность. */
    OPACITY("Прозрачность", KeyShape.CIRCLE, 0x5AA9E6),
    /** Сетка деформации. */
    MESH("Mesh", KeyShape.SQUARE, 0x8CC63F),
    /** Warp-искажение. */
    WARP("Warp", KeyShape.TRIANGLE, 0xE06A8B),
    /** Видимость слоя. */
    VISIBILITY("Видимость", KeyShape.HEXAGON, 0x9B8CE0),
}

/**
 * Пять форм ключей (стиль Blender): форма читается с первого взгляда и не зависит от цвета —
 * это важно для дальтоников и для мелкого зума, где цвет «сливается».
 */
internal enum class KeyShape { DIAMOND, SQUARE, CIRCLE, TRIANGLE, HEXAGON }

/** Чем заполнять промежуток между ключами. */
internal enum class GapFillMode(val label: String, val hint: String) {
    /** Ничего не делать: значение держится до следующего ключа (hold/шаг). */
    HOLD("Ничего", "Держать значение до следующего ключа (шаг)"),
    /** Плавно доводить: линейный переход. */
    LINEAR("Плавно", "Линейно доводить до следующего ключа"),
    /** Интерполяция по выбранному профилю кривой. */
    CURVE("По кривой", "Интерполировать выбранным профилем кривой"),
}

/**
 * Настройки таймлайна одного проекта.
 *
 * @param mode режим отображения
 * @param gapFill заполнение промежутков
 * @param curve профиль кривой для [GapFillMode.CURVE] (и для оверлея кривых)
 * @param keys ключи по типам: кадр + тип (форма и цвет берутся из [KeyKind])
 */
internal data class TimelineSettings(
    val mode: TimelineMode = TimelineMode.FRAME_BY_FRAME,
    val gapFill: GapFillMode = GapFillMode.HOLD,
    val curve: CurvePreset = CurvePreset.EASE_IN_OUT,
    val keys: List<TimelineKey> = emptyList(),
) {
    /** Ключи в порядке кадров; одинаковые (кадр, тип) схлопываются — так их и рисуем. */
    val sortedKeys: List<TimelineKey> get() = keys.distinctBy { it.frame to it.kind }.sortedWith(ORDER)

    fun keysAt(frame: Int): List<TimelineKey> = sortedKeys.filter { it.frame == frame }

    /**
     * Добавляет ключ (upsert). Основа — [sortedKeys]: повторное нажатие на тот же ключ не должно
     * удлинять список, иначе клик по полосе ключей бесконечно «пухнет» и уезжает в sidecar.
     */
    fun withKey(key: TimelineKey): TimelineSettings =
        copy(keys = (sortedKeys.filterNot { it.frame == key.frame && it.kind == key.kind } + key).sortedWith(ORDER))

    fun withoutKeysAt(frame: Int): TimelineSettings =
        copy(keys = sortedKeys.filterNot { it.frame == frame })

    private companion object {
        /** Сквозной порядок: по кадру, затем по типу — тот же, что у [sortedKeys]. */
        val ORDER = compareBy<TimelineKey>({ it.frame }, { it.kind.ordinal })
    }

    /** Кривая одного типа ключей — уже существующий движок, без второй математики. */
    fun curveFor(kind: KeyKind, value: (TimelineKey) -> Float = { 1f }): AnimationCurve = AnimationCurve(
        keys = sortedKeys.filter { it.kind == kind }.map { CurveKey(it.frame, value(it)) },
        preset = curve,
    )

    /**
     * Значение свойства [kind] на кадре [frame] с учётом режима заполнения.
     *
     * HOLD повторяет «ничего не делать»: берётся значение последнего ключа слева (шаг).
     * LINEAR/CURVE идут через [CurveMath.sample], подменяя только профиль кривой —
     * так оверлей и воспроизведение считают одно и то же.
     */
    fun valueAt(kind: KeyKind, frame: Int, values: Map<Int, Float>): Float? {
        val track = curveFor(kind) { key -> values[key.frame] ?: 0f }
        if (track.sortedKeys.isEmpty()) return null
        if (gapFill == GapFillMode.HOLD) {
            return track.sortedKeys.lastOrNull { it.frame <= frame }?.value ?: track.sortedKeys.first().value
        }
        val preset = when (gapFill) {
            GapFillMode.LINEAR -> CurvePreset.LINEAR
            else -> curve
        }
        return CurveMath.sample(track.copy(preset = preset), frame)
    }
}

/** Один ключ: кадр и тип (форма/цвет — из [KeyKind]). */
internal data class TimelineKey(val frame: Int, val kind: KeyKind)

/**
 * Sidecar-файл настроек таймлайна: `<проект>.timeline`.
 *
 * Формат собственный (magic `VTT1`), версионированный и с жёсткими границами: файл лежит
 * рядом с проектом, его может испортить/подменить что угодно, а таймлайн обязан открыться
 * с настройками по умолчанию, а не упасть. Неизвестная версия → [IOException], отсутствие
 * файла обрабатывает вызывающая сторона (настройки по умолчанию).
 */
internal object TimelineSettingsCodec {

    private const val MAGIC = 0x56545431 // VTT1
    private const val VERSION_LEGACY = 1
    private const val VERSION_PAYLOADS = 2

    /**
     * Спринт 31: версия 3 добавляет в sidecar эффекты слоя и библиотеку символов.
     *
     * Обратная совместимость в обе стороны: файл версии 1/2 читается как раньше (списки пустые),
     * а файл без эффектов/символов пишется прежней версией — старые сборки ничего не замечают.
     */
    private const val VERSION_FX = 3
    const val MAX_FX = 64
    const val MAX_SYMBOLS = 512
    private const val MAX_NAME_CHARS = 200
    const val MAX_BYTES = 256 * 1024
    const val MAX_KEYS = 4096
    private const val MAX_FRAME = 100_000

    /**
     * Содержимое sidecar: настройки таймлайна и (начиная с версии 2) данные правок —
     * параметры `TRANSFORM`, сетки `MESH`/`WARP`.
     */
    data class File(
        val settings: TimelineSettings = TimelineSettings(),
        val payloads: EditPayloads = EditPayloads.EMPTY,
        val fx: List<FxLayerSpec> = emptyList(),
        val symbols: List<SymbolSpec> = emptyList(),
    )

    /**
     * Кодирует настройки.
     *
     * Без данных правок формат остаётся **байт в байт прежним** (версия 1): файл, записанный
     * sprint 26, читается и пишется той же сборкой без изменений. Как только появляются данные
     * ключей, пишется версия 2 — старые сборки её отвергают и открывают проект со значениями по
     * умолчанию, а `.vtproj` не страдает ни в одном из случаев.
     */
    fun encode(
        settings: TimelineSettings,
        payloads: EditPayloads = EditPayloads.EMPTY,
        fx: List<FxLayerSpec> = emptyList(),
        symbols: List<SymbolSpec> = emptyList(),
    ): ByteArray {
        val keys = settings.sortedKeys
        require(keys.size <= MAX_KEYS) { "слишком много ключей" }
        val normalizedFx = FxStackPolicy.normalize(fx)
        val validSymbols = symbols.filter(SymbolLibraryPolicy::isValid).take(MAX_SYMBOLS)
        require(normalizedFx.size <= MAX_FX) { "слишком много эффектов" }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            val version = when {
                normalizedFx.isNotEmpty() || validSymbols.isNotEmpty() -> VERSION_FX
                !payloads.isEmpty -> VERSION_PAYLOADS
                else -> VERSION_LEGACY
            }
            out.writeInt(version)
            out.writeByte(settings.mode.ordinal)
            out.writeByte(settings.gapFill.ordinal)
            out.writeByte(settings.curve.ordinal)
            out.writeInt(keys.size)
            for (key in keys) {
                out.writeInt(key.frame)
                out.writeByte(key.kind.ordinal)
            }
            // Блок данных правок обязателен для всех версий >= 2: версия 3 с пустыми ключами
            // всё равно пишет его (нулевые счётчики), иначе чтение съехало бы на эффекты.
            if (version >= VERSION_PAYLOADS) EditPayloadsCodec.write(out, payloads)
            if (version >= VERSION_FX) {
                out.writeInt(normalizedFx.size)
                for (spec in normalizedFx) {
                    out.writeInt(spec.id)
                    out.writeUTF(spec.name.take(MAX_NAME_CHARS))
                    out.writeByte(spec.kind.code)
                    out.writeBoolean(spec.enabled)
                    out.writeFloat(spec.opacity)
                    out.writeFloat(spec.radiusPx)
                    out.writeInt(spec.colorArgb)
                }
                out.writeInt(validSymbols.size)
                for (spec in validSymbols) {
                    out.writeInt(spec.id)
                    out.writeUTF(spec.name.take(MAX_NAME_CHARS))
                    out.writeInt(spec.startFrame)
                    out.writeInt(spec.lengthFrames)
                    out.writeBoolean(spec.loop)
                }
            }
        }
        return bytes.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    /** Бросает [IOException] на мусоре; вызывающая сторона подставляет значения по умолчанию. */
    fun decode(bytes: ByteArray): TimelineSettings = decodeFile(bytes).settings

    /** Полное содержимое sidecar: настройки и данные правок. */
    fun decodeFile(bytes: ByteArray): File {
        if (bytes.size > MAX_BYTES) throw IOException("Файл настроек таймлайна слишком велик")
        try {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            if (input.readInt() != MAGIC) throw IOException("Не файл настроек таймлайна")
            val version = input.readInt()
            if (version != VERSION_LEGACY && version != VERSION_PAYLOADS && version != VERSION_FX) {
                throw IOException("Неизвестная версия настроек таймлайна")
            }
            val mode = enumAt(TimelineMode.entries, input.readUnsignedByte(), "режим")
            val gap = enumAt(GapFillMode.entries, input.readUnsignedByte(), "заполнение")
            val curve = enumAt(CurvePreset.entries, input.readUnsignedByte(), "кривая")
            val count = input.readInt()
            if (count !in 0..MAX_KEYS) throw IOException("Неверное число ключей")
            val keys = ArrayList<TimelineKey>(count)
            repeat(count) {
                val frame = input.readInt()
                if (frame !in 0..MAX_FRAME) throw IOException("Кадр ключа вне диапазона")
                keys.add(TimelineKey(frame, enumAt(KeyKind.entries, input.readUnsignedByte(), "тип ключа")))
            }
            val payloads = if (version >= VERSION_PAYLOADS) EditPayloadsCodec.read(input) else EditPayloads.EMPTY
            var fx: List<FxLayerSpec> = emptyList()
            var symbols: List<SymbolSpec> = emptyList()
            if (version >= VERSION_FX) {
                val fxCount = input.readInt()
                if (fxCount !in 0..MAX_FX) throw IOException("Неверное число эффектов")
                val fxList = ArrayList<FxLayerSpec>(fxCount)
                repeat(fxCount) {
                    val id = input.readInt()
                    val name = input.readUTF()
                    val kind = FxKind.fromCode(input.readUnsignedByte())
                        ?: throw IOException("Неизвестный тип эффекта")
                    val enabled = input.readBoolean()
                    val opacity = input.readFloat()
                    val radius = input.readFloat()
                    val color = input.readInt()
                    fxList.add(FxLayerSpec(id, name, kind, enabled, opacity, radius, color))
                }
                // Невалидные записи отбрасываются теми же правилами, что и в UI.
                fx = FxStackPolicy.normalize(fxList)
                val symbolCount = input.readInt()
                if (symbolCount !in 0..MAX_SYMBOLS) throw IOException("Неверное число символов")
                val symbolList = ArrayList<SymbolSpec>(symbolCount)
                repeat(symbolCount) {
                    symbolList.add(
                        SymbolSpec(
                            id = input.readInt(),
                            name = input.readUTF(),
                            startFrame = input.readInt(),
                            lengthFrames = input.readInt(),
                            loop = input.readBoolean(),
                        ),
                    )
                }
                symbols = symbolList.filter(SymbolLibraryPolicy::isValid)
            }
            if (input.available() != 0) throw IOException("Лишние байты в настройках таймлайна")
            return File(TimelineSettings(mode, gap, curve, keys), payloads, fx, symbols)
        } catch (e: IllegalArgumentException) {
            throw IOException("Повреждённые настройки таймлайна", e)
        }
    }

    private fun <T> enumAt(values: List<T>, index: Int, what: String): T =
        values.getOrNull(index) ?: throw IOException("Неизвестный $what: $index")
}
