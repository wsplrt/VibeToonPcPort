package com.vibetoon.desktop

import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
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

    /** Каталог данных приложения: `~/.vibetoon` (или `%USERPROFILE%\.vibetoon`). */
    fun dataDir(): Path = Paths.get(System.getProperty("user.home") ?: ".", ".vibetoon")

    fun logPath(): Path? = logFile

    /** Открывает файл лога, ставит обработчики необработанных исключений. Идемпотентно. */
    fun install() {
        if (logFile != null) return
        // Консоль Windows по умолчанию печатает в кодировке ANSI/CP866: кириллица и имена
        // слоёв PSD превращались в «╨╕╨╖ ╨║╤Н╤И╨░» и «?Обычный слой». Явный UTF-8 и для
        // stderr, и для файла убирает кракозябры на всех машинах без настройки локали.
        runCatching {
            val utf8 = java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.err), true, "UTF-8")
            System.setErr(utf8)
        }.onFailure { System.err.println("VibeToon: stderr остаётся в системной кодировке (${it.message})") }
        val dir = dataDir()
        runCatching { Files.createDirectories(dir) }
        val file = dir.resolve("vibetoon.log")
        runCatching {
            if (Files.exists(file) && Files.size(file) > MAX_BYTES) {
                Files.move(file, dir.resolve("vibetoon.prev.log"), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            Files.createDirectories(dir)
            logFile = file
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
        if (mirrorToConsole) System.err.println(line)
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

    private fun stackTrace(error: Throwable): String {
        val writer = StringWriter()
        PrintWriter(writer).use { error.printStackTrace(it) }
        val text = writer.toString()
        // Каждая строка стека начинается с отступа — так же, как в консоли JVM: строку
        // легко отличить от записи лога и при этом ничего не переписываем.
        return if (text.endsWith("\n")) text else text + "\n"
    }
}
