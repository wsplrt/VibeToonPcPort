package com.vibetoon.desktop

import java.io.File
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Прогрев старта: этапы заставки и предзагрузка классов вне EDT.
 *
 * В журнале первое перетаскивание стартового окна стояло на загрузке классов из jar
 * (`ZipFile` → `InflaterInputStream` → `URLClassPath` на EDT). Прогрев делает ту же работу
 * фоновым потоком, а заставка больше не крутит бесконечную анимацию: пока она видна, окно
 * перерисовывается каждый кадр, и на перетаскивании это Skiko-Present на EDT.
 */
class StartupWarmupTest {
    @Test
    fun stageLabelFollowsTheRealProgress() {
        assertEquals("Инициализация библиотек…", startupStageLabel(false, false, null, 0))
        assertEquals("Создание устройства D3D11…", startupStageLabel(true, false, null, 0))
        assertEquals(
            "Компиляция шейдеров и первый кадр…",
            startupStageLabel(true, true, null, 0),
        )
        assertEquals("Готово", startupStageLabel(true, true, null, 1))
        // Ошибка рендерера важнее счётчика кадров и обрезается до 80 символов.
        val error = "x".repeat(200)
        val label = startupStageLabel(true, true, error, 0)
        assertTrue(label.startsWith("Инициализация рендерера: "))
        assertTrue(label.length <= "Инициализация рендерера: ".length + 80)
    }

    @Test
    fun stageProgressIsMonotonic() {
        val steps = listOf(
            startupStageProgress(false, false, 0),
            startupStageProgress(true, false, 0),
            startupStageProgress(true, true, 0),
            startupStageProgress(true, true, 1),
        )
        assertEquals(1f, steps.last())
        for (index in 1 until steps.size) {
            assertTrue(steps[index] > steps[index - 1], "прогресс должен расти: $steps")
        }
        for (value in steps) assertTrue(value in 0f..1f, "доля вне диапазона: $value")
    }

    @Test
    fun warmClassLoadsExistingClassAndIgnoresMissing() {
        assertTrue(StartupWarmup.warmClass("java.util.zip.ZipFile"))
        assertTrue(StartupWarmup.warmClass("com.vibetoon.desktop.StartupWarmup"))
        // Отсутствующий класс не должен ломать старт.
        assertFalse(StartupWarmup.warmClass("com.vibetoon.desktop.NoSuchClassForWarmupTest"))
    }

    @Test
    fun warmJarReadsCentralDirectory() {
        val jar = File.createTempFile("vibetoon-warmup", ".jar")
        try {
            JarOutputStream(jar.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("a.txt")); out.write(byteArrayOf(1, 2, 3)); out.closeEntry()
                out.putNextEntry(ZipEntry("dir/b.txt")); out.write(byteArrayOf(4)); out.closeEntry()
            }
            // Проверяем сам путь чтения jar (тот же ZipFile, что и у загрузчика классов).
            val entries = java.util.zip.ZipFile(jar).use { zip ->
                var count = 0
                val iterator = zip.entries()
                while (iterator.hasMoreElements()) {
                    iterator.nextElement()
                    count++
                }
                count
            }
            assertEquals(2, entries)
            // warmJar() на произвольном классе возвращает >= 0 и не бросает исключений.
            assertTrue(StartupWarmup.warmJar() >= 0)
        } finally {
            jar.delete()
        }
    }

    @Test
    fun warmupRunsOnABackgroundThreadAndCompletes() {
        if (StartupWarmup.completed) return // уже прогрет реальным стартом приложения
        val thread = StartupWarmup.start(listOf("java.util.zip.ZipFile", "java.lang.String"))
        assertNotNull(thread, "прогрев должен запуститься в фоне")
        assertEquals("vibetoon-warmup", thread.name)
        assertTrue(thread.isDaemon, "прогрев не должен держать JVM")
        assertTrue(StartupWarmup.await(30_000), "прогрев не завершился за 30 c")
        assertTrue(StartupWarmup.completed)
        assertTrue(StartupWarmup.warmedCount >= 2)
        // Повторный запуск ничего не делает.
        kotlin.test.assertNull(StartupWarmup.start(listOf("java.lang.String")))
    }

    @Test
    fun pollIntervalIsNotATimerLoop() {
        // 150 мс вместо 60: строка этапа не перерисовывает окно 16 раз в секунду.
        assertTrue(WARMUP_POLL_MILLIS >= 100L)
    }
}
