package com.vibetoon.nativebridge

/** Desktop DTO matching the PSD JNI constructor; no Android annotations or JNI bridge yet. */
data class LayerInfo @JvmOverloads constructor(
    val id: Int,
    val name: String,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val opacity: Float,
    val isVisible: Boolean,
    val kindCode: Int,
    val parentId: Int,
    val blendMode: String,
    val isClipped: Boolean,
    /** PSD channel -1 is present; says nothing about its pixel values or masks. */
    val hasAlphaChannel: Boolean = false,
)
