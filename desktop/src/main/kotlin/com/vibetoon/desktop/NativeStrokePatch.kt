package com.vibetoon.desktop

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Validate the JNI wire record before allocating copies or altering history.
 * A null result from native is handled by the caller as a no-patch/rollback case. */
internal fun decodeNativeStrokePatch(blob: ByteArray, target: StrokePatchHistory.Target): Pair<StrokePatchHistory.Patch, StrokePatchHistory.Patch> {
    val maxRecord = 16L * 1024 * 1024 + 16 // header plus retained before/after pixel arrays
    require(blob.size >= 16 && blob.size.toLong() <= maxRecord) { "Invalid native stroke patch size" }
    val header = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
    val x = header.int; val y = header.int; val width = header.int; val height = header.int
    require(x >= 0 && y >= 0 && width > 0 && height > 0 &&
        x.toLong() + width <= target.width && y.toLong() + height <= target.height) { "Invalid native stroke patch rectangle" }
    val pixels = width.toLong() * height
    require(pixels <= (blob.size - 16L) / 8 && 16L + pixels * 8 == blob.size.toLong()) { "Invalid native stroke patch payload" }
    val size = (pixels * 4).toInt() // bounded above by the verified record size
    return StrokePatchHistory.Patch(x, y, width, height, blob.copyOfRange(16, 16 + size)) to
        StrokePatchHistory.Patch(x, y, width, height, blob.copyOfRange(16 + size, blob.size))
}
