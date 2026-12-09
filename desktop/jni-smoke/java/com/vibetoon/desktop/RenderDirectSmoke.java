package com.vibetoon.desktop;
import com.vibetoon.nativebridge.RenderNative;
import java.io.File;
import java.nio.ByteBuffer;
public final class RenderDirectSmoke {
    static void check(boolean v, String message) { if (!v) throw new AssertionError(message); }
    public static void main(String[] args) {
        System.load(new File(args[0], "vibetoon_native.dll").getAbsolutePath());
        RenderNative n = new RenderNative(); n.clearPendingUploads();
        ByteBuffer rgba = ByteBuffer.allocateDirect(20);
        for (int i = 0; i < 20; i++) rgba.put(i, (byte)i);
        check(!n.uploadBitmap(1, ByteBuffer.allocate(20), 2, 2, 12), "heap buffer accepted");
        check(!n.uploadBitmap(1, ByteBuffer.allocateDirect(19), 2, 2, 12), "short buffer accepted");
        check(!n.uploadBitmap(1, rgba, 2, 2, 7), "short stride accepted");
        check(!n.uploadBitmap(1, rgba, Integer.MAX_VALUE, 2, Integer.MAX_VALUE), "overflow accepted");
        check(n.uploadBitmap(1, rgba, 2, 2, 12), "normal upload rejected");
        check(n.uploadPendingFor(1) && n.pendingUploadBytes() == 16, "row/queue accounting");
        long stale = n.textureUploadTicket(2); n.clearPendingUploads();
        check(!n.uploadBitmapIfCurrent(2, rgba, 2, 2, 12, stale), "stale ticket accepted");
        long current = n.textureUploadTicket(2);
        check(n.uploadBitmapIfCurrent(2, rgba, 2, 2, 12, current), "current ticket rejected");
        check(n.uploadShadowBitmap(3, rgba, 2, 2, 12), "shadow upload rejected");
        check(!n.uploadPendingFor(3) && n.pendingUploadBytes() == 32, "shadow queue isolation");
        n.clearPendingUploads();
        System.out.println("Direct buffer validation, stride sizing, tickets and shadow queue OK; pixel/alpha output not verified");
    }
}
