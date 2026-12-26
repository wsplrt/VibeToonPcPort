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
        // Sprint 25: консоль переключается на UTF-8 ДО создания System.err.
        //
        // Первопричина «кракозябр после [warmup]»: кодовую страницу консоли менял нативный
        // хост уже посреди сессии (`SetConsoleOutputCP(CP_UTF8)` в прогреве). JVM к этому
        // моменту создала свой PrintStream с кодировкой CP866/CP1251, поэтому всё, что
        // печаталось после `[warmup]` (начиная с `хост создан`), уходило в консоль байтами
        // старой кодировки, а консоль читала их как UTF-8. Теперь кодировка одна на процесс
        // и выставлена заранее — до первой строки журнала.
        val utf8Console = requestUtf8Console()
        installConsole(utf8Console)
        val dir = dataDir()
        runCatching { Files.createDirectories(dir) }
        val file = dir.resolve("vibetoon.log")
        runCatching {
            if (Files.exists(file) && Files.size(file) > MAX_BYTES) {
                Files.move(file, dir.resolve("vibetoon.prev.log"), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            // Файл мог остаться от сборки, которая писала в системной кодировке (или в него
            // дописали строки нативной консоли): тогда после UTF-8-строк идут «кракозябры».
            // Дописывать UTF-8 в такой файл нельзя — он навсегда останется нечитаемым.
            // Сдвигаем его в prev-лог и начинаем новый: история не теряется, кодировка честная.
            if (Files.exists(file) && Files.size(file) > 0L && !isUtf8File(file)) {
                Files.move(file, dir.resolve("vibetoon.mixed.log"), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                mixedLogRotations.incrementAndGet()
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
            append(" консоль=").append(if (utf8Console || console == Charsets.UTF_8) "UTF-8" else console.name())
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
    /**
     * Просит нативный слой переключить консоль процесса на UTF-8.
     *
     * `false` — библиотека ещё не собрана/недоступна, консоли нет или ОС отказала: тогда
     * зеркало печатается в кодировке консоли ([consoleCharset]) как раньше.
     */
    internal fun requestUtf8Console(): Boolean =
        runCatching {
            NativeSmoke.load()
            NativeSmoke.ensureUtf8Console()
        }.getOrDefault(false)

    /**
     * Кодировка зеркала журнала: UTF-8, если нативный слой подтвердил переключение консоли,
     * иначе — кодировка консоли. Вынесено отдельной функцией, чтобы тест проверял именно то
     * решение, которое принимает [installConsole], без запуска нативной библиотеки.
     */
    internal fun mirrorCharset(utf8Console: Boolean, console: Charset): Charset =
        if (utf8Console) Charsets.UTF_8 else console

    private fun installConsole(utf8Console: Boolean = false) {
        console = mirrorCharset(utf8Console, runCatching { consoleCharset() }.getOrDefault(Charsets.UTF_8))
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

    /**
     * Похож ли файл на честный UTF-8 (без учёта BOM).
     *
     * Лог пишется только этой функцией, поэтому любой невалидный UTF-8 в файле означает
     * «сюда писали в другой кодировке»: CP1251/CP866-байты кириллицы почти всегда ломают
     * последовательность. Строгая проверка, а не «прочитать с заменой»: нам нужно именно
     * отличить испорченный файл от корректного.
     */
    internal fun looksLikeUtf8(bytes: ByteArray, from: Int = 0): Boolean {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return runCatching {
            decoder.decode(java.nio.ByteBuffer.wrap(bytes, from, bytes.size - from))
            true
        }.getOrDefault(false)
    }

    /** Проверка файла: пропускает UTF-8 BOM и ограничивает чтение (файл бывает до 8 МиБ). */
    internal fun isUtf8File(path: Path, limit: Long = 1L * 1024 * 1024): Boolean = runCatching {
        val size = Files.size(path)
        val head = Files.newInputStream(path).use { input ->
            val buffer = ByteArray(minOf(size, limit).toInt())
            var read = 0
            while (read < buffer.size) {
                val step = input.read(buffer, read, buffer.size - read)
                if (step <= 0) break
                read += step
            }
            if (read == buffer.size) buffer else buffer.copyOf(read)
        }
        val skip = if (head.size >= 3 && head[0] == FILE_BOM[0] && head[1] == FILE_BOM[1] && head[2] == FILE_BOM[2]) 3 else 0
        looksLikeUtf8(head, skip)
    }.getOrDefault(true) // не смогли прочитать — не мешаем логированию

    /** Сколько раз лог-файл откладывался из-за чужой кодировки (для теста и диагностики). */
    internal val mixedLogRotations = AtomicLong()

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

    private fun stackTrace(error: Throwable): String {
        val writer = StringWriter()
        PrintWriter(writer).use { error.printStackTrace(it) }
        val text = writer.toString()
        // Каждая строка стека начинается с отступа — так же, как в консоли JVM: строку
        // легко отличить от записи лога и при этом ничего не переписываем.
        return if (text.endsWith("\n")) text else text + "\n"
    }
}
