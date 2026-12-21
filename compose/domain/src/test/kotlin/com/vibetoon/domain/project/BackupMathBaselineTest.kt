package com.vibetoon.domain.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Characterization of e867fff6; BackupMath is test-only, never used by the desktop validator. */
class BackupMathBaselineTest {
    @Test fun compareLegacyAndDesktopContracts() {
        assertEquals("root/file", BackupMath.safePath("/root/file"))
        assertNull(DesktopArchivePath.normalize("/root/file"))
        assertEquals("server/share", BackupMath.safePath("\\\\server\\share"))
        assertNull(DesktopArchivePath.normalize("\\\\server\\share"))
        assertEquals("C:/file", BackupMath.safePath("C:\\file"))
        assertNull(DesktopArchivePath.normalize("C:\\file"))
        assertNull(BackupMath.safePath("a/../b"))
        assertNull(DesktopArchivePath.normalize("a/../b"))
        assertEquals("ok/file", BackupMath.safePath("ok\\file"))
        assertEquals("ok/file", DesktopArchivePath.normalize("ok\\file"))
    }
}
