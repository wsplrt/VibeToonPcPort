package com.vibetoon.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.vibetoon.desktop.export.flatPsdFrame
import java.awt.image.BufferedImage
import java.nio.file.Path
import javax.swing.ImageIcon
import javax.swing.JLabel
import javax.swing.JScrollPane
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.system.exitProcess

/** Explicit read-only CPU preview: does not touch a GL host, tool, selection or live session. */
internal fun flatPsdPreview(path: String, smoke: Boolean = false) = application {
    var image by remember { mutableStateOf<BufferedImage?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(path) {
        try {
            val frame = withContext(Dispatchers.IO) { flatPsdFrame(Path.of(path)) }
            image = frame
            if (smoke) {
                check(frame.width == 4 && frame.height == 4 && frame.getRGB(0, 0) == 0xff7f0080.toInt())
                println("Flat PSD read-only preview smoke: synthetic fixture pixels OK; visual output not verified")
                exitProcess(0)
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            error = diagnosticDetail(e)
            if (smoke) { e.printStackTrace(); exitProcess(1) }
        } catch (e: LinkageError) {
            error = diagnosticDetail(e)
            if (smoke) { e.printStackTrace(); exitProcess(1) }
        }
    }
    Window(onCloseRequest = ::exitApplication, title = "VibeToon flat PSD preview · experimental") {
        Column(Modifier.fillMaxSize()) {
            Text("Read-only approximate flat PSD · SDK may omit effects · no strokes or layer editing")
            error?.let { Text("Flat preview unavailable: $it") }
            val displayed = image
            if (displayed == null && error == null) Text("Loading flat preview…")
            if (displayed != null) SwingPanel(
                factory = { JScrollPane(JLabel(ImageIcon(displayed))) },
                modifier = Modifier.weight(1f).fillMaxSize(),
            )
        }
    }
}
