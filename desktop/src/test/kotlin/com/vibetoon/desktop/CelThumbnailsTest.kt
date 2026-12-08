package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Sprint 9 timeline thumbnails: the rasterizer that turns a premultiplied cel buffer into a small
 * thumbnail, and the model cache that keeps those thumbnails stable between snapshots while still
 * following every edit of the cel.
 */
class CelThumbnailsTest {
    private fun solidPatch(x: Int, y: Int, w: Int, h: Int, r: Int, g: Int, b: Int, a: Int): StrokePatchHistory.Patch =
        StrokePatchHistory.Patch(
            x, y, w, h,
            ByteArray(w * h * 4).also { rgba ->
                for (i in rgba.indices step 4) {
                    rgba[i] = r.toByte()
                    rgba[i + 1] = g.toByte()
                    rgba[i + 2] = b.toByte()
                    rgba[i + 3] = a.toByte()
                }
            },
        )

    private fun opaqueBuffer(width: Int, height: Int, r: Int, g: Int, b: Int): ByteArray =
        ByteArray(width * height * 4).also { rgba ->
            for (i in rgba.indices step 4) {
                rgba[i] = r.toByte()
                rgba[i + 1] = g.toByte()
                rgba[i + 2] = b.toByte()
                rgba[i + 3] = 255.toByte()
            }
        }

    @Test fun rasterizerDownscalesToTheThumbnailBudgetKeepingColour() {
        val width = 96
        val height = 48
        val thumb = assertNotNull(CelThumbnailRasterizer.rasterize(opaqueBuffer(width, height, 200, 120, 40), width, height))
        // 2:1 source -> the full thumbnail width, half its height; the aspect ratio is preserved.
        assertEquals(CelThumbnailRasterizer.MAX_WIDTH, thumb.width)
        assertEquals(CelThumbnailRasterizer.MAX_WIDTH / 2, thumb.height)
        var index = 0
        while (index < thumb.premultipliedRgba.size) {
            // A constant premultiplied colour averages back to itself at every sampled step.
            assertEquals(200, thumb.premultipliedRgba[index].toInt() and 0xFF)
            assertEquals(120, thumb.premultipliedRgba[index + 1].toInt() and 0xFF)
            assertEquals(40, thumb.premultipliedRgba[index + 2].toInt() and 0xFF)
            assertEquals(255, thumb.premultipliedRgba[index + 3].toInt() and 0xFF)
            index += 4
        }
    }

    @Test fun rasterizerKeepsSmallCelsAtTheirOwnResolution() {
        val source = opaqueBuffer(4, 3, 10, 20, 30)
        val thumb = assertNotNull(CelThumbnailRasterizer.rasterize(source, 4, 3))
        assertEquals(4, thumb.width)
        assertEquals(3, thumb.height)
        assertTrue(source.contentEquals(thumb.premultipliedRgba))
    }

    @Test fun rasterizerSamplesAcrossVeryLargeCanvases() {
        val width = 1024
        val height = 768
        val source = ByteArray(width * height * 4)
        // A single opaque pixel in the top-left corner proves the sampled average keeps the drawing.
        source[0] = 255.toByte()
        source[3] = 255.toByte()
        val thumb = assertNotNull(CelThumbnailRasterizer.rasterize(source, width, height))
        assertEquals(CelThumbnailRasterizer.MAX_HEIGHT, thumb.height)
        assertTrue(thumb.width in 1..CelThumbnailRasterizer.MAX_WIDTH)
        val aspect = thumb.width.toFloat() / thumb.height
        assertTrue(kotlin.math.abs(aspect - width.toFloat() / height) < 0.1f, "Aspect ratio must survive the sampling")
        val firstAlpha = thumb.premultipliedRgba[3].toInt() and 0xFF
        assertTrue(firstAlpha in 1..254, "Strided sampling must average, not copy: $firstAlpha")
    }

    @Test fun rasterizerRejectsMismatchedOrEmptyBuffers() {
        assertNull(CelThumbnailRasterizer.rasterize(ByteArray(0), 0, 10))
        assertNull(CelThumbnailRasterizer.rasterize(ByteArray(16), 4, 4))
        assertNull(CelThumbnailRasterizer.rasterize(ByteArray(8 * 8 * 4 - 4), 8, 8))
    }

    @Test fun emptyThumbnailDetectsTransparency() {
        val blank = CelThumb(2, 2, ByteArray(16))
        assertTrue(blank.isEmpty())
        val painted = ByteArray(16)
        painted[7] = 255.toByte()
        assertFalse(CelThumb(2, 2, painted).isEmpty())
    }

    @Test fun snapshotPublishesCachedThumbnailsForPaintedCels() {
        val model = EditableSessionModel.starter(32, 32)
        val first = model.timelineSnapshot()
        val layerOne = assertNotNull(first.thumbnails[1]?.get(0))
        val layerTwo = assertNotNull(first.thumbnails[2]?.get(0))
        assertEquals(2, model.celThumbnailRasterizations)
        val reused = model.timelineSnapshot()
        assertSame(layerOne, reused.thumbnails[1]?.get(0), "An unchanged cel must reuse its cached thumbnail")
        assertSame(layerTwo, reused.thumbnails[2]?.get(0))
        assertEquals(2, model.celThumbnailRasterizations, "A repeated snapshot must not rasterize again")
    }

    @Test fun strokeInvalidatesOnlyThePaintedCel() {
        val model = EditableSessionModel.starter(16, 16)
        val before = model.timelineSnapshot()
        assertTrue(model.recordStroke(1, solidPatch(0, 0, 16, 16, 0, 0, 0, 0), solidPatch(0, 0, 16, 16, 255, 0, 0, 255)))
        val after = model.timelineSnapshot()
        val painted = assertNotNull(after.thumbnails[1]?.get(0))
        assertNotSame(before.thumbnails[1]?.get(0), painted, "The painted cel must be re-rasterized")
        assertSame(before.thumbnails[2]?.get(0), after.thumbnails[2]?.get(0), "Other cels keep their thumbnails")
        assertEquals(255, painted.premultipliedRgba[0].toInt() and 0xFF)
        assertEquals(0, painted.premultipliedRgba[1].toInt() and 0xFF)
        assertEquals(255, painted.premultipliedRgba[3].toInt() and 0xFF)
        assertEquals(3, model.celThumbnailRasterizations)
    }

    @Test fun blankCelGainsAThumbnailOnlyWhenItIsDrawnOn() {
        val model = EditableSessionModel.starter(16, 16)
        assertTrue(model.addBlankFrame())
        val blank = model.timelineSnapshot()
        assertTrue(blank.cels.getValue(1).any { it.start == 1 && !it.hasArt })
        assertNull(blank.thumbnails[1]?.get(1), "An empty cel has no thumbnail to draw")
        assertTrue(model.recordStroke(1, solidPatch(0, 0, 4, 4, 0, 0, 0, 0), solidPatch(0, 0, 4, 4, 0, 0, 255, 255)))
        val drawn = model.timelineSnapshot()
        assertNotNull(drawn.thumbnails[1]?.get(1))
        assertTrue(drawn.cels.getValue(1).any { it.start == 1 && it.hasArt })
    }

    @Test fun imageCacheConvertsEachThumbnailOnlyOnce() {
        val cache = CelThumbImageCache()
        val red = CelThumb(2, 1, byteArrayOf(255.toByte(), 0, 0, 255.toByte(), 0, 0, 0, 0))
        val first = cache.image(red)
        if (first == null) {
            // A JVM without the skia raster backend cannot build images; the cache must stay empty then.
            assertEquals(0, cache.cachedCount())
            return
        }
        assertEquals(2, first.width)
        assertEquals(1, first.height)
        assertSame(first, cache.image(red), "The same thumbnail must reuse its uploaded image")
        assertEquals(1, cache.cachedCount())
    }

    @Test fun imageCacheStaysBounded() {
        val cache = CelThumbImageCache(maxEntries = 1)
        val one = CelThumb(1, 1, byteArrayOf(0, 0, 0, 0))
        val two = CelThumb(1, 1, byteArrayOf(255.toByte(), 255.toByte(), 255.toByte(), 255.toByte()))
        val firstImage = cache.image(one) ?: return
        val secondImage = cache.image(two) ?: return
        assertNotSame(firstImage, secondImage)
        assertTrue(cache.cachedCount() <= 1, "The cache must not grow past its entry budget")
    }

    @Test fun timelineUndoDropsTheThumbnailCacheOfRestoredCels() {
        val model = EditableSessionModel.starter(16, 16)
        assertNotNull(model.timelineSnapshot().thumbnails[1]?.get(0))
        assertTrue(model.addBlankFrame())
        model.timelineSnapshot()
        val beforeUndo = model.celThumbnailRasterizations
        assertTrue(model.undoTimeline())
        // The restored timeline rebuilds every cel buffer, so the stale thumbnails must not be reused.
        assertNotNull(model.timelineSnapshot().thumbnails[1]?.get(0))
        assertTrue(
            model.celThumbnailRasterizations > beforeUndo,
            "Restored cels own new buffers, so their thumbnails must be rasterized again",
        )
    }
}
