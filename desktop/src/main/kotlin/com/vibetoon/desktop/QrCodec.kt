package com.vibetoon.desktop

/**
 * QR-код без внешних зависимостей: byte-режим, уровень коррекции M, версии 1–10.
 *
 * Нужен для шаринга пресетов кисти: пресет сериализуется в компактную строку
 * ([BrushPresetCodec.encodeCompact]), строка упаковывается в QR и показывается в панели кистей.
 * Обратный путь — [QrImage.sample] с картинки (скриншот/сохранённый PNG) и [QrDecoder.decode].
 *
 * Реализация повторяет спецификацию ISO/IEC 18004 в объёме byte-режима:
 * таблицы версий 1–10 для уровня M, порождающие полиномы Рида–Соломона над GF(256),
 * BCH для служебных полей формата и версии, выбор маски по штрафным баллам.
 */
internal class QrMatrix(val version: Int, val size: Int, private val cells: BooleanArray) {
    init {
        require(size == 17 + 4 * version) { "QR size $size does not match version $version" }
        require(cells.size == size * size) { "QR cell buffer does not match size" }
    }

    fun isDark(row: Int, col: Int): Boolean = cells[row * size + col]

    /** Пиксели картинки для предпросмотра: строка за строкой, ARGB. */
    fun toBitmap(scale: Int = 6, quietZone: Int = 4): QrBitmap = QrImage.render(this, scale, quietZone)
}

internal class QrBitmap(val width: Int, val height: Int, val argb: IntArray) {
    fun colorAt(x: Int, y: Int): Int = argb[y * width + x]
}

internal sealed class QrEncodeResult {
    class Ok(val matrix: QrMatrix) : QrEncodeResult()
    class Error(val message: String) : QrEncodeResult()
}

internal sealed class QrDecodeResult {
    class Ok(val payload: ByteArray) : QrDecodeResult()
    class Error(val message: String) : QrDecodeResult()
}

/** Арифметика GF(256) и коды Рида–Соломона для QR. */
private object Gf {
    val exp = IntArray(512)
    val log = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            exp[i] = x
            log[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) exp[i] = exp[i - 255]
    }

    fun mul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else exp[log[a] + log[b]]

    fun generator(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor mul(poly[j], exp[i])
            }
            poly = next
        }
        return poly
    }

    fun remainder(data: IntArray, eccLength: Int): IntArray {
        val generator = generator(eccLength)
        val buffer = IntArray(data.size + eccLength)
        data.copyInto(buffer, 0, 0, data.size)
        for (i in data.indices) {
            val coefficient = buffer[i]
            if (coefficient == 0) continue
            for (j in 1 until generator.size) {
                buffer[i + j] = buffer[i + j] xor mul(generator[j], coefficient)
            }
        }
        return buffer.copyOfRange(data.size, buffer.size)
    }

    /** Синдромы кодового слова: все нули — блок корректен (используется тестами). */
    fun syndromes(codeword: IntArray, eccLength: Int): IntArray {
        val out = IntArray(eccLength)
        for (i in 0 until eccLength) {
            var value = 0
            for (c in codeword) value = mul(value, exp[i]) xor c
            out[i] = value
        }
        return out
    }
}

internal object QrEncoder {
    private class BlockGroup(val count: Int, val dataLength: Int)

    private class VersionSpec(
        val totalCodewords: Int,
        val groups: Array<BlockGroup>,
        val eccPerBlock: Int,
        val alignment: IntArray,
    ) {
        val dataCodewords: Int get() = groups.sumOf { it.count * it.dataLength }
        val blockCount: Int get() = groups.sumOf { it.count }
    }

    /** Версии 1–10, уровень коррекции M. */
    private val specs: Array<VersionSpec> = arrayOf(
        VersionSpec(26, arrayOf(BlockGroup(1, 16)), 10, intArrayOf()),
        VersionSpec(44, arrayOf(BlockGroup(1, 28)), 16, intArrayOf(6, 18)),
        VersionSpec(70, arrayOf(BlockGroup(1, 44)), 26, intArrayOf(6, 22)),
        VersionSpec(100, arrayOf(BlockGroup(2, 32)), 18, intArrayOf(6, 26)),
        VersionSpec(134, arrayOf(BlockGroup(2, 43)), 24, intArrayOf(6, 30)),
        VersionSpec(172, arrayOf(BlockGroup(4, 27)), 16, intArrayOf(6, 34)),
        VersionSpec(196, arrayOf(BlockGroup(4, 31)), 18, intArrayOf(6, 22, 38)),
        VersionSpec(242, arrayOf(BlockGroup(2, 38), BlockGroup(2, 39)), 22, intArrayOf(6, 24, 42)),
        VersionSpec(292, arrayOf(BlockGroup(3, 36), BlockGroup(2, 37)), 22, intArrayOf(6, 26, 46)),
        VersionSpec(346, arrayOf(BlockGroup(4, 43), BlockGroup(1, 44)), 26, intArrayOf(6, 28, 50)),
    )

    const val MAX_VERSION = 10

    /** Сколько байт полезной нагрузки влезает в максимальную версию. */
    val maxPayloadBytes: Int get() = specs.last().dataCodewords - 3

    fun encode(payload: ByteArray): QrEncodeResult {
        val version = pickVersion(payload.size)
            ?: return QrEncodeResult.Error(
                "пресет слишком велик для QR: ${payload.size} байт, максимум $maxPayloadBytes",
            )
        val spec = specs[version - 1]
        val codewords = buildCodewords(payload, spec, version)
        var best: QrMatrix? = null
        var bestScore = Int.MAX_VALUE
        for (mask in 0 until 8) {
            val matrix = buildMatrix(version, spec, codewords, mask)
            val score = penalty(matrix)
            if (score < bestScore) {
                bestScore = score
                best = matrix
            }
        }
        return QrEncodeResult.Ok(best ?: return QrEncodeResult.Error("QR: не удалось собрать матрицу"))
    }

    fun encodeText(text: String): QrEncodeResult = encode(text.toByteArray(Charsets.UTF_8))

    /** Остаток Рида–Соломона: открыт тестам, чтобы структуру блоков можно было проверить отдельно. */
    fun eccRemainder(data: IntArray, eccLength: Int): IntArray = Gf.remainder(data, eccLength)

    /** Синдромы кодового слова: все нули означают корректный блок коррекции. */
    fun eccSyndromes(codeword: IntArray, eccLength: Int): IntArray = Gf.syndromes(codeword, eccLength)

    private fun pickVersion(bytes: Int): Int? {
        for (version in 1..MAX_VERSION) {
            val capacityBits = specs[version - 1].dataCodewords * 8
            val headerBits = 4 + if (version >= 10) 16 else 8
            if (headerBits + bytes * 8 <= capacityBits) return version
        }
        return null
    }

    private fun buildCodewords(payload: ByteArray, spec: VersionSpec, version: Int): IntArray {
        val capacityBits = spec.dataCodewords * 8
        val bits = BooleanArray(capacityBits)
        var cursor = 0

        fun put(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                if (cursor < bits.size) bits[cursor] = (value shr i) and 1 == 1
                cursor++
            }
        }

        put(MODE_BYTE, 4)
        put(payload.size, if (version >= 10) 16 else 8)
        for (byte in payload) put(byte.toInt() and 0xFF, 8)

        // Терминатор, выравнивание по байту и стандартные заполнители 0xEC/0x11.
        if (capacityBits - cursor >= 4) put(0, 4)
        while (cursor % 8 != 0 && cursor < capacityBits) put(0, 1)
        var pad = 0
        while (cursor < capacityBits) {
            put(if (pad % 2 == 0) 0xEC else 0x11, 8)
            pad++
        }

        val data = IntArray(spec.dataCodewords) { index ->
            var value = 0
            for (bit in 0 until 8) {
                value = value shl 1
                if (bits[index * 8 + bit]) value = value or 1
            }
            value
        }

        val blocks = ArrayList<IntArray>(spec.blockCount)
        var offset = 0
        for (group in spec.groups) {
            repeat(group.count) {
                blocks += data.copyOfRange(offset, offset + group.dataLength)
                offset += group.dataLength
            }
        }
        val ecc = blocks.map { Gf.remainder(it, spec.eccPerBlock) }

        val out = IntArray(spec.totalCodewords)
        var outIndex = 0
        val longest = blocks.maxOf { it.size }
        for (i in 0 until longest) {
            for (block in blocks) {
                if (i < block.size) out[outIndex++] = block[i]
            }
        }
        for (i in 0 until spec.eccPerBlock) {
            for (block in ecc) out[outIndex++] = block[i]
        }
        return out
    }

    private fun buildMatrix(version: Int, spec: VersionSpec, codewords: IntArray, mask: Int): QrMatrix {
        val size = 17 + 4 * version
        val cells = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)

        fun setFunction(row: Int, col: Int, dark: Boolean) {
            cells[row * size + col] = dark
            isFunction[row * size + col] = true
        }

        fun finder(row0: Int, col0: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val row = row0 + dr
                    val col = col0 + dc
                    if (row < 0 || row >= size || col < 0 || col >= size) continue
                    val inside = dr in 0..6 && dc in 0..6
                    val dark = inside && (dr == 0 || dr == 6 || dc == 0 || dc == 6 || (dr in 2..4 && dc in 2..4))
                    setFunction(row, col, dark)
                }
            }
        }

        finder(0, 0)
        finder(0, size - 7)
        finder(size - 7, 0)

        for (i in 8 until size - 8) {
            setFunction(6, i, i % 2 == 0)
            setFunction(i, 6, i % 2 == 0)
        }

        val centers = spec.alignment
        if (centers.isNotEmpty()) {
            for (i in centers.indices) {
                for (j in centers.indices) {
                    val corner = (i == 0 && j == 0) || (i == 0 && j == centers.lastIndex) ||
                        (i == centers.lastIndex && j == 0)
                    if (corner) continue
                    for (dr in -2..2) {
                        for (dc in -2..2) {
                            val ring = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc))
                            setFunction(centers[i] + dr, centers[j] + dc, ring != 1)
                        }
                    }
                }
            }
        }

        // Тёмный модуль и резерв под поля формата.
        setFunction(size - 8, 8, true)
        for (i in 0 until 9) {
            if (!isFunction[8 * size + i]) setFunction(8, i, false)
            if (!isFunction[i * size + 8]) setFunction(i, 8, false)
        }
        for (i in 0 until 8) {
            if (!isFunction[8 * size + (size - 1 - i)]) setFunction(8, size - 1 - i, false)
            if (!isFunction[(size - 1 - i) * size + 8]) setFunction(size - 1 - i, 8, false)
        }

        if (version >= 7) {
            val versionBits = versionBits(version)
            for (i in 0 until 18) {
                val dark = (versionBits shr i) and 1 == 1
                val row = i / 3
                val col = size - 11 + i % 3
                setFunction(row, col, dark)
                setFunction(col, row, dark)
            }
        }

        // Данные: зигзаг по два столбца снизу вверх, обходя столбец тайминга.
        val dataBits = BooleanArray(codewords.size * 8)
        for (i in codewords.indices) {
            val value = codewords[i]
            for (bit in 0 until 8) dataBits[i * 8 + bit] = (value shr (7 - bit)) and 1 == 1
        }
        var bitIndex = 0
        var col = size - 1
        var upward = true
        while (col > 0) {
            if (col == 6) col--
            val rows = if (upward) (size - 1) downTo 0 else 0 until size
            for (row in rows) {
                for (c in intArrayOf(col, col - 1)) {
                    if (isFunction[row * size + c]) continue
                    val dark = if (bitIndex < dataBits.size) dataBits[bitIndex] else false
                    bitIndex++
                    cells[row * size + c] = dark
                }
            }
            upward = !upward
            col -= 2
        }

        // Маска и служебное поле формата.
        for (row in 0 until size) {
            for (c in 0 until size) {
                if (isFunction[row * size + c]) continue
                if (maskAt(mask, row, c)) cells[row * size + c] = !cells[row * size + c]
            }
        }
        val format = formatBits(mask)
        for (i in 0 until 6) setFunction(8, i, (format shr i) and 1 == 1)
        setFunction(8, 7, (format shr 6) and 1 == 1)
        setFunction(8, 8, (format shr 7) and 1 == 1)
        setFunction(7, 8, (format shr 8) and 1 == 1)
        for (i in 9 until 15) setFunction(14 - i, 8, (format shr i) and 1 == 1)
        for (i in 0 until 8) setFunction(size - 1 - i, 8, (format shr i) and 1 == 1)
        for (i in 8 until 15) setFunction(8, size - 15 + i, (format shr i) and 1 == 1)
        setFunction(size - 8, 8, true)
        return QrMatrix(version, size, cells)
    }

    private fun penalty(matrix: QrMatrix): Int {
        val size = matrix.size
        var score = 0
        for (row in 0 until size) {
            var run = 1
            for (col in 1 until size) {
                if (matrix.isDark(row, col) == matrix.isDark(row, col - 1)) {
                    run++
                } else {
                    if (run >= 5) score += 3 + run - 5
                    run = 1
                }
            }
            if (run >= 5) score += 3 + run - 5
        }
        for (col in 0 until size) {
            var run = 1
            for (row in 1 until size) {
                if (matrix.isDark(row, col) == matrix.isDark(row - 1, col)) {
                    run++
                } else {
                    if (run >= 5) score += 3 + run - 5
                    run = 1
                }
            }
            if (run >= 5) score += 3 + run - 5
        }
        for (row in 0 until size - 1) {
            for (col in 0 until size - 1) {
                val value = matrix.isDark(row, col)
                if (matrix.isDark(row, col + 1) == value && matrix.isDark(row + 1, col) == value &&
                    matrix.isDark(row + 1, col + 1) == value
                ) {
                    score += 3
                }
            }
        }
        for (row in 0 until size) {
            for (col in 0..size - 11) {
                val pattern = BooleanArray(11) { matrix.isDark(row, col + it) }
                if (matchesFinderLike(pattern)) score += 40
            }
        }
        for (col in 0 until size) {
            for (row in 0..size - 11) {
                val pattern = BooleanArray(11) { matrix.isDark(row + it, col) }
                if (matchesFinderLike(pattern)) score += 40
            }
        }
        var dark = 0
        for (i in 0 until size * size) if (matrix.isDark(i / size, i % size)) dark++
        val percent = dark * 100 / (size * size)
        val deviation = kotlin.math.abs(percent - 50) / 5
        score += deviation * 10
        return score
    }

    private fun matchesFinderLike(pattern: BooleanArray): Boolean {
        val first = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
        val second = booleanArrayOf(false, false, false, false, true, false, true, true, true, false, true)
        var firstMatch = true
        var secondMatch = true
        for (i in pattern.indices) {
            if (pattern[i] != first[i]) firstMatch = false
            if (pattern[i] != second[i]) secondMatch = false
        }
        return firstMatch || secondMatch
    }

    /** Биты поля формата: уровень M (00) и номер маски, BCH(15,5), XOR 0x5412. */
    fun formatBits(mask: Int): Int {
        val data = (ECC_FORMAT_M) shl 3 or mask
        return ((data shl 10) or bchRemainder(data, 0x537, 10)) xor 0x5412
    }

    /** Биты версии: BCH(18,6) с порождающим 0x1F25 (только для версий 7+). */
    fun versionBits(version: Int): Int = (version shl 12) or bchRemainder(version, 0x1F25, 12)

    private fun bchRemainder(value: Int, polynomial: Int, pad: Int): Int {
        var register = value shl pad
        var bit = pad + Integer.toBinaryString(value).length - 1
        while (bit >= pad) {
            if ((register shr bit) and 1 == 1) register = register xor (polynomial shl (bit - pad))
            bit--
        }
        return register and ((1 shl pad) - 1)
    }

    fun maskAt(mask: Int, row: Int, col: Int): Boolean = when (mask) {
        0 -> (row + col) % 2 == 0
        1 -> row % 2 == 0
        2 -> col % 3 == 0
        3 -> (row + col) % 3 == 0
        4 -> (row / 2 + col / 3) % 2 == 0
        5 -> (row * col) % 2 + (row * col) % 3 == 0
        6 -> ((row * col) % 2 + (row * col) % 3) % 2 == 0
        else -> ((row + col) % 2 + (row * col) % 3) % 2 == 0
    }

    private const val MODE_BYTE = 0b0100
    private const val ECC_FORMAT_M = 0b00
}

internal object QrDecoder {
    private class Spec(
        val totalCodewords: Int,
        val dataLengths: IntArray,
        val eccPerBlock: Int,
        val alignment: IntArray,
    )

    private val specs: Array<Spec> = arrayOf(
            Spec(26, intArrayOf(16), 10, intArrayOf()),
            Spec(44, intArrayOf(28), 16, intArrayOf(6, 18)),
            Spec(70, intArrayOf(44), 26, intArrayOf(6, 22)),
            Spec(100, intArrayOf(32, 32), 18, intArrayOf(6, 26)),
            Spec(134, intArrayOf(43, 43), 24, intArrayOf(6, 30)),
            Spec(172, intArrayOf(27, 27, 27, 27), 16, intArrayOf(6, 34)),
            Spec(196, intArrayOf(31, 31, 31, 31), 18, intArrayOf(6, 22, 38)),
            Spec(242, intArrayOf(38, 38, 39, 39), 22, intArrayOf(6, 24, 42)),
            Spec(292, intArrayOf(36, 36, 36, 37, 37), 22, intArrayOf(6, 26, 46)),
        Spec(346, intArrayOf(43, 43, 43, 43, 44), 26, intArrayOf(6, 28, 50)),
    )

    fun decode(matrix: QrMatrix): QrDecodeResult {
        val version = (matrix.size - 17) / 4
        if (version < 1 || version > specs.size) {
            return QrDecodeResult.Error("QR: неподдерживаемый размер ${matrix.size}")
        }
        val spec = specs[version - 1]
        val size = matrix.size
        val mask = readMask(matrix) ?: return QrDecodeResult.Error("QR: повреждено поле формата")
        val isFunction = functionMap(size, version, spec.alignment)
        val bits = ArrayList<Boolean>(spec.totalCodewords * 8)
        var col = size - 1
        var upward = true
        while (col > 0) {
            if (col == 6) col--
            val rows = if (upward) (size - 1) downTo 0 else 0 until size
            for (row in rows) {
                for (c in intArrayOf(col, col - 1)) {
                    if (isFunction[row * size + c]) continue
                    var dark = matrix.isDark(row, c)
                    if (QrEncoder.maskAt(mask, row, c)) dark = !dark
                    bits.add(dark)
                }
            }
            upward = !upward
            col -= 2
        }
        if (bits.size < spec.totalCodewords * 8) return QrDecodeResult.Error("QR: мало данных")
        val codewords = IntArray(spec.totalCodewords) { index ->
            var value = 0
            for (bit in 0 until 8) {
                value = value shl 1
                if (bits[index * 8 + bit]) value = value or 1
            }
            value
        }

        val blockCount = spec.dataLengths.size
        val dataBlocks = Array(blockCount) { IntArray(spec.dataLengths[it]) }
        val eccBlocks = Array(blockCount) { IntArray(spec.eccPerBlock) }
        var cursor = 0
        val longest = spec.dataLengths.max()
        for (i in 0 until longest) {
            for (block in 0 until blockCount) {
                if (i < spec.dataLengths[block]) dataBlocks[block][i] = codewords[cursor++]
            }
        }
        for (i in 0 until spec.eccPerBlock) {
            for (block in 0 until blockCount) eccBlocks[block][i] = codewords[cursor++]
        }

        val data = IntArray(spec.dataLengths.sum())
        var offset = 0
        for (block in dataBlocks) {
            block.copyInto(data, offset)
            offset += block.size
        }
        return parsePayload(data, version)
    }

    /**
     * Три поисковых узора на месте? Это единственный надёжный признак версии при чтении с
     * картинки: подсетка настоящего символа (меньшая «версия») тоже может «декодироваться»,
     * потому что поле формата лежит рядом с началом координат и читается одинаково.
     */
    fun hasFinderPatterns(matrix: QrMatrix): Boolean {
        val size = matrix.size
        if (size < 21) return false
        fun finder(row0: Int, col0: Int): Boolean {
            for (dr in 0..6) {
                for (dc in 0..6) {
                    val expected = dr == 0 || dr == 6 || dc == 0 || dc == 6 || (dr in 2..4 && dc in 2..4)
                    if (matrix.isDark(row0 + dr, col0 + dc) != expected) return false
                }
            }
            return true
        }
        return finder(0, 0) && finder(0, size - 7) && finder(size - 7, 0)
    }

    /** Матрица служебных модулей: та же раскладка, что и при сборке. */
    fun functionMap(size: Int, version: Int, alignment: IntArray): BooleanArray {
        val map = BooleanArray(size * size)
        fun mark(row: Int, col: Int) {
            if (row in 0 until size && col in 0 until size) map[row * size + col] = true
        }
        for (dr in -1..7) {
            for (dc in -1..7) {
                mark(dr, dc)
                mark(dr, size - 7 + dc)
                mark(size - 7 + dr, dc)
            }
        }
        for (i in 0 until size) {
            map[6 * size + i] = true
            map[i * size + 6] = true
        }
        if (alignment.isNotEmpty()) {
            for (i in alignment.indices) {
                for (j in alignment.indices) {
                    val corner = (i == 0 && j == 0) || (i == 0 && j == alignment.lastIndex) ||
                        (i == alignment.lastIndex && j == 0)
                    if (corner) continue
                    for (dr in -2..2) {
                        for (dc in -2..2) mark(alignment[i] + dr, alignment[j] + dc)
                    }
                }
            }
        }
        for (i in 0 until 9) {
            mark(8, i)
            mark(i, 8)
        }
        for (i in 0 until 8) {
            mark(8, size - 1 - i)
            mark(size - 1 - i, 8)
        }
        if (version >= 7) {
            for (i in 0 until 18) {
                val row = i / 3
                val col = size - 11 + i % 3
                mark(row, col)
                mark(col, row)
            }
        }
        return map
    }

    private fun readMask(matrix: QrMatrix): Int? {
        val size = matrix.size
        var format = 0
        for (i in 0 until 6) if (matrix.isDark(8, i)) format = format or (1 shl i)
        if (matrix.isDark(8, 7)) format = format or (1 shl 6)
        if (matrix.isDark(8, 8)) format = format or (1 shl 7)
        if (matrix.isDark(7, 8)) format = format or (1 shl 8)
        for (i in 9 until 15) if (matrix.isDark(14 - i, 8)) format = format or (1 shl i)
        val unmasked = format xor 0x5412
        val ecc = (unmasked shr 13) and 0b11
        if (ecc != 0b00) return null   // принимаем только уровень M
        return (unmasked shr 10) and 0b111
    }

    private fun parsePayload(data: IntArray, version: Int): QrDecodeResult {
        var cursor = 0
        fun take(count: Int): Int {
            var value = 0
            repeat(count) {
                value = value shl 1
                val byteIndex = cursor / 8
                if (byteIndex < data.size) {
                    val bit = (data[byteIndex] shr (7 - cursor % 8)) and 1
                    value = value or bit
                }
                cursor++
            }
            return value
        }

        val mode = take(4)
        if (mode != 0b0100) return QrDecodeResult.Error("QR: поддерживается только byte-режим (mode=$mode)")
        val length = take(if (version >= 10) 16 else 8)
        if (length < 0 || length > data.size) return QrDecodeResult.Error("QR: некорректная длина $length")
        val payload = ByteArray(length)
        for (i in 0 until length) payload[i] = take(8).toByte()
        return QrDecodeResult.Ok(payload)
    }
}

internal object QrImage {
    fun render(matrix: QrMatrix, scale: Int = 6, quietZone: Int = 4): QrBitmap {
        val moduleScale = scale.coerceIn(1, 32)
        val border = quietZone.coerceIn(0, 16)
        val side = (matrix.size + border * 2) * moduleScale
        // Фон светлый: тёмные модули только дорисовываются. (Инициализация тёмным давала
        // полностью чёрную картинку, и декодер не мог найти поисковый узор.)
        val pixels = IntArray(side * side) { LIGHT }
        for (row in 0 until matrix.size) {
            for (col in 0 until matrix.size) {
                if (!matrix.isDark(row, col)) continue
                val left = (col + border) * moduleScale
                val top = (row + border) * moduleScale
                for (y in top until top + moduleScale) {
                    val base = y * side
                    for (x in left until left + moduleScale) pixels[base + x] = DARK
                }
            }
        }
        return QrBitmap(side, side, pixels)
    }

    /**
     * Читает QR с растровой картинки (скриншот панели или сохранённый PNG).
     *
     * Картинка бинаризуется, тёмные модули ограничиваются прямоугольником, после чего
     * перебираются допустимые версии: шаг модуля и позиция оцениваются по габаритам, каждый
     * модуль читается по большинству голосов в окне 3×3. Первая успешно декодированная версия
     * и считается ответом.
     */
    fun sample(bitmap: QrBitmap): QrDecodeResult {
        val dark = BooleanArray(bitmap.width * bitmap.height)
        var minY = Int.MAX_VALUE
        var maxY = -1
        for (y in 0 until bitmap.height) {
            val base = y * bitmap.width
            for (x in 0 until bitmap.width) {
                val pixel = bitmap.argb[base + x]
                val luma = (((pixel shr 16) and 0xFF) * 299 + ((pixel shr 8) and 0xFF) * 587 +
                    (pixel and 0xFF) * 114) / 1000
                if (luma < 128) {
                    dark[base + x] = true
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxY < 0) return QrDecodeResult.Error("QR: на картинке нет тёмных модулей")

        // Верхняя тёмная строка — верхняя кромка левого верхнего поисковика, а первый
        // тёмный прогон в ней — его внешнее кольцо шириной ровно 7 модулей. Размер модуля
        // берётся отсюда: граница всех тёмных точек символом НЕ является (правый нижний
        // угол почти наверняка светлый), и оценка «по габаритам» ломается.
        val topRowBase = minY * bitmap.width
        var runStart = -1
        var runLength = 0
        for (x in 0 until bitmap.width) {
            if (dark[topRowBase + x]) {
                if (runStart < 0) runStart = x
                runLength++
            } else if (runStart >= 0) {
                break
            }
        }
        val originY = minY
        if (runStart < 0 || runLength < 7) return QrDecodeResult.Error("QR: не найден поисковый узор")
        val module = runLength / 7.0
        if (module < 1.0) return QrDecodeResult.Error("QR: модули слишком мелкие (${module}px)")

        var lastError = "нет попыток"
        // От большей версии к меньшей и с обязательными поисковыми узорами: меньшая версия —
        // это подсетка символа, и без проверки она иногда «декодируется» в мусорные байты.
        for (version in QrEncoder.MAX_VERSION downTo 1) {
            val size = 17 + 4 * version
            if (runStart + size * module > bitmap.width + module) {
                lastError = "v=$version skipped by width"
                continue
            }
            if (originY + size * module > bitmap.height + module) continue
            val cells = BooleanArray(size * size)
            for (row in 0 until size) {
                for (col in 0 until size) {
                    val centerX = runStart + (col + 0.5) * module
                    val centerY = originY + (row + 0.5) * module
                    var votes = 0
                    var total = 0
                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            val px = (centerX + dx * module * 0.25).toInt()
                            val py = (centerY + dy * module * 0.25).toInt()
                            if (px < 0 || py < 0 || px >= bitmap.width || py >= bitmap.height) continue
                            total++
                            if (dark[py * bitmap.width + px]) votes++
                        }
                    }
                    cells[row * size + col] = total > 0 && votes * 2 >= total
                }
            }
            val matrix = QrMatrix(version, size, cells)
            if (!QrDecoder.hasFinderPatterns(matrix)) {
                lastError = "v=$version: no finder patterns"
                continue
            }
            when (val decoded = QrDecoder.decode(matrix)) {
                is QrDecodeResult.Ok -> return decoded
                is QrDecodeResult.Error -> lastError = "v=$version: ${decoded.message}"
            }
        }
        return QrDecodeResult.Error(
            "QR: не удалось прочитать код с картинки (module=$module, origin=$runStart,$originY, " +
                "image=${bitmap.width}x${bitmap.height}, last=$lastError)",
        )
    }

    private const val DARK = -0x1000000
    private const val LIGHT = -0x1
}
