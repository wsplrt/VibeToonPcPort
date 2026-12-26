package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Автосейв (sprint 26, блок 5).
 *
 * Главное требование: автосейв включается **только после первого реального сохранения** — у
 * безымянного проекта нет пути, и recovery-файлы в этом состоянии были бы мусором.
 */
internal class AutosavePolicyTest {

    private fun decide(
        path: String? = "/home/user/Documents/Проект.vtproj",
        dirty: Boolean = true,
        sinceLastSaveMs: Long = AutosavePolicy.MIN_WRITE_GAP_MS,
        strokePending: Boolean = false,
        playing: Boolean = false,
        loading: Boolean = false,
    ) = AutosavePolicy.decide(path, dirty, sinceLastSaveMs, strokePending, playing, loading)

    @Test
    fun unsavedProjectNeverAutosaves() {
        for (path in listOf(null, "", "   ")) {
            val decision = decide(path = path)
            assertFalse(decision.shouldSave, "без пути автосейв запрещён: $path")
            assertTrue(decision.reason.contains("не сохранён"), decision.reason)
        }
    }

    @Test
    fun afterFirstSaveDirtyProjectIsSaved() {
        val decision = decide()
        assertTrue(decision.shouldSave)
        assertTrue(decision.reason.isNotBlank())
        assertFalse(decide(dirty = false).shouldSave, "без изменений писать нечего")
    }

    @Test
    fun strokePlaybackAndLoadingDeferTheWrite() {
        // Штрих никогда не ждёт диска: тик просто пропускается.
        assertFalse(decide(strokePending = true).shouldSave)
        assertFalse(decide(playing = true).shouldSave)
        assertFalse(decide(loading = true).shouldSave)
        // И у каждой причины есть текст для журнала.
        assertTrue(decide(strokePending = true).reason.contains("штрих"))
        assertTrue(decide(playing = true).reason.contains("воспроизведение"))
        assertTrue(decide(loading = true).reason.contains("загружается"))
    }

    @Test
    fun writesAreThrottled() {
        assertFalse(decide(sinceLastSaveMs = 0).shouldSave)
        assertFalse(decide(sinceLastSaveMs = AutosavePolicy.MIN_WRITE_GAP_MS - 1).shouldSave)
        assertTrue(decide(sinceLastSaveMs = AutosavePolicy.MIN_WRITE_GAP_MS).shouldSave)
    }

    @Test
    fun recoveryPathIsStableAndReadable() {
        val first = AutosavePolicy.recoveryPathFor("/home/user/Documents/Проект.vtproj")
        val second = AutosavePolicy.recoveryPathFor("/home/user/Documents/Проект.vtproj")
        assertEquals(first, second, "путь recovery стабилен между запусками")
        assertTrue(first.fileName.toString().endsWith(".vtproj"), first.toString())
        // Разные проекты — разные файлы, даже если имена совпадают.
        val other = AutosavePolicy.recoveryPathFor("/home/user/Other/Проект.vtproj")
        assertTrue(first != other, "разные проекты не должны делить recovery-файл")
        // Имя не содержит недопустимых символов: проект «Мой: проект?» не сломает запись (и,
        // что важнее, не бросит InvalidPathException на Windows — автосейв не должен падать).
        val weird = AutosavePolicy.recoveryPathFor("/home/user/Мой: проект?.vtproj")
        assertTrue(weird.fileName.toString().none { it in "\\/:*?\"<>|" }, weird.toString())
        assertEquals("recovery", first.parent?.fileName?.toString())
    }

    @Test
    fun restoreCandidateOnlyWhenRecoveryIsNewer() {
        val dir = Files.createTempDirectory("vibetoon-autosave-test")
        val project = dir.resolve("scene.vtproj")
        val recovery = AutosavePolicy.recoveryPathFor(project.toAbsolutePath().toString())
        try {
            Files.createDirectories(recovery.parent)
            // Нет recovery — восстанавливать нечего.
            assertNull(AutosavePolicy.restoreCandidate(project.toString()))

            Files.write(project, byteArrayOf(1))
            Files.write(recovery, byteArrayOf(2))

            // Recovery новее проекта — предлагаем восстановление.
            Files.setLastModifiedTime(project, FileTime.fromMillis(1_000))
            Files.setLastModifiedTime(recovery, FileTime.fromMillis(2_000))
            assertNotNull(AutosavePolicy.restoreCandidate(project.toString()))

            // Проект сохранён позже recovery — восстанавливать нечего.
            Files.setLastModifiedTime(project, FileTime.fromMillis(3_000))
            assertNull(AutosavePolicy.restoreCandidate(project.toString()))

            // Проект исчез (аварийное завершение + удаление файла) — recovery остаётся ценным.
            Files.delete(project)
            assertNotNull(AutosavePolicy.restoreCandidate(project.toString()))

            // Штатное сохранение чистит recovery.
            assertTrue(AutosavePolicy.clearRecovery(project.toString()))
            assertFalse(Files.exists(recovery))
            assertFalse(AutosavePolicy.clearRecovery(project.toString()), "повторное удаление — не ошибка")
        } finally {
            dir.toFile().deleteRecursively()
            runCatching { Files.deleteIfExists(recovery) }
        }
    }
}
