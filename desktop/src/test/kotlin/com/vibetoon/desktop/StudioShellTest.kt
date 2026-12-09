package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pure studio-shell logic: palette maths, tool mapping, layer tree flattening and recents. */
class StudioShellTest {
    @Test fun hexAndHsvRoundTrip() {
        val white = StudioColor.fromRgb(255, 255, 255)
        assertEquals("#FFFFFF", white.toHex())
        assertEquals("FFFFFF", white.toHex(withHash = false))
        assertEquals(0f, white.saturation)
        assertEquals(1f, white.value)

        val red = StudioColor.fromRgb(230, 52, 52)
        assertEquals("E63434", red.toHex(withHash = false))
        val parsed = checkNotNull(StudioColor.parseHex("#E63434"))
        assertEquals(red.red, parsed.red)
        assertEquals(red.green, parsed.green)
        assertEquals(red.blue, parsed.blue)

        assertNull(StudioColor.parseHex("#12"))
        assertNull(StudioColor.parseHex("zzzzzz"))
        assertEquals(StudioColor.fromRgb(255, 255, 255), checkNotNull(StudioColor.parseHex("FFF")))
        assertEquals(0xFFFF0000.toInt(), StudioColor.fromRgb(255, 0, 0).argbInt)
        assertEquals(40, StudioColor.DEFAULT_SWATCHES.size)
        assertTrue(StudioColor.DEFAULT_SWATCHES.all { it.second in 0..0xFFFFFF })
    }

    @Test fun toolLettersAndBrushSizeLimits() {
        assertEquals(StudioTool.BRUSH, StudioTool.fromLetter('b'))
        assertEquals(StudioTool.BRUSH, StudioTool.fromLetter('B'))
        assertEquals(StudioTool.MARKER, StudioTool.fromLetter('m'))
        assertEquals(StudioTool.ERASER, StudioTool.fromLetter('e'))
        assertEquals(StudioTool.EYEDROPPER, StudioTool.fromLetter('i'))
        assertEquals(StudioTool.HAND, StudioTool.fromLetter('h'))
        assertEquals(StudioTool.ZOOM, StudioTool.fromLetter('z'))
        assertNull(StudioTool.fromLetter('q'))
        assertTrue(StudioTool.BRUSH.isPainting)
        assertFalse(StudioTool.HAND.isPainting)
        assertEquals(5f, brushRadiusForDiameter(10f))
        assertEquals(0.5f, brushRadiusForDiameter(0f))
        assertEquals(300f, brushRadiusForDiameter(10_000f))
        assertEquals(1f, clampZoom(Float.NaN))
        assertEquals(MAX_ZOOM, clampZoom(1_000f))
        assertEquals(MIN_ZOOM, clampZoom(0f))
        assertEquals("100%", zoomLabel(1f))
        assertEquals(listOf(2, 5, 10, 20, 25), INTERACTIVE_FPS_PRESETS)
        assertTrue(STUDIO_FPS_PRESETS.containsAll(INTERACTIVE_FPS_PRESETS))
    }

    @Test fun stabilizerOnlyAffectsTheActiveStroke() {
        val stabilizer = StrokeStabilizer()
        val start = stabilizer.begin(0f, 0f)
        assertEquals(0f to 0f, start)
        // A filtered move lands between the raw points, never beyond them.
        val filtered = stabilizer.filterMove(100f, 0f, enabled = true, strength = 0.65f)
        assertTrue(filtered.first > 0f && filtered.first < 100f)
        // Disabled or zero strength is a pass-through and must not alter previously committed data.
        assertEquals(100f to 0f, stabilizer.filterMove(100f, 0f, enabled = false))
        stabilizer.finish(120f, 0f, enabled = true)
        // After finishing, the next stroke starts unfiltered at its own first point.
        assertEquals(7f to 8f, stabilizer.begin(7f, 8f))
        assertTrue(stabilizer.filterMove(Float.NaN, 1f, enabled = true).first.isNaN())
    }

    @Test fun layerTreeFlattensNestedFoldersTopFirst() {
        val bg = layer(1, "bg", parent = -1)
        val group = layer(2, "Group", parent = -1)
        val childA = layer(3, "A", parent = 2)
        val childB = layer(4, "B", parent = 2)
        val layers = listOf(bg, group, childA, childB)

        val rows = flattenLayerRows(layers, emptySet())
        assertEquals(listOf(2, 4, 3, 1), rows.map { it.layer.id })
        assertEquals(listOf(0, 1, 1, 0), rows.map { it.depth })
        assertTrue(rows[0].isGroup)
        assertFalse(rows[1].isGroup)
        assertEquals(listOf(1, 3, 2, 0), rows.map { it.index })

        val collapsed = flattenLayerRows(layers, setOf(2))
        assertEquals(listOf(2, 1), collapsed.map { it.layer.id })
        assertTrue(collapsed[0].isGroup)
        assertEquals("G", layerInitial("Group"))
        assertEquals("B", layerInitial("[bg]"))
        assertEquals("•", layerInitial("   "))
        assertTrue(flattenLayerRows(emptyList(), emptySet()).isEmpty())
    }

    @Test fun orphanedRecordsStayReachable() {
        val orphan = layer(9, "Orphan", parent = 42)
        val root = layer(1, "Root", parent = -1)
        val rows = flattenLayerRows(listOf(root, orphan), emptySet())
        assertEquals(setOf(1, 9), rows.map { it.layer.id }.toSet())
    }

    @Test fun newProjectConfigIsClamped() {
        val clamped = NewProjectConfig(name = "  ", width = 1, height = 999_999, fps = 999).validated()
        assertEquals("Без названия", clamped.name)
        assertEquals(16, clamped.width)
        assertEquals(4096, clamped.height)
        assertEquals(60, clamped.fps)
        val preset = NewProjectConfig.PRESETS.first()
        assertTrue(preset.width in 16..4096 && preset.fps in 1..60)
    }

    @Test fun recentProjectsRoundTripAndClear() {
        val dir = Files.createTempDirectory("vibetoon recents ")
        try {
            val file = dir.resolve("recent.tsv")
            assertTrue(RecentProjectsStore.load(file).isEmpty())
            RecentProjectsStore.record("C:/work/a.psd", "a.psd", 1920, 1080, file = file)
            RecentProjectsStore.record("C:/work/b.psd", "b.psd", 800, 600, file = file)
            val loaded = RecentProjectsStore.load(file)
            assertEquals(listOf("C:/work/b.psd", "C:/work/a.psd"), loaded.map { it.path })
            assertEquals("1920×1080", loaded[1].dimensionsLabel)
            // Re-recording moves the entry to the front without duplicating it.
            RecentProjectsStore.record("C:/work/a.psd", "a.psd", 1920, 1080, file = file)
            assertEquals(listOf("C:/work/a.psd", "C:/work/b.psd"), RecentProjectsStore.load(file).map { it.path })
            RecentProjectsStore.clear(file)
            assertTrue(RecentProjectsStore.load(file).isEmpty())
        } finally {
            Files.walk(dir).use { stream ->
                stream.toList().sortedByDescending { it.toString() }.forEach { Files.deleteIfExists(it) }
            }
        }
    }

    @Test fun recentTitleFallsBackToFileName() {
        val dir = Files.createTempDirectory("vibetoon recent title ")
        try {
            val file = dir.resolve("recent.tsv")
            val entries = RecentProjectsStore.record("/tmp/scene.psd", "", 100, 100, file = file)
            assertEquals("scene.psd", entries.first().title)
            assertNotNull(RecentProjectsStore.encodeThumbnailBase64(java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_ARGB)))
            assertTrue(RecentProjectsStore.load(file.parent.resolve("missing.tsv")).isEmpty())
        } finally {
            Files.walk(dir).use { stream ->
                stream.toList().sortedByDescending { it.toString() }.forEach { Files.deleteIfExists(it) }
            }
        }
    }

    private fun layer(id: Int, name: String, parent: Int) =
        LayerInfo(id, name, 0, 0, 32, 32, 1f, true, 0, parent, "norm", false)
}
