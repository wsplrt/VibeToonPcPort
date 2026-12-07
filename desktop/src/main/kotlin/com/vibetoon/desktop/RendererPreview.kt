package com.vibetoon.desktop

import com.vibetoon.desktop.theme.KdeColors
import java.awt.Canvas
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Graphics
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.image.BufferedImage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.ceil

/** EGL is owned by a single worker. All scheduling and image presentation use the EDT. */
class RendererPreview(private val triangle: Boolean = false, private val psdPath: String? = null, private val layerIndex: Int? = null) : JPanel() {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "vibetoon-gl").apply { isDaemon = true } }
    private val closedLatch = CountDownLatch(1)
    private var closed = false // EDT only
    private var busy = false
    private var dirty = false
    private var failed = false
    private var playing = true
    private var tool = StrokeTool.BRUSH // EDT only
    private var operationLocked = false // EDT: metadata/export must not race with input
    @Volatile private var operationEpoch = 0L // native callback producer may be off-EDT
    private var mouseDown = false // one active mouse, touch, or pen stroke (EDT)
    private var activeId = 0
    private var activeKind = PointerKind.MOUSE
    private var lastPressure = 1f
    private var lastTiltX = 0f
    private var lastTiltY = 0f
    private var pointerAdapter = 0L
    private val pointerCallbacks = AtomicInteger()
    private val pointerOverflow = AtomicBoolean()
    @Volatile internal var pointerStatusCount = 0
        private set
    @Volatile internal var pointerInstalled = false
        private set
    private val canvas = object : Canvas() {
        override fun paint(g: Graphics) { paintPreview(g) }
        override fun update(g: Graphics) = paint(g)
    }
    private var historyBusy = false // EDT: excludes strokes and layer changes while restoring
    private val strokeHistory = StrokePatchHistory() // GL worker only
    private var historyTarget: StrokePatchHistory.Target? = null // GL worker only
    private var finishingStroke = false
    private var strokeTool = StrokeTool.BRUSH
    private var lastPoint = 0f to 0f
    private var queuedPenEvents = 0
    private var workerStrokeFailed = false // worker only
    private var workerTerminalFailure = false // worker only; reject queued work after a fatal failure
    private var failRecoveryForSmoke = false // worker only; deterministic process smoke
    @Volatile private var recoveryEpoch = 0
    @Volatile private var recovering = false
    @Volatile internal var recoveryCount = 0
        private set
    private val layerState = DesktopLayerState() // worker only; no native resources
    internal var onLayersChanged: ((LayerPanelState) -> Unit)? = null // EDT only
    internal var onStrokeHistoryChanged: ((Boolean, Boolean) -> Unit)? = null // EDT only
    @Volatile internal var latestLayerPanel = LayerPanelState()
        private set
    private var host = 0L // worker only
    private var hostWidth = 0
    private var hostHeight = 0
    private var frame: BufferedImage? = null
    private var message = "Starting ANGLE..."
    private val samples = ArrayDeque<Double>()
    @Volatile internal var frameSignature = 0
        private set
    @Volatile var framesCompleted = 0
        private set
    @Volatile var lastError: String? = null
        private set
    private val windowColors = KdeColors.loadResource()
    private fun awtColor(key: String): Color = windowColors.rgb("Colors:Window", key).let { Color(it.red, it.green, it.blue) }
    private val timer = Timer(16) { invalidateFrame() }.apply { isRepeats = false }

    init {
        background = awtColor("BackgroundNormal")
        layout = BorderLayout()
        canvas.background = background
        add(canvas, BorderLayout.CENTER)
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) { cancelMouseStroke(); invalidateFrame() }
            override fun componentShown(e: ComponentEvent) = invalidateFrame()
        })
        addPropertyChangeListener("graphicsConfiguration") { cancelMouseStroke(); invalidateFrame() }
        canvas.isFocusable = true
        val mouse = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (e.button != MouseEvent.BUTTON1 || closed || failed || recovering || operationLocked || triangle || psdPath == null ||
                    mouseDown || finishingStroke || historyBusy || latestLayerPanel.selecting) return
                val point = pointForMouse(e) ?: return
                val layer = inputPreviewLayer(latestLayerPanel) ?: return
                if (point.first < 0f || point.second < 0f || point.first >= layer.width || point.second >= layer.height) return
                canvas.requestFocusInWindow()
                mouseDown = true; activeId = 0; activeKind = PointerKind.MOUSE; strokeTool = tool; lastPoint = point
                lastPressure = 1f; lastTiltX = 0f; lastTiltY = 0f
                queueInput(PenPhase.DOWN, point)
            }
            override fun mouseDragged(e: MouseEvent) {
                if (!mouseDown || activeKind != PointerKind.MOUSE) return
                val point = pointForMouse(e) ?: return cancelMouseStroke()
                lastPoint = point
                if (queuedPenEvents >= 128) cancelMouseStroke() else queueInput(PenPhase.MOVE, point)
            }
            override fun mouseReleased(e: MouseEvent) {
                if (!mouseDown || activeKind != PointerKind.MOUSE || e.button != MouseEvent.BUTTON1) return
                mouseDown = false; finishingStroke = true
                queueInput(PenPhase.UP, pointForMouse(e) ?: lastPoint)
            }
        }
        canvas.addMouseListener(mouse); canvas.addMouseMotionListener(mouse)
        canvas.addFocusListener(object : FocusAdapter() { override fun focusLost(e: FocusEvent) = cancelMouseStroke() })
    }

    override fun addNotify() {
        super.addNotify()
        SwingUtilities.invokeLater {
            if (!closed && isDisplayable && pointerAdapter == 0L && psdPath != null && !triangle) {
                try { pointerAdapter = NativeSmoke.installPointerAdapter(canvas, this) }
                catch (e: Exception) { e.printStackTrace(); pointerInstalled = false; message = "Windows pointer unavailable: ${e.message}"; canvas.repaint() }
            }
        }
    }

    override fun removeNotify() { cancelMouseStroke(); detachPointer(); super.removeNotify() }

    private fun detachPointer() {
        check(SwingUtilities.isEventDispatchThread())
        if (pointerAdapter != 0L) { NativeSmoke.removePointerAdapter(pointerAdapter); pointerAdapter = 0L }
        pointerInstalled = false
    }

    // Invoked on the HWND thread; always marshal to EDT and bound the pending queue.
    fun onNativePointerStatus(ok: Boolean) {
        SwingUtilities.invokeLater {
            if (!closed) {
                pointerInstalled = ok; pointerStatusCount++; System.err.println("Pointer adapter callback: $ok")
                if (!ok) {
                    if (shouldCancelOnPointerAdapterLoss(mouseDown, activeKind)) cancelMouseStroke()
                    message = "Windows pointer unavailable"; canvas.repaint()
                }
            }
        }
    }
    fun onNativePointer(phase: Int, id: Int, kind: Int, eraser: Int, x: Float, y: Float, pressure: Float, tiltX: Float, tiltY: Float) {
        val epoch = operationEpoch
        if (pointerCallbacks.incrementAndGet() > 128) {
            pointerCallbacks.decrementAndGet()
            if (pointerOverflow.compareAndSet(false, true)) SwingUtilities.invokeLater {
                pointerOverflow.set(false); if (!closed) cancelMouseStroke()
            }
            return
        }
        SwingUtilities.invokeLater {
            pointerCallbacks.decrementAndGet()
            if (!closed && epoch == operationEpoch) handleNativePointer(phase, id, kind, eraser, x, y, pressure, tiltX, tiltY)
        }
    }

    private fun handleNativePointer(phase: Int, id: Int, kind: Int, eraser: Int, x: Float, y: Float, pressure: Float, tiltX: Float, tiltY: Float) {
        if (closed || failed || recovering || operationLocked || triangle || psdPath == null) return
        val k = when (kind) { 0 -> PointerKind.PEN; 2 -> PointerKind.TOUCH; else -> return }
        if (!x.isFinite() || !y.isFinite() || !validPointerSample(phase, id, pressure, tiltX, tiltY, eraser)) {
            if (shouldCancelMalformedPointer(mouseDown, activeId, activeKind, id, k)) cancelMouseStroke()
            return
        }
        if (phase == 0) {
            if (mouseDown || finishingStroke || historyBusy || latestLayerPanel.selecting) return
            val info = inputPreviewLayer(latestLayerPanel) ?: return
            val image = frame ?: return
            val p = previewLayerPoint(x * canvas.width, y * canvas.height, canvas.width, canvas.height, image.width, image.height, info.width, info.height) ?: return
            if (p.first < 0f || p.second < 0f || p.first >= info.width || p.second >= info.height) return
            mouseDown = true; activeId = id; activeKind = k; strokeTool = if (eraser != 0) StrokeTool.ERASER else tool
        } else if (!mouseDown || activeId != id || activeKind != k) return
        val info = inputPreviewLayer(latestLayerPanel) ?: return cancelMouseStroke()
        val image = frame ?: return cancelMouseStroke()
        val p = previewLayerPoint(x * canvas.width, y * canvas.height, canvas.width, canvas.height, image.width, image.height, info.width, info.height) ?: return cancelMouseStroke()
        lastPoint = p; lastPressure = pressure; lastTiltX = tiltX; lastTiltY = tiltY
        when (phase) {
            0 -> queueInput(PenPhase.DOWN, p)
            1 -> if (queuedPenEvents >= 128) cancelMouseStroke() else queueInput(PenPhase.MOVE, p)
            2, 3 -> { mouseDown = false; finishingStroke = true; queueInput(if (phase == 2) PenPhase.UP else PenPhase.CANCEL, p) }
        }
    }

    internal fun lockOperations(): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || strokePending() || latestLayerPanel.selecting) return false
        operationEpoch++
        operationLocked = true
        return true
    }
    internal fun unlockOperations() {
        check(SwingUtilities.isEventDispatchThread())
        operationEpoch++ // discard native callbacks enqueued while locked, even if processed later
        operationLocked = false
    }
    internal fun strokePending(): Boolean = mouseDown || finishingStroke || historyBusy || queuedPenEvents != 0 || pointerCallbacks.get() != 0
    internal fun releasePointerForSmoke() = detachPointer()
    internal fun probePointer(): Boolean = pointerAdapter != 0L && NativeSmoke.probePointerAdapter(pointerAdapter)
    internal fun syntheticMouse(x: Int, y: Int) {
        canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(), java.awt.event.InputEvent.BUTTON1_DOWN_MASK, x, y, 1, false, MouseEvent.BUTTON1))
        canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), 0, x, y, 1, false, MouseEvent.BUTTON1))
    }

    internal fun setTool(value: StrokeTool) {
        check(SwingUtilities.isEventDispatchThread())
        if (mouseDown) cancelMouseStroke()
        tool = value
    }

    private fun pointForMouse(e: MouseEvent): Pair<Float, Float>? {
        val image = frame ?: return null
        val info = inputPreviewLayer(latestLayerPanel) ?: return null
        return previewLayerPoint(e.x.toFloat(), e.y.toFloat(), canvas.width, canvas.height, image.width, image.height, info.width, info.height)
    }

    private fun cancelMouseStroke() {
        if (!mouseDown || closed) return
        mouseDown = false; finishingStroke = true
        queueInput(PenPhase.CANCEL, lastPoint)
    }

    private fun queueInput(phase: PenPhase, point: Pair<Float, Float>) {
        // Bounded by 128 moves plus a terminal cancel; all scheduling and counters are EDT-only.
        val event = PenEvent(phase, activeId, activeKind, strokeTool,
            point.first.coerceIn(-1_000_000f, 1_000_000f), point.second.coerceIn(-1_000_000f, 1_000_000f), lastPressure, lastTiltX, lastTiltY, 5f)
        queuedPenEvents++
        val epoch = recoveryEpoch
        worker.execute {
            var failure: String? = null
            var recovered = false
            try {
                if (!workerTerminalFailure && epoch == recoveryEpoch) {
                    if (phase == PenPhase.DOWN) workerStrokeFailed = false
                    if (!workerStrokeFailed) {
                        event.send(host)
                        if (phase == PenPhase.UP) { recordStrokePatch(); publishStrokeAvailability() }
                    }
                }
            } catch (e: Throwable) {
                clearStrokeHistory()
                recovered = recoverAfterLoss(e)
                failure = if (recovered) null else "Stroke failed: ${diagnosticText(e.message)}"
                if (!recovered && !isPreviewContextLoss(e) && !workerStrokeFailed && phase != PenPhase.DOWN) {
                    try { event.copy(phase = PenPhase.CANCEL).send(host) } catch (_: Throwable) { }
                }
                workerStrokeFailed = true
                // A failed native stroke can leave its texture or transaction uncertain.
                // Do not accept new edits against an untracked texture/empty history.
                if (!recovered && !isPreviewContextLoss(e)) publishRendererFailure(checkNotNull(failure))
            }
            SwingUtilities.invokeLater {
                if (!closed) {
                    queuedPenEvents--
                    if (failure != null) {
                        mouseDown = false
                        if (!failed) {
                            latestLayerPanel = latestLayerPanel.copy(error = failure)
                            onLayersChanged?.invoke(latestLayerPanel)
                        }
                    }
                    if (phase == PenPhase.UP || phase == PenPhase.CANCEL || failure != null) finishingStroke = false
                    if (!failed) invalidateFrame()
                }
            }
        }
    }

    /** Worker snapshots are sent to the EDT in worker order. */
    private fun publishStrokeAvailability() {
        val undo = strokeHistory.canUndo; val redo = strokeHistory.canRedo
        SwingUtilities.invokeLater { if (!closed) onStrokeHistoryChanged?.invoke(undo, redo) }
    }
    /** Worker only. Native validates the generation again at the actual GL restore. */
    private fun clearStrokeHistory() { strokeHistory.reset(null); historyTarget = null; publishStrokeAvailability() }
    private fun resetStrokeHistoryForSelection() {
        clearStrokeHistory()
        val selected = layerState.selectedLayer ?: return
        val doc = psdPath ?: return
        val generation = NativeSmoke.textureGeneration(host)
        if (generation <= 0) return
        val target = StrokePatchHistory.Target(doc, selected.id, generation, selected.width, selected.height)
        strokeHistory.reset(target); historyTarget = target
    }
    private fun recordStrokePatch() {
        val target = checkNotNull(historyTarget) { "No stroke history target for committed preview" }
        val blob = NativeSmoke.takeStrokePatch(host)
        check(NativeSmoke.textureGeneration(host) == target.generation) { "Stroke texture generation changed during commit" }
        if (blob == null) { strokeHistory.reset(target); return } // no change or native budget rollback
        val (before, after) = decodeNativeStrokePatch(blob, target)
        check(strokeHistory.record(target, before, after)) { "Native stroke patch rejected by history" }
    }
    internal fun moveStrokeHistory(redo: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || latestLayerPanel.selecting || strokePending() || inputPreviewLayer(latestLayerPanel) == null) return
        historyBusy = true
        worker.execute {
            var failure: String? = null
            try {
                val target = historyTarget
                if (!workerTerminalFailure && target != null) {
                    strokeHistory.move(target, redo) { patch ->
                        NativeSmoke.restoreStrokePatch(host, target.generation, patch.x, patch.y, patch.width, patch.height, patch.rgba)
                        true
                    }
                    publishStrokeAvailability()
                }
            } catch (e: Throwable) {
                clearStrokeHistory()
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) {
                    failure = "Stroke history failed: ${diagnosticDetail(e)}"
                    // A rejected or partially failed restore cannot safely accept more edits.
                    publishRendererFailure(checkNotNull(failure))
                }
            }
            SwingUtilities.invokeLater {
                historyBusy = false
                if (!closed && !failed) {
                    if (failure != null) { latestLayerPanel = latestLayerPanel.copy(error = failure); onLayersChanged?.invoke(latestLayerPanel) }
                    invalidateFrame()
                }
            }
        }
    }

    private fun publishLayers(snapshot: LayerPanelState) {
        SwingUtilities.invokeLater {
            if (!closed && !failed) {
                if (latestLayerPanel.selecting && !snapshot.selecting) operationEpoch++
                latestLayerPanel = snapshot; onLayersChanged?.invoke(snapshot)
            }
        }
    }

    /** Worker creates the snapshot; all renderer/UI state changes happen together on the EDT. */
    private fun publishRendererFailure(detail: String) {
        workerTerminalFailure = true
        val snapshot = if (psdPath != null) failedLayerPanel(layerState, detail) else null
        SwingUtilities.invokeLater {
            if (!closed) {
                busy = false; recovering = false; failed = true; timer.stop()
                mouseDown = false; finishingStroke = false; frame = null
                lastError = detail; message = "Renderer error: $detail"; canvas.repaint()
                if (snapshot != null) { latestLayerPanel = snapshot; onLayersChanged?.invoke(snapshot) }
            }
        }
    }

    private fun logPreviewRelatedFailures(error: Throwable) {
        relatedErrorLines(error, "Preview operation accompanying error").forEach(System.err::println)
    }

    /** Serialize PSD reopen/decode/upload with drawFrame; recoverable errors keep the prior selection. */
    internal fun selectLayer(index: Int): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || psdPath == null || strokePending()) return false
        if (planSelectionRequest(latestLayerPanel, index) != SelectionRequest.START) return false
        operationEpoch++ // invalidate callbacks racing with the selection start
        latestLayerPanel = latestLayerPanel.copy(selecting = true, error = null)
        onLayersChanged?.invoke(latestLayerPanel)
        worker.execute {
            if (workerTerminalFailure) return@execute
            val closeTracker = PsdCloseTracker()
            var historyCleared = false
            try {
                check(host != 0L) { "Preview is still starting" }
                selectPsdLayer(host, psdPath, index, layerState, closeTracker) {
                    // Retain undo for validation/decode failures, but invalidate before
                    // attempting an upload that can replace the active texture.
                    historyCleared = true
                    clearStrokeHistory()
                }
                resetStrokeHistoryForSelection()
                publishLayers(LayerPanelState.from(layerState))
                SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
            } catch (e: Throwable) {
                // Preserve cleanup diagnostics even when the original failure drives context recovery.
                logPreviewRelatedFailures(e)
                val closeFailure = psdCloseFailureDetail(closeTracker, e)
                if (closeFailure != null) { publishRendererFailure(closeFailure); return@execute }
                if (!recoverAfterLoss(e)) {
                    if (isPreviewContextLoss(e)) return@execute // recovery failure already published
                    val detail = diagnosticDetail(e)
                    if (selectionNeedsShutdown(e)) publishRendererFailure(detail)
                    else {
                        // Pre-upload failure leaves the old texture and its history intact.
                        // If clearing itself failed, rebind only after successful recovery.
                        try {
                            if (historyCleared) resetStrokeHistoryForSelection()
                            publishLayers(LayerPanelState.from(layerState, detail))
                        } catch (resetError: Throwable) {
                            publishRendererFailure("Cannot rebind stroke history: ${diagnosticDetail(resetError)}")
                        }
                    }
                }
            }
        }
        return true
    }

    /** Worker only. Recovery reloads the original selected PSD layer, never pretends edits survived. */
    private fun recoverAfterLoss(e: Throwable): Boolean {
        if (!isPreviewContextLoss(e)) return false
        recovering = true
        clearStrokeHistory()
        recoveryEpoch++ // reject input that was queued for the destroyed host
        workerStrokeFailed = true
        return try {
            val old = host; host = 0L
            if (old != 0L) NativeSmoke.closeHost(old)
            if (failRecoveryForSmoke) { failRecoveryForSmoke = false; error("Synthetic context recovery failure") }
            host = if (triangle) NativeSmoke.createTriangleHost(hostWidth, hostHeight) else NativeSmoke.createHost(hostWidth, hostHeight)
            restorePsdAfterRecovery(psdPath != null, layerState.selectedIndex,
                initial = { loadPsdLayer(host, checkNotNull(psdPath), layerIndex, layerState) },
                selected = { selectPsdLayer(host, checkNotNull(psdPath), it, layerState) })
            resetStrokeHistoryForSelection()
            recoveryCount++
            publishLayers(LayerPanelState.from(layerState, "Graphics context reset: unsaved preview edits were lost"))
            SwingUtilities.invokeLater {
                if (!closed) { mouseDown = false; finishingStroke = false; recovering = false; invalidateFrame() }
            }
            true
        } catch (failure: Throwable) {
            logPreviewRelatedFailures(failure)
            publishRendererFailure("Context recovery failed: ${diagnosticDetail(failure)}")
            false
        }
    }

    internal fun injectContextLossForSmoke() {
        check(SwingUtilities.isEventDispatchThread())
        worker.execute {
            NativeSmoke.injectContextLossForSmoke(host)
            SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
        }
    }

    /** Test-only failure after closing the old host; never represents a real driver failure. */
    internal fun injectFailedRecoveryForSmoke() {
        check(SwingUtilities.isEventDispatchThread())
        worker.execute {
            failRecoveryForSmoke = true
            NativeSmoke.injectContextLossForSmoke(host)
            SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
        }
    }

    fun setPlaying(value: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        playing = value
        if (!value) timer.stop() else invalidateFrame()
    }

    // Call on EDT whenever editor state, viewport or display scale changes.
    fun invalidateFrame() {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed) return
        dirty = true
        requestFrame()
    }

    private fun requestFrame() {
        if (closed || failed || busy || !dirty || width <= 0 || height <= 0) return
        dirty = false
        busy = true
        val transform = graphicsConfiguration?.defaultTransform
        val pixelWidth = ceil(width * (transform?.scaleX ?: 1.0)).toInt().coerceIn(1, 4096)
        val pixelHeight = ceil(height * (transform?.scaleY ?: 1.0)).toInt().coerceIn(1, 4096)
        val angle = (System.nanoTime() / 1_000_000_000.0).toFloat()
        worker.execute {
            if (workerTerminalFailure) return@execute
            val started = System.nanoTime()
            val closeTracker = PsdCloseTracker()
            try {
                if (host == 0L) {
                    hostWidth = pixelWidth; hostHeight = pixelHeight
                    host = if (triangle) NativeSmoke.createTriangleHost(pixelWidth, pixelHeight) else NativeSmoke.createHost(pixelWidth, pixelHeight)
                    if (psdPath != null) {
                        loadPsdLayer(host, psdPath, layerIndex, layerState, closeTracker)
                        resetStrokeHistoryForSelection()
                        publishLayers(LayerPanelState.from(layerState))
                    }
                } else if (hostWidth != pixelWidth || hostHeight != pixelHeight) {
                    NativeSmoke.resizeHost(host, pixelWidth, pixelHeight)
                    hostWidth = pixelWidth; hostHeight = pixelHeight
                }
                val data = if (triangle) NativeSmoke.renderTriangleHost(host, angle) else NativeSmoke.renderHost(host)
                check(data.size == pixelWidth * pixelHeight + 1) { "Invalid JNI frame length" }
                val needsMore = data.last() != 0
                val signature = java.util.Arrays.hashCode(data)
                val image = BufferedImage(pixelWidth, pixelHeight, BufferedImage.TYPE_INT_ARGB)
                image.setRGB(0, 0, pixelWidth, pixelHeight, data, 0, pixelWidth)
                val elapsed = (System.nanoTime() - started) / 1_000_000.0
                SwingUtilities.invokeLater {
                    if (!closed && !failed) {
                        busy = false
                        frame = image
                        frameSignature = signature
                        framesCompleted++
                        samples.addLast(elapsed)
                        if (samples.size > 120) samples.removeFirst()
                        val sorted = samples.sorted()
                        val p95 = sorted[((sorted.size * 95 + 99) / 100 - 1).coerceAtLeast(0)]
                        message = if (triangle) "CPU frame/readback p95: ${"%.1f".format(p95)} ms (${samples.size} samples)" else ""
                        canvas.repaint()
                        if (dirty) requestFrame()
                        else if (needsMore || (triangle && playing)) timer.restart()
                    }
                }
            } catch (e: Throwable) {
                logPreviewRelatedFailures(e)
                val closeFailure = psdCloseFailureDetail(closeTracker, e)
                if (closeFailure != null) { publishRendererFailure(closeFailure); return@execute }
                if (recoverAfterLoss(e)) {
                    SwingUtilities.invokeLater { if (!closed) { busy = false; invalidateFrame() } }
                    return@execute
                }
                if (isPreviewContextLoss(e)) return@execute // recovery failure already published
                publishRendererFailure(diagnosticDetail(e))
            }
        }
    }

    private fun paintPreview(g: Graphics) {
        val image = frame
        if (image == null) { g.color = canvas.background; g.fillRect(0, 0, width, height) }
        else g.drawImage(image, 0, 0, width, height, null)
        if (message.isNotEmpty()) { g.color = awtColor("ForegroundNormal"); g.drawString(message, 12, 24) }
    }

    fun close() {
        check(SwingUtilities.isEventDispatchThread())
        if (closed) return
        closed = true
        detachPointer()
        onLayersChanged = null
        onStrokeHistoryChanged = null
        timer.stop()
        worker.execute {
            try { if (host != 0L) { NativeSmoke.closeHost(host); host = 0L } }
            catch (e: Throwable) { lastError = "close: ${e.message}" }
            finally { clearStrokeHistory(); layerState.close(); closedLatch.countDown() }
        }
        worker.shutdown()
    }
    fun awaitClosed(timeoutMillis: Long): Boolean = closedLatch.await(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
}
