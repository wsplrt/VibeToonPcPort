package com.vibetoon.nativebridge;
/** JNI smoke-only stand-in; production DTO is Kotlin. */
public final class LayerInfo {
    public final int id, x, y, width, height, kindCode, parentId;
    public final String name, blendMode;
    public final float opacity;
    public final boolean isVisible, isClipped, hasAlphaChannel;
    public LayerInfo(int id, String name, int x, int y, int width, int height, float opacity,
                     boolean isVisible, int kindCode, int parentId, String blendMode, boolean isClipped, boolean hasAlphaChannel) {
        this.id=id; this.name=name; this.x=x; this.y=y; this.width=width; this.height=height;
        this.opacity=opacity; this.isVisible=isVisible; this.kindCode=kindCode; this.parentId=parentId;
        this.blendMode=blendMode; this.isClipped=isClipped; this.hasAlphaChannel=hasAlphaChannel;
    }
}
