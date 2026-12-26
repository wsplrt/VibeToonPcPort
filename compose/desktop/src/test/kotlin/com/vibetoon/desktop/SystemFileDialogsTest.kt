package com.vibetoon.desktop

import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Контракт обёртки системных диалогов и безопасный фолбэк (sprint 27).
 *
 * Главное требование: приложение **никогда** не остаётся без окна выбора файла и никогда не
 * показывает второе окно после «Отмены» в первом.
 */
internal class SystemFileDialogsTest {

    @AfterTest
    fun restore() {
        SystemFileDialogs.resetForTests()
    }

    private fun nativeReturning(reply: FileDialogReply): FileDialogBackend = object : FileDialogBackend {
        override fun show(request: FileDialogRequest): FileDialogReply = reply
    }

    private fun counting(backend: FileDialogBackend): Pair<FileDialogBackend, () -> Int> {
        var calls = 0
        val wrapped = object : FileDialogBackend {
            override fun show(request: FileDialogRequest): FileDialogReply {
                calls += 1
                return backend.show(request)
            }
        }
        return wrapped to { calls }
    }

    @Test
    fun nativeFailureFallsBackToSwing() {
        SystemFileDialogs.resetForTests()
        SystemFileDialogs.native = nativeReturning(FileDialogReply(FileDialogOutcome.FAILED, detail = "нет COM"))
        val (fallback, calls) = counting(nativeReturning(FileDialogReply(FileDialogOutcome.CHOSEN, Path.of("C:/work/a.vtproj"))))
        SystemFileDialogs.fallback = fallback

        val chosen = SystemFileDialogs.open("Open", listOf(FileFilterSpec.of("VibeToon (*.vtproj)", "*.vtproj")))
        assertEquals(Path.of("C:/work/a.vtproj"), chosen)
        assertEquals(1, calls(), "фолбэк показан один раз")
        assertEquals(1, SystemFileDialogs.fallbackCount)
        assertEquals(FileDialogOutcome.CHOSEN, SystemFileDialogs.lastReply?.outcome)
    }

    @Test
    fun cancelDoesNotShowASecondDialog() {
        SystemFileDialogs.resetForTests()
        SystemFileDialogs.native = nativeReturning(FileDialogReply(FileDialogOutcome.CANCELLED, detail = "отмена"))
        val (fallback, calls) = counting(nativeReturning(FileDialogReply(FileDialogOutcome.CHOSEN, Path.of("x"))))
        SystemFileDialogs.fallback = fallback

        assertNull(SystemFileDialogs.save("Save", "vtproj"))
        assertEquals(0, calls(), "после «Отмены» второй диалог не появляется")
        assertEquals(0, SystemFileDialogs.fallbackCount)
    }

    @Test
    fun nativeExceptionNeverEscapes() {
        SystemFileDialogs.resetForTests()
        SystemFileDialogs.native = object : FileDialogBackend {
            override fun show(request: FileDialogRequest): FileDialogReply = error("UnsatisfiedLinkError-подобный сбой")
        }
        val (fallback, calls) = counting(nativeReturning(FileDialogReply(FileDialogOutcome.CHOSEN, Path.of("C:/work/b.png"))))
        SystemFileDialogs.fallback = fallback

        assertEquals(Path.of("C:/work/b.png"), SystemFileDialogs.save("Export", "png"))
        assertEquals(1, calls())
        assertEquals(1, SystemFileDialogs.fallbackCount)
    }

    @Test
    fun failingFallbackReturnsNullInsteadOfThrowing() {
        SystemFileDialogs.resetForTests()
        SystemFileDialogs.native = nativeReturning(FileDialogReply(FileDialogOutcome.FAILED, detail = "нет библиотеки"))
        SystemFileDialogs.fallback = object : FileDialogBackend {
            override fun show(request: FileDialogRequest): FileDialogReply = error("Swing тоже недоступен")
        }
        assertNull(SystemFileDialogs.open("Open"))
        assertEquals(FileDialogOutcome.FAILED, SystemFileDialogs.lastReply?.outcome)
    }

    @Test
    fun nativeBackendValidatesRequestBeforeTouchingCom() {
        SystemFileDialogs.resetForTests()
        // У «Сохранить как» обязано быть расширение по умолчанию: иначе нативный диалог вернёт
        // путь без расширения и файл будет «ничей».
        assertFalse(FileDialogRequest(FileDialogKind.SAVE, "Save").isUsable)
        assertTrue(FileDialogRequest(FileDialogKind.SAVE, "Save", defaultExtension = "vtproj").isUsable)
        assertTrue(FileDialogRequest(FileDialogKind.OPEN, "Open").isUsable)
        assertFalse(FileDialogRequest(FileDialogKind.OPEN, "   ").isUsable)

        val reply = NativeFileDialogBackend.show(FileDialogRequest(FileDialogKind.SAVE, "Save"))
        assertEquals(FileDialogOutcome.FAILED, reply.outcome)
        assertTrue(reply.detail.contains("некорректный"))
        // Недоступный нативный слой не должен ломать сессию: после сбоя он просто выключен.
        NativeFileDialogBackend.supported = true
    }

    @Test
    fun filtersAreMappedForBothBackends() {
        val spec = FileFilterSpec.of("Images (*.png)", "*.png", "*.PNG", "*.gif")
        assertEquals("*.png;*.PNG;*.gif", spec.nativePatterns)
        // Swing ждёт расширения без звёздочек и в нижнем регистре, без дублей.
        assertEquals(listOf("png", "gif"), spec.extensions)
        // Шаблоны без звёздочки тоже понимаем («png»), а «*» отбрасываем: это не расширение.
        assertEquals(listOf("png"), FileFilterSpec.of("Bad", "png", "*").extensions)
        // Нативный слой получает шаблоны как есть и нормализует их сам (FileDialogPolicy
        // отбрасывает «*» и дописывает звёздочку) — дублирующей фильтрации в Kotlin нет.
        assertEquals("png;*", FileFilterSpec.of("Bad", "png", "*").nativePatterns)
    }

    @Test
    fun extensionIsAppendedOnce() {
        assertEquals(Path.of("C:/w/report.png"), SystemFileDialogs.withExtension(Path.of("C:/w/report"), "png"))
        assertEquals(Path.of("C:/w/report.PNG"), SystemFileDialogs.withExtension(Path.of("C:/w/report.PNG"), "png"))
        assertEquals(Path.of("C:/w/report"), SystemFileDialogs.withExtension(Path.of("C:/w/report"), "  "))
    }

    @Test
    fun abiVersionIsQueriedSafely() {
        // Без загруженной библиотеки мост возвращает 0, а не бросает исключение наружу.
        assertEquals(0, NativeFileDialog.abiVersion())
    }
}
