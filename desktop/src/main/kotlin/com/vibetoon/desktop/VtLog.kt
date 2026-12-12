package com.vibetoon.desktop

import java.io.FileOutputStream
import java.io.IOException
import java.io.PrintStream
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.nio.charset.Charset
import java.nio.charset.CharsetEncoder
import java.nio.charset.CodingErrorAction
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

/**
 * Единая точка логирования для ручного теста на Windows.
 *
 * Зачем: консольное окно у portable-сборки легко потерять/закрыть, а «молчаливые» отказы
 * (PSD не открылся, рендерер не выдал первый кадр) без текста невозможно разобрать.
 * Поэтому каждая запись идёт **и** в stderr (окно консоли), **и** в файл
 * `%USERPROFILE%\.vibetoon\vibetoon.log`, который тестировщик может просто прислать.
 *
 * Формат: `2026-12-07 21:14:02.417 [render] W ...`. Потокобезопасно, без зависимостей.
 */
internal object VtLog {
    private const val MAX_BYTES = 8L * 1024 * 1024
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val dropped = AtomicLong()
    private var logFile: Path? = null
    private var mirrorToConsole = true
    /** Кодировка консоли: в неё печатается зеркало лога (файл всегда UTF-8). */
    private var console: Charset = Charsets.UTF_8

    /** Каталог данных приложения: `~/.vibetoon` (или `%USERPROFILE%\.vibetoon`). */
    fun dataDir(): Path = Paths.get(System.getProperty("user.home") ?: ".", ".vibetoon")

    fun logPath(): Path? = logFile

    /** Открывает файл лога, ставит обработчики необработанных исключений. Идемпотентно. */
    fun install() {
        if (logFile != null) return
        installConsole()
        val dir = dataDir()
        runCatching { Files.createDirectories(dir) }
        val file = dir.resolve("vibetoon.log")
        runCatching {
            if (Files.exists(file) && Files.size(file) > MAX_BYTES) {
                Files.move(file, dir.resolve("vibetoon.prev.log"), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            Files.createDirectories(dir)
            logFile = file
            // BOM в начале файла: без него PowerShell 5.1 (`Get-Content`) и часть редакторов
            // читают UTF-8 как ANSI/CP1251 и снова показывают «╨╖╨░╨┐╨╕╤Б╨░╨╜» вместо текста.
            if (Files.notExists(file) || Files.size(file) == 0L) {
                runCatching { Files.write(file, FILE_BOM, StandardOpenOption.CREATE, StandardOpenOption.APPEND) }
            }
            file.toString()
        }.onFailure { System.err.println("VibeToon: лог-файл недоступен ($it); пишем только в консоль") }
        mirrorToConsole = true

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            e("crash", "необработанное исключение в потоке ${thread.name}", throwable)
        }

        i("app", buildString {
            append("VibeToon запускается: java=").append(System.getProperty("java.version"))
            append(" os=").append(System.getProperty("os.name")).append(' ').append(System.getProperty("os.version"))
            append(" arch=").append(System.getProperty("os.arch"))
            append(" user.dir=").append(System.getProperty("user.dir"))
            append(" log=").append(logFile?.toString() ?: "-")
        })
    }

    fun i(tag: String, message: String) = write("I", tag, message, null)

    fun w(tag: String, message: String) = write("W", tag, message, null)

    fun e(tag: String, message: String, error: Throwable? = null) = write("E", tag, message, error)

    private fun write(level: String, tag: String, message: String, error: Throwable?) {
        val time = LocalDateTime.now().format(stamp)
        val thread = Thread.currentThread().name
        val line = "$time [$tag] $level $thread: $message"
        if (mirrorToConsole) System.err.println(consoleLine(line, console))
        val file = logFile ?: return
        val bytes = encodeRecord(line, error)
        synchronized(this) {
            try {
                Files.write(file, bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            } catch (io: IOException) {
                // Файл занят/диск полон: не роняем приложение из-за логирования.
                if (dropped.incrementAndGet() == 1L) {
                    System.err.println("VibeToon: запись лога в файл не удалась ($io)")
                }
                mirrorToConsole = true
            }
        }
    }

    /**
     * Консольный поток в кодировке самой консоли.
     *
     * Раньше здесь принудительно ставился UTF-8 «для файла и консоли». Файл от этого стал
     * правильным, а консоль — нет: `cmd.exe`/PowerShell на русской Windows печатают в CP866,
     * поэтому UTF-8-байты показывались как «╨╖╨░╨┐╨╕╤Б╨░╨╜», а длинное тире — как «тАФ»
     * (это ровно те кракозябры из отчёта). Теперь stderr собирается с кодировкой консоли,
     * а непредставимые символы заменяются ASCII-аналогами.
     */
    private fun installConsole() {
        console = runCatching { consoleCharset() }.getOrDefault(Charsets.UTF_8)
        runCatching {
            System.setErr(PrintStream(FileOutputStream(java.io.FileDescriptor.err), true, console))
        }.onFailure { System.err.println("VibeToon: stderr остаётся в системной кодировке (${it.message})") }
    }

    /**
     * Кодировка, в которой печатает консоль: у JVM это `sun.stdout.encoding` (JDK 8..18),
     * `stdout.encoding` (JDK 19+) или `native.encoding`. Если ничего не известно —
     * системная кодировка: печатать «по-своему» всё равно нельзя, выйдут кракозябры.
     */
    internal fun consoleCharset(): Charset {
        val candidates = listOf(
            System.getProperty("sun.stdout.encoding"),
            System.getProperty("stdout.encoding"),
            System.getProperty("native.encoding"),
        )
        for (name in candidates) {
            if (name.isNullOrBlank()) continue
            val charset = runCatching { Charset.forName(name) }.getOrNull() ?: continue
            if (charset.canEncode()) return charset
        }
        return Charset.defaultCharset()
    }

    /**
     * Готовит строку к печати в консоли с кодировкой [charset].
     *
     * Типографские символы («—», ««», «»», «…», «✓») в CP866/CP1251 не представимы, и без
     * замены они превращались в «тАФ» и «?». Для консоли (не для файла!) они заменяются
     * ASCII-аналогами; всё остальное, что не кодируется, печатается как «?».
     */
    internal fun consoleLine(line: String, charset: Charset): String {
        val encoder = runCatching { encoderFor(charset) }.getOrNull() ?: return line
        val out = StringBuilder(line.length + 8)
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            val chars = Character.charCount(cp)
            val replacement = ASCII_ALIASES[cp]
            when {
                replacement != null -> out.append(replacement)
                encoder.canEncode(line.substring(i, i + chars)) -> out.appendCodePoint(cp)
                else -> out.append('?')
            }
            i += chars
        }
        return out.toString()
    }

    private fun encoderFor(charset: Charset): CharsetEncoder =
        charset.newEncoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)

    /**
     * Запись лога в байтах строго UTF-8.
     *
     * Вынесено отдельной функцией, потому что раньше кодировку задавала «системная»
     * (на русской Windows — CP1251): файл лога не читался как UTF-8, а имена слоёв PSD
     * превращались в «?Обычный слой». Тест кодировки проверяет именно эту функцию —
     * она же используется при записи, так что проверка не расходится с поведением.
     */
    internal fun encodeRecord(line: String, error: Throwable? = null): ByteArray {
        val text = buildString {
            append(line).append('\n')
            if (error != null) append(stackTrace(error))
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    companion object {
        /** BOM UTF-8: по нему Windows-инструменты (PowerShell 5.1, часть редакторов) узнают UTF-8. */
        internal val FILE_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

        /**
         * ASCII-аналоги символов, которых нет в консольных кодировках Windows.
         * Ключ — код символа, значение — то, что безопасно печатать в любой кодировке.
         */
        private val ASCII_ALIASES: Map<Int, String> = mapOf(
            0x2014 to "-",    // —
            0x2013 to "-",    // –
            0x2015 to "-",    // ―
            0x2212 to "-",    // −
            0x00AB to "\"",   // «
            0x00BB to "\"",   // »
            0x201C to "\"",   // “
            0x201D to "\"",   // ”
            0x201E to "\"",   // „
            0x2026 to "...",  // …
            0x2192 to "->",   // →
            0x2190 to "<-",   // ←
            0x2265 to ">=",   // ≥
            0x2264 to "<=",   // ≤
            0x00D7 to "x",    // ×
            0x00B7 to ".",    // ·
            0x2022 to "*",    // •
            0x2713 to "ok",   // ✓
            0x2717 to "x",    // ✗
            0x26A0 to "!",    // ⚠
            0x00B1 to "+/-",  // ±
            0x00A0 to " ",    // неразрывный пробел
        )
    }

    private fun stackTrace(error: Throwable): String {
        val writer = StringWriter()
        PrintWriter(writer).use { error.printStackTrace(it) }
        val text = writer.toString()
        // Каждая строка стека начинается с отступа — так же, как в консоли JVM: строку
        // легко отличить от записи лога и при этом ничего не переписываем.
        return if (text.endsWith("\n")) text else text + "\n"
    }
}
