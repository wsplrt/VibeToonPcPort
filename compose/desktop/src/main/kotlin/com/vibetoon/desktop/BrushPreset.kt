package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path

/**
 * Пресет кисти: всё, что определяет поведение штриха, в одном переносимом объекте.
 *
 * Пресет — единица обмена: `.vtbrush` (текстовый файл), QR-код (компактная строка) и панель
 * конструктора работают с одним и тем же типом, поэтому сохранение, шаринг и применение
 * не расходятся. Поля сгруппированы как в эталоне Android: форма оттиска, смешивание,
 * динамика пера, стабилизация, интерполяция и Taper.
 *
 * Радиус в движке — половина [diameter]; [diameter] задан в пикселях слоя, как в UI.
 */
internal data class BrushPreset(
    val name: String = "Ink pen",
    /** Инструмент, которым пресет рисует: кисть, маркер или ластик. */
    val tool: StudioTool = StudioTool.BRUSH,
    val diameter: Float = 18f,
    val opacity: Float = 1f,
    /** Жёсткость края 0..1: 0 — мягкий аэрограф, 1 — резкая кромка. */
    val hardness: Float = 0.6f,
    /** Шаг штампов как доля диаметра: меньше — плотнее линия. */
    val spacing: Float = 0.12f,
    val stabilizer: Boolean = true,
    val stabilizerStrength: Float = 0.45f,
    val interpolation: StrokeInterpolation = StrokeInterpolation.SOFT,
    val taper: StrokeTaper = StrokeTaper(),
    /** Чувствительность размера к давлению 0..1. */
    val pressureSize: Float = 0.55f,
    /** Чувствительность прозрачности к давлению 0..1. */
    val pressureOpacity: Float = 0.35f,
    /** Чувствительность размера к наклону пера 0..1. */
    val tiltSize: Float = 0.0f,
) {
    /** Радиус оттиска для движка штриха. */
    val radius: Float get() = brushRadiusForDiameter(diameter)

    fun sanitized(): BrushPreset = copy(
        name = name.trim().take(MAX_NAME).ifBlank { "Brush" },
        diameter = finite(diameter, 18f).coerceIn(MIN_BRUSH_DIAMETER, MAX_BRUSH_DIAMETER),
        opacity = finite(opacity, 1f).coerceIn(MIN_OPACITY, 1f),
        hardness = finite(hardness, 0.6f).coerceIn(0f, 1f),
        spacing = finite(spacing, 0.12f).coerceIn(MIN_SPACING, 1f),
        stabilizerStrength = finite(stabilizerStrength, 0.45f).coerceIn(0f, 1f),
        taper = taper.sanitized(),
        pressureSize = finite(pressureSize, 0.55f).coerceIn(0f, 1f),
        pressureOpacity = finite(pressureOpacity, 0.35f).coerceIn(0f, 1f),
        tiltSize = finite(tiltSize, 0f).coerceIn(0f, 1f),
    )

    /** Человекочитаемые проблемы пресета: пусто — всё в порядке. */
    fun problems(): List<String> {
        val out = ArrayList<String>(4)
        if (name.isBlank()) out += "пустое имя пресета"
        if (!diameter.isFinite() || diameter < MIN_BRUSH_DIAMETER || diameter > MAX_BRUSH_DIAMETER) {
            out += "размер вне диапазона $MIN_BRUSH_DIAMETER..$MAX_BRUSH_DIAMETER px"
        }
        if (!opacity.isFinite() || opacity < MIN_OPACITY || opacity > 1f) out += "прозрачность вне 0.01..1"
        if (!hardness.isFinite() || hardness < 0f || hardness > 1f) out += "жёсткость вне 0..1"
        if (!spacing.isFinite() || spacing < MIN_SPACING || spacing > 1f) out += "шаг штампов вне диапазона"
        if (taper.enabled && !taper.entryLength.isFinite()) out += "длина входного Taper не число"
        return out
    }

    /**
     * Квантование под перенос между устройствами: проценты и десятые доли пикселя.
     *
     * Диаметр округляется до 0.1, потому что компактная QR-строка хранит его именно так
     * (`d` — десятые доли). Раньше здесь были сотые, и `encodeCompact` → `decodeCompact`
     * не возвращал [quantized] для пресета вида 18.27: пресет «менялся» после шаринга.
     */
    fun quantized(): BrushPreset = sanitized().copy(
        diameter = diameter.roundTo(1),
        opacity = opacity.toPercent().toFloat() / 100f,
        hardness = hardness.toPercent().toFloat() / 100f,
        spacing = spacing.toPercent().toFloat() / 100f,
        stabilizerStrength = stabilizerStrength.toPercent().toFloat() / 100f,
        pressureSize = pressureSize.toPercent().toFloat() / 100f,
        pressureOpacity = pressureOpacity.toPercent().toFloat() / 100f,
        tiltSize = tiltSize.toPercent().toFloat() / 100f,
        taper = taper.copy(
            entryLength = taper.entryLength.roundTo(1),
            exitLength = taper.exitLength.roundTo(1),
            strength = taper.strength.toPercent().toFloat() / 100f,
        ),
    )

    /**
     * Пресет в том виде, в котором он уедет в QR: квантование плюс имя, влезающее в префикс
     * `n=`. Без этого длинное имя молча обрезалось при кодировании, и получатель видел уже
     * другой пресет.
     */
    fun quantizedForShare(): BrushPreset {
        val clean = quantized()
        // Обрезка по середине слова может оставить пробел на конце — санитизация его срежет,
        // поэтому срезаем здесь же: иначе получатель увидел бы имя на символ короче.
        val short = clean.name.trim().take(MAX_QR_NAME).trimEnd().ifBlank { "Brush" }
        return if (short == clean.name) clean else clean.copy(name = short)
    }

    companion object {
        const val MAX_NAME = 48
        /** Бюджет имени в компактной строке QR: длиннее — не влезает в разумную версию кода. */
        const val MAX_QR_NAME = 24
        const val MIN_OPACITY = 0.01f
        const val MIN_SPACING = 0.02f
        const val MAX_FILE_BYTES = 64 * 1024

        private fun finite(value: Float, fallback: Float): Float =
            if (value.isFinite()) value else fallback

        private fun Float.toPercent(): Int = kotlin.math.round(this * 100f).toInt()

        private fun Float.roundTo(scale: Int): Float {
            val factor = when (scale) {
                0 -> 1f
                1 -> 10f
                else -> 100f
            }
            return kotlin.math.round(this * factor) / factor
        }
    }
}

internal sealed class BrushPresetResult {
    class Ok(val preset: BrushPreset, val warnings: List<String> = emptyList()) : BrushPresetResult()
    class Error(val message: String) : BrushPresetResult()
}

/**
 * Текстовый формат `.vtbrush`.
 *
 * Формат намеренно простой и диффопригодный: заголовок `vtbrush 1`, дальше строки `ключ=значение`.
 * Неизвестные ключи игнорируются (совместимость вперёд), отсутствующие берут значения по умолчанию,
 * значения вне диапазона зажимаются с предупреждением, а мусор в числах и неизвестный инструмент —
 * это ошибка с внятным сообщением, а не молчаливо испорченный пресет.
 */
internal object BrushPresetFormat {
    const val EXTENSION = "vtbrush"
    private const val MAGIC = "vtbrush"
    private const val VERSION = 1
    /** Предел основы имени файла: длиннее — уже неудобно, и путь может упереться в лимит. */
    private const val MAX_FILE_STEM = 40

    fun encode(preset: BrushPreset): String {
        val clean = preset.sanitized()
        val builder = StringBuilder(256)
        builder.append(MAGIC).append(' ').append(VERSION).append('\n')
        builder.append("name=").append(escape(clean.name)).append('\n')
        builder.append("tool=").append(clean.tool.name).append('\n')
        builder.append("diameter=").append(clean.diameter).append('\n')
        builder.append("opacity=").append(clean.opacity).append('\n')
        builder.append("hardness=").append(clean.hardness).append('\n')
        builder.append("spacing=").append(clean.spacing).append('\n')
        builder.append("stabilizer=").append(if (clean.stabilizer) 1 else 0).append('\n')
        builder.append("stabilizer_strength=").append(clean.stabilizerStrength).append('\n')
        builder.append("interpolation=").append(clean.interpolation.name).append('\n')
        builder.append("taper_enabled=").append(if (clean.taper.enabled) 1 else 0).append('\n')
        builder.append("taper_entry=").append(clean.taper.entryLength).append('\n')
        builder.append("taper_exit=").append(clean.taper.exitLength).append('\n')
        builder.append("taper_strength=").append(clean.taper.strength).append('\n')
        builder.append("pressure_size=").append(clean.pressureSize).append('\n')
        builder.append("pressure_opacity=").append(clean.pressureOpacity).append('\n')
        builder.append("tilt_size=").append(clean.tiltSize).append('\n')
        return builder.toString()
    }

    fun decode(source: String): BrushPresetResult {
        // Блокнот сохраняет UTF-8 с BOM, и файл с «невидимым» первым символом раньше
        // отвергался как «это не пресет VibeToon» — на Windows это самый частый случай.
        val text = source.removePrefix("\uFEFF")
        if (text.isBlank()) return BrushPresetResult.Error("файл пресета пуст")
        if (text.length > BrushPreset.MAX_FILE_BYTES) return BrushPresetResult.Error("файл пресета слишком велик")
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
        if (lines.isEmpty()) return BrushPresetResult.Error("в файле нет данных")
        val header = lines.first().split(' ')
        if (header.getOrNull(0)?.lowercase() != MAGIC) {
            return BrushPresetResult.Error("это не пресет VibeToon: ожидался заголовок \"$MAGIC $VERSION\"")
        }
        val version = header.getOrNull(1)?.toIntOrNull()
            ?: return BrushPresetResult.Error("в заголовке пресета нет номера версии")
        if (version < 1) return BrushPresetResult.Error("некорректная версия пресета: $version")
        if (version > VERSION) {
            return BrushPresetResult.Error("версия пресета $version новее поддерживаемой ($VERSION)")
        }

        val values = HashMap<String, String>(24)
        for (line in lines.drop(1)) {
            val separator = line.indexOf('=')
            if (separator <= 0) return BrushPresetResult.Error("строка без \"=\": ${line.take(32)}")
            values[line.substring(0, separator).trim().lowercase()] = line.substring(separator + 1).trim()
        }

        val warnings = ArrayList<String>(4)
        fun number(key: String, fallback: Float): Float {
            val raw = values[key] ?: return fallback
            val parsed = raw.toFloatOrNull()
            if (parsed == null || !parsed.isFinite()) {
                warnings += "$key: \"$raw\" не число, взято $fallback"
                return fallback
            }
            return parsed
        }

        fun flag(key: String, fallback: Boolean): Boolean = when (values[key]?.lowercase()) {
            null -> fallback
            "1", "true", "yes", "on" -> true
            "0", "false", "no", "off" -> false
            else -> {
                warnings += "$key: ожидалось 0/1, взято ${if (fallback) 1 else 0}"
                fallback
            }
        }

        val tool = when (values["tool"]?.uppercase()) {
            null -> StudioTool.BRUSH
            "BRUSH" -> StudioTool.BRUSH
            "MARKER" -> StudioTool.MARKER
            "SMUDGE" -> StudioTool.SMUDGE
            "ERASER" -> StudioTool.ERASER
            else -> return BrushPresetResult.Error("неизвестный инструмент пресета: ${values["tool"]}")
        }
        val interpolation = when (values["interpolation"]?.uppercase()) {
            null -> StrokeInterpolation.SOFT
            "OFF" -> StrokeInterpolation.OFF
            "SOFT" -> StrokeInterpolation.SOFT
            "STRONG" -> StrokeInterpolation.STRONG
            else -> return BrushPresetResult.Error("неизвестная интерполяция: ${values["interpolation"]}")
        }

        val raw = BrushPreset(
            name = values["name"]?.let(::unescape) ?: "Brush",
            tool = tool,
            diameter = number("diameter", 18f),
            opacity = number("opacity", 1f),
            hardness = number("hardness", 0.6f),
            spacing = number("spacing", 0.12f),
            stabilizer = flag("stabilizer", true),
            stabilizerStrength = number("stabilizer_strength", 0.45f),
            interpolation = interpolation,
            taper = StrokeTaper(
                enabled = flag("taper_enabled", true),
                entryLength = number("taper_entry", 18f),
                exitLength = number("taper_exit", 26f),
                strength = number("taper_strength", 0.7f),
            ).sanitized(),
            pressureSize = number("pressure_size", 0.55f),
            pressureOpacity = number("pressure_opacity", 0.35f),
            tiltSize = number("tilt_size", 0f),
        )
        val clean = raw.sanitized()
        if (clean.name != raw.name.trim().take(BrushPreset.MAX_NAME)) warnings += "имя пресета обрезано"
        return BrushPresetResult.Ok(clean, warnings.toList())
    }

    fun read(path: Path): BrushPresetResult = try {
        if (!Files.exists(path)) {
            BrushPresetResult.Error("файл не найден: ${path.fileName}")
        } else if (Files.size(path) > BrushPreset.MAX_FILE_BYTES) {
            BrushPresetResult.Error("файл пресета слишком велик: ${Files.size(path)} байт")
        } else {
            decode(Files.readString(path))
        }
    } catch (e: Throwable) {
        BrushPresetResult.Error("не удалось прочитать пресет: ${e.message ?: e::class.simpleName}")
    }

    /**
     * Запись пресета атомарная: временный файл рядом, затем переименование поверх цели.
     * Прямая запись оставляла обрезанный `.vtbrush`, если приложение падало посреди
     * сохранения, — а пресет в библиотеке после этого уже не читался.
     */
    fun write(path: Path, preset: BrushPreset): BrushPresetResult = try {
        path.parent?.let { Files.createDirectories(it) }
        val temp = path.resolveSibling(path.fileName.toString() + ".tmp")
        Files.writeString(temp, encode(preset))
        runCatching {
            Files.move(
                temp, path,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
        }.recoverCatching {
            Files.move(temp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }.getOrThrow()
        BrushPresetResult.Ok(preset.sanitized())
    } catch (e: Throwable) {
        BrushPresetResult.Error("не удалось сохранить пресет: ${e.message ?: e::class.simpleName}")
    }

    /**
     * Имя файла, безопасное для диска.
     *
     * Кроме разделителей и управляющих символов учитываются правила Win32, которых нет в
     * POSIX: имена устройств (`CON`, `NUL`, `COM1`…) запрещены даже с расширением, а точки и
     * пробелы в конце имени система молча отбрасывает — пресет «CON» или «кисть.» раньше
     * сохранялся в файл, который нельзя создать или прочитать обратно.
     */
    fun fileNameFor(preset: BrushPreset): String {
        val base = preset.name.trim()
            .map { if (it.isLetterOrDigit() || it == '-' || it == '_' || it == ' ') it else '_' }
            .joinToString("")
            .trim()
            .replace(' ', '_')
            .trimEnd('.', ' ')
            .take(MAX_FILE_STEM)
            .trimEnd('.', ' ')
            .ifBlank { "brush" }
        val stem = if (isWindowsDeviceName(base)) "${base}_" else base
        return "$stem.$EXTENSION"
    }

    /** Занятые имена устройств Win32: `CON.vtbrush` — тоже устройство, а не файл. */
    private val WINDOWS_DEVICE_NAMES: Set<String> = buildSet {
        addAll(listOf("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$"))
        for (i in 1..9) {
            add("COM$i")
            add("LPT$i")
        }
    }

    internal fun isWindowsDeviceName(stem: String): Boolean {
        val upper = stem.uppercase()
        return upper.substringBefore('.') in WINDOWS_DEVICE_NAMES
    }

    private fun escape(name: String): String = name.replace("\n", " ").replace("\r", " ")

    private fun unescape(value: String): String = value.replace("\n", " ").replace("\r", " ").trim()
}

/**
 * Компактная строка для QR: `vtbrush1:` и короткие ключи через запятую.
 *
 * Значения квантованы (проценты, десятые доли пикселя), поэтому строка короткая — это
 * критично для QR: на версии 10 уровня M влезает 213 байт, а бюджет панели ещё меньше.
 */
internal object BrushPresetCodec {
    private const val PREFIX = "vtbrush1:"

    fun encodeCompact(preset: BrushPreset): String {
        val clean = preset.quantizedForShare()
        fun p(value: Float): Int = kotlin.math.round(value * 100f).toInt()
        val fields = ArrayList<String>(16)
        // Имя экранируется, а не «портится» заменой разделителей на пробелы: раньше пресет
        // «Ink, pen» после QR становился «Ink  pen», и получатель видел другое имя.
        fields += "n=${escapeName(clean.name)}"
        fields += "t=${toolLetter(clean.tool)}"
        fields += "d=${kotlin.math.round(clean.diameter * 10f).toInt()}"
        fields += "o=${p(clean.opacity)}"
        fields += "h=${p(clean.hardness)}"
        fields += "s=${p(clean.spacing)}"
        fields += "st=${if (clean.stabilizer) 1 else 0}"
        fields += "ss=${p(clean.stabilizerStrength)}"
        fields += "i=${interpolationLetter(clean.interpolation)}"
        fields += "te=${if (clean.taper.enabled) 1 else 0}"
        fields += "tl=${kotlin.math.round(clean.taper.entryLength * 10f).toInt()}"
        fields += "tx=${kotlin.math.round(clean.taper.exitLength * 10f).toInt()}"
        fields += "ts=${p(clean.taper.strength)}"
        fields += "ps=${p(clean.pressureSize)}"
        fields += "po=${p(clean.pressureOpacity)}"
        fields += "ti=${p(clean.tiltSize)}"
        return PREFIX + fields.joinToString(",")
    }

    fun decodeCompact(source: String): BrushPresetResult {
        // Строку пресета копируют из чата: BOM и переводы строк там тоже встречаются.
        val trimmed = source.removePrefix("\uFEFF").trim()
        if (!trimmed.startsWith(PREFIX)) {
            return BrushPresetResult.Error("это не компактный пресет кисти: ожидался префикс \"$PREFIX\"")
        }
        val body = trimmed.removePrefix(PREFIX)
        if (body.isBlank()) return BrushPresetResult.Error("компактный пресет пуст")
        val values = HashMap<String, String>(20)
        for (part in body.split(',')) {
            if (part.isBlank()) continue
            val separator = part.indexOf('=')
            if (separator <= 0) return BrushPresetResult.Error("поле без \"=\": ${part.take(24)}")
            values[part.substring(0, separator).trim()] = part.substring(separator + 1).trim()
        }
        val warnings = ArrayList<String>(3)
        fun number(key: String, fallback: Float, scale: Float = 1f): Float {
            val raw = values[key] ?: return fallback
            val parsed = raw.toFloatOrNull()
            if (parsed == null) {
                warnings += "$key: \"$raw\" не число"
                return fallback
            }
            return parsed / scale
        }

        val tool = when (values["t"]?.lowercase()) {
            null -> StudioTool.BRUSH
            "b" -> StudioTool.BRUSH
            "m" -> StudioTool.MARKER
            "s" -> StudioTool.SMUDGE
            "e" -> StudioTool.ERASER
            else -> return BrushPresetResult.Error("неизвестный инструмент: ${values["t"]}")
        }
        val interpolation = when (values["i"]?.lowercase()) {
            null -> StrokeInterpolation.SOFT
            "o" -> StrokeInterpolation.OFF
            "s" -> StrokeInterpolation.SOFT
            "t" -> StrokeInterpolation.STRONG
            else -> return BrushPresetResult.Error("неизвестная интерполяция: ${values["i"]}")
        }
        val preset = BrushPreset(
            name = values["n"]?.let(::unescapeName) ?: "Brush",
            tool = tool,
            diameter = number("d", 180f, 10f),
            opacity = number("o", 100f, 100f),
            hardness = number("h", 60f, 100f),
            spacing = number("s", 12f, 100f),
            stabilizer = values["st"] != "0",
            stabilizerStrength = number("ss", 45f, 100f),
            interpolation = interpolation,
            taper = StrokeTaper(
                enabled = values["te"] != "0",
                entryLength = number("tl", 180f, 10f),
                exitLength = number("tx", 260f, 10f),
                strength = number("ts", 70f, 100f),
            ),
            pressureSize = number("ps", 55f, 100f),
            pressureOpacity = number("po", 35f, 100f),
            tiltSize = number("ti", 0f, 100f),
        ).quantized()
        return BrushPresetResult.Ok(preset, warnings.toList())
    }

    /** Строка пресета → QR-матрица (для панели и печати). */
    fun encodeQr(preset: BrushPreset): QrEncodeResult = QrEncoder.encodeText(encodeCompact(preset))

    /** QR-матрица → пресет. */
    fun decodeQr(matrix: QrMatrix): BrushPresetResult = when (val decoded = QrDecoder.decode(matrix)) {
        is QrDecodeResult.Ok -> decodeCompact(String(decoded.payload, Charsets.UTF_8))
        is QrDecodeResult.Error -> BrushPresetResult.Error(decoded.message)
    }

    /** Картинка с QR → пресет (импорт по скриншоту/PNG). */
    fun decodeQr(bitmap: QrBitmap): BrushPresetResult = when (val decoded = QrImage.sample(bitmap)) {
        is QrDecodeResult.Ok -> decodeCompact(String(decoded.payload, Charsets.UTF_8))
        is QrDecodeResult.Error -> BrushPresetResult.Error(decoded.message)
    }

    private fun toolLetter(tool: StudioTool): String = when (tool) {
        StudioTool.MARKER -> "m"
        StudioTool.SMUDGE -> "s"
        StudioTool.ERASER -> "e"
        else -> "b"
    }

    /**
     * Экранирование имени внутри компактной строки: разделители полей (`=` и `,`) и `;`
     * заменяются на `%XX`, поэтому имя переживает QR без потери символов.
     */
    private fun escapeName(name: String): String = buildString(name.length + 4) {
        for (c in name) {
            when (c) {
                '%' -> append("%25")
                ',' -> append("%2C")
                ';' -> append("%3B")
                '=' -> append("%3D")
                else -> append(c)
            }
        }
    }

    /** Обратное к [escapeName]; одиночный `%` без пары остаётся как есть. */
    private fun unescapeName(value: String): String {
        if ('%' !in value) return value
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val code = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (code != null && code in 0x20..0x7E) {
                    out.append(code.toChar())
                    i += 3
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun interpolationLetter(mode: StrokeInterpolation): String = when (mode) {
        StrokeInterpolation.OFF -> "o"
        StrokeInterpolation.SOFT -> "s"
        StrokeInterpolation.STRONG -> "t"
    }
}
