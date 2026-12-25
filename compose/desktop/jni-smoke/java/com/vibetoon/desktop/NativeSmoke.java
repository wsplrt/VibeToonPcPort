package com.vibetoon.desktop;

import java.io.File;
import java.util.concurrent.atomic.AtomicReference;

/** Standalone JNI smoke; this class is not included in the desktop application. */
public final class NativeSmoke {
    public native int ping();
    public native long createHost(int width, int height);
    public native long createTriangleHost(int width, int height);
    public native int[] renderTriangleHost(long host, float angle);
    public native void showLayer(long host, int id, int width, int height, java.nio.ByteBuffer pixels, int stride);
    public native void uploadLayer(long host, int id, int width, int height, java.nio.ByteBuffer pixels, int stride);
    public native void configureScene(long host, int canvasWidth, int canvasHeight, int[] ops, float[] params, int itemCount, int activeLayerId, int activeWidth, int activeHeight);
    public native void dropLayers(long host, int[] ids);
    public native void clearLayers(long host);
    public native byte[] readLayerPixels(long host, int layerId);
    public native void setPaintStyle(long host, float r, float g, float b, float opacity, boolean alphaLock);
    public native void setCameraView(long host, float zoom, float panX, float panY, float rotDeg, boolean flipX, boolean flipY);
    public native void setCanvasBackground(long host, float r, float g, float b, float a);
    public native int sampleScreenPixel(long host, int x, int y);
    public native void resizeHost(long host, int width, int height);
    public native int[] renderHost(long host);
    public native void penEvent(long host, int phase, int pointerId, int pointerType, int tool, float x, float y, float pressure, float tiltX, float tiltY, float radius);
    public native long textureGeneration(long host);
    public native long layerGeneration(long host, int layerId);
    public native byte[] takeStrokePatch(long host);
    /** Отложенный снимок области штриха: true — пиксели ещё едут с GPU. */
    public native boolean pollStrokePatch(long host);
    public native boolean strokePatchPending(long host);
    /** Пиксели слоя, прочитанные во время активного штриха: должно быть 0. */
    public native long strokeReadbacks(long host);
    /** Штрихи, оставленные на холсте без шага Undo (патч больше бюджета истории). */
    public native long historySkipped(long host);
    public native void setSmudgeParams(long host, float strength, float lengthPx, float spacingPx, float pressureInfluence);
    public native void restoreStrokePatch(long host, long generation, int x, int y, int w, int h, byte[] pixels);
    public native void restoreLayerStrokePatch(long host, int layerId, long generation, int x, int y, int w, int h, byte[] pixels);
    public native boolean copyShaderVerified(long host);
    public native int replaceLayerChecked(long host, int id, int width, int height, java.nio.ByteBuffer pixels);
    public native void injectContextLossForSmoke(long host);
    public native void closeHost(long host);

    private void checkFrame(long host, int width, int height) {
        int[] frame = renderHost(host);
        if (frame == null || frame.length != width * height + 1) throw new AssertionError("Unexpected frame size");
        if (frame[width * height] != 0) throw new AssertionError("Unexpected queued work on empty renderer");
        int corner = frame[0];
        int center = frame[(height / 2) * width + width / 2];
        if (corner == center) throw new AssertionError("Canvas and background unexpectedly match: " + Integer.toHexString(center));
        System.out.printf("Renderer frame %dx%d corner=%08x center=%08x%n", width, height, corner, center);
    }
    public static void main(String[] args) throws InterruptedException {
        if (args.length < 1 || args.length > 2) throw new IllegalArgumentException("Expected DLL directory [--renderer]");
        System.load(new File(args[0], "vibetoon_native.dll").getAbsolutePath());
        NativeSmoke bridge = new NativeSmoke();
        int result = bridge.ping();
        if (result != 2026) throw new AssertionError("Unexpected ping: " + result);
        System.out.println("JNI ping: " + result);
        if (args.length == 2) {
            if (!"--renderer".equals(args[1])) throw new IllegalArgumentException("Unknown option");
            long host = bridge.createHost(64, 48);
            if (host == 0) throw new AssertionError("Null host");
            try {
                bridge.checkFrame(host, 64, 48);
                AtomicReference<Throwable> threadError = new AtomicReference<>();
                Thread wrongThread = new Thread(() -> {
                    try { bridge.resizeHost(host, 64, 48); }
                    catch (Throwable e) { threadError.set(e); }
                });
                wrongThread.start(); wrongThread.join();
                if (!(threadError.get() instanceof IllegalStateException)) throw new AssertionError("Wrong-thread call was not rejected");
                bridge.resizeHost(host, 80, 60);
                bridge.checkFrame(host, 80, 60);
            } finally { bridge.closeHost(host); }
            System.out.println("Renderer host create/readback/resize/thread-check/close OK");
            long triangle = bridge.createTriangleHost(64, 48);
            try {
                int[] first = bridge.renderTriangleHost(triangle, 0f);
                int[] rotated = bridge.renderTriangleHost(triangle, 1f);
                if (first.length != 64 * 48 + 1 || first[0] == first[24 * 64 + 32]) throw new AssertionError("Triangle missing");
                if (java.util.Arrays.equals(first, rotated)) throw new AssertionError("Triangle did not animate");
                bridge.resizeHost(triangle, 80, 60);
                if (bridge.renderTriangleHost(triangle, 1f).length != 80 * 60 + 1) throw new AssertionError("Triangle resize failed");
            } finally { bridge.closeHost(triangle); }
            System.out.println("Triangle pbuffer animation/resize/close OK");
        }
    }
}
