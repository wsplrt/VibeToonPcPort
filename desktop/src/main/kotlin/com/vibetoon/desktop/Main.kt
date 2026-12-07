package com.vibetoon.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import com.vibetoon.desktop.theme.CatppuccinTheme
import com.vibetoon.desktop.export.exportCli
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import com.vibetoon.domain.project.SessionStateFile
import javax.swing.JFileChooser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.swing.SwingUtilities
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.any { it == "--export-isolated" || it == "--export-flat-psd" ||
            it.startsWith("--export-isolated=") || it.startsWith("--export-flat-psd=") }) {
        exitProcess(exportCli(args))
    }
    val flatRequest = flatPreviewRequest(args)
    if (flatRequest != null) {
        flatPsdPreview(flatRequest.path, flatRequest.smoke)
        return
    }
    application {
    val triangleSmoke = args.contains("--triangle-smoke")
    val psdSmoke = args.contains("--psd-smoke")
    val smoke = triangleSmoke || psdSmoke || args.contains("--renderer-smoke")
    val triangle = triangleSmoke || args.contains("--triangle")
    val psdPath = args.firstOrNull { it.startsWith("--psd=") }?.substringAfter("=")
    val layerIndex = args.firstOrNull { it.startsWith("--layer=") }?.substringAfter("=")?.toInt()
    require(!triangle || psdPath == null) { "PSD preview and triangle mode are mutually exclusive" }
    require(!psdSmoke || psdPath != null) { "--psd-smoke requires --psd=<path>" }
    val startup = remember { runCatching { NativeSmoke.load(); check(NativeSmoke.ping() == 2026) { "JNI ping failed" } } }
    val preview = remember { if (startup.isSuccess) RendererPreview(triangle, psdPath, layerIndex) else null }
    val state = rememberWindowState(width = 640.dp, height = 480.dp)
    var playing by remember { mutableStateOf(true) }
    if (smoke) {
        LaunchedEffect(preview) {
            try {
                check(preview != null) { "Native startup: ${startup.exceptionOrNull()}" }
                delay(4000)
                check(preview.lastError == null && preview.framesCompleted >= if (triangle) 2 else 1) { "Preview did not start: ${preview.lastError}" }
                if (!triangle) {
                    val idle = preview.framesCompleted
                    delay(1000)
                    check(preview.framesCompleted == idle) { "Idle renderer kept rendering" }
                }
                if (psdSmoke) {
                    val initial = preview.latestLayerPanel
                    val target = initial.layers.indices.firstOrNull { it != initial.selectedIndex && isPreviewable(initial.layers[it]) }
                        ?: error("PSD smoke needs a second previewable layer")
                    val beforeSelection = preview.framesCompleted
                    SwingUtilities.invokeLater {
                        preview.selectLayer(target)
                        // Same-EDT burst while selecting: repeats and a different request must not queue.
                        preview.selectLayer(target)
                        initial.selectedIndex?.let { preview.selectLayer(it) }
                    }
                    var attempts = 0
                    while ((preview.latestLayerPanel.selectedIndex != target || preview.framesCompleted <= beforeSelection) && attempts++ < 100) delay(100)
                    check(preview.latestLayerPanel.selectedIndex == target && preview.framesCompleted > beforeSelection && preview.latestLayerPanel.error == null) {
                        "Layer selection failed: ${preview.latestLayerPanel}"
                    }
                    SwingUtilities.invokeLater { preview.selectLayer(-1) }
                    attempts = 0
                    while (preview.latestLayerPanel.error == null && attempts++ < 100) delay(100)
                    check(preview.latestLayerPanel.selectedIndex == target && preview.latestLayerPanel.error != null) { "Invalid selection changed state" }
                    val signature = preview.frameSignature
                    check(preview.pointerInstalled) { "HWND pointer adapter did not install" }
                    val statusBefore = preview.pointerStatusCount
                    check(preview.probePointer()) { "Could not post pointer probe" }
                    attempts = 0
                    while (preview.pointerStatusCount <= statusBefore && attempts++ < 100) delay(100)
                    check(preview.pointerStatusCount > statusBefore) { "HWND subclass probe not acknowledged" }
                    SwingUtilities.invokeLater { preview.syntheticMouse(preview.width / 2, preview.height / 2) }
                    attempts = 0
                    while (preview.frameSignature == signature && attempts++ < 100) delay(100)
                    check(preview.frameSignature != signature) { "Synthetic mouse stroke did not update frame: ${preview.latestLayerPanel.error}" }
                    attempts = 0
                    while (preview.strokePending() && attempts++ < 100) delay(100)
                    check(!preview.strokePending()) { "Synthetic mouse stroke did not finish" }
                    val beforeSettleFrames = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.invalidateFrame() }
                    attempts = 0
                    while (preview.framesCompleted <= beforeSettleFrames && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > beforeSettleFrames) { "Preview did not redraw after mouse stroke" }
                    val afterMouse = preview.frameSignature
                    val beforeUndoFrames = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.moveStrokeHistory(false) }
                    attempts = 0
                    while ((preview.framesCompleted <= beforeUndoFrames || preview.strokePending()) && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > beforeUndoFrames && preview.frameSignature == signature) { "Stroke undo did not restore drawFrame pixels: before=$signature afterStroke=$afterMouse afterUndo=${preview.frameSignature}, error=${preview.latestLayerPanel.error}" }
                    val beforeRedoFrames = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.moveStrokeHistory(true) }
                    attempts = 0
                    while ((preview.framesCompleted <= beforeRedoFrames || preview.strokePending()) && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > beforeRedoFrames && preview.frameSignature == afterMouse) { "Stroke redo did not restore drawFrame pixels" }
                    println("Synthetic mouse stroke history undo/redo drawFrame pixels OK")
                    val beforeReselectFrames = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.selectLayer(target); preview.invalidateFrame() }
                    attempts = 0
                    while (preview.framesCompleted <= beforeReselectFrames && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > beforeReselectFrames && preview.frameSignature == afterMouse &&
                        preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.selecting) {
                        "Re-selecting current layer changed the isolated preview"
                    }
                    val requestedInvalid = java.util.concurrent.atomic.AtomicBoolean(false)
                    SwingUtilities.invokeLater { preview.selectLayer(-1); requestedInvalid.set(true) }
                    attempts = 0
                    while ((!requestedInvalid.get() || preview.latestLayerPanel.selecting || preview.latestLayerPanel.error == null) && attempts++ < 100) delay(100)
                    check(requestedInvalid.get() && !preview.latestLayerPanel.selecting && preview.latestLayerPanel.error != null &&
                        preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.unavailable) {
                        "Invalid selection did not retain the previously committed selection"
                    }
                    val beforeInvalidRedraw = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.invalidateFrame() }
                    attempts = 0
                    while (preview.framesCompleted <= beforeInvalidRedraw && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > beforeInvalidRedraw && preview.frameSignature == afterMouse) {
                        "Invalid selection changed the preview after redraw"
                    }
                    val undoAfterInvalid = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.moveStrokeHistory(false) }
                    attempts = 0
                    while ((preview.framesCompleted <= undoAfterInvalid || preview.strokePending()) && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > undoAfterInvalid && preview.frameSignature == signature) {
                        "Pre-upload selection failure lost stroke undo"
                    }
                    val redoAfterInvalid = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.moveStrokeHistory(true) }
                    attempts = 0
                    while ((preview.framesCompleted <= redoAfterInvalid || preview.strokePending()) && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > redoAfterInvalid && preview.frameSignature == afterMouse) {
                        "Pre-upload selection failure lost stroke redo"
                    }
                    println("Synthetic invalid selection preserves stroke undo/redo drawFrame OK")
                    preview.onNativePointer(0, 17, 0, 1, .5f, .5f, 1f, 20f, -20f)
                    preview.onNativePointer(2, 17, 0, 1, .5f, .5f, 1f, 20f, -20f)
                    attempts = 0
                    while (preview.frameSignature == afterMouse && attempts++ < 100) delay(100)
                    check(preview.frameSignature != afterMouse) { "Synthetic native pen route failed: ${preview.latestLayerPanel.error}" }
                    attempts = 0
                    while (preview.strokePending() && attempts++ < 100) delay(100)
                    check(!preview.strokePending()) { "Synthetic pen stroke did not finish" }
                    val beforeInvalidPen = preview.frameSignature
                    preview.onNativePointer(0, 18, 0, 0, .5f, .5f, Float.NaN, 0f, 0f)
                    preview.onNativePointer(2, 18, 0, 0, .5f, .5f, 1f, 0f, 0f)
                    withContext(Dispatchers.IO) { SwingUtilities.invokeAndWait { } }
                    check(!preview.strokePending() && preview.frameSignature == beforeInvalidPen &&
                        preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.unavailable) {
                        "Malformed synthetic pointer changed preview or left a pending stroke"
                    }
                    // Synthetic invalid move on an active pointer must cancel the stroke,
                    // then an ordinary drawFrame must show the pre-stroke preview again.
                    val beforeCancelled = preview.frameSignature
                    preview.onNativePointer(0, 19, 0, 0, .5f, .5f, 1f, 0f, 0f)
                    preview.onNativePointer(1, 19, 0, 0, .5f, .5f, Float.NaN, 0f, 0f)
                    withContext(Dispatchers.IO) { SwingUtilities.invokeAndWait { } }
                    attempts = 0
                    while (preview.strokePending() && attempts++ < 100) delay(100)
                    check(!preview.strokePending()) { "Malformed active pointer was not cancelled" }
                    val beforeCancelRedraw = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.invalidateFrame() }
                    attempts = 0
                    while (preview.framesCompleted <= beforeCancelRedraw && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > beforeCancelRedraw && preview.frameSignature == beforeCancelled &&
                        preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.unavailable) {
                        "Malformed active pointer cancellation changed preview or selection"
                    }
                    // A malformed eraser flag for the active synthetic pen also cancels.
                    val beforeBadEraser = preview.frameSignature
                    preview.onNativePointer(0, 20, 0, 0, .5f, .5f, 1f, 0f, 0f)
                    preview.onNativePointer(1, 20, 0, 2, .5f, .5f, 1f, 0f, 0f)
                    withContext(Dispatchers.IO) { SwingUtilities.invokeAndWait { } }
                    attempts = 0
                    while (preview.strokePending() && attempts++ < 100) delay(100)
                    check(!preview.strokePending()) { "Malformed eraser flag left a pending stroke" }
                    val beforeEraserRedraw = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.invalidateFrame() }
                    attempts = 0
                    while (preview.framesCompleted <= beforeEraserRedraw && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > beforeEraserRedraw && preview.frameSignature == beforeBadEraser &&
                        preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.unavailable) {
                        "Malformed eraser flag cancellation changed preview or selection"
                    }
                    // An adapter failure must cancel an active native stroke even if its
                    // terminal callback was lost; mouse input remains on its own route.
                    val beforeAdapterLoss = preview.frameSignature
                    preview.onNativePointer(0, 21, 0, 0, .5f, .5f, 1f, 0f, 0f)
                    preview.onNativePointerStatus(false)
                    withContext(Dispatchers.IO) { SwingUtilities.invokeAndWait { } }
                    attempts = 0
                    while (preview.strokePending() && attempts++ < 100) delay(100)
                    check(!preview.strokePending()) { "Pointer adapter loss left a pending stroke" }
                    val beforeAdapterRedraw = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.invalidateFrame() }
                    attempts = 0
                    while (preview.framesCompleted <= beforeAdapterRedraw && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > beforeAdapterRedraw && preview.frameSignature == beforeAdapterLoss &&
                        preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.unavailable) {
                        "Pointer adapter loss cancellation changed preview or selection"
                    }
                    println("Synthetic pointer adapter loss cancellation drawFrame OK")
                    // Existing toolbar tool route and the ordinary history path, not native test-only paint.
                    val beforeMarker = preview.frameSignature
                    SwingUtilities.invokeLater { preview.setTool(StrokeTool.MARKER); preview.syntheticMouse(preview.width / 2, preview.height / 2) }
                    attempts = 0
                    while ((preview.frameSignature == beforeMarker || preview.strokePending()) && attempts++ < 100) delay(100)
                    check(!preview.strokePending() && preview.frameSignature != beforeMarker) { "Synthetic marker did not paint: ${preview.lastError}" }
                    val afterMarker = preview.frameSignature
                    val beforeMarkerUndo = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.moveStrokeHistory(false) }
                    attempts = 0
                    while ((preview.framesCompleted <= beforeMarkerUndo || preview.strokePending()) && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > beforeMarkerUndo && preview.frameSignature == beforeMarker) { "Marker undo did not restore drawFrame" }
                    val beforeMarkerRedo = preview.framesCompleted
                    SwingUtilities.invokeLater { preview.moveStrokeHistory(true) }
                    attempts = 0
                    while ((preview.framesCompleted <= beforeMarkerRedo || preview.strokePending()) && attempts++ < 100) delay(100)
                    check(preview.framesCompleted > beforeMarkerRedo && preview.frameSignature == afterMarker) { "Marker redo did not restore drawFrame" }
                    println("Synthetic marker mouse route and drawFrame undo/redo OK")
                    val beforeLoss = preview.recoveryCount
                    val beforeLossFrames = preview.framesCompleted
                    val selectedBeforeLoss = preview.latestLayerPanel.selectedIndex
                    preview.injectContextLossForSmoke()
                    attempts = 0
                    while ((preview.recoveryCount <= beforeLoss || preview.framesCompleted <= beforeLossFrames) && attempts++ < 150) delay(100)
                    check(preview.recoveryCount > beforeLoss && preview.framesCompleted > beforeLossFrames &&
                        preview.latestLayerPanel.selectedIndex == selectedBeforeLoss &&
                        preview.latestLayerPanel.error?.contains("unsaved preview edits were lost") == true) {
                        "Injected context loss did not recover: ${preview.lastError} ${preview.latestLayerPanel.error}"
                    }
                    val beforeRemove = preview.pointerStatusCount
                    preview.releasePointerForSmoke()
                    attempts = 0
                    while (preview.pointerStatusCount <= beforeRemove && attempts++ < 100) delay(100)
                    check(preview.pointerStatusCount > beforeRemove && !preview.pointerInstalled) { "HWND subclass removal was not acknowledged" }
                    val raceReceiver = RendererPreview()
                    check(withContext(Dispatchers.IO) { NativeSmoke.pointerDestroyDuringInstallForSmoke(raceReceiver) }) {
                        "Window destruction during pending subclass installation failed"
                    }
                    val cookies = mutableListOf<Long>()
                    repeat(16) { i ->
                        val window = java.awt.Frame("Pointer lifecycle smoke")
                        val canvas = java.awt.Canvas()
                        window.add(canvas); window.setSize(20, 20); window.addNotify()
                        val cookie = NativeSmoke.installPointerAdapter(canvas, raceReceiver)
                        cookies += cookie
                        if (i % 2 == 0) NativeSmoke.removePointerAdapter(cookie)
                        window.dispose()
                    }
                    attempts = 0
                    while (cookies.any { NativeSmoke.pointerAdapterRegistered(it) } && attempts++ < 100) delay(100)
                    check(cookies.none { NativeSmoke.pointerAdapterRegistered(it) }) { "Pointer adapter remained registered after window disposal" }
                    raceReceiver.close()
                    println("PSD selection, deterministic pending HWND destroy and install/destroy stress, synthetic injected loss recovery and pointer/mouse drawFrame smoke OK; no real pointer or device loss verified")
                }
                val before = preview.framesCompleted
                state.size = androidx.compose.ui.unit.DpSize(800.dp, 600.dp)
                delay(3000)
                check(preview.lastError == null && preview.framesCompleted > before) { "Preview resize failed: ${preview.lastError}" }
                if (psdSmoke) {
                    val selectedBeforeFailure = preview.latestLayerPanel.selectedIndex
                    SwingUtilities.invokeLater { preview.injectFailedRecoveryForSmoke() }
                    var attempts = 0
                    while (!preview.latestLayerPanel.unavailable && attempts++ < 150) delay(100)
                    val failedPanel = preview.latestLayerPanel
                    check(failedPanel.unavailable && failedPanel.selectedIndex == selectedBeforeFailure &&
                        failedPanel.error?.contains("Synthetic context recovery failure") == true &&
                        inputPreviewLayer(failedPanel) == null && panelNavigationTarget(true, failedPanel, 1) == null &&
                        planSelectionRequest(failedPanel, selectedBeforeFailure ?: -1) == SelectionRequest.IGNORE_UNAVAILABLE) {
                        "Synthetic recovery failure did not publish unavailable state: $failedPanel"
                    }
                    println("Synthetic recovery failure: unavailable panel, input and selection blocked; no real driver failure tested")
                }
                preview.setPlaying(false); preview.close()
                val closed = withContext(Dispatchers.IO) { preview.awaitClosed(10000) }
                check(closed && (if (psdSmoke) preview.lastError?.contains("Synthetic context recovery failure") == true else preview.lastError == null)) {
                    "Preview close failed: ${preview.lastError}"
                }
                println("Compose ${if (triangle) "triangle animation" else "renderer idle"}/resize/close smoke OK; visual output and actual DPI not verified")
                exitProcess(0)
            } catch (e: Throwable) { e.printStackTrace(); exitProcess(1) }
        }
    }
    Window(onCloseRequest = ::exitApplication, title = if (triangle) "ANGLE triangle S1 preview" else "VibeToon Windows renderer preview", state = state) {
        var tool by remember { mutableStateOf(StrokeTool.BRUSH) }
        val toolHistory = remember(preview) { ToolSessionHistory() }
        var historyVersion by remember(preview) { mutableIntStateOf(0) }
        var panelRevision by remember(preview) { mutableLongStateOf(0L) }
        var metadataMessage by remember(preview) { mutableStateOf<String?>(null) }
        var metadataBusy by remember(preview) { mutableStateOf(false) }
        var strokeUndo by remember(preview) { mutableStateOf(false) }
        var strokeRedo by remember(preview) { mutableStateOf(false) }
        val sessionScope = rememberCoroutineScope()
        var layerPanel by remember(preview) { mutableStateOf(
            if (preview == null) LayerPanelState(error = "Native startup failed", unavailable = true) else LayerPanelState()
        ) }
        DisposableEffect(preview) {
            // Compose Desktop window callbacks and Swing listeners use the AWT event thread.
            preview?.onStrokeHistoryChanged = { undo, redo -> strokeUndo = undo; strokeRedo = redo }
            preview?.onLayersChanged = {
                layerPanel = it
                panelRevision++
                toolHistory.sync(psdPath, it, tool)
                historyVersion++
            }
            preview?.let { layerPanel = it.latestLayerPanel; toolHistory.sync(psdPath, layerPanel, tool); historyVersion++ }
            onDispose { toolHistory.clear(); preview?.onStrokeHistoryChanged = null; preview?.onLayersChanged = null; preview?.let { SwingUtilities.invokeLater { it.close() } } }
        }
        MaterialTheme(colors = CatppuccinTheme.colors) {
            Column(Modifier.fillMaxSize().background(MaterialTheme.colors.background)) {
                Text(if (psdPath != null) "Isolated preview · experimental pointer · edits discarded on layer change/close" else "VibeToon · preview shell")
                metadataMessage?.let { Text(it) }
                Row(Modifier.weight(1f).fillMaxSize()) {
                    // Reading the version makes changes in the EDT-owned history observable to Compose.
                    val canUndoTool = remember(historyVersion) { toolHistory.canUndo }
                    val canRedoTool = remember(historyVersion) { toolHistory.canRedo }
                    fun currentSessionReady(): Boolean {
                        val p = preview ?: return false
                        if (p.strokePending()) return false
                        toolHistory.sync(psdPath, p.latestLayerPanel, tool)
                        historyVersion++
                        return toolHistory.snapshot() != null
                    }
                    fun chooseMetadata(save: Boolean): java.nio.file.Path? {
                        val chooser = JFileChooser().apply { dialogTitle = if (save) "Save metadata to a private trusted folder (new file)" else "Load metadata from a private trusted folder" }
                        val result = if (save) chooser.showSaveDialog(null) else chooser.showOpenDialog(null)
                        return if (result == JFileChooser.APPROVE_OPTION) chooser.selectedFile.toPath() else null
                    }
                    val toolbarEnabled = preview != null && psdPath != null && !triangle && !metadataBusy && inputPreviewLayer(layerPanel) != null
                    EditorToolbar(tool, toolbarEnabled, toolbarEnabled && layerPanel.error == null, canUndoTool, canRedoTool, strokeUndo, strokeRedo,
                        onUndoTool = {
                            if (currentSessionReady()) toolHistory.undo()?.let { tool = it; preview?.setTool(it) }
                            historyVersion++
                        },
                        onRedoTool = {
                            if (currentSessionReady()) toolHistory.redo()?.let { tool = it; preview?.setTool(it) }
                            historyVersion++
                        },
                        onSaveMetadata = {
                            if (currentSessionReady()) chooseMetadata(true)?.let { path ->
                                if (currentSessionReady()) toolHistory.snapshot()?.let { snapshot ->
                                    metadataBusy = true
                                    sessionScope.launch {
                                        try {
                                            withContext(Dispatchers.IO) { SessionStateFile.saveAtomicNew(path, snapshot) }
                                            metadataMessage = "Metadata saved (includes document path; no strokes or pixels)"
                                        } catch (e: CancellationException) { throw e }
                                        catch (e: Exception) { metadataMessage = "Metadata save failed: ${diagnosticDetail(e)}" }
                                        finally { metadataBusy = false }
                                    }
                                }
                            }
                        },
                        onLoadMetadata = {
                            if (currentSessionReady()) chooseMetadata(false)?.let { path ->
                                if (currentSessionReady()) toolHistory.snapshot()?.let { baseline ->
                                    val baselineRevision = panelRevision
                                    metadataBusy = true
                                    sessionScope.launch {
                                        try {
                                            val saved = withContext(Dispatchers.IO) { SessionStateFile.load(path) }
                                            if (panelRevision != baselineRevision || !currentSessionReady() || toolHistory.snapshot() != baseline)
                                                metadataMessage = "Metadata not applied: preview state changed or stroke active"
                                            else {
                                                val restored = toolHistory.restore(saved)
                                                if (restored == null) metadataMessage = "Metadata not applied: document, layers or selection differ"
                                                else { tool = restored; preview?.setTool(restored); metadataMessage = "Tool restored; no strokes or pixels loaded" }
                                                historyVersion++
                                            }
                                        } catch (e: CancellationException) { throw e }
                                        catch (e: Exception) { metadataMessage = "Metadata load failed: ${diagnosticDetail(e)}" }
                                        finally { metadataBusy = false }
                                    }
                                }
                            }
                        },
                        onUndoStroke = { preview?.moveStrokeHistory(false) },
                        onRedoStroke = { preview?.moveStrokeHistory(true) },
                        onTool = { chosen ->
                            toolHistory.sync(psdPath, preview?.latestLayerPanel ?: LayerPanelState(), tool)
                            toolHistory.change(chosen); historyVersion++
                            tool = chosen
                            preview?.setTool(chosen)
                        },
                    )
                    if (preview != null) {
                        SwingPanel(factory = { preview }, modifier = Modifier.weight(1f).fillMaxSize())
                    } else Text("Native startup failed: ${startup.exceptionOrNull()?.message}", modifier = Modifier.weight(1f))
                    LayerPanel(layerPanel, psdPath != null) { preview?.selectLayer(it) }
                }
                TimelinePanel(triangle, playing, psdPath != null, layerPanel) {
                    playing = !playing
                    preview?.let { SwingUtilities.invokeLater { it.setPlaying(playing) } }
                }
            }
        }
    }
}

}
