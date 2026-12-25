package com.vibetoon.desktop

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Сколько ждать между опросами прогрева рендерера на заставке.
 *
 * 60 мс было слишком часто: строка этапа обновлялась 16 раз в секунду, а вместе с ней
 * перерисовывалось всё окно. Во время перетаскивания окна каждая такая перерисовка
 * заканчивалась синхронным Skiko-Present на EDT — в журнале это «EDT занят >1.5 c».
 */
internal const val WARMUP_POLL_MILLIS = 150L

/** Текст этапа прогрева: чистая функция, чтобы её можно было проверить тестом. */
internal fun startupStageLabel(
    librariesLoaded: Boolean,
    previewCreated: Boolean,
    rendererError: String?,
    framesCompleted: Int,
): String = when {
    !librariesLoaded -> "Инициализация библиотек…"
    !previewCreated -> "Создание устройства D3D11…"
    rendererError != null -> "Инициализация рендерера: ${rendererError.take(80)}"
    framesCompleted <= 0 -> "Компиляция шейдеров и первый кадр…"
    else -> "Готово"
}

/**
 * Доля выполненного прогрева (0..1) для заставки.
 *
 * Раньше на заставке крутился бесконечный индикатор: пока он виден, Compose перерисовывает
 * окно каждый кадр, а на перетаскивании это тот самый Skiko-`flush` на EDT. Теперь прогресс
 * детерминированный — перерисовок ровно столько, сколько сменилось этапов.
 */
internal fun startupStageProgress(
    librariesLoaded: Boolean,
    previewCreated: Boolean,
    framesCompleted: Int,
): Float = when {
    !librariesLoaded -> 0.15f
    !previewCreated -> 0.45f
    framesCompleted <= 0 -> 0.75f
    else -> 1f
}

/**
 * Прогрев загрузки классов вне EDT.
 *
 * В журнале первое перетаскивание стартового окна намертво стояло на загрузке классов из
 * jar: `java.util.zip.ZipFile` → `InflaterInputStream` → `URLClassPath` в стеке EDT. Пока
 * классы грузятся впервые, окно не отвечает на `WM_MOVING`/`WM_SIZE`, и сторож пишет
 * «EDT занят >1.5 c».
 *
 * Здесь тот же путь (открыть jar, прочитать центральный каталог, загрузить горячие классы)
 * выполняется фоновым потоком сразу после старта — пока человек ещё смотрит на заставку.
 * Никаких подмен класслоадера нет: это обычная загрузка тех же классов, только заранее.
 */
internal object StartupWarmup {
    /** Сколько классов прогрето (диагностика). */
    private val warmed = AtomicInteger()
    private val finished = CountDownLatch(1)

    @Volatile
    var completed: Boolean = false
        private set

    /** Сколько классов прогрето к текущему моменту. */
    val warmedCount: Int get() = warmed.get()

    /**
     * Классы, которые точно нужны при первом кадре окна: наш UI, Compose-ядро и AWT-хелперы.
     * Список намеренно короткий — прогрев не должен сам стать причиной долгого старта.
     */
    internal val HOT_CLASSES: List<String> = listOf(
        "com.vibetoon.desktop.MainKt",
        "com.vibetoon.desktop.StudioChromeKt",
        "com.vibetoon.desktop.StartScreenKt",
        "com.vibetoon.desktop.RendererPreview",
        "com.vibetoon.desktop.NativeSmoke",
        "com.vibetoon.desktop.VtLog",
        "com.vibetoon.desktop.StudioPalette",
        "com.vibetoon.desktop.ShortcutSystemKt",
        "java.util.zip.ZipFile",
        "java.util.zip.InflaterInputStream",
        "java.util.zip.ZipEntry",
        "javax.swing.Timer",
        "javax.swing.RepaintManager",
        "java.awt.event.ComponentEvent",
        "sun.awt.windows.WWindowPeer",
        "org.jetbrains.skia.Canvas",
        "org.jetbrains.skiko.SkiaLayer",
        "androidx.compose.ui.awt.ComposeWindow",
        "androidx.compose.runtime.Composer",
        "androidx.compose.ui.platform.GlobalSnapshotManager",
    )

    /**
     * Запускает прогрев в отдельном демон-потоке. Повторный вызов ничего не делает.
     *
     * @param classes имена классов для предзагрузки (в тестах — свои)
     * @return поток прогрева либо null, если он уже запускался
     */
    fun start(classes: List<String> = HOT_CLASSES): Thread? {
        if (started) return null
        started = true
        val thread = Thread({
            val begin = System.nanoTime()
            try {
                warmJar()
                classes.forEach { name -> warmClass(name) }
            } finally {
                completed = true
                finished.countDown()
                VtLog.i(
                    "startup",
                    "прогрев классов: ${warmed.get()}/${classes.size} за " +
                        "${(System.nanoTime() - begin) / 1_000_000} ms (вне EDT)",
                )
            }
        }, "vibetoon-warmup")
        thread.isDaemon = true
        thread.priority = Thread.MIN_PRIORITY
        thread.start()
        return thread
    }

    /** Ждёт завершения прогрева; возвращает true, если он закончился за [millis]. */
    fun await(millis: Long): Boolean = finished.await(millis, java.util.concurrent.TimeUnit.MILLISECONDS)

    @Volatile
    private var started = false

    /**
     * Открывает jar приложения и читает его центральный каталог: первый `ZipFile` в процессе —
     * самый дорогой (страницы файла, индексация), и лучше сделать это не на EDT.
     */
    internal fun warmJar(): Int {
        val location = runCatching {
            StartupWarmup::class.java.protectionDomain?.codeSource?.location
        }.getOrNull() ?: return 0
        val file = runCatching { File(location.toURI()) }.getOrNull() ?: return 0
        if (!file.isFile) return 0
        return runCatching {
            java.util.zip.ZipFile(file).use { zip ->
                val entries = zip.entries()
                var count = 0
                while (entries.hasMoreElements()) {
                    entries.nextElement()
                    count++
                }
                count
            }
        }.getOrDefault(0)
    }

    /** Загружает класс, если он есть в пути классов: отсутствие — не ошибка старта. */
    internal fun warmClass(name: String): Boolean {
        val loader = Thread.currentThread().contextClassLoader
            ?: StartupWarmup::class.java.classLoader
        return runCatching {
            Class.forName(name, false, loader)
            warmed.incrementAndGet()
            true
        }.getOrDefault(false)
    }

    /** Только для тестов: сбрасывает состояние прогрева. */
    internal fun resetForTest() {
        finished.countDown()
        completed = true
        started = true
    }
}
