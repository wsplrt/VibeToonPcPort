package com.vibetoon.domain.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopArchivePathTest {
    @Test fun relativeUnicodeAndSeparators() {
        assertEquals("Слой 🎨/файл.png", DesktopArchivePath.normalize("Слой 🎨\\файл.png"))
        assertEquals("folder/sub", DesktopArchivePath.normalize("folder/sub/", directory = true))
        assertEquals("folder/a.b", DesktopArchivePath.normalize("folder/a.b"))
    }
    @Test fun rejectsAbsoluteTraversalAndEmpty() {
        listOf("", "/a", "\\a", "//server/share", "\\\\server\\share", "\\\\?\\C:\\a", "C:\\a", "C:a", "a/../b", "../a", "a/./b", "a//b", "a/", ".", "..", "a\\..\\b").forEach {
            assertNull(DesktopArchivePath.normalize(it), it)
        }
        assertNull(DesktopArchivePath.normalize("a//", directory = true))
    }
    @Test fun rejectsWindowsAliasesAndInvalidCharacters() {
        listOf("CON", "con.txt", "NUL.dat", "aux", "PRN .txt", "com1.png", "LPT9", "COM¹.txt", "CONIN$", "a:stream", "a<b", "a>b", "a|b", "a?b", "a*b", "a\"b", "a\u0000b", "a\n", "bad.", "bad ", "\uD800", "\uDC00", "a".repeat(256), "x/".repeat(2050) + "y").forEach {
            assertNull(DesktopArchivePath.normalize(it), it)
        }
        assertEquals("COM10.txt", DesktopArchivePath.normalize("COM10.txt"))
    }
}
