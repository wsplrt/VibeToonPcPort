package com.vibetoon.desktop

import com.vibetoon.desktop.export.ExportFormat
import com.vibetoon.desktop.export.ExportResult
import com.vibetoon.desktop.export.FrameExporter
import com.vibetoon.desktop.theme.KdeColors
import com.vibetoon.nativebridge.LayerInfo
import java.awt.BorderLayout
import java.awt.Canvas
import java.awt.Color
import java.awt.Graphics
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.ceil

/** EGL is owned by a single worker. All scheduling and image presentation use the EDT. */
class RendererPreview(
    private val triangle: Boolean = false,
    initialPsdPath: String? = null,
    private val layerIndex: Int? = null,
    private val enableStarterCanvas: Boolean = false,
) : JPanel() {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "vibetoon-gl").apply { isDaemon = true } }
    private val closedLatch = CountDownLatch(1)
    private var closed = false // EDT only
    private var busy = false
    private var dirty = false
    private var failed = false
    private var playing = true
    @Volatile var activePsdPath: String? = initialPsdPath
        private set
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
    private var session: EditableSessionModel? = null // GL worker only
    private var originalPsdBaseline: List<LayerInfo> = emptyList() // GL worker only
    private val uploadedLayerGenerations = linkedMapOf<Int, Long>() // GL worker only
    @Volatile private var activeCanvasWidth = EditableSessionModel.STARTER_WIDTH
    @Volatile private var activeCanvasHeight = EditableSessionModel.STARTER_HEIGHT
    @Volatile private var activeLayerOffsetX = 0
    @Volatile private var activeLayerOffsetY = 0
    @Volatile private var activeLayerIsVisible = true
    @Volatile internal var compositeSession = false
        private set
    @Volatile internal var latestTimelineSnapshot: EditableSessionModel.TimelineSnapshot? = null
        private set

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
    internal var onTimelineChanged: ((EditableSessionModel.TimelineSnapshot?) -> Unit)? = null // EDT only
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

    val currentDocumentId: String?
        get() = activePsdPath ?: if ((enableStarterCanvas || latestTimelineSnapshot != null) && !triangle) EditableSessionModel.STARTER_DOCUMENT_ID else null

    val isInteractiveSession: Boolean
        get() = !triangle && (activePsdPath != null || enableStarterCanvas || latestTimelineSnapshot != null)

    init {
        background = awtColor("BackgroundNormal")
        layout = BorderLayout()
        canvas.background = background
        add(canvas, BorderLayout.CENTER)
        val resizeAdapter = object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) { cancelMouseStroke(); invalidateFrame() }
            override fun componentShown(e: ComponentEvent) = invalidateFrame()
        }
        addComponentListener(resizeAdapter)
        canvas.addComponentListener(resizeAdapter)
        addPropertyChangeListener("graphicsConfiguration") { cancelMouseStroke(); invalidateFrame() }
        canvas.isFocusable = true
        val mouse = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (e.button != MouseEvent.BUTTON1 || closed || failed || recovering || operationLocked || !isInteractiveSession ||
                    mouseDown || finishingStroke || historyBusy || latestLayerPanel.selecting || !activeLayerIsVisible) return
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
        SwingUtilities.invokeLater { ensurePointerAdapterInstalled() }
    }

    private fun ensurePointerAdapterInstalled() {
        check(SwingUtilities.isEventDispatchThread())
        if (!closed && isDisplayable && pointerAdapter == 0L && isInteractiveSession) {
            try { pointerAdapter = NativeSmoke.installPointerAdapter(canvas, this) }
            catch (e: Exception) { e.printStackTrace(); pointerInstalled = false; message = "Windows pointer unavailable: ${e.message}"; canvas.repaint() }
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
        if (closed || failed || recovering || operationLocked || !isInteractiveSession) return
        val k = when (kind) { 0 -> PointerKind.PEN; 2 -> PointerKind.TOUCH; else -> return }
        if (!x.isFinite() || !y.isFinite() || !validPointerSample(phase, id, pressure, tiltX, tiltY, eraser)) {
            if (shouldCancelMalformedPointer(mouseDown, activeId, activeKind, id, k)) cancelMouseStroke()
            return
        }
        if (phase == 0) {
            if (mouseDown || finishingStroke || historyBusy || latestLayerPanel.selecting || !activeLayerIsVisible) return
            val info = inputPreviewLayer(latestLayerPanel) ?: return
            val p = pointFromNormalized(x, y, info) ?: return
            if (p.first < 0f || p.second < 0f || p.first >= info.width || p.second >= info.height) return
            mouseDown = true; activeId = id; activeKind = k; strokeTool = if (eraser != 0) StrokeTool.ERASER else tool
        } else if (!mouseDown || activeId != id || activeKind != k) return
        val info = inputPreviewLayer(latestLayerPanel) ?: return cancelMouseStroke()
        val p = pointFromNormalized(x, y, info) ?: return cancelMouseStroke()
        lastPoint = p; lastPressure = if (k == PointerKind.PEN) pressure else if (pressure > 0f) pressure else 1f
        lastTiltX = tiltX; lastTiltY = tiltY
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
    internal fun syntheticMouse(x: Int, y: Int, dragToX: Int? = null, dragToY: Int? = null) {
        val now = System.currentTimeMillis()
        canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_PRESSED, now, java.awt.event.InputEvent.BUTTON1_DOWN_MASK, x, y, 1, false, MouseEvent.BUTTON1))
        if (dragToX != null && dragToY != null) {
            canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_DRAGGED, now + 8, java.awt.event.InputEvent.BUTTON1_DOWN_MASK, dragToX, dragToY, 1, false, MouseEvent.BUTTON1))
            canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_RELEASED, now + 16, 0, dragToX, dragToY, 1, false, MouseEvent.BUTTON1))
        } else {
            canvas.dispatchEvent(MouseEvent(canvas, MouseEvent.MOUSE_RELEASED, now + 8, 0, x, y, 1, false, MouseEvent.BUTTON1))
        }
    }

    /** Compute screen client coordinates corresponding to the center of the currently selected layer. */
    internal fun activeLayerScreenCenter(): Pair<Int, Int>? {
        val info = inputPreviewLayer(latestLayerPanel) ?: return null
        val image = frame ?: return null
        val compW = canvas.width.takeIf { it > 0 } ?: width
        val compH = canvas.height.takeIf { it > 0 } ?: height
        if (compW <= 0 || compH <= 0) return null
        val cw = if (compositeSession) activeCanvasWidth else info.width
        val ch = if (compositeSession) activeCanvasHeight else info.height
        val fit = 0.95 * kotlin.math.min(image.width.toDouble() / cw, image.height.toDouble() / ch)
        val ox = (image.width - cw * fit) * 0.5
        val oy = (image.height - ch * fit) * 0.5
        val lx = (if (compositeSession) activeLayerOffsetX else 0) + info.width * 0.5
        val ly = (if (compositeSession) activeLayerOffsetY else 0) + info.height * 0.5
        val frameX = ox + lx * fit
        val frameY = oy + ly * fit
        val sx = (frameX * compW / image.width).toInt().coerceIn(0, compW - 1)
        val sy = (frameY * compH / image.height).toInt().coerceIn(0, compH - 1)
        return sx to sy
    }

    internal fun setTool(value: StrokeTool) {
        check(SwingUtilities.isEventDispatchThread())
        if (mouseDown) cancelMouseStroke()
        tool = value
    }

    private fun pointFromNormalized(nx: Float, ny: Float, info: LayerInfo): Pair<Float, Float>? {
        val image = frame ?: return null
        val compW = canvas.width.takeIf { it > 0 } ?: width
        val compH = canvas.height.takeIf { it > 0 } ?: height
        val cw = if (compositeSession) activeCanvasWidth else info.width
        val ch = if (compositeSession) activeCanvasHeight else info.height
        val ox = if (compositeSession) activeLayerOffsetX else 0
        val oy = if (compositeSession) activeLayerOffsetY else 0
        return previewCanvasLayerPoint(nx * compW, ny * compH, compW, compH, image.width, image.height, cw, ch, ox, oy)
    }

    private fun pointForMouse(e: MouseEvent): Pair<Float, Float>? {
        val image = frame ?: return null
        val info = inputPreviewLayer(latestLayerPanel) ?: return null
        val compW = canvas.width.takeIf { it > 0 } ?: width
        val compH = canvas.height.takeIf { it > 0 } ?: height
        val cw = if (compositeSession) activeCanvasWidth else info.width
        val ch = if (compositeSession) activeCanvasHeight else info.height
        val ox = if (compositeSession) activeLayerOffsetX else 0
        val oy = if (compositeSession) activeLayerOffsetY else 0
        return previewCanvasLayerPoint(e.x.toFloat(), e.y.toFloat(), compW, compH, image.width, image.height, cw, ch, ox, oy)
    }

    private fun cancelMouseStroke() {
        if (!mouseDown || closed) return
        mouseDown = false; finishingStroke = true
        queueInput(PenPhase.CANCEL, lastPoint)
    }

    private fun queueInput(phase: PenPhase, point: Pair<Float, Float>) {
        val event = PenEvent(
            phase, activeId, activeKind, strokeTool,
            point.first.coerceIn(-1_000_000f, 1_000_000f),
            point.second.coerceIn(-1_000_000f, 1_000_000f),
            lastPressure, lastTiltX, lastTiltY, 5f,
        )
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
                clearSessionHistoryOnWorker()
                recovered = recoverAfterLoss(e)
                failure = if (recovered) null else "Stroke failed: ${diagnosticText(e.message)}"
                if (!recovered && !isPreviewContextLoss(e) && !workerStrokeFailed && phase != PenPhase.DOWN) {
                    try { event.copy(phase = PenPhase.CANCEL).send(host) } catch (_: Throwable) { }
                }
                workerStrokeFailed = true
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
        val s = session
        val undo = s?.canUndoEdit == true
        val redo = s?.canRedoEdit == true
        val tlSnap = s?.timelineSnapshot()
        SwingUtilities.invokeLater {
            if (!closed) {
                latestTimelineSnapshot = tlSnap
                onStrokeHistoryChanged?.invoke(undo, redo)
                onTimelineChanged?.invoke(tlSnap)
            }
        }
    }

    private fun clearSessionHistoryOnWorker() {
        uploadedLayerGenerations.clear()
        publishStrokeAvailability()
    }

    /** Worker only: uploads all working layers of the active frame to GPU textures and configures scene. */
    private fun syncSessionToHost(model: EditableSessionModel, reloadAllTextures: Boolean) {
        if (reloadAllTextures) {
            NativeSmoke.clearLayers(host)
            uploadedLayerGenerations.clear()
        }
        val activeEntry = model.selectedEntry
        val layersToUpload = if (model.compositeCanvas) {
            model.layers.filter { it.previewable && model.hasLayerPixels(it.info.id) }
        } else {
            // Isolated fallback (>4096 PSD): keep only active layer on GPU to avoid exceeding VRAM budget
            val keepIds = if (activeEntry != null && activeEntry.previewable) setOf(activeEntry.info.id) else emptySet()
            val stale = uploadedLayerGenerations.keys.filter { it !in keepIds }
            if (stale.isNotEmpty()) {
                NativeSmoke.dropLayers(host, stale.toIntArray())
                stale.forEach { uploadedLayerGenerations.remove(it) }
            }
            listOfNotNull(activeEntry?.takeIf { it.previewable && model.hasLayerPixels(it.info.id) })
        }
        for (entry in layersToUpload) {
            if (!reloadAllTextures && uploadedLayerGenerations.containsKey(entry.info.id)) continue
            val bytes = model.layerPixelsForFrame(entry.info.id) ?: continue
            val stride = Math.multiplyExact(entry.info.width, 4)
            val direct = ByteBuffer.allocateDirect(bytes.size)
            direct.put(bytes)
            direct.flip()
            NativeSmoke.uploadLayer(host, entry.info.id, entry.info.width, entry.info.height, direct, stride)
            val gen = NativeSmoke.layerGeneration(host, entry.info.id)
            check(gen > 0) { "Missing native generation after layer upload" }
            uploadedLayerGenerations[entry.info.id] = gen
        }
        applySceneConfiguration(model)
    }

    private fun applySceneConfiguration(model: EditableSessionModel) {
        val spec = model.buildSceneSpec(uploadedLayerGenerations.keys)
        NativeSmoke.configureScene(
            host,
            spec.canvasWidth, spec.canvasHeight,
            spec.ops, spec.params, spec.itemCount,
            spec.activeLayerId, spec.activeWidth, spec.activeHeight,
        )
        compositeSession = model.compositeCanvas
        activeCanvasWidth = spec.canvasWidth
        activeCanvasHeight = spec.canvasHeight
        activeLayerOffsetX = spec.activeOffsetX
        activeLayerOffsetY = spec.activeOffsetY
        activeLayerIsVisible = model.selectedEntry?.visible == true
        check(layerState.open(model.documentId, model.currentLayerInfos)) { "Layer state sync failed: ${layerState.error}" }
        check(layerState.selectPhysicalIndex(model.selectedIndex)) { "Layer selection sync failed" }
    }

    private fun recordStrokePatch() {
        val model = checkNotNull(session) { "No active editable session" }
        val selected = checkNotNull(model.selectedEntry) { "No selected layer for committed stroke" }
        val expectedGen = checkNotNull(uploadedLayerGenerations[selected.info.id]) { "Selected layer has no uploaded generation" }
        val blob = NativeSmoke.takeStrokePatch(host)
        check(NativeSmoke.layerGeneration(host, selected.info.id) == expectedGen) { "Stroke texture generation changed during commit" }
        if (blob == null) return // no change or native budget rollback
        val target = StrokePatchHistory.Target(model.documentId, selected.info.id, expectedGen, selected.info.width, selected.info.height)
        val (before, after) = decodeNativeStrokePatch(blob, target)
        check(model.recordStroke(selected.info.id, before, after)) { "Stroke patch rejected by working session budget" }
    }

    internal fun moveStrokeHistory(redo: Boolean) {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || latestLayerPanel.selecting || strokePending() || !isInteractiveSession) return
        historyBusy = true
        worker.execute {
            var failure: String? = null
            try {
                val model = session
                if (!workerTerminalFailure && model != null) {
                    val applied = if (redo) model.redoEdit() else model.undoEdit()
                    if (applied != null) {
                        when (val act = applied.action) {
                            is EditableSessionModel.EditAction.Stroke -> {
                                if (applied.switchedFrame || !uploadedLayerGenerations.containsKey(act.layerId)) {
                                    syncSessionToHost(model, reloadAllTextures = true)
                                } else {
                                    val gen = checkNotNull(uploadedLayerGenerations[act.layerId])
                                    val patch = if (applied.redo) act.after else act.before
                                    NativeSmoke.restoreLayerStrokePatch(host, act.layerId, gen, patch.x, patch.y, patch.width, patch.height, patch.rgba)
                                    applySceneConfiguration(model)
                                }
                            }
                            is EditableSessionModel.EditAction.ToggleVisibility,
                            is EditableSessionModel.EditAction.ReorderLayers -> {
                                applySceneConfiguration(model)
                            }
                        }
                        publishLayers(LayerPanelState.from(layerState))
                        publishStrokeAvailability()
                    }
                }
            } catch (e: Throwable) {
                clearSessionHistoryOnWorker()
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) {
                    failure = "Stroke history failed: ${diagnosticDetail(e)}"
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
        val snapshot = if (isInteractiveSession) failedLayerPanel(layerState, detail) else null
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

    /** Open a PSD document or reset to a clean starter canvas on the live GL worker. */
    internal fun openPsdDocument(path: String) {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || triangle || strokePending() || latestLayerPanel.selecting) return
        operationEpoch++
        latestLayerPanel = latestLayerPanel.copy(selecting = true, error = null)
        onLayersChanged?.invoke(latestLayerPanel)
        worker.execute {
            if (workerTerminalFailure) return@execute
            val closeTracker = PsdCloseTracker()
            try {
                check(host != 0L) { "Preview is still starting" }
                val candidateState = DesktopLayerState()
                val loaded = loadPsdEditableSession(path, null, candidateState, closeTracker)
                activePsdPath = path
                originalPsdBaseline = candidateState.layers.toList()
                session = loaded
                syncSessionToHost(loaded, reloadAllTextures = true)
                publishLayers(LayerPanelState.from(layerState))
                publishStrokeAvailability()
                SwingUtilities.invokeLater {
                    if (!closed) {
                        ensurePointerAdapterInstalled()
                        invalidateFrame()
                    }
                }
            } catch (e: Throwable) {
                logPreviewRelatedFailures(e)
                val closeFailure = psdCloseFailureDetail(closeTracker, e)
                if (closeFailure != null) { publishRendererFailure(closeFailure); return@execute }
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) {
                    publishLayers(LayerPanelState.from(layerState, diagnosticDetail(e)))
                }
            }
        }
    }

    internal fun newStarterDocument(width: Int = EditableSessionModel.STARTER_WIDTH, height: Int = EditableSessionModel.STARTER_HEIGHT) {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || triangle || strokePending() || latestLayerPanel.selecting) return
        operationEpoch++
        latestLayerPanel = latestLayerPanel.copy(selecting = true, error = null)
        onLayersChanged?.invoke(latestLayerPanel)
        worker.execute {
            if (workerTerminalFailure) return@execute
            try {
                check(host != 0L) { "Preview is still starting" }
                val fresh = EditableSessionModel.starter(width, height)
                activePsdPath = null
                originalPsdBaseline = emptyList()
                session = fresh
                syncSessionToHost(fresh, reloadAllTextures = true)
                publishLayers(LayerPanelState.from(layerState))
                publishStrokeAvailability()
                SwingUtilities.invokeLater {
                    if (!closed) {
                        ensurePointerAdapterInstalled()
                        invalidateFrame()
                    }
                }
            } catch (e: Throwable) {
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) publishRendererFailure(diagnosticDetail(e))
            }
        }
    }

    /** Switch active layer while retaining strokes drawn on all layers. */
    internal fun selectLayer(index: Int): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || !isInteractiveSession || strokePending()) return false
        if (planSelectionRequest(latestLayerPanel, index) != SelectionRequest.START) return false
        operationEpoch++ // invalidate callbacks racing with the selection start
        latestLayerPanel = latestLayerPanel.copy(selecting = true, error = null)
        onLayersChanged?.invoke(latestLayerPanel)
        worker.execute {
            if (workerTerminalFailure) return@execute
            val closeTracker = PsdCloseTracker()
            try {
                check(host != 0L) { "Preview is still starting" }
                val model = checkNotNull(session) { "Session not initialized" }
                val targetEntry = model.layers.getOrNull(index)
                    ?: throw IllegalArgumentException("Invalid layer index: $index")
                require(targetEntry.previewable) {
                    "Selected PSD record is not a supported non-empty pixel layer within the 64 MiB preview limit"
                }
                val psd = activePsdPath
                if (psd != null && !model.hasLayerPixels(targetEntry.info.id)) {
                    ensurePsdLayerDecodedInSession(psd, targetEntry.info.id, originalPsdBaseline, model, closeTracker)
                }
                check(model.selectLayerIndex(index)) { "Layer selection failed for index $index" }
                syncSessionToHost(model, reloadAllTextures = false)
                publishLayers(LayerPanelState.from(layerState))
                publishStrokeAvailability()
                SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
            } catch (e: Throwable) {
                logPreviewRelatedFailures(e)
                val closeFailure = psdCloseFailureDetail(closeTracker, e)
                if (closeFailure != null) { publishRendererFailure(closeFailure); return@execute }
                if (!recoverAfterLoss(e)) {
                    if (isPreviewContextLoss(e)) return@execute
                    val detail = diagnosticDetail(e)
                    if (selectionNeedsShutdown(e)) publishRendererFailure(detail)
                    else {
                        publishLayers(LayerPanelState.from(layerState, detail))
                        publishStrokeAvailability()
                    }
                }
            }
        }
        return true
    }

    internal fun toggleLayerVisibility(index: Int): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || !isInteractiveSession || strokePending() || latestLayerPanel.selecting) return false
        operationEpoch++
        worker.execute {
            if (workerTerminalFailure) return@execute
            try {
                val model = session ?: return@execute
                if (model.toggleVisibility(index)) {
                    applySceneConfiguration(model)
                    publishLayers(LayerPanelState.from(layerState))
                    publishStrokeAvailability()
                    SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
                }
            } catch (e: Throwable) {
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) publishRendererFailure(diagnosticDetail(e))
            }
        }
        return true
    }

    internal fun reorderLayer(index: Int, delta: Int): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || !isInteractiveSession || strokePending() || latestLayerPanel.selecting) return false
        if (delta != -1 && delta != 1) return false
        operationEpoch++
        worker.execute {
            if (workerTerminalFailure) return@execute
            try {
                val model = session ?: return@execute
                if (model.moveLayer(index, delta)) {
                    applySceneConfiguration(model)
                    publishLayers(LayerPanelState.from(layerState))
                    publishStrokeAvailability()
                    SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
                }
            } catch (e: Throwable) {
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) publishRendererFailure(diagnosticDetail(e))
            }
        }
        return true
    }

    enum class WorkingTimelineAction { PREVIOUS, NEXT, NEXT_WRAP, SEEK, ADD_BLANK, DUPLICATE, DELETE, UNDO, REDO }

    internal fun applyTimelineAction(action: WorkingTimelineAction, seekIndex: Int? = null): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (closed || failed || recovering || operationLocked || !isInteractiveSession || strokePending() || latestLayerPanel.selecting) return false
        operationEpoch++
        worker.execute {
            if (workerTerminalFailure) return@execute
            try {
                val model = session ?: return@execute
                val changed = when (action) {
                    WorkingTimelineAction.PREVIOUS -> model.stepFrame(-1, wrap = false)
                    WorkingTimelineAction.NEXT -> model.stepFrame(1, wrap = false)
                    WorkingTimelineAction.NEXT_WRAP -> model.stepFrame(1, wrap = true)
                    WorkingTimelineAction.SEEK -> if (seekIndex != null) model.seekFrame(seekIndex) else false
                    WorkingTimelineAction.ADD_BLANK -> model.addBlankFrame()
                    WorkingTimelineAction.DUPLICATE -> model.duplicateActiveFrame()
                    WorkingTimelineAction.DELETE -> model.deleteActiveFrame()
                    WorkingTimelineAction.UNDO -> model.undoTimeline()
                    WorkingTimelineAction.REDO -> model.redoTimeline()
                }
                if (changed) {
                    syncSessionToHost(model, reloadAllTextures = true)
                    publishLayers(LayerPanelState.from(layerState))
                    publishStrokeAvailability()
                    SwingUtilities.invokeLater { if (!closed) invalidateFrame() }
                }
            } catch (e: Throwable) {
                if (!recoverAfterLoss(e) && !isPreviewContextLoss(e)) publishRendererFailure(diagnosticDetail(e))
            }
        }
        return true
    }

    /** Renders working timeline frames (including all drawn layer strokes, visibility, and layer order) on the GL worker
     * and encodes them to PNG/ZIP/GIF/MOV using FrameExporter's non-overwriting publication. */
    internal fun exportWorkingSession(format: ExportFormat, fps: Int, output: Path, onResult: (ExportResult) -> Unit): Boolean {
        check(SwingUtilities.isEventDispatchThread())
        if (!lockOperations()) return false
        worker.execute {
            val result = try {
                val model = checkNotNull(session) { "No active session to export" }
                val psd = activePsdPath
                if (psd != null) {
                    require(Path.of(psd).toAbsolutePath().normalize() != output.toAbsolutePath().normalize()) {
                        "Output must differ from input"
                    }
                }
                val frames = model.renderAllExportFrames(singleActiveOnly = format == ExportFormat.PNG)
                FrameExporter.export(frames, fps, format, output)
            } catch (e: Exception) {
                ExportResult.Failure(
                    "Export failed: ${diagnosticDetail(e)}",
                    relatedErrorLines(e, "Export accompanying error"),
                )
            }
            SwingUtilities.invokeLater {
                if (!closed) {
                    unlockOperations()
                    onResult(result)
                }
            }
        }
        return true
    }

    /** Worker only. Recovery reloads the original selected PSD layer or starter canvas, never pretends edits survived. */
    private fun recoverAfterLoss(e: Throwable): Boolean {
        if (!isPreviewContextLoss(e)) return false
        recovering = true
        clearSessionHistoryOnWorker()
        recoveryEpoch++ // reject input that was queued for the destroyed host
        workerStrokeFailed = true
        return try {
            val old = host; host = 0L
            if (old != 0L) NativeSmoke.closeHost(old)
            if (failRecoveryForSmoke) { failRecoveryForSmoke = false; error("Synthetic context recovery failure") }
            host = if (triangle) NativeSmoke.createTriangleHost(hostWidth, hostHeight) else NativeSmoke.createHost(hostWidth, hostHeight)
            val psd = activePsdPath
            if (psd != null) {
                val previousSelectedId = layerState.selectedLayer?.id
                val reloaded = loadPsdEditableSession(psd, layerIndex, layerState)
                originalPsdBaseline = layerState.layers.toList()
                if (previousSelectedId != null) {
                    val idx = reloaded.layers.indexOfFirst { it.info.id == previousSelectedId && it.previewable }
                    if (idx >= 0) {
                        ensurePsdLayerDecodedInSession(psd, previousSelectedId, originalPsdBaseline, reloaded)
                        reloaded.selectLayerIndex(idx)
                    }
                }
                session = reloaded
                syncSessionToHost(reloaded, reloadAllTextures = true)
            } else if ((enableStarterCanvas || session != null) && !triangle) {
                val fresh = EditableSessionModel.starter()
                session = fresh
                syncSessionToHost(fresh, reloadAllTextures = true)
            }
            recoveryCount++
            if (isInteractiveSession) {
                publishLayers(LayerPanelState.from(layerState, "Graphics context reset: unsaved preview edits were lost"))
                publishStrokeAvailability()
            }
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
        val compW = canvas.width.takeIf { it > 0 } ?: width
        val compH = canvas.height.takeIf { it > 0 } ?: height
        if (closed || failed || busy || !dirty || compW <= 0 || compH <= 0) return
        dirty = false
        busy = true
        val transform = (canvas.graphicsConfiguration ?: graphicsConfiguration)?.defaultTransform
        val pixelWidth = ceil(compW * (transform?.scaleX ?: 1.0)).toInt().coerceIn(1, 4096)
        val pixelHeight = ceil(compH * (transform?.scaleY ?: 1.0)).toInt().coerceIn(1, 4096)
        val angle = (System.nanoTime() / 1_000_000_000.0).toFloat()
        worker.execute {
            if (workerTerminalFailure) return@execute
            val started = System.nanoTime()
            val closeTracker = PsdCloseTracker()
            try {
                if (host == 0L) {
                    hostWidth = pixelWidth; hostHeight = pixelHeight
                    host = if (triangle) NativeSmoke.createTriangleHost(pixelWidth, pixelHeight) else NativeSmoke.createHost(pixelWidth, pixelHeight)
                    val psd = activePsdPath
                    if (psd != null) {
                        val loaded = loadPsdEditableSession(psd, layerIndex, layerState, closeTracker)
                        originalPsdBaseline = layerState.layers.toList()
                        session = loaded
                        syncSessionToHost(loaded, reloadAllTextures = true)
                        publishLayers(LayerPanelState.from(layerState))
                        publishStrokeAvailability()
                    } else if (enableStarterCanvas && !triangle) {
                        val starter = EditableSessionModel.starter()
                        session = starter
                        syncSessionToHost(starter, reloadAllTextures = true)
                        publishLayers(LayerPanelState.from(layerState))
                        publishStrokeAvailability()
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
                if (isPreviewContextLoss(e)) return@execute
                publishRendererFailure(diagnosticDetail(e))
            }
        }
    }

    private fun paintPreview(g: Graphics) {
        val image = frame
        val targetW = canvas.width.takeIf { it > 0 } ?: width
        val targetH = canvas.height.takeIf { it > 0 } ?: height
        if (image == null) { g.color = canvas.background; g.fillRect(0, 0, targetW, targetH) }
        else g.drawImage(image, 0, 0, targetW, targetH, null)
        if (message.isNotEmpty()) { g.color = awtColor("ForegroundNormal"); g.drawString(message, 12, 24) }
    }

    fun close() {
        check(SwingUtilities.isEventDispatchThread())
        if (closed) return
        closed = true
        detachPointer()
        onLayersChanged = null
        onStrokeHistoryChanged = null
        onTimelineChanged = null
        timer.stop()
        worker.execute {
            try { if (host != 0L) { NativeSmoke.closeHost(host); host = 0L } }
            catch (e: Throwable) { lastError = "close: ${e.message}" }
            finally { clearSessionHistoryOnWorker(); session = null; layerState.close(); closedLatch.countDown() }
        }
        worker.shutdown()
    }

    fun awaitClosed(timeoutMillis: Long): Boolean = closedLatch.await(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
}
