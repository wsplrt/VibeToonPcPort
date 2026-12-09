package com.vibetoon.nativebridge;
import java.nio.ByteBuffer;
public final class PsdNative {
    public native long nativeOpen(String path);
    public native int nativeGetLayerCount(long handle);
    public native int[] nativeGetDocumentInfo(long handle);
    public native int nativeGetLayerFeatures(long handle, int index);
    public native LayerInfo nativeGetLayerInfo(long handle, int index);
    public native int nativeDecodeLayer(long handle, int index, ByteBuffer buffer, int stride);
    public native int[] nativeDecodeLayerScaled(long handle, int index, float scale, int maxTex, ByteBuffer outRgba);
    public native void nativeClose(long handle);
}
