package com.vibetoon.desktop;

import com.vibetoon.nativebridge.LayerInfo;
import com.vibetoon.nativebridge.PsdNative;
import com.vibetoon.nativebridge.RenderNative;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicReference;

/** Checks the actual default-framebuffer drawFrame readback, not the export capture path. */
public final class PsdHostSmoke {
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    public static void main(String[] args) throws Exception {
        System.load(new File(args[0], "vibetoon_native.dll").getAbsolutePath());
        PsdNative psd = new PsdNative();
        long doc = psd.nativeOpen(new File(args[1]).getAbsolutePath());
        ByteBuffer pixels = ByteBuffer.allocateDirect(768);
        LayerInfo selected = null;
        try {
            for (int i=0; i<psd.nativeGetLayerCount(doc); i++) {
                LayerInfo info = psd.nativeGetLayerInfo(doc, i);
                if (info.name.equals("\u0421\u043B\u043E\u0439 00 \uD83C\uDFA8")) {
                    selected = info;
                    check(psd.nativeDecodeLayer(doc, i, pixels, 64) == 64, "PSD decode");
                    break;
                }
            }
        } finally { psd.nativeClose(doc); }
        check(selected != null, "selected PSD layer missing");
        NativeSmoke bridge = new NativeSmoke();
        RenderNative global = new RenderNative();
        long a = bridge.createHost(320, 240), b = 0;
        try {
            b = bridge.createHost(320, 240);
            int[] blank = bridge.renderHost(b);
            // A globally queued upload with the same ID must neither be consumed nor affect this host.
            ByteBuffer red = ByteBuffer.allocateDirect(768);
            for (int i=0; i<192; i++) red.put((byte)255).put((byte)0).put((byte)0).put((byte)255);
            check(global.uploadBitmap(selected.id, red, 16, 12, 64), "global queue setup");
            bridge.showLayer(a, selected.id, 16, 12, pixels, 64);
            int[] frame = bridge.renderHost(a);
            check(global.uploadPendingFor(selected.id), "host consumed global queue");
            check(java.util.Arrays.equals(blank, bridge.renderHost(b)), "second host changed");
            // Canvas is fitted at 95%, with 8px/6px margins, scale 19px per source pixel.
            // Compare samples against CPU premultiplied alpha over the host's opaque canvas.
            for (int y : new int[] {1, 3, 7, 10}) for (int x : new int[] {1, 4, 8, 13}) {
                int src = (y * 16 + x) * 4;
                int alpha = pixels.get(src + 3) & 255;
                int color = frame[(int)(6 + (y + .5) * 19) * 320 + (int)(8 + (x + .5) * 19)];
                for (int c=0; c<3; c++) {
                    int expected = (pixels.get(src+c) & 255) + (int)Math.round(237.15 * (255-alpha) / 255.0);
                    int actual = (color >> (16 - c*8)) & 255;
                    check(Math.abs(actual-expected) <= 18, "frame pixel mismatch x="+x+" y="+y+" channel="+c+" expected="+expected+" got="+actual);
                }
            }
            check(!java.util.Arrays.equals(blank, frame), "PSD not displayed");
            try { bridge.showLayer(a, selected.id, 16, 12, ByteBuffer.allocate(768), 64); throw new AssertionError("heap buffer accepted"); }
            catch (IllegalStateException expected) { }
            try { bridge.showLayer(a, selected.id, 16, 12, ByteBuffer.allocateDirect(767), 64); throw new AssertionError("short buffer accepted"); }
            catch (IllegalStateException expected) { }
            AtomicReference<Throwable> failure = new AtomicReference<>();
            final long host = a; final int id = selected.id;
            Thread other = new Thread(() -> { try { bridge.showLayer(host, id, 16, 12, pixels, 64); } catch (Throwable e) { failure.set(e); } });
            other.start(); other.join();
            check(failure.get() instanceof IllegalStateException, "wrong-thread upload accepted");
            bridge.resizeHost(a, 160, 120);
            check(bridge.renderHost(a).length == 160 * 120 + 1, "resize failed");
            System.out.println("PSD host drawFrame pixel/alpha samples, independent hosts, global queue isolation, buffers, thread, resize OK");
        } finally {
            global.clearPendingUploads();
            if (b != 0) bridge.closeHost(b);
            bridge.closeHost(a);
        }
    }
}
