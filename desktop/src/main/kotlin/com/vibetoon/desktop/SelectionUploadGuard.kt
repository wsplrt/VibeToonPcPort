package com.vibetoon.desktop

/** Upload may already have changed the GL texture/scene; the prior preview is not guaranteed. */
internal class SelectionUploadUncertainException(cause: Exception) :
    IllegalStateException("Layer upload or cleanup failed; preview state is uncertain: ${cause.javaClass.simpleName}: ${cause.message}", cause)

internal fun isPreviewContextLoss(error: Throwable): Boolean =
    error is IllegalStateException &&
        (error.message?.startsWith("D3D11_DEVICE_LOST:") == true || error.message?.startsWith("EGL_CONTEXT_LOST:") == true)

/** Cleanup errors may be attached to a wrapped primary exception. */
internal fun selectionCleanupFailures(error: Throwable): List<Throwable> = relatedErrors(error).errors

/** Mark the exact boundary before the first potentially mutating upload; also covers document close. */
internal fun <T> guardSelectionUpload(block: (markUploadAttempt: () -> Unit) -> T): T {
    var attempted = false
    try {
        return block { attempted = true }
    } catch (e: Exception) {
        if (attempted && !isPreviewContextLoss(e)) throw SelectionUploadUncertainException(e)
        throw e
    }
}

/** Exceptions before upload can be reported without a fatal renderer error; Errors cannot. */
internal fun selectionNeedsShutdown(error: Throwable): Boolean =
    error !is Exception || error is SelectionUploadUncertainException

/** Context recovery must reload the initial PSD if no selection was ever committed. */
internal fun restorePsdAfterRecovery(hasPsd: Boolean, selectedIndex: Int?, initial: () -> Unit, selected: (Int) -> Unit) {
    if (!hasPsd) return
    if (selectedIndex == null) initial() else selected(selectedIndex)
}

/** Per-operation, worker-owned evidence; a failed close does not prove a leak or successful release. */
internal class PsdCloseTracker {
    var failure: Throwable? = null
        private set
    internal fun record(error: Throwable) { failure = error }
}

/** Always attempt close once; keep the primary failure and track a separate close failure. */
internal fun <D, T> withPsdDocument(
    open: () -> D, close: (D) -> Unit, tracker: PsdCloseTracker = PsdCloseTracker(), action: (D) -> T,
): T {
    val document = open()
    var failure: Throwable? = null
    try {
        return action(document)
    } catch (t: Throwable) {
        failure = t
        throw t
    } finally {
        try { close(document) } catch (cleanup: Throwable) {
            tracker.record(cleanup)
            if (failure == null) throw cleanup
            if (failure !== cleanup) failure.addSuppressed(cleanup)
        }
    }
}

/** Do not retry while a document close result is uncertain, even for a recognized context loss. */
internal fun psdCloseFailureDetail(tracker: PsdCloseTracker, primary: Throwable): String? {
    val close = tracker.failure ?: return null
    return "PSD close failed; handle state unknown. Original: ${diagnosticDetail(primary)}; " +
        "close: ${diagnosticDetail(close)}"
}
