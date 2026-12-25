package com.vibetoon.nativebridge;
import java.nio.ByteBuffer;
/** Standalone JNI smoke declarations; not part of the desktop application. */
public final class RenderNative {
    public native boolean uploadBitmap(int layer, ByteBuffer pixels, int width, int height, int stride);
    public native boolean uploadBitmapIfCurrent(int layer, ByteBuffer pixels, int width, int height, int stride, long ticket);
    public native boolean uploadShadowBitmap(int layer, ByteBuffer pixels, int width, int height, int stride);
    public native boolean uploadPendingFor(int layer);
    public native long textureUploadTicket(int layer);
    public native long pendingUploadBytes();
    public native void clearPendingUploads();
}
