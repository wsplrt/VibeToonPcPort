# Sprint 7 — neutral-graphite studio shell (desktop)

This sprint replaces the placeholder Compose toolbar/panel layout of the Windows preview with the
approved studio shell: a frameless graphite workspace, a start screen, a Krita-style tool dock and a
multi-layer cel timeline. Nothing here is a claim of finished animation authoring; the limitations
below are part of the change.

## What changed

- **Neutral dark-graphite theme** (`theme/StudioTheme.kt`): `#282828` window, `#313131`/`#383838`
  panels, `#1E1E1E` sunken lists, `#4A6984` steel-blue sliders/selection and `#6CB4C8` active cel.
  The vendored Catppuccin `.colors` file and `KdeColors` parsing stay untouched (their pinned
  SHA-256 test still passes); the AWT preview surface now paints graphite instead of a tinted window.
- **Frameless custom title bar** with the application icon, document label, vector minimise/
  maximise/close buttons, drag-to-move and double-click maximise. The AWT window keeps the exact
  title `VibeToon Windows renderer preview` and the `SunAwtFrame` class so the CI capture script and
  the stderr `VT/Native: decode layer` marker continue to work.
- **Start screen** (`StartScreen.kt`) shown only for an interactive launch without `--psd`
  (`!smoke && !triangle && initialPsdPath == null`): New/Open columns plus a recent-image grid with
  checkerboard thumbnails and a `Clear` link. Recents persist in `~/.vibetoon/recent-projects.tsv`
  (TSV, base64 PNG thumbnails, newest first, capped at 12).
- **New Project modal**: presets, name/width/height fields, FPS chips, transparent background and
  clamped validation (16…4096 px, ≤16 Mpx, 1…60 fps).
- **Menu bar** (File/Edit/View/Layer/Animation/Help) with shortcuts on every action, replacing the
  standalone "New canvas" button; plus a tool-options bar with steel-blue `Opacity`/`Size` sliders.
- **Left tool dock**: six-tool vector grid (Brush, Marker, Eraser, Eyedropper, Pan, Zoom), the
  Krita-inspired Default palette, an HSV ring + SV square advanced colour selector, HEX/RGB entry,
  recent colours and brush size/opacity/smoothing/alpha-lock/stabilizer controls.
- **Right docks**: `Layers` (flattened PSD tree with folder expand/collapse, indentation, physical
  record indices, visibility toggles, drag-to-reorder and ordering buttons) and `Tool Options`.
- **Bottom timeline**: scene header, transport, onion/loop toggles, FPS presets, frame ruler,
  one track per layer with checkerboard cel thumbs, cyan active cel/ruler pill, and
  `+`/`Add Drawing`/`Duplicate`/`Extend`/`Delete Cel`/Undo/Redo plus PNG/ZIP/GIF/MOV export.
- **Camera and input**: the renderer camera (zoom/pan/rotation/flip) is now mirrored by the desktop
  coordinate mapping (`previewCameraLayerPoint`), so painting stays accurate after zooming or
  panning; the eyedropper samples the rendered pixel; brush colour, opacity and alpha lock are
  pushed to the native `paintBegin` path instead of a hard-coded red.
- **Window sizing**: the frameless studio window defaults to 1280x820 dp but is clamped to the AWT
  desktop work area at startup, so 1024x768 CI runners and small laptops still show the whole
  window instead of pushing the canvas or the timeline off-screen.
- **Forward-only stabilizer** (`StrokeStabilizer.kt`): an EMA applied to incoming stroke samples
  only. Committed stamps are never re-filtered or rewritten. It is off by default.

## Explicit limitations

- ~~Frames are global in the working model.~~ Superseded by
  [`sprint8-cels.md`](sprint8-cels.md): layers now own cels with their own exposure, and holds are
  drawn as hold bars.
- ~~Onion skin and layer opacity are UI toggles only.~~ Superseded by sprint 8: the onion overlay is
  composited from the neighbouring frames and per-layer opacity is editable and undoable.
- ~~`Add Layer`, `Add Group` and `Delete` are visible but disabled.~~ Superseded by sprint 8: layer
  creation, grouping and deletion are real operations with pixel-preserving undo.
- ~~Pass-through is not surfaced as a badge.~~ Superseded by sprint 8: the Layers dock shows a `PT`
  badge, still without any `LayerInfo` field.
- Recents and thumbnails are a convenience cache with no privacy guarantees beyond staying in the
  user's home directory; they are never uploaded.

## Local verification performed

- `g++` policy tests: `PaintBackupPolicy`, `PaintUndoBudget`, `PointerPolicy`, `DesktopStrokeSampler`.
- `python3 -m unittest discover -s tools/windows -p "test_*.py"` (15 tests).
- `git diff --check`, plus a manual review pass over every new Compose file (no local JDK/Compose
  toolchain is available in this environment, so Kotlin compilation is verified by Windows CI).

## CI verification

Sprint 1 Windows build run `47894211935` (commit `9e8acd1`) is green end to end, including the
screenshot capture step that the earlier run could not complete: policy binaries,
PSD fixtures and `run_compare.py`, JNI smokes, `:desktop:assemble`, `:domain:test`, `:desktop:test`
(including the new `StudioShellTest`), the `LayerInfo` `javap` descriptor check, the triangle /
renderer / PSD compose smokes, `flatPsdPreviewSmoke` and the portable packaging plus export smokes.
The screenshot step writes `prototype-ui-screenshot-unverified` on the 1024x768 virtual desktop and
stays a best-effort artifact rather than a pass/fail gate; sprint 8 work is documented in
[`sprint8-cels.md`](sprint8-cels.md).
