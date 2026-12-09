package com.vibetoon.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Конструктор кистей: история правок и библиотека пресетов на диске. */
internal class BrushLabStateTest {
    @Test
    fun editsAreUndoableAndRedoable() {
        val lab = BrushLabState(BrushPreset(name = "Base", diameter = 10f))
        assertFalse(lab.canUndo)

        assertTrue(lab.edit { it.copy(diameter = 20f) })
        assertTrue(lab.edit { it.copy(opacity = 0.5f) })
        assertEquals(20f, lab.current.diameter)
        assertEquals(0.5f, lab.current.opacity)
        assertEquals(2, lab.undoDepth)

        assertTrue(lab.undo())
        assertEquals(1f, lab.current.opacity, "Undo возвращает прозрачность")
        assertEquals(20f, lab.current.diameter)
        assertTrue(lab.undo())
        assertEquals(10f, lab.current.diameter)
        assertFalse(lab.canUndo)

        assertTrue(lab.redo())
        assertEquals(20f, lab.current.diameter)
        assertTrue(lab.redo())
        assertEquals(0.5f, lab.current.opacity)
        assertFalse(lab.canRedo)
    }

    @Test
    fun noOpEditDoesNotPolluteHistory() {
        val lab = BrushLabState(BrushPreset(diameter = 12f))
        assertFalse(lab.edit { it.copy(diameter = 12f) }, "правка без изменений — не шаг истории")
        assertEquals(0, lab.undoDepth)
    }

    @Test
    fun newEditDropsRedoBranch() {
        val lab = BrushLabState(BrushPreset(diameter = 10f))
        lab.edit { it.copy(diameter = 30f) }
        lab.undo()
        assertTrue(lab.canRedo)
        lab.edit { it.copy(hardness = 0.2f) }
        assertFalse(lab.canRedo, "новая правка обнуляет ветку Redo")
        assertEquals(10f, lab.current.diameter)
    }

    @Test
    fun historyIsBounded() {
        val lab = BrushLabState(BrushPreset(), limit = 4)
        repeat(10) { index -> lab.edit { it.copy(diameter = 10f + index) } }
        assertEquals(4, lab.undoDepth)
    }

    @Test
    fun replaceCountsAsHistoryStep() {
        val lab = BrushLabState(BrushPreset(name = "A"))
        assertTrue(lab.replace(BrushPreset(name = "B")))
        assertEquals("B", lab.current.name)
        assertTrue(lab.undo())
        assertEquals("A", lab.current.name)
    }

    @Test
    fun presetsRoundTripThroughLibrary() {
        val dir = Files.createTempDirectory("vtbrush-store")
        try {
            val store = BrushPresetStore(dir)
            assertTrue(store.list().isEmpty())
            val first = BrushPreset(name = "Ink", diameter = 14f)
            val second = BrushPreset(name = "Marker", tool = StudioTool.MARKER, diameter = 40f)
            assertTrue(store.save(first) is BrushPresetResult.Ok)
            assertTrue(store.save(second) is BrushPresetResult.Ok)

            val listed = store.list()
            assertEquals(2, listed.size)
            assertEquals(listOf("Ink", "Marker"), listed.map { it.name })
            assertEquals(second.sanitized(), listed.first { it.name == "Marker" })

            // Экспорт пишет файл вне библиотеки: иначе он сам попадёт в list() как пресет.
            val exported = Files.createTempFile("vtbrush-export", ".vtbrush")
            Files.deleteIfExists(exported)
            assertTrue(store.export(first, exported) is BrushPresetResult.Ok)
            val importDir = Files.createTempDirectory("vtbrush-import")
            try {
                val other = BrushPresetStore(importDir)
                assertTrue(other.import(exported) is BrushPresetResult.Ok)
                assertEquals(listOf("Ink"), other.list().map { it.name })
            } finally {
                importDir.toFile().deleteRecursively()
            }

            assertTrue(store.delete(first))
            assertEquals(listOf("Marker"), store.list().map { it.name })
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun brokenLibraryFileDoesNotBreakListing() {
        val dir = Files.createTempDirectory("vtbrush-broken")
        try {
            val store = BrushPresetStore(dir)
            store.save(BrushPreset(name = "Good"))
            Files.writeString(dir.resolve("broken.vtbrush"), "not a preset at all")
            assertEquals(listOf("Good"), store.list().map { it.name })
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun presetDrivesStrokeRadius() {
        val lab = BrushLabState(BrushPreset(diameter = 24f))
        assertEquals(12f, lab.strokeRadius())
    }
}
