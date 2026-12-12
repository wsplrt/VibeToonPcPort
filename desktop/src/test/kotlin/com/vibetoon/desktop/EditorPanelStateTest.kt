package com.vibetoon.desktop

import com.vibetoon.nativebridge.LayerInfo
import com.vibetoon.domain.project.StaticPreviewTimelineMarker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EditorPanelStateTest {
    private fun layer(id: Int, kind: Int = 0, width: Int = 10, visible: Boolean = true) =
        LayerInfo(id, "layer $id", 0, 0, width, 10, 1f, visible, kind, -1, "norm", false)

    @Test fun physicalSelectionAndImmutablePanelSnapshots() {
        val state = DesktopLayerState()
        assertTrue(state.open("p", listOf(layer(42), layer(7, visible = false), layer(8, kind = 1), layer(9, width = 0))))
        assertTrue(state.selectPhysicalIndex(0))
        val before = LayerPanelState.from(state)
        assertTrue(state.selectPhysicalIndex(1))
        val after = LayerPanelState.from(state)
        assertEquals(0, before.selectedIndex); assertEquals(1, after.selectedIndex)
        assertEquals(7, after.layers[after.selectedIndex!!].id)
        assertFalse(after.layers[1].isVisible)
        assertTrue(isPreviewable(after.layers[1])); assertFalse(isPreviewable(after.layers[2])); assertFalse(isPreviewable(after.layers[3]))
        assertFalse(state.selectPhysicalIndex(999))
        assertEquals(1, LayerPanelState.from(state, "error").selectedIndex)
        state.close(); assertEquals(4, before.layers.size)
    }

    @Test fun navigationUsesPhysicalOrderSkipsUnsupportedAndDoesNotWrap() {
        val layers = listOf(layer(42), layer(8, kind = 1), layer(7, visible = false), layer(9, width = 0))
        assertEquals(0, adjacentPreviewableIndex(layers, null, 1))
        assertEquals(2, adjacentPreviewableIndex(layers, null, -1))
        assertEquals(2, adjacentPreviewableIndex(layers, 0, 1))
        assertEquals(0, adjacentPreviewableIndex(layers, 2, -1))
        assertNull(adjacentPreviewableIndex(layers, 2, 1))
        assertNull(adjacentPreviewableIndex(layers, 0, -1))
        assertNull(adjacentPreviewableIndex(layers, 999, -1))
        assertNull(adjacentPreviewableIndex(emptyList(), null, 1))
        assertFailsWith<IllegalArgumentException> { adjacentPreviewableIndex(layers, 0, 0) }
    }

    @Test fun previewBudgetAndInvalidMetadataDoNotInventASelection() {
        val within = layer(1).copy(width = 4096, height = 4096)
        // Границы считаются от MAX_PREVIEW_PIXELS: раньше тест держал зашитые 16 Mpx.
        val tooLarge = layer(2).copy(width = 8192, height = (MAX_PREVIEW_PIXELS / 8192).toInt() + 1)
        val extreme = layer(3).copy(width = Int.MAX_VALUE, height = Int.MAX_VALUE)
        assertTrue(isPreviewable(within)); assertFalse(isPreviewable(tooLarge)); assertFalse(isPreviewable(extreme))
        val state = DesktopLayerState()
        assertTrue(state.open("p", listOf(tooLarge, within, extreme)))
        assertEquals(1, adjacentPreviewableIndex(state.layers, null, 1))
        assertTrue(state.selectPhysicalIndex(0))
        val unsupported = LayerPanelState.from(state)
        assertEquals(LayerPanelMessage.INVALID_SELECTION, layerPanelMessage(true, unsupported))
        assertNull(inputPreviewLayer(unsupported)); assertNull(panelNavigationTarget(true, unsupported, 1))
        assertEquals("No selected preview layer · no timeline frames", isolatedTimelineCaption(true, unsupported))
        assertTrue(state.selectPhysicalIndex(1))
        val panel = LayerPanelState.from(state)
        for (opacity in listOf(Float.NaN, Float.POSITIVE_INFINITY, -0.1f, 1.1f)) {
            val invalid = panel.copy(layers = listOf(tooLarge, within.copy(opacity = opacity), extreme))
            assertEquals("Layer opacity: unknown · blend: norm", selectedLayerMetadata(invalid)[2])
        }
        assertEquals("Transparency channel: absent", selectedLayerMetadata(panel)[3])
        assertTrue(matchesPhysicalLayerSnapshot(state.layers, state.layers.size) { state.layers[it] })
        assertFalse(matchesPhysicalLayerSnapshot(state.layers, state.layers.size) { if (it == 1) within.copy(hasAlphaChannel = true) else state.layers[it] })
    }

    @Test fun previewLimitAndUnavailableTransitionsRetainOnlyLastKnownState() {
        val limitHeight = (MAX_PREVIEW_PIXELS / 8192).toInt()
        val exact = layer(1).copy(width = 8192, height = limitHeight, x = Int.MIN_VALUE, y = Int.MAX_VALUE,
            opacity = 0f, hasAlphaChannel = true, isVisible = false)
        val excess = layer(2).copy(width = 8192, height = limitHeight + 1)
        assertTrue(isPreviewable(exact)); assertFalse(isPreviewable(excess))
        for (bad in listOf(exact.copy(width = -1), exact.copy(height = 0), exact.copy(kindCode = 1))) assertFalse(isPreviewable(bad))
        val state = DesktopLayerState(); assertTrue(state.open("p", listOf(exact, excess)))
        assertTrue(state.selectPhysicalIndex(0))
        val valid = LayerPanelState.from(state)
        assertEquals(exact, inputPreviewLayer(valid)); assertEquals(SelectionRequest.NO_OP, planSelectionRequest(valid, 0))
        assertEquals("Layer opacity: 0% · blend: norm", selectedLayerMetadata(valid)[2])
        assertEquals("Transparency channel: present", selectedLayerMetadata(valid)[3])
        assertNull(panelNavigationTarget(true, valid, 1))
        val unavailable = valid.copy(unavailable = true, selecting = true)
        assertEquals(LayerPanelMessage.UNAVAILABLE, layerPanelMessage(true, unavailable))
        assertNull(inputPreviewLayer(unavailable)); assertNull(panelNavigationTarget(true, unavailable, -1))
        assertEquals(SelectionRequest.IGNORE_UNAVAILABLE, planSelectionRequest(unavailable, 0))
        assertEquals("Preview unavailable · no timeline frames", isolatedTimelineCaption(true, unavailable))
        assertTrue(selectedLayerMetadata(unavailable).first().startsWith("Last known PSD record"))
        assertFalse(state.selectPhysicalIndex(Int.MAX_VALUE)); assertEquals(exact, state.selectedLayer)
        state.close(); assertNull(inputPreviewLayer(LayerPanelState.from(state)))
    }

    @Test fun unavailableAndPendingSnapshotsNeverExposeInputOrLiveTimeline() {
        val info = layer(1).copy(width = 4096, height = 4096, hasAlphaChannel = true, opacity = Float.NaN)
        val state = DesktopLayerState(); assertTrue(state.open("p", listOf(info, layer(2))))
        assertTrue(state.selectPhysicalIndex(0)); val panel = LayerPanelState.from(state)
        assertTrue(isPreviewable(info)); assertEquals("Layer opacity: unknown · blend: norm", selectedLayerMetadata(panel)[2])
        assertEquals("Transparency channel: present", selectedLayerMetadata(panel)[3])
        for (blocked in listOf(panel.copy(unavailable = true), panel.copy(unavailable = true, selecting = true))) {
            assertEquals(LayerPanelMessage.UNAVAILABLE, layerPanelMessage(true, blocked))
            assertNull(inputPreviewLayer(blocked)); assertNull(panelNavigationTarget(true, blocked, 1))
            assertEquals(SelectionRequest.IGNORE_UNAVAILABLE, planSelectionRequest(blocked, 1))
            assertEquals("Preview unavailable · no timeline frames", isolatedTimelineCaption(true, blocked))
        }
        val pending = panel.copy(selecting = true)
        assertNull(inputPreviewLayer(pending)); assertNull(panelNavigationTarget(true, pending, 1))
        assertTrue(isolatedTimelineCaption(true, pending).startsWith("Previous preview:"))
        state.close(); assertNull(LayerPanelState.from(state).timelineMarker)
    }

    @Test fun staleMarkersAndBudgetChangesCannotEnableInputDuringTransitions() {
        val first = layer(5).copy(x = Int.MIN_VALUE, y = Int.MAX_VALUE, hasAlphaChannel = true, opacity = Float.NaN)
        val second = layer(6).copy(width = 4096, height = 4096, hasAlphaChannel = false)
        val state = DesktopLayerState(); assertTrue(state.open("p", listOf(first, second)))
        assertTrue(state.selectPhysicalIndex(0)); val snapshot = LayerPanelState.from(state)
        assertEquals("Layer opacity: unknown · blend: norm", selectedLayerMetadata(snapshot)[2])
        assertEquals("Transparency channel: present", selectedLayerMetadata(snapshot)[3])
        assertEquals(1, panelNavigationTarget(true, snapshot, 1))
        val corrupt = listOf(snapshot.copy(timelineMarker = StaticPreviewTimelineMarker(5, "stale")),
            snapshot.copy(layers = listOf(first.copy(width = Int.MAX_VALUE, height = Int.MAX_VALUE), second)))
        for (candidate in corrupt) {
            assertEquals(LayerPanelMessage.INVALID_SELECTION, layerPanelMessage(true, candidate))
            assertNull(inputPreviewLayer(candidate)); assertNull(panelNavigationTarget(true, candidate, 1))
            assertEquals("No selected preview layer · no timeline frames", isolatedTimelineCaption(true, candidate))
            assertEquals(LayerPanelMessage.UNAVAILABLE, layerPanelMessage(true, candidate.copy(unavailable = true)))
            assertNull(inputPreviewLayer(candidate.copy(selecting = true)))
        }
        assertTrue(state.selectPhysicalIndex(1)); val changed = LayerPanelState.from(state)
        assertEquals("Transparency channel: absent", selectedLayerMetadata(changed)[3])
        assertTrue(isolatedTimelineCaption(true, changed).contains("not a frame"))
        state.close(); assertNull(LayerPanelState.from(state).timelineMarker)
    }

    @Test fun snapshotGuardChecksAllPhysicalRecordsAndProperties() {
        val original = listOf(layer(4), layer(9, visible = false).copy(hasAlphaChannel = true))
        fun matches(actual: List<LayerInfo>) = matchesPhysicalLayerSnapshot(original, actual.size) { actual[it] }
        assertTrue(matches(original.toList()))
        assertFalse(matches(original.reversed()))
        assertFalse(matches(original.dropLast(1)))
        assertFalse(matches(listOf(original[0], original[1].copy(isVisible = true))))
        assertFalse(matches(listOf(original[0], original[1].copy(hasAlphaChannel = false))))
        assertFalse(matches(listOf(original[0].copy(x = 2), original[1])))
    }

    @Test fun panelSnapshotCannotBeMutatedThroughItsList() {
        val state = DesktopLayerState()
        assertTrue(state.open("p", listOf(layer(1), layer(2))))
        val panel = LayerPanelState.from(state)
        assertFailsWith<UnsupportedOperationException> { (panel.layers as MutableList).clear() }
        state.close()
        assertEquals(listOf(1, 2), panel.layers.map { it.id })
    }

    @Test fun emptyInvalidAndFailedPanelStatesAreNotReportedAsLoading() {
        val state = DesktopLayerState()
        assertEquals(LayerPanelMessage.NO_PSD, layerPanelMessage(false, LayerPanelState()))
        assertEquals(LayerPanelMessage.LOADING, layerPanelMessage(true, LayerPanelState()))
        assertEquals(LayerPanelMessage.UNAVAILABLE, layerPanelMessage(true, LayerPanelState(unavailable = true)))
        assertTrue(state.open("p", emptyList()))
        val empty = LayerPanelState.from(state, "No preview", unavailable = true)
        assertTrue(empty.loaded)
        assertEquals(LayerPanelMessage.UNAVAILABLE, layerPanelMessage(true, empty))
        assertEquals(LayerPanelMessage.EMPTY, layerPanelMessage(true, empty.copy(unavailable = false)))
        assertNull(adjacentPreviewableIndex(empty.layers, empty.selectedIndex, 1))
        assertTrue(state.open("p", listOf(layer(2, kind = 1))))
        assertEquals(LayerPanelMessage.NO_PREVIEWABLE, layerPanelMessage(true, LayerPanelState.from(state)))
        assertEquals(LayerPanelMessage.UNAVAILABLE, layerPanelMessage(true, LayerPanelState.from(state, "failed", unavailable = true)))
        assertTrue(state.open("p", listOf(layer(3))))
        val ready = LayerPanelState.from(state)
        assertEquals(LayerPanelMessage.READY, layerPanelMessage(true, ready))
        assertEquals(LayerPanelMessage.INVALID_SELECTION, layerPanelMessage(true, ready.copy(selectedIndex = 10)))
        assertTrue(selectedLayerMetadata(ready.copy(selectedIndex = -1)).isEmpty())
        assertEquals(LayerPanelMessage.UNAVAILABLE, layerPanelMessage(true, ready.copy(unavailable = true)))
        assertEquals(LayerPanelMessage.UNAVAILABLE, layerPanelMessage(true, ready.copy(unavailable = true, selectedIndex = 10)))
        assertNull(inputPreviewLayer(ready.copy(unavailable = true)))
        assertEquals("Preview unavailable · no timeline frames", isolatedTimelineCaption(true, ready.copy(unavailable = true)))
        state.close(); assertFalse(LayerPanelState.from(state).loaded)
    }

    @Test fun metadataLabelsDistinguishOpacityFromChannelAndUsePhysicalIndex() {
        val info = layer(70, visible = false).copy(x = -17, y = 29, width = 12, height = 4,
            opacity = 0.5f, hasAlphaChannel = false, isClipped = true, parentId = 8)
        val panel = LayerPanelState(layers = listOf(layer(5), info), selectedIndex = 1, loaded = true,
            timelineMarker = StaticPreviewTimelineMarker(info.id, info.name))
        val lines = selectedLayerMetadata(panel)
        assertEquals("PSD record 1 · hidden", lines[0])
        assertEquals("PSD bounds: -17, 29 · 12 × 4", lines[1])
        assertEquals("Layer opacity: 50% · blend: norm", lines[2])
        assertEquals("Transparency channel: absent", lines[3])
        assertEquals("Clipped: yes · parent ID: 8", lines[4])
        assertTrue(lines.last().contains("not composited"))
        val present = panel.copy(layers = listOf(layer(5), info.copy(hasAlphaChannel = true)))
        assertEquals("Transparency channel: present", selectedLayerMetadata(present)[3])
        assertTrue(selectedLayerMetadata(panel.copy(selectedIndex = null)).isEmpty())
    }

    @Test fun timelineMarkerFollowsOnlyCommittedLayerSelectionAndClearsOnClose() {
        val state = DesktopLayerState()
        assertEquals("No PSD selected · no timeline frames", isolatedTimelineCaption(false, LayerPanelState()))
        assertEquals("Loading preview · no timeline frames", isolatedTimelineCaption(true, LayerPanelState()))
        assertTrue(state.open("p", listOf(layer(42), layer(8, kind = 1), layer(7, visible = false))))
        assertEquals("No selected preview layer · no timeline frames", isolatedTimelineCaption(true, LayerPanelState.from(state)))
        assertTrue(state.selectPhysicalIndex(0))
        val previous = LayerPanelState.from(state)
        assertEquals("Isolated preview: PSD record 0 · layer 42 · static marker 0 (not a frame)", isolatedTimelineCaption(true, previous))
        assertTrue(isolatedTimelineCaption(true, previous.copy(selecting = true)).startsWith("Previous preview:"))
        assertFalse(state.selectPhysicalIndex(500))
        assertEquals(previous.timelineMarker, LayerPanelState.from(state, "failure").timelineMarker)
        assertTrue(state.selectPhysicalIndex(2))
        val current = LayerPanelState.from(state)
        assertEquals(7, current.timelineMarker?.layerId)
        assertEquals(42, previous.timelineMarker?.layerId)
        assertEquals("Isolated preview: PSD record 2 · layer 7 · static marker 0 (not a frame)", isolatedTimelineCaption(true, current))
        assertEquals("Preview unavailable · no timeline frames", isolatedTimelineCaption(true, current.copy(unavailable = true)))
        assertEquals("No selected preview layer · no timeline frames", isolatedTimelineCaption(true, current.copy(selectedIndex = 0)))
        assertEquals("No selected preview layer · no timeline frames", isolatedTimelineCaption(true, current.copy(selectedIndex = 99)))
        assertTrue(state.selectPhysicalIndex(1))
        assertEquals("No selected preview layer · no timeline frames", isolatedTimelineCaption(true, LayerPanelState.from(state)))
        assertTrue(state.selectPhysicalIndex(null))
        assertNull(LayerPanelState.from(state).timelineMarker)
        state.close()
        assertNull(LayerPanelState.from(state).timelineMarker)
    }

    @Test fun selectionPropertiesMarkerAndNavigationShareOneValidatedSnapshot() {
        val state = DesktopLayerState()
        val hidden = layer(7, visible = false).copy(x = -3, opacity = 0.5f, hasAlphaChannel = true)
        assertTrue(state.open("p", listOf(layer(42), layer(8, kind = 1), hidden)))
        assertTrue(state.selectPhysicalIndex(0))
        val first = LayerPanelState.from(state)
        assertEquals(2, panelNavigationTarget(true, first, 1))
        assertNull(panelNavigationTarget(true, first, -1))
        val pending = first.copy(selecting = true)
        assertNull(panelNavigationTarget(true, pending, 1))
        assertTrue(selectedLayerMetadata(pending).first().startsWith("Previous PSD record 0"))
        assertTrue(isolatedTimelineCaption(true, pending).startsWith("Previous preview: PSD record 0"))
        assertTrue(state.selectPhysicalIndex(2))
        val second = LayerPanelState.from(state)
        assertEquals(0, panelNavigationTarget(true, second, -1))
        assertEquals(hidden, selectedLayerRecord(second)?.layer)
        assertEquals("PSD record 2 · hidden", selectedLayerMetadata(second).first())
        assertTrue(isolatedTimelineCaption(true, second).contains("PSD record 2 · layer 7"))
        assertTrue(selectedLayerMetadata(second.copy(unavailable = true)).first().startsWith("Last known PSD record 2"))
        assertNull(panelNavigationTarget(true, second.copy(unavailable = true), -1))
        val corrupt = listOf(second.copy(timelineMarker = null), second.copy(selectedIndex = 0),
            second.copy(timelineMarker = StaticPreviewTimelineMarker(7, "renamed")), second.copy(selectedIndex = null))
        for (invalid in corrupt) {
            assertEquals(LayerPanelMessage.INVALID_SELECTION, layerPanelMessage(true, invalid))
            assertNull(selectedLayerRecord(invalid))
            assertTrue(selectedLayerMetadata(invalid).isEmpty())
            assertEquals("No selected preview layer · no timeline frames", isolatedTimelineCaption(true, invalid))
            assertNull(panelNavigationTarget(true, invalid, -1))
            assertNull(panelNavigationTarget(true, invalid, 1))
        }
        assertTrue(state.selectPhysicalIndex(null))
        val none = LayerPanelState.from(state)
        assertEquals(0, panelNavigationTarget(true, none, 1))
        assertEquals(2, panelNavigationTarget(true, none, -1))
        assertNull(panelNavigationTarget(false, none, 1))
    }

    @Test fun inputAndReselectUseOnlyCommittedConsistentPreview() {
        val state = DesktopLayerState()
        val hidden = layer(7, visible = false).copy(x = -2, hasAlphaChannel = true)
        assertTrue(state.open("p", listOf(layer(42), hidden, layer(9, kind = 1))))
        assertTrue(state.selectPhysicalIndex(1))
        val selected = LayerPanelState.from(state)
        assertEquals(hidden, inputPreviewLayer(selected))
        assertTrue(alreadySelectedPreviewLayer(selected, 1))
        assertFalse(alreadySelectedPreviewLayer(selected, 0))
        for (blocked in listOf(selected.copy(selecting = true), selected.copy(unavailable = true),
            selected.copy(loaded = false), selected.copy(timelineMarker = null), selected.copy(selectedIndex = 0))) {
            assertNull(inputPreviewLayer(blocked))
            assertFalse(alreadySelectedPreviewLayer(blocked, 1))
        }
        assertTrue(state.selectPhysicalIndex(2))
        assertNull(inputPreviewLayer(LayerPanelState.from(state)))
        assertFalse(alreadySelectedPreviewLayer(LayerPanelState.from(state), 2))
        state.close()
        assertNull(inputPreviewLayer(LayerPanelState.from(state)))
    }

    @Test fun selectionRequestsAreSingleFlightAndDoNotReloadTheCommittedLayer() {
        val state = DesktopLayerState()
        assertEquals(SelectionRequest.IGNORE_UNAVAILABLE, planSelectionRequest(LayerPanelState(), 0))
        assertTrue(state.open("p", listOf(layer(42), layer(7), layer(9, kind = 1))))
        assertTrue(state.selectPhysicalIndex(0))
        val selected = LayerPanelState.from(state)
        assertEquals(SelectionRequest.NO_OP, planSelectionRequest(selected, 0))
        assertEquals(SelectionRequest.START, planSelectionRequest(selected, 1))
        assertEquals(SelectionRequest.START, planSelectionRequest(selected, -1))
        assertEquals(SelectionRequest.START, planSelectionRequest(selected, 2))
        for (index in listOf(0, 1, -1)) {
            assertEquals(SelectionRequest.IGNORE_PENDING, planSelectionRequest(selected.copy(selecting = true), index))
            assertEquals(SelectionRequest.IGNORE_UNAVAILABLE, planSelectionRequest(selected.copy(unavailable = true), index))
        }
        assertEquals(SelectionRequest.START, planSelectionRequest(selected.copy(timelineMarker = null), 0))
        state.close()
        assertEquals(SelectionRequest.IGNORE_UNAVAILABLE, planSelectionRequest(LayerPanelState.from(state), 0))
    }

    @Test fun failedRecoverySnapshotRetainsOnlyLastKnownMetadataAndBlocksActions() {
        val state = DesktopLayerState()
        assertTrue(state.open("p", listOf(layer(42), layer(7))))
        assertTrue(state.selectPhysicalIndex(0))
        val failed = failedLayerPanel(state, "Context recovery failed: test")
        assertTrue(failed.unavailable)
        assertFalse(failed.selecting)
        assertEquals(0, failed.selectedIndex)
        assertEquals("Context recovery failed: test", failed.error)
        assertTrue(selectedLayerMetadata(failed).first().startsWith("Last known PSD record 0"))
        assertEquals("Preview unavailable · no timeline frames", isolatedTimelineCaption(true, failed))
        assertNull(inputPreviewLayer(failed))
        assertNull(panelNavigationTarget(true, failed, 1))
        assertEquals(SelectionRequest.IGNORE_UNAVAILABLE, planSelectionRequest(failed, 1))
        state.close()
        assertEquals(2, failed.layers.size)
    }

    @Test fun everyPanelIconIsPinnedAndAvailable() {
        val paths = listOf(EditorIcons.BRUSH, EditorIcons.ERASER, EditorIcons.SAVE, EditorIcons.UNDO,
            EditorIcons.REDO, EditorIcons.LAYERS, EditorIcons.VISIBLE, EditorIcons.HIDDEN, EditorIcons.PLAY, EditorIcons.PAUSE)
        assertEquals(10, paths.toSet().size)
        for (path in paths) assertTrue(javaClass.classLoader.getResource(path) != null, path)
    }
}
