package com.vibetoon.desktop.export

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FlatExportCliTest {
    @Test fun explicitFlatModeUsesFlatReaderAndRejectsLayerOrMixedModes() {
        var flatReads = 0; var isolatedReads = 0; var exports = 0; var nativeLoads = 0
        val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
        val deps = ExportCliDependencies(loadNative = { nativeLoads++ },
            readFrame = { _, _ -> isolatedReads++; image },
            readFlatFrame = { flatReads++; image },
            export = { frames, _, _, target -> exports++; assertEquals(image, frames.single()); ExportResult.Success(target, 1) })
        val out = ByteArrayOutputStream(); val err = ByteArrayOutputStream()
        fun run(vararg args: String) = exportCli(arrayOf(*args), deps, PrintStream(out), PrintStream(err))
        val base = arrayOf("--export-flat-psd=png", "--psd=source with spaces.psd", "--out=result with spaces.png")
        assertEquals(0, run(*base)); assertEquals(1, flatReads); assertEquals(0, isolatedReads); assertEquals(1, exports)
        assertTrue(out.toString().contains("SDK may omit effects"))
        assertEquals(2, run(*base, "--layer=0"))
        assertEquals(2, run(*base, "--export-isolated=png"))
        for (mode in listOf("--preview-flat-psd", "--flat-preview-smoke", "--triangle", "--renderer-smoke", "--psd-smoke"))
            assertEquals(2, run(*base, mode))
        assertEquals(2, run(*base, "--psd=second.psd"))
        assertEquals(2, run(*base, "--unknown=ignored-before"))
        assertEquals(2, run(*base, "--layer"))
        assertEquals(2, run("--export-flat-psd", "--psd=source.psd", "--out=result.png"))
        assertEquals(2, run(*base, "--export-flat-psd=gif"))
        for (format in listOf("png", "zip", "gif", "mov")) {
            val args = arrayOf("--export-flat-psd=$format", "--psd=source with spaces.psd", "--out=result with spaces.$format")
            assertEquals(2, run(*args, "--flat-preview-smoke"))
            assertEquals(2, run(*args, "--out=duplicate.$format"))
        }
        assertEquals(1, nativeLoads); assertEquals(1, flatReads); assertEquals(1, exports)
    }
}
