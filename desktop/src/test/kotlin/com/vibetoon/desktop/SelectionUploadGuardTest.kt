package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class SelectionUploadGuardTest {
    @Test fun errorsBeforeUploadStayRecoverableAndPreserveTheOriginalException() {
        val invalid = IllegalArgumentException("bad record")
        assertSame(invalid, assertFailsWith<IllegalArgumentException> { guardSelectionUpload<Unit> { throw invalid } })
        val decode = IllegalStateException("decode failed")
        assertSame(decode, assertFailsWith<IllegalStateException> { guardSelectionUpload<Unit> { throw decode } })
    }

    @Test fun uploadAndSubsequentCleanupFailuresAreUncertain() {
        val upload = IllegalStateException("GL failure")
        val caught = assertFailsWith<SelectionUploadUncertainException> {
            guardSelectionUpload<Unit> { mark -> mark(); throw upload }
        }
        assertSame(upload, caught.cause)
        val close = IllegalStateException("close failure")
        val cleanup = assertFailsWith<SelectionUploadUncertainException> {
            guardSelectionUpload<Unit> { mark -> try { mark() } finally { throw close } }
        }
        assertSame(close, cleanup.cause)
    }

    @Test fun cleanupNeverMasksPrimaryFailureAndRunsExactlyOnce() {
        var opens = 0; var closes = 0
        val primary = IllegalStateException("D3D11_DEVICE_LOST: injected")
        val cleanup = IllegalStateException("close failed")
        val caught = assertFailsWith<IllegalStateException> {
            guardSelectionUpload<Unit> { mark ->
                withPsdDocument({ opens++; 12 }, { closes++; throw cleanup }) { _: Int -> mark(); throw primary }
            }
        }
        assertSame(primary, caught)
        assertTrue(isPreviewContextLoss(caught))
        assertSame(cleanup, caught.suppressed.single())
        assertEquals(1, opens); assertEquals(1, closes)
        val upload = IllegalStateException("upload failed")
        val wrapped = assertFailsWith<SelectionUploadUncertainException> {
            guardSelectionUpload<Unit> { mark ->
                withPsdDocument({ 1 }, { throw cleanup }) { _: Int -> mark(); throw upload }
            }
        }
        assertSame(upload, wrapped.cause)
        assertSame(cleanup, upload.suppressed.single())
        val closeOnly = assertFailsWith<SelectionUploadUncertainException> {
            guardSelectionUpload<Unit> { mark -> withPsdDocument({ 1 }, { throw cleanup }) { _: Int -> mark() } }
        }
        assertSame(cleanup, closeOnly.cause)
        assertEquals(8, withPsdDocument({ 7 }, { closes++ }) { it + 1 })
        assertEquals(2, closes)
        assertFailsWith<IllegalArgumentException> {
            withPsdDocument<Int, Unit>({ throw IllegalArgumentException("open") }, { closes++ }) { }
        }
        assertEquals(2, closes)
    }

    @Test fun cleanupDiagnosticsIncludeWrappedFailuresWithoutDuplicateIdentity() {
        val first = IllegalStateException("first close")
        val second = IllegalStateException("second close")
        val cause = IllegalStateException("upload")
        cause.addSuppressed(first); cause.addSuppressed(second)
        val wrapper = SelectionUploadUncertainException(cause)
        wrapper.addSuppressed(first)
        val failures = selectionCleanupFailures(wrapper)
        assertEquals(2, failures.size)
        assertSame(first, failures[0]); assertSame(second, failures[1])
        assertTrue(selectionCleanupFailures(IllegalStateException("no cleanup")).isEmpty())
    }

    @Test fun initialOpenAndSelectionBothPreserveCleanupFailureAndPrimaryContextLoss() {
        val loss = IllegalStateException("D3D11_DEVICE_LOST: first upload")
        val close = IllegalStateException("initial PSD close failed")
        var closed = 0
        val caught = assertFailsWith<IllegalStateException> {
            withPsdDocument({ 11L }, { closed++; throw close }) { _: Long -> throw loss }
        }
        assertSame(loss, caught)
        assertSame(close, selectionCleanupFailures(caught).single())
        assertTrue(isPreviewContextLoss(caught)); assertEquals(1, closed)
    }

    @Test fun failedCloseIsTrackedEvenBeforeUploadAndBlocksContextRecovery() {
        val primary = IllegalStateException("D3D11_DEVICE_LOST: metadata")
        val close = IllegalStateException("close failed")
        val tracker = PsdCloseTracker()
        var closes = 0
        val caught = assertFailsWith<IllegalStateException> {
            guardSelectionUpload<Unit> {
                withPsdDocument({ 3 }, { closes++; throw close }, tracker) { _: Int -> throw primary }
            }
        }
        assertSame(primary, caught); assertSame(close, caught.suppressed.single())
        assertTrue(isPreviewContextLoss(caught)); assertSame(close, tracker.failure)
        assertTrue(psdCloseFailureDetail(tracker, caught)!!.contains("handle state unknown"))
        assertEquals(1, closes)
        val successTracker = PsdCloseTracker()
        assertEquals(4, withPsdDocument({ 3 }, {}, successTracker) { it + 1 })
        assertNull(successTracker.failure); assertNull(psdCloseFailureDetail(successTracker, primary))
    }

    @Test fun closeOnlyAndSelfSuppressionAreRecordedWithoutLosingPrimary() {
        val close = IllegalStateException("close")
        val tracker = PsdCloseTracker()
        assertSame(close, assertFailsWith<IllegalStateException> {
            withPsdDocument({ 1 }, { throw close }, tracker) { }
        })
        assertSame(close, tracker.failure)
        val afterUpload = PsdCloseTracker()
        val wrapped = assertFailsWith<SelectionUploadUncertainException> {
            guardSelectionUpload<Unit> { mark -> withPsdDocument({ 1 }, { throw close }, afterUpload) { mark() } }
        }
        assertSame(close, wrapped.cause); assertSame(close, afterUpload.failure)
        assertTrue(psdCloseFailureDetail(afterUpload, wrapped)!!.contains("handle state unknown"))
        val sameTracker = PsdCloseTracker()
        assertSame(close, assertFailsWith<IllegalStateException> {
            withPsdDocument({ 1 }, { throw close }, sameTracker) { throw close }
        })
        assertSame(close, sameTracker.failure)
        assertTrue(close.suppressed.isEmpty())
        val unopened = PsdCloseTracker()
        assertFailsWith<IllegalArgumentException> {
            withPsdDocument<Int, Unit>({ throw IllegalArgumentException("open") }, { error("must not close") }, unopened) { }
        }
        assertNull(unopened.failure)
    }

    @Test fun recoveryDistinguishesInitialPsdFromCommittedSelection() {
        val calls = mutableListOf<String>()
        fun recover(hasPsd: Boolean, index: Int?) = restorePsdAfterRecovery(hasPsd, index,
            initial = { calls += "initial" }, selected = { calls += "selected:$it" })
        recover(false, null); assertTrue(calls.isEmpty())
        recover(true, null); recover(true, 4)
        assertEquals(listOf("initial", "selected:4"), calls)
        val failure = IllegalStateException("reopen failed")
        assertSame(failure, assertFailsWith<IllegalStateException> {
            restorePsdAfterRecovery(true, null, initial = { throw failure }, selected = { error("must not select") })
        })
    }

    @Test fun fatalSelectionErrorsAreClassifiedForFailClosedHandling() {
        assertFalse(selectionNeedsShutdown(IllegalArgumentException("bad index")))
        assertTrue(selectionNeedsShutdown(SelectionUploadUncertainException(IllegalStateException("upload"))))
        assertTrue(selectionNeedsShutdown(AssertionError("fatal")))
        assertFalse(selectionNeedsShutdown(IllegalStateException("D3D11_DEVICE_LOST: test")))
    }

    @Test fun contextLossRemainsRecognizableForExistingRecoveryAndSuccessReturnsValue() {
        val loss = IllegalStateException("D3D11_DEVICE_LOST: injected")
        assertSame(loss, assertFailsWith<IllegalStateException> { guardSelectionUpload<Unit> { mark -> mark(); throw loss } })
        assertTrue(isPreviewContextLoss(loss))
        assertFalse(isPreviewContextLoss(IllegalStateException("not lost")))
        assertEquals(42, guardSelectionUpload { mark -> mark(); 42 })
    }

    /**
     * Потеря устройства может прийти из DXGI без нашего префикса. Раньше такой отказ
     * считался «неизвестной ошибкой кадра», превью останавливалось, и приложение выглядело
     * зависшим: холст замирал, управление пропадало до создания нового проекта.
     */
    @Test fun deviceLossIsRecognisedFromRawDxgiText() {
        assertTrue(isPreviewContextLoss(IllegalStateException("Present: устройство потеряно")))
        assertTrue(isPreviewContextLoss(IllegalStateException("Present: 0x887A0005 (DXGI_ERROR_DEVICE_REMOVED)")))
        assertTrue(isPreviewContextLoss(IllegalStateException("Present(stretch): device reset")))
        // Обычный сбой present-пути потерей устройства не является.
        assertFalse(isPreviewContextLoss(IllegalStateException("Present: ResizeBuffers DXGI_ERROR_INVALID_CALL")))
    }
}
