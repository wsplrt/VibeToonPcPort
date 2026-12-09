# Sprint 10 — studio workflow, timeline, layer hierarchy and rendering

This change set expands the editor shell around the existing project/session model. It keeps the
native window title (`VibeToon Windows renderer preview`), `SunAwtFrame`, native stderr marker
`VT/Native: decode layer`, and JNI `LayerInfo` descriptors stable.

## Color, tools and keyboard input

- The color selector keeps its hue ring outside the saturation/value square and now offers editable
  RGB, HSV, and HEX channels sized for readable values. Focused fields retain their draft while
  external color changes update unfocused fields; RGB edits to gray retain the previous hue.
- Tool buttons use a consistent vector glyph size and readable captions. The brush outline follows
  brush diameter and canvas zoom over the canvas only; ordinary UI cursors remain in docks and
  menus. Playback blocks new strokes until paused.
- Main-window shortcuts remain routed through the existing handler, while text-field focus prevents
  shortcuts from consuming typed input. Menu entries expose shortcut hints.

## Timeline and layers

- Timeline thumbnails are rasterized from real cel pixels, cached by cel-buffer identity, and bounded
  by entry/pixel budgets. Blank cels show the checkerboard rather than synthetic colored placeholders.
  Timeline actions sit above the tracks, frame rate is selected through one 1–60 FPS dropdown with
  presets, and export choices remain in the File menu.
- Layer rows support explicit before/after/inside drop targets, grouping selected layers, moving a
  child out, collapsing groups, visibility, effective ancestor opacity, and lock state. Drag/drop and
  effective-visibility/opacity rules are model-tested.
- Group blend/pass-through composition is **not** fully implemented: the existing pass-through badge
  is informational, not a promise of isolated group compositing. Group opacity/visibility/lock
  propagate through the ancestor hierarchy.

## PSD, onion skin, loading and window behavior

- Large PSD logical canvases are no longer arbitrarily reduced to the selected layer at the former
  4096-pixel composite cutoff. Individual texture limits and memory budgets still apply; extremely
  large documents may omit layers that cannot be uploaded. CPU frame export remains limited to
  4096 pixels per side and its configured pixel budget.
- Onion images use the same project-canvas/camera coordinate transform as the artwork, publish
  previous/next frames as a coherent pair, and are hidden during playback and isolated-layer view.
  Playback frame advances are coalesced and avoid re-uploading unchanged cel buffers.
- Startup and project opening display a branded progress state; the start screen and actions use
  Project/File wording. The optional isolated-layer tab reuses the same model, renderer, undo history,
  and project export; exports continue to include the full project.
- Frameless windows have resize handles on edges/corners and screen-space bounds math. Geometry
  helpers have unit tests; actual Windows mouse/DPI feel still requires manual desktop verification.

## Validation

- `:domain:test` and `:desktop:test` cover the JVM/model/UI math, including the new color-channel,
  thumbnail, layer-drop, PSD-canvas, and window-resize tests.
- Windows-native CMake/JNI/Direct3D 11 builds, JNI descriptor checks, portable package manifest/export
  checks, GPU rendering, pen input, multi-monitor DPI, and visual acceptance are verified separately
  by the Windows workflow and/or a real Windows desktop run; local results are recorded with the
  release build report.
- Packaging regenerates `SHA256SUMS.txt` from the final portable folder, including the updated
  runtime notes. A manifest regression test checks those shipped notes and rejects modified bytes.
  No generated fixtures, native build trees, or portable archives are committed.
