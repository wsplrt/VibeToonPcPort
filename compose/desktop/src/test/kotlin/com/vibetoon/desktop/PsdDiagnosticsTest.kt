package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PsdDiagnosticsTest {
    @Test fun messagesAreSingleLineBoundedAndKeepUnicode() {
        assertEquals("ошибка\\nстрока\\r\\t?", diagnosticText("ошибка\nстрока\r\t\u0001"))
        assertEquals("unknown", diagnosticText(null))
        val long = diagnosticText("x".repeat(10000))
        assertEquals(241, long.length); assertTrue(long.endsWith("…"))
        assertFalse(long.contains('\n'))
    }

    @Test fun unicodeSeparatorsControlsAndBidiCannotForgeLines() {
        assertEquals("a?b?c?d?e?f?", diagnosticText("a\u0085b\u2028c\u2029d\u202Ee\u2066f\uD800"))
        assertEquals("missing\\n?", diagnosticText(null, "missing\n\u2028"))
        assertEquals("файл 🖌", diagnosticText("файл 🖌"))
    }

    @Test fun truncationDoesNotSplitSupplementaryCodePointOrEscape() {
        assertEquals("x".repeat(239) + "…", diagnosticText("x".repeat(239) + "🖌"))
        assertEquals("x".repeat(238) + "🖌", diagnosticText("x".repeat(238) + "🖌"))
        assertEquals("x".repeat(239) + "…", diagnosticText("x".repeat(239) + "\n"))
    }

    @Test fun nestedSuppressedAndCauseCyclesAreBoundedAndDeduplicated() {
        val root = IllegalStateException("primary")
        val cause = IllegalStateException("cause")
        val first = IllegalStateException("cleanup\nfirst")
        val nested = IllegalArgumentException("nested")
        root.initCause(cause); cause.initCause(root)
        root.addSuppressed(first); cause.addSuppressed(first); first.addSuppressed(nested)
        val result = relatedErrors(root)
        assertFalse(result.truncated); assertEquals(2, result.errors.size)
        assertSame(first, result.errors[0]); assertSame(nested, result.errors[1])
        val lines = relatedErrorLines(root, "Related")
        assertTrue(lines.first().contains("cleanup\\nfirst"))
        assertTrue(lines.all { !it.contains('\n') })
        assertSame(cause, root.cause); assertSame(first, root.suppressed.single())
    }

    @Test fun deepCauseChainStopsAtTraversalLimit() {
        val root = IllegalStateException("root")
        var current = root
        repeat(100) {
            val next = IllegalStateException("cause $it")
            current.initCause(next); current = next
        }
        current.addSuppressed(IllegalStateException("too deep"))
        val report = relatedErrors(root)
        assertTrue(report.truncated)
        assertTrue(report.errors.isEmpty())
        assertEquals(listOf("Related: additional details omitted"), relatedErrorLines(root, "Related"))
    }

    @Test fun excessiveRelatedErrorsAreExplicitlyOmitted() {
        val root = IllegalStateException("primary")
        repeat(100) { root.addSuppressed(IllegalStateException("close $it")) }
        val result = relatedErrors(root)
        assertEquals(8, result.errors.size); assertTrue(result.truncated)
        assertEquals("Related: additional details omitted", relatedErrorLines(root, "Related").last())
    }
}
