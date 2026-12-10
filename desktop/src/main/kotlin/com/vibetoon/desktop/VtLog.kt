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
        val dir = dataDir()
        runCatching { Files.createDirectories(dir) }
        val file = dir.resolve("vibetoon.log")
        runCatching {
            if (Files.exists(file) && Files.size(file) > MAX_BYTES) {
                Files.move(file, dir.resolve("vibetoon.prev.log"), StandardOpenOption.CREATE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            Files.createDirectories(dir)
            logFile = file
            file.toString()
        }.onFailure { System.err.println("VibeToon: лог-файл недоступен ($it); пишем только в консоль") }
        mirrorToConsole = true

        val handler = Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            e("crash", "необработанное исключение в потоке ${thread.name}", throwable)
        }
        // Некоторые нативные/Compose сбои приходят в EDT через свой диспетчер — дублируем.
        Thread.setDefaultUncaughtExceptionHandler(handler)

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
        val text = buildString {
            append(line).append('\n')
            if (error != null) append(stackTrace(error))
        }
        synchronized(this) {
            try {
                Files.write(file, text.toByteArray(), StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            } catch (io: IOException) {
                // Файл занят/диск полон: не роняем приложение из-за логирования.
                if (dropped.incrementAndGet() == 1L) {
                    System.err.println("VibeToon: запись лога в файл не удалась ($io)")
                }
                mirrorToConsole = true
            }
        }
    }

    private fun stackTrace(error: Throwable): String {
        val writer = StringWriter()
        PrintWriter(writer).use { error.printStackTrace(it) }
        return writer.toString().lineSequence().joinToString("") { "    at-marker$it\n" }
            .replace("at-marker", "")
    }
}
