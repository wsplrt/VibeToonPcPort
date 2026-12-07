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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.vibetoon.desktop.export.ExportFormat
import com.vibetoon.desktop.export.ExportResult
import com.vibetoon.desktop.export.exportCli
import com.vibetoon.desktop.export.exportTimeline
import com.vibetoon.desktop.theme.CatppuccinTheme
import com.vibetoon.domain.project.SessionStateFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
        val rendererSmoke = args.contains("--renderer-smoke")
        val smoke = triangleSmoke || psdSmoke || rendererSmoke
        val triangle = triangleSmoke || args.contains("--triangle")
        val initialPsdPath = args.firstOrNull { it.startsWith("--psd=") }?.substringAfter("=")
        val layerIndex = args.firstOrNull { it.startsWith("--layer=") }?.substringAfter("=")?.toInt()
        require(!triangle || initialPsdPath == null) { "PSD preview and triangle mode are mutually exclusive" }
        require(!psdSmoke || initialPsdPath != null) { "--psd-smoke requires --psd=<path>" }
        val startup = remember { runCatching { NativeSmoke.load(); check(NativeSmoke.ping() == 2026) { "JNI ping failed" } } }
        val enableStarter = !triangle && initialPsdPath == null
        val preview = remember {
            if (startup.isSuccess) RendererPreview(triangle, initialPsdPath, layerIndex, enableStarterCanvas = enableStarter)
            else null
        }
        val state = rememberWindowState(width = 960.dp, height = 680.dp)
        var playing by remember { mutableStateOf(true) }
        var timelinePlaying by remember { mutableStateOf(false) }
        var exportFps by remember { mutableIntStateOf(10) }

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
                    if (rendererSmoke) {
                        // Verify starter canvas interactive drawing (no --psd required!) + Brush/Eraser/Marker + per-layer retention + PNG/ZIP/GIF/MOV export
                        var attempts = 0
                        while ((!preview.pointerInstalled || preview.latestLayerPanel.layers.size < 2) && attempts++ < 100) delay(100)
                        check(preview.pointerInstalled && preview.latestLayerPanel.layers.size == 2 && preview.latestLayerPanel.selectedIndex == 0) {
                            "Starter canvas did not initialize two interactive layers: ${preview.latestLayerPanel}"
                        }
                        val blankSig = preview.frameSignature
                        val center = checkNotNull(preview.activeLayerScreenCenter()) { "Starter canvas active layer center missing" }
                        SwingUtilities.invokeLater {
                            preview.setTool(StrokeTool.BRUSH)
                            preview.syntheticMouse(center.first - 15, center.second, center.first + 15, center.second)
                        }
                        attempts = 0
                        while ((preview.frameSignature == blankSig || preview.strokePending()) && attempts++ < 100) delay(100)
                        check(!preview.strokePending() && preview.frameSignature != blankSig) { "Starter canvas mouse drag did not draw" }
                        val afterLayer1Sig = preview.frameSignature
                        // Switch to Layer 2 and verify Layer 1 stroke remains visible!
                        val beforeSwitch = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.selectLayer(1) }
                        attempts = 0
                        while ((preview.latestLayerPanel.selectedIndex != 1 || preview.latestLayerPanel.selecting || preview.framesCompleted <= beforeSwitch) && attempts++ < 100) delay(100)
                        check(preview.frameSignature == afterLayer1Sig) { "Switching to Layer 2 lost Layer 1 stroke" }
                        SwingUtilities.invokeLater {
                            preview.setTool(StrokeTool.MARKER)
                            preview.syntheticMouse(center.first, center.second - 15, center.first, center.second + 15)
                        }
                        attempts = 0
                        while ((preview.frameSignature == afterLayer1Sig || preview.strokePending()) && attempts++ < 100) delay(100)
                        val afterBothLayersSig = preview.frameSignature
                        check(afterBothLayersSig != afterLayer1Sig) { "Layer 2 marker stroke did not render" }
                        // Hide Layer 1 -> signature changes, still differs from blank because Layer 2 is visible
                        val beforeHide = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.toggleLayerVisibility(0) }
                        attempts = 0
                        while (preview.framesCompleted <= beforeHide && attempts++ < 100) delay(100)
                        check(preview.frameSignature != afterBothLayersSig && preview.frameSignature != blankSig) {
                            "Hiding Layer 1 did not isolate Layer 2 stroke"
                        }
                        // Unhide Layer 1 -> restores combined signature
                        val beforeUnhide = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.toggleLayerVisibility(0) }
                        attempts = 0
                        while (preview.framesCompleted <= beforeUnhide && attempts++ < 100) delay(100)
                        check(preview.frameSignature == afterBothLayersSig) { "Restoring Layer 1 visibility did not restore composite" }
                        // Add blank frame, draw on Frame 2, and export PNG/ZIP/GIF/MOV with strokes
                        val beforeBlankAdd = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.applyTimelineAction(RendererPreview.WorkingTimelineAction.ADD_BLANK) }
                        attempts = 0
                        while ((preview.latestTimelineSnapshot?.frameCount != 2 || preview.framesCompleted <= beforeBlankAdd) && attempts++ < 100) delay(100)
                        check(preview.frameSignature == blankSig) { "Added blank frame was not blank" }
                        SwingUtilities.invokeLater {
                            preview.setTool(StrokeTool.BRUSH)
                            preview.syntheticMouse(center.first, center.second)
                        }
                        attempts = 0
                        while ((preview.frameSignature == blankSig || preview.strokePending()) && attempts++ < 100) delay(100)
                        val exportDir = withContext(Dispatchers.IO) { Files.createTempDirectory("vibetoon starter export smoke ") }
                        try {
                            for (format in listOf(ExportFormat.PNG, ExportFormat.ZIP, ExportFormat.GIF, ExportFormat.MOV)) {
                                val out = exportDir.resolve("starter.${format.name.lowercase()}")
                                var done: ExportResult? = null
                                SwingUtilities.invokeLater {
                                    check(preview.exportWorkingSession(format, 10, out) { done = it }) { "Export lock rejected $format" }
                                }
                                attempts = 0
                                while (done == null && attempts++ < 200) delay(100)
                                check(done is ExportResult.Success && Files.size(out) > 0) { "Starter session export $format failed: $done" }
                            }
                            withContext(Dispatchers.IO) {
                                ZipFile(exportDir.resolve("starter.zip").toFile()).use { zip ->
                                    val entries = zip.entries().asSequence().toList()
                                    check(entries.size == 2) { "Expected 2 timeline frames in starter ZIP" }
                                    check(entries.all { ImageIO.read(zip.getInputStream(it)) != null })
                                }
                            }
                        } finally {
                            withContext(Dispatchers.IO) {
                                Files.walk(exportDir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                            }
                        }
                        println("Starter canvas interactive drawing, multi-layer visibility/retention, 2-frame timeline and PNG/ZIP/GIF/MOV export smoke OK")
                    }
                    if (psdSmoke) {
                        val psdPath = checkNotNull(initialPsdPath)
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
                        // During asynchronous metadata/export work the canvas and selection must not mutate.
                        check(SwingUtilities.isEventDispatchThread())
                        val lockedSignature = preview.frameSignature
                        val lockedCenter = checkNotNull(preview.activeLayerScreenCenter())
                        check(preview.lockOperations())
                        try {
                            preview.syntheticMouse(lockedCenter.first, lockedCenter.second)
                            check(!preview.strokePending() && preview.frameSignature == lockedSignature)
                            check(!preview.selectLayer(checkNotNull(initial.selectedIndex)))
                            // Enqueued callbacks deliberately run after unlock; epoch must reject them.
                            preview.onNativePointer(0, 904, 0, 0, .5f, .5f, 1f, 0f, 0f)
                            preview.onNativePointer(2, 904, 0, 0, .5f, .5f, 1f, 0f, 0f)
                        } finally { preview.unlockOperations() }
                        withContext(Dispatchers.IO) { SwingUtilities.invokeAndWait { } }
                        check(!preview.strokePending() && preview.frameSignature == lockedSignature)
                        println("Synthetic operation lock blocks input, delayed pointer and selection")
                        // Exercise the isolated timeline coordinator against asynchronous selection/upload,
                        // then decode and encode its two original exposures to a real ZIP.
                        val timelineSmoke = EditorTimelineController()
                        timelineSmoke.sync(psdPath, preview.latestLayerPanel)
                        check(timelineSmoke.apply(EditorTimelineController.Action.ADD, preview.latestLayerPanel) { preview.selectLayer(it) })
                        val originalIndex = checkNotNull(initial.selectedIndex)
                        val beforeTimelineSelection = preview.framesCompleted
                        check(preview.selectLayer(originalIndex))
                        attempts = 0
                        while ((preview.latestLayerPanel.selecting || preview.latestLayerPanel.selectedIndex != originalIndex ||
                                    preview.framesCompleted <= beforeTimelineSelection) && attempts++ < 100) delay(100)
                        check(preview.latestLayerPanel.selectedIndex == originalIndex && preview.latestLayerPanel.error == null) {
                            "Timeline source selection failed"
                        }
                        timelineSmoke.sync(psdPath, preview.latestLayerPanel)
                        val beforeTimelinePrevious = preview.framesCompleted
                        check(timelineSmoke.apply(EditorTimelineController.Action.PREVIOUS, preview.latestLayerPanel) { preview.selectLayer(it) })
                        attempts = 0
                        while ((preview.latestLayerPanel.selecting || preview.latestLayerPanel.selectedIndex != target ||
                                    preview.framesCompleted <= beforeTimelinePrevious) && attempts++ < 100) delay(100)
                        check(preview.latestLayerPanel.selectedIndex == target && preview.latestLayerPanel.error == null) {
                            "Timeline previous selection did not restore target"
                        }
                        timelineSmoke.sync(psdPath, preview.latestLayerPanel)
                        check(!timelineSmoke.busy && timelineSmoke.snapshot()?.position == 0)
                        val smokeState = checkNotNull(timelineSmoke.snapshot())
                        val smokeRecords = preview.latestLayerPanel.layers.toList()
                        withContext(Dispatchers.IO) {
                            val dir = Files.createTempDirectory("vibetoon timeline smoke ")
                            val out = dir.resolve("frames.zip")
                            try {
                                val result = exportTimeline(Path.of(psdPath), smokeRecords, smokeState, ExportFormat.ZIP, out)
                                check(result is ExportResult.Success && result.frameCount == 2) { "Timeline ZIP failed: $result" }
                                ZipFile(out.toFile()).use { zip ->
                                    val entries = zip.entries().asSequence().toList()
                                    check(entries.size == 2)
                                    check(entries.all { ImageIO.read(zip.getInputStream(it)) != null })
                                }
                            } finally { Files.deleteIfExists(out); Files.deleteIfExists(dir) }
                        }
                        println("Synthetic timeline controller, async PSD selection, drawFrame and ZIP decode smoke OK")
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
                        val targetCenter = checkNotNull(preview.activeLayerScreenCenter()) { "Active PSD layer center unavailable" }
                        SwingUtilities.invokeLater { preview.syntheticMouse(targetCenter.first, targetCenter.second) }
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
                        check(preview.framesCompleted > beforeUndoFrames && preview.frameSignature == signature) {
                            "Stroke undo did not restore drawFrame pixels: before=$signature afterStroke=$afterMouse afterUndo=${preview.frameSignature}, error=${preview.latestLayerPanel.error}"
                        }
                        val beforeRedoFrames = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.moveStrokeHistory(true) }
                        attempts = 0
                        while ((preview.framesCompleted <= beforeRedoFrames || preview.strokePending()) && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeRedoFrames && preview.frameSignature == afterMouse) { "Stroke redo did not restore drawFrame pixels" }
                        println("Synthetic mouse stroke history undo/redo drawFrame pixels OK")
                        // Verify switching PSD layers and coming back preserves strokes!
                        val beforeLayerBounce = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.selectLayer(originalIndex) }
                        attempts = 0
                        while ((preview.latestLayerPanel.selectedIndex != originalIndex || preview.latestLayerPanel.selecting || preview.framesCompleted <= beforeLayerBounce) && attempts++ < 100) delay(100)
                        val beforeLayerReturn = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.selectLayer(target) }
                        attempts = 0
                        while ((preview.latestLayerPanel.selectedIndex != target || preview.latestLayerPanel.selecting || preview.framesCompleted <= beforeLayerReturn) && attempts++ < 100) delay(100)
                        check(preview.frameSignature == afterMouse) { "Switching PSD layers discarded committed stroke!" }
                        val beforeReselectFrames = preview.framesCompleted
                        SwingUtilities.invokeLater { preview.selectLayer(target); preview.invalidateFrame() }
                        attempts = 0
                        while (preview.framesCompleted <= beforeReselectFrames && attempts++ < 100) delay(100)
                        check(preview.framesCompleted > beforeReselectFrames && preview.frameSignature == afterMouse &&
                            preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.selecting) {
                            "Re-selecting current layer changed the preview"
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
                        val normX = (targetCenter.first + 0.5f) / preview.width.coerceAtLeast(1)
                        val normY = (targetCenter.second + 0.5f) / preview.height.coerceAtLeast(1)
                        preview.onNativePointer(0, 17, 0, 1, normX, normY, 1f, 20f, -20f)
                        preview.onNativePointer(2, 17, 0, 1, normX, normY, 1f, 20f, -20f)
                        attempts = 0
                        while (preview.frameSignature == afterMouse && attempts++ < 100) delay(100)
                        check(preview.frameSignature != afterMouse) { "Synthetic native pen route failed: ${preview.latestLayerPanel.error}" }
                        attempts = 0
                        while (preview.strokePending() && attempts++ < 100) delay(100)
                        check(!preview.strokePending()) { "Synthetic pen stroke did not finish" }
                        val beforeInvalidPen = preview.frameSignature
                        preview.onNativePointer(0, 18, 0, 0, normX, normY, Float.NaN, 0f, 0f)
                        preview.onNativePointer(2, 18, 0, 0, normX, normY, 1f, 0f, 0f)
                        withContext(Dispatchers.IO) { SwingUtilities.invokeAndWait { } }
                        check(!preview.strokePending() && preview.frameSignature == beforeInvalidPen &&
                            preview.latestLayerPanel.selectedIndex == target && !preview.latestLayerPanel.unavailable) {
                            "Malformed synthetic pointer changed preview or left a pending stroke"
                        }
                        val beforeCancelled = preview.frameSignature
                        preview.onNativePointer(0, 19, 0, 0, normX, normY, 1f, 0f, 0f)
                        preview.onNativePointer(1, 19, 0, 0, normX, normY, Float.NaN, 0f, 0f)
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
                        val beforeBadEraser = preview.frameSignature
                        preview.onNativePointer(0, 20, 0, 0, normX, normY, 1f, 0f, 0f)
                        preview.onNativePointer(1, 20, 0, 2, normX, normY, 1f, 0f, 0f)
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
                        val beforeAdapterLoss = preview.frameSignature
                        preview.onNativePointer(0, 21, 0, 0, normX, normY, 1f, 0f, 0f)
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
                        val beforeMarker = preview.frameSignature
                        SwingUtilities.invokeLater { preview.setTool(StrokeTool.MARKER); preview.syntheticMouse(targetCenter.first, targetCenter.second) }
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
                        println("PSD selection, layer-switch stroke retention, deterministic pending HWND destroy and install/destroy stress, synthetic injected loss recovery and pointer/mouse drawFrame smoke OK; no real pointer or device loss verified")
                    }
                    val before = preview.framesCompleted
                    state.size = androidx.compose.ui.unit.DpSize(1024.dp, 720.dp)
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

        // Timeline preview playback loop
        LaunchedEffect(preview, timelinePlaying, exportFps) {
            if (!timelinePlaying || preview == null || triangle) return@LaunchedEffect
            val delayMs = (1000L / exportFps.coerceIn(1, 60)).coerceAtLeast(16L)
            while (timelinePlaying) {
                delay(delayMs)
                val snap = preview.latestTimelineSnapshot
                if (snap == null || snap.frameCount <= 1 || preview.latestLayerPanel.unavailable) {
                    timelinePlaying = false
                    break
                }
                if (!preview.strokePending() && !preview.latestLayerPanel.selecting) {
                    SwingUtilities.invokeLater {
                        preview.applyTimelineAction(RendererPreview.WorkingTimelineAction.NEXT_WRAP)
                    }
                }
            }
        }

        Window(
            onCloseRequest = ::exitApplication,
            title = if (triangle) "ANGLE triangle S1 preview" else "VibeToon Windows renderer preview",
            state = state,
        ) {
            var tool by remember { mutableStateOf(StrokeTool.BRUSH) }
            val toolHistory = remember(preview) { ToolSessionHistory() }
            var timelineSnap by remember(preview) { mutableStateOf<EditableSessionModel.TimelineSnapshot?>(null) }
            var historyVersion by remember(preview) { mutableIntStateOf(0) }
            var panelRevision by remember(preview) { mutableLongStateOf(0L) }
            var metadataMessage by remember(preview) { mutableStateOf<String?>(null) }
            var metadataBusy by remember(preview) { mutableStateOf(false) }
            var strokeUndo by remember(preview) { mutableStateOf(false) }
            var strokeRedo by remember(preview) { mutableStateOf(false) }
            val sessionScope = rememberCoroutineScope()
            var layerPanel by remember(preview) {
                mutableStateOf(
                    if (preview == null) LayerPanelState(error = "Native startup failed", unavailable = true) else LayerPanelState()
                )
            }
            DisposableEffect(preview) {
                preview?.onStrokeHistoryChanged = { undo, redo -> strokeUndo = undo; strokeRedo = redo }
                preview?.onTimelineChanged = { snap -> timelineSnap = snap }
                preview?.onLayersChanged = {
                    layerPanel = it
                    panelRevision++
                    toolHistory.sync(preview.currentDocumentId, it, tool)
                    historyVersion++
                }
                preview?.let {
                    layerPanel = it.latestLayerPanel
                    timelineSnap = it.latestTimelineSnapshot
                    toolHistory.sync(it.currentDocumentId, layerPanel, tool)
                    historyVersion++
                }
                onDispose {
                    toolHistory.clear()
                    preview?.onStrokeHistoryChanged = null
                    preview?.onTimelineChanged = null
                    preview?.onLayersChanged = null
                    preview?.let { SwingUtilities.invokeLater { it.close() } }
                }
            }
            MaterialTheme(colors = CatppuccinTheme.colors) {
                val hasSession = preview?.isInteractiveSession == true
                val interactiveReady = preview != null && hasSession && !metadataBusy && !timelinePlaying && !layerPanel.unavailable && !layerPanel.selecting
                val docLabel = preview?.activePsdPath ?: if (hasSession) "Starter canvas (1024×768)" else "Preview shell"
                Column(Modifier.fillMaxSize().background(MaterialTheme.colors.background)) {
                    Text("VibeToon · $docLabel · Brush / Eraser / Marker · per-layer stroke retention")
                    metadataMessage?.let { Text(it) }
                    Row(Modifier.weight(1f).fillMaxSize()) {
                        val canUndoTool = remember(historyVersion) { toolHistory.canUndo }
                        val canRedoTool = remember(historyVersion) { toolHistory.canRedo }
                        fun currentSessionReady(): Boolean {
                            val p = preview ?: return false
                            if (p.strokePending() || timelinePlaying) return false
                            toolHistory.sync(p.currentDocumentId, p.latestLayerPanel, tool)
                            historyVersion++
                            return toolHistory.snapshot() != null
                        }
                        fun chooseMetadata(save: Boolean): Path? {
                            val chooser = JFileChooser().apply {
                                dialogTitle = if (save) "Save metadata to a private trusted folder (new file)" else "Load metadata from a private trusted folder"
                            }
                            val result = if (save) chooser.showSaveDialog(null) else chooser.showOpenDialog(null)
                            return if (result == JFileChooser.APPROVE_OPTION) chooser.selectedFile.toPath() else null
                        }
                        val toolbarEnabled = interactiveReady && layerPanel.loaded
                        val workspaceEnabled = preview != null && !triangle && !metadataBusy && !timelinePlaying && !layerPanel.unavailable && !layerPanel.selecting
                        EditorToolbar(
                            tool = tool,
                            enabled = toolbarEnabled,
                            workspaceEnabled = workspaceEnabled,
                            metadataEnabled = toolbarEnabled && layerPanel.error == null && inputPreviewLayer(layerPanel) != null,
                            canUndoTool = canUndoTool,
                            canRedoTool = canRedoTool,
                            canUndoStroke = strokeUndo,
                            canRedoStroke = strokeRedo,
                            onOpenPsd = {
                                val p = preview ?: return@EditorToolbar
                                if (!p.strokePending() && !metadataBusy) {
                                    timelinePlaying = false
                                    val chooser = JFileChooser().apply {
                                        dialogTitle = "Open PSD document"
                                        fileFilter = FileNameExtensionFilter("Photoshop PSD (*.psd)", "psd")
                                    }
                                    if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                                        metadataMessage = null
                                        p.openPsdDocument(chooser.selectedFile.absolutePath)
                                    }
                                }
                            },
                            onNewCanvas = {
                                val p = preview ?: return@EditorToolbar
                                if (!p.strokePending() && !metadataBusy) {
                                    timelinePlaying = false
                                    metadataMessage = null
                                    p.newStarterDocument()
                                }
                            },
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
                                        val p = preview ?: return@let
                                        if (!p.lockOperations()) return@let
                                        metadataBusy = true
                                        sessionScope.launch {
                                            try {
                                                withContext(Dispatchers.IO) { SessionStateFile.saveAtomicNew(path, snapshot) }
                                                metadataMessage = "Metadata saved (new file; tool & layer metadata)"
                                            } catch (e: CancellationException) { throw e }
                                            catch (e: Exception) { metadataMessage = "Metadata save failed: ${diagnosticDetail(e)}" }
                                            finally { p.unlockOperations(); metadataBusy = false }
                                        }
                                    }
                                }
                            },
                            onLoadMetadata = {
                                if (currentSessionReady()) chooseMetadata(false)?.let { path ->
                                    if (currentSessionReady()) toolHistory.snapshot()?.let { baseline ->
                                        val p = preview ?: return@let
                                        if (!p.lockOperations()) return@let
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
                                                    else { tool = restored; preview?.setTool(restored); metadataMessage = "Tool restored" }
                                                    historyVersion++
                                                }
                                            } catch (e: CancellationException) { throw e }
                                            catch (e: Exception) { metadataMessage = "Metadata load failed: ${diagnosticDetail(e)}" }
                                            finally { p.unlockOperations(); metadataBusy = false }
                                        }
                                    }
                                }
                            },
                            onUndoStroke = { preview?.moveStrokeHistory(false) },
                            onRedoStroke = { preview?.moveStrokeHistory(true) },
                            onTool = { chosen ->
                                val p = preview
                                toolHistory.sync(p?.currentDocumentId, p?.latestLayerPanel ?: LayerPanelState(), tool)
                                toolHistory.change(chosen); historyVersion++
                                tool = chosen
                                p?.setTool(chosen)
                            },
                        )
                        if (preview != null) {
                            SwingPanel(factory = { preview }, modifier = Modifier.weight(1f).fillMaxSize())
                        } else Text("Native startup failed: ${startup.exceptionOrNull()?.message}", modifier = Modifier.weight(1f))
                        LayerPanel(
                            panel = layerPanel,
                            hasSession = hasSession,
                            compositeMode = preview?.compositeSession == true,
                            enabled = interactiveReady,
                            onSelect = { preview?.selectLayer(it) },
                            onToggleVisibility = { preview?.toggleLayerVisibility(it) },
                            onMoveLayer = { idx, delta -> preview?.reorderLayer(idx, delta) },
                        )
                    }
                    TimelinePanel(
                        triangle = triangle,
                        playing = playing,
                        timelinePlaying = timelinePlaying,
                        fps = exportFps,
                        hasSession = hasSession,
                        panel = layerPanel,
                        timeline = timelineSnap,
                        enabled = interactiveReady && layerPanel.error == null,
                        onAction = { action ->
                            val p = preview
                            if (p != null && !metadataBusy && !timelinePlaying && !p.strokePending()) {
                                p.applyTimelineAction(action)
                            }
                        },
                        onSeek = { index ->
                            val p = preview
                            if (p != null && !metadataBusy && !timelinePlaying && !p.strokePending()) {
                                p.applyTimelineAction(RendererPreview.WorkingTimelineAction.SEEK, index)
                            }
                        },
                        onToggleTimelinePlay = {
                            if (timelinePlaying) timelinePlaying = false
                            else if (preview != null && !metadataBusy && !preview.strokePending() && (timelineSnap?.frameCount ?: 0) > 1) {
                                timelinePlaying = true
                            }
                        },
                        onSelectFps = { chosen -> exportFps = chosen },
                        onExport = { format ->
                            val p = preview
                            if (p != null && !metadataBusy && !timelinePlaying && !p.strokePending()) {
                                val ext = format.name.lowercase()
                                val chooser = JFileChooser().apply {
                                    dialogTitle = "Export ${format.name} (new file; includes working strokes & visibility)"
                                    fileFilter = FileNameExtensionFilter("${format.name} (*.$ext)", ext)
                                }
                                if (chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION && !p.strokePending()) {
                                    var out = chooser.selectedFile.toPath()
                                    if (!out.fileName.toString().lowercase().endsWith(".$ext")) {
                                        out = out.resolveSibling("${out.fileName}.$ext")
                                    }
                                    metadataBusy = true
                                    if (!p.exportWorkingSession(format, exportFps, out) { result ->
                                        metadataBusy = false
                                        metadataMessage = when (result) {
                                            is ExportResult.Success -> "Exported ${result.frameCount} frame(s) to ${result.path.fileName} (${format.name} @ ${exportFps} FPS)"
                                            is ExportResult.Failure -> (listOf(result.message) + result.details).joinToString(" · ")
                                        }
                                    }) {
                                        metadataBusy = false
                                        metadataMessage = "Export could not start: preview is busy"
                                    }
                                }
                            }
                        },
                        onToggleTriangle = {
                            playing = !playing
                            preview?.let { SwingUtilities.invokeLater { it.setPlaying(playing) } }
                        },
                    )
                }
            }
        }
    }
}
