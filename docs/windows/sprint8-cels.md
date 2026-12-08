# Sprint 8 — per-layer cels, real layer ops, opacity, onion skin

This sprint closes the five items sprint 7 left open in
[`sprint7-shell.md`](sprint7-shell.md#explicit-limitations). The desktop shell, the native
renderer contract (`LayerInfo` JNI descriptors, window title, `VT/Native` stderr markers) and the
portable export exit codes are unchanged.

## 1. Per-layer cels with real exposure

- `EditableSessionModel.FrameCell` now stores, per layer, a cel buffer plus a `celLengths` exposure
  and a `celArt` flag. A layer holds a drawing only on the frames where that cel is exposed; other
  tracks are independent.
- `celStartIndex(layerId, frame)` resolves the cel covering a frame; `celLength` is clamped to the
  gap before the layer's next cel (`clampCelLengths`), so exposures never overlap and a frame always
  resolves to exactly one drawing.
- Compositing (`buildSceneSpec`, `renderExportFrame`), stroke recording and PNG/ZIP/GIF/MOV export
  all read the cel that covers the frame, so a held drawing is exported on every frame it covers
  while untouched tracks stay empty.
- Cel operations, all undoable through the timeline history: `addCel` (new empty drawing),
  `duplicateCel` (insert a frame holding a copy), `extendCel` (hold one more frame, never past the
  next cel) and `deleteCel`. Frame operations (`addBlankFrame`, `duplicateActiveFrame`,
  `deleteActiveFrame`) keep working and now create blank cels instead of copying every layer.
- `TimelineSnapshot.cels` exposes `CelSpan(layerId, start, length, hasArt)` per layer; the timeline
  dock draws a checkerboard thumb on the cel start and a hold bar on the frames it covers.

## 2. Add Layer / Add Group / Delete with hierarchy and history

- `addLayer` inserts a raster layer above the selection (inside the selected folder when there is
  one); `addGroup` inserts an empty folder; `groupSelectedLayer` wraps the selected layer in a new
  folder and keeps it selected.
- `deleteLayer` removes the selected layer and its folder descendants.
- All three are recorded as `EditAction.LayerStructure(beforeEntries, afterEntries, …)`. Removed
  pixels are parked in a `DetachedLayer` (base + cels + exposure) and re-attached on undo, so
  undo/redo restores drawings, not just rows. Detached bytes are counted in `workingBytesUsed()` and
  released when history evicts the entry.
- Selection always lands on a drawable layer; folders refuse selection and are hidden from the
  timeline tracks. The Layers dock `+`, `Group`, `Grp Sel`, `Del` chips and the Layer menu drive
  these operations.

## 3. Editable layer opacity

- `setLayerOpacity(index, 0..1)` is undoable (`EditAction.LayerOpacity`), reflected in
  `LayerInfo.opacity` (the field already existed, no descriptor change), composed by
  `buildSceneSpec` for the GL preview and applied by `renderExportFrame` for every export format.
- The Layers dock opacity slider is live and drives the selected layer.

## 4. Onion skin

- `OnionSkin.kt` tints a rendered neighbouring frame (`tintOnionFrame`, premultiplied ARGB) and
  `RendererPreview` composites the previous frame (warm red) and next frame (steel blue) over the
  live frame with 38 % alpha. The overlay is display-only: it never edits pixels and never enters an
  export.
- Reference frames come from `onionReferenceFrames()` (previous + next inside the timeline), cached
  per model revision and rebuilt on stroke commits, cel/layer edits, undo/redo and frame changes.
  Canvases above 4 Mpx skip the overlay (`onionFrameFits`) instead of allocating two extra frames.
- The timeline `Onion` chip and the Animation menu toggle it.

## 5. Pass-through badge without touching `LayerInfo`

- Pass-through folders are detected in native (feature bit `16`) and passed to the session through
  the `passThroughLayers` constructor argument, then to the panel as
  `LayerPanelState.passThrough`.
- The Layers dock shows a `PT` badge and a `· pass-through` caption for those rows. The `LayerInfo`
  JNI constructor descriptor `(ILjava/lang/String;IIIIFZIILjava/lang/String;ZZ)V` stays frozen and
  is still asserted by the CI `javap` step.

## Follow-up

Manual Windows acceptance of build `609c6a9` reported window-chrome and HSV-picker defects; they
are fixed in [`sprint9-ui-fixes.md`](sprint9-ui-fixes.md).

## Tests

- `EditableCelsTest`: independent cels per layer, holds across frames, cel add/duplicate/delete,
  layer add/group/delete undo-redo, drawable-selection rules, opacity composition + undo and the
  pass-through flag.
- `OnionSkinTest`: tint strength/alpha, transparent pixels, size guard and the reference-frame window.
- Existing `EditableSessionModelTest` (budgets, timeline history, blend/clip export) and
  `StudioShellTest` remain unchanged and green.

## Explicit limitations

- Cels still live on a shared frame list: every frame stores the cels exposed on it, so a "hold" is
  an exposure length rather than a sparse exposure sheet with keyframe interpolation.
- Onion skin is limited to one previous and one next frame, previous-only/next-only ranges are not
  configurable, and it is skipped above 4 Mpx canvases.
- Layer groups are visual/organisational: they do not yet apply group-level opacity, blending or
  pass-through compositing to their children (the badge reports what the PSD reader saw; the GL
  scene is still a flat list).
- Layer merging, masks and per-layer blend-mode editing are not implemented.
- Everything above is verified by unit tests and Windows CI; real Windows Ink stylus behaviour,
  physical GPU drivers, per-monitor DPI scaling and playback of exported MOV files in external
  players still need a real Windows PC.

## Local verification performed

- `g++` policy tests: `PaintBackupPolicy`, `PaintUndoBudget`, `PointerPolicy`, `DesktopStrokeSampler`.
- `python3 -m unittest discover -s tools/windows -p "test_*.py"` (15 tests).
- `git diff --check`, brace/paren balance sweep and a manual review pass over every touched Kotlin
  file; no local JDK/Compose toolchain exists in this environment, so compilation is verified by the
  Windows CI `:desktop:test` job.
