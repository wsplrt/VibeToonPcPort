package com.vibetoon.desktop.export

import com.vibetoon.nativebridge.LayerInfo
import java.nio.ByteBuffer
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Test-only fake; no native PSD/GPU resources are opened. */
class IsolatedPsdLifetimeTest {
    private class FakeReader : IsolatedPsdReader {
        var opens = 0; var closes = 0; var decodedIndex: Int? = null; var openPath = ""
        var openError: Throwable? = null; var decodeError: Throwable? = null; var closeError: Throwable? = null
        override fun open(path: String): Long { opens++; openPath = path; openError?.let { throw it }; return 41 }
        override fun count(handle: Long): Int = 2
        override fun info(handle: Long, index: Int) = LayerInfo(index, "layer $index", 0, 0, 1, 1, 1f, true,
            if (index == 0) 1 else 0, -1, "norm", false)
        override fun decode(handle: Long, index: Int, pixels: ByteBuffer, stride: Int): Int {
            decodedIndex = index; decodeError?.let { throw it }
            pixels.put(0, 32); pixels.put(1, 64); pixels.put(2, 96); pixels.put(3, 128.toByte())
            return stride
        }
        override fun close(handle: Long) { closes++; closeError?.let { throw it } }
    }

    @Test fun successClosesOnceAndFirstMeansFirstPreviewablePhysicalLayer() {
        val fake = FakeReader()
        val image = isolatedPsdFrame(Path.of("test path", "sample.psd"), -1, fake)
        assertEquals(1, fake.opens); assertEquals(1, fake.closes); assertEquals(1, fake.decodedIndex)
        assertTrue(fake.openPath.contains("test path"))
        assertEquals(1, image.width); assertEquals(1, image.height); assertEquals(128, image.getRGB(0, 0) ushr 24)
    }

    @Test fun invalidIndexAndFailedOpenDoNotAttemptClose() {
        val fake = FakeReader()
        assertFailsWith<IllegalArgumentException> { isolatedPsdFrame(Path.of("x"), -2, fake) }
        assertEquals(0, fake.opens); assertEquals(0, fake.closes)
        val openError = IllegalStateException("open failed"); fake.openError = openError
        assertSame(openError, assertFailsWith<IllegalStateException> { isolatedPsdFrame(Path.of("x"), 1, fake) })
        assertEquals(1, fake.opens); assertEquals(0, fake.closes)
    }

    @Test fun unsupportedAndOutOfRangeRecordsCloseWithoutDecoding() {
        for (index in listOf(0, 2, Int.MAX_VALUE)) {
            val fake = FakeReader()
            assertFailsWith<IllegalArgumentException> { isolatedPsdFrame(Path.of("x"), index, fake) }
            assertEquals(1, fake.opens); assertEquals(1, fake.closes); assertEquals(null, fake.decodedIndex)
        }
    }

    @Test fun decodeAndCloseFailuresRemainDistinguishableAndNoFrameIsReturned() {
        val fake = FakeReader()
        val decode = IllegalStateException("decode failed"); val close = IllegalStateException("close failed")
        fake.decodeError = decode; fake.closeError = close
        var frameReturned = false
        val error = assertFailsWith<IllegalStateException> {
            isolatedPsdFrame(Path.of("x"), 1, fake); frameReturned = true
        }
        assertSame(decode, error); assertSame(close, error.suppressed.single())
        assertEquals(1, fake.closes); assertFalse(frameReturned)
        val diagnostics = exportErrorLines(error)
        assertEquals("Export failed: decode failed", diagnostics[0])
        assertTrue(diagnostics[1].contains("close failed"))
    }

    private class NoSuppressionException(message: String) : Exception(message, null, false, true)

    @Test fun disabledSuppressionStillReportsPrimaryAndCloseFailure() {
        val fake = FakeReader(); val primary = NoSuppressionException("decode failed")
        val close = IllegalStateException("close failed")
        fake.decodeError = primary; fake.closeError = close
        val error = assertFailsWith<PsdExportCleanupException> { isolatedPsdFrame(Path.of("x"), 1, fake) }
        assertSame(primary, error.cause); assertSame(close, error.suppressed.single())
        assertEquals(1, fake.closes)
        val lines = exportErrorLines(error)
        assertEquals("Export failed: decode failed", lines.first())
        assertTrue(lines.any { it.contains("close failed") })
    }

    @Test fun cliReportsSimulatedCloseFailuresAndNeverCallsExporter() {
        for (primary in listOf(null, IllegalStateException("decode\nfailed"), NoSuppressionException("decode failed"))) {
            val fake = FakeReader().apply { decodeError = primary; closeError = IllegalStateException("close\u2028failed") }
            var exportCalls = 0; var loadCalls = 0
            val deps = ExportCliDependencies(
                loadNative = { loadCalls++ },
                readFrame = { path, index -> isolatedPsdFrame(path, index, fake) },
                export = { _, _, _, _ -> exportCalls++; error("export must not run") },
            )
            val stdout = ByteArrayOutputStream(); val stderr = ByteArrayOutputStream()
            val status = exportCli(arrayOf("--export-isolated=png", "--psd=path with spaces/in.psd", "--layer=first", "--out=path with spaces/out.png"),
                deps, PrintStream(stdout, true, StandardCharsets.UTF_8), PrintStream(stderr, true, StandardCharsets.UTF_8))
            val lines = stderr.toString(StandardCharsets.UTF_8).lines().filter { it.isNotEmpty() }
            assertEquals(2, status); assertEquals(1, loadCalls); assertEquals(1, fake.closes)
            assertEquals(0, exportCalls); assertEquals("", stdout.toString(StandardCharsets.UTF_8))
            if (primary == null) {
                assertEquals(listOf("Export failed: close?failed"), lines)
            } else {
                assertEquals("Export failed: ${if (primary is NoSuppressionException) "decode failed" else "decode\\nfailed"}", lines[0])
                assertEquals("Export accompanying error: IllegalStateException: close?failed", lines[1])
                assertEquals(2, lines.size)
            }
        }
    }

    @Test fun cliSanitizesExporterFailureAfterSuccessfulRead() {
        var calls = 0
        val fake = FakeReader()
        val deps = ExportCliDependencies(loadNative = {}, readFrame = { path, index -> isolatedPsdFrame(path, index, fake) },
            export = { frames, fps, format, _ ->
                calls++; assertEquals(1, frames.size); assertEquals(10, fps); assertEquals(ExportFormat.PNG, format)
                ExportResult.Failure("Export failed: unsafe\n\u202E" + "x".repeat(300), listOf("cleanup\nfailed"))
            })
        val stdout = ByteArrayOutputStream(); val stderr = ByteArrayOutputStream()
        val status = exportCli(arrayOf("--export-isolated=png", "--psd=in.psd", "--layer=first", "--out=out.png"),
            deps, PrintStream(stdout, true, StandardCharsets.UTF_8), PrintStream(stderr, true, StandardCharsets.UTF_8))
        val lines = stderr.toString(StandardCharsets.UTF_8).lines().filter { it.isNotEmpty() }
        assertEquals(2, status); assertEquals(1, calls); assertEquals(1, fake.closes)
        assertEquals("", stdout.toString(StandardCharsets.UTF_8)); assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("Export failed: unsafe\\n?")); assertTrue(lines[0].endsWith("…"))
        assertEquals(241, lines[0].length); assertEquals("cleanup\\nfailed", lines[1])
    }

    @Test fun cliSuccessRequiresClosedFrameAndSuccessfulExporter() {
        val fake = FakeReader(); val stdout = ByteArrayOutputStream(); val stderr = ByteArrayOutputStream()
        var calls = 0
        val deps = ExportCliDependencies(loadNative = {}, readFrame = { path, index -> isolatedPsdFrame(path, index, fake) },
            export = { frames, fps, format, path ->
                calls++; assertEquals(1, fake.closes); assertEquals(1, frames.size)
                assertEquals(10, fps); assertEquals(ExportFormat.PNG, format)
                ExportResult.Success(path, frames.size)
            })
        val status = exportCli(arrayOf("--export-isolated=png", "--psd=in.psd", "--layer=first", "--out=out.png"),
            deps, PrintStream(stdout, true, StandardCharsets.UTF_8), PrintStream(stderr, true, StandardCharsets.UTF_8))
        assertEquals(0, status); assertEquals(1, calls); assertEquals("", stderr.toString(StandardCharsets.UTF_8))
        assertTrue(stdout.toString(StandardCharsets.UTF_8).contains("no PSD composition or preview edits"))
    }

    @Test fun cliHandlesSimulatedLinkageErrorWithAccompanyingCleanup() {
        val fake = FakeReader().apply {
            decodeError = UnsatisfiedLinkError("decode\nlink")
            closeError = IllegalStateException("close\u2028failed")
        }
        var calls = 0; val stdout = ByteArrayOutputStream(); val stderr = ByteArrayOutputStream()
        val deps = ExportCliDependencies(loadNative = {}, readFrame = { path, index -> isolatedPsdFrame(path, index, fake) },
            export = { _, _, _, _ -> calls++; error("must not export") })
        val status = exportCli(arrayOf("--export-isolated=png", "--psd=in.psd", "--layer=first", "--out=out.png"),
            deps, PrintStream(stdout, true, StandardCharsets.UTF_8), PrintStream(stderr, true, StandardCharsets.UTF_8))
        val lines = stderr.toString(StandardCharsets.UTF_8).lines().filter { it.isNotEmpty() }
        assertEquals(2, status); assertEquals(0, calls); assertEquals(1, fake.closes)
        assertEquals("", stdout.toString(StandardCharsets.UTF_8)); assertEquals(2, lines.size)
        assertTrue(lines[0].contains("decode\\nlink")); assertTrue(lines[0].contains("Check-Runtime.ps1"))
        assertEquals("Export accompanying error: IllegalStateException: close?failed", lines[1])
    }

    @Test fun closeFailureAfterDecodePreventsReturningAFrame() {
        val fake = FakeReader(); val close = IllegalStateException("close failed"); fake.closeError = close
        var frameReturned = false
        assertSame(close, assertFailsWith<IllegalStateException> {
            isolatedPsdFrame(Path.of("x"), 1, fake); frameReturned = true
        })
        assertEquals(1, fake.decodedIndex); assertEquals(1, fake.closes); assertFalse(frameReturned)
    }
}
