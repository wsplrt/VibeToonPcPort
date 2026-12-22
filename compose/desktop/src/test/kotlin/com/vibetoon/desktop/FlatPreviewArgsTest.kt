package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class FlatPreviewArgsTest {
    @Test fun parsesExplicitModesAndPathsWithSpaces() {
        assertNull(flatPreviewRequest(arrayOf("--layer=0")))
        assertEquals(FlatPreviewRequest("path with spaces/x.psd", false), flatPreviewRequest(arrayOf("--preview-flat-psd", "--psd=path with spaces/x.psd")))
        assertEquals(FlatPreviewRequest("x", true), flatPreviewRequest(arrayOf("--flat-preview-smoke", "--psd=x")))
    }
    @Test fun rejectsMixedDuplicateAndMissingModesBeforeOpen() {
        val base = arrayOf("--preview-flat-psd", "--psd=x")
        for (extra in listOf("--layer=0", "--triangle", "--triangle-smoke", "--renderer-smoke", "--psd-smoke", "--export-flat-psd=png", "--export-isolated=png", "--psd=y", "--preview-flat-psd", "--flat-preview-smoke", "--unknown=1", "--psd"))
            assertFailsWith<IllegalArgumentException> { flatPreviewRequest(base + extra) }
        assertFailsWith<IllegalArgumentException> { flatPreviewRequest(arrayOf("--preview-flat-psd")) }
        assertFailsWith<IllegalArgumentException> { flatPreviewRequest(arrayOf("--preview-flat-psd", "--psd= ")) }
    }
}
