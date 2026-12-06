package com.vibetoon.desktop

import java.io.File

object NativeSmoke {
    private var loaded = false
    @Synchronized fun load() {
        if (loaded) return
        val directory = System.getProperty("vibetoon.native.dir")
            ?: System.getProperty("compose.application.resources.dir")
            ?: error("Set vibetoon.native.dir to the absolute native DLL directory")
        // JAWT is a dependency of the JNI DLL. A packaged headless CLI may
        // load native code before AWT has started, and the bundled runtime's
        // bin directory need not be on PATH. Load the JDK's own JAWT first.
        if (System.getProperty("os.name").startsWith("Windows")) {
            System.load(File(System.getProperty("java.home"), "bin/jawt.dll").absolutePath)
        }
        System.load(File(directory, "vibetoon_native.dll").absolutePath)
        loaded = true
    }

    external fun ping(): Int
    external fun createHost(width: Int, height: Int): Long
    external fun createTriangleHost(width: Int, height: Int): Long
    external fun renderTriangleHost(host: Long, angle: Float): IntArray
    external fun showLayer(host: Long, id: Int, width: Int, height: Int, pixels: java.nio.ByteBuffer, stride: Int)
    external fun resizeHost(host: Long, width: Int, height: Int)
    external fun renderHost(host: Long): IntArray
    external fun penEvent(host: Long, phase: Int, pointerId: Int, pointerType: Int, tool: Int, x: Float, y: Float, pressure: Float, tiltX: Float, tiltY: Float, radius: Float)
    external fun textureGeneration(host: Long): Long
    external fun takeStrokePatch(host: Long): ByteArray?
    external fun restoreStrokePatch(host: Long, generation: Long, x: Int, y: Int, width: Int, height: Int, pixels: ByteArray)
    external fun copyShaderVerified(host: Long): Boolean
    external fun replaceLayerChecked(host: Long, id: Int, width: Int, height: Int, pixels: java.nio.ByteBuffer): Int
    external fun installPointerAdapter(canvas: java.awt.Canvas, receiver: RendererPreview): Long
    external fun removePointerAdapter(cookie: Long)
    external fun probePointerAdapter(cookie: Long): Boolean
    external fun pointerAdapterRegistered(cookie: Long): Boolean
    external fun pointerDestroyDuringInstallForSmoke(receiver: RendererPreview): Boolean
    external fun injectContextLossForSmoke(host: Long)
    external fun closeHost(host: Long)
}
