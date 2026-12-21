# Qt Studio shell

The Qt desktop shell is separated from the canvas/DXGI path: `StudioShell` owns the shared dark
style and versioned `QMainWindow` geometry/dock-state persistence; `MainWindow` assembles menus,
toolbars, docks and the settings row. No shell helper calls into `CanvasPipeline`, DXGI, or HWND
lifecycle code. Dock object names and state version `1` are persisted by `QSettings` under the
`VibeToon/Studio` application scope. Brush settings are stored independently as the existing
`BrushPreset` XML plus the selected tool. The shell persistence regression test verifies dock
area/visibility restoration; the preset XML test verifies Smudge and smoothing settings round-trip.

## Icons and provenance

The shell bundles only the following upstream Breeze icons as Qt resources under `:/breeze/`:
`blur.svg`, `color-picker.svg`, `document-open.svg`, `document-save.svg`, `draw-brush.svg`,
`draw-eraser.svg`, `edit-redo.svg`, `edit-select.svg`, `edit-select-lasso.svg`, `edit-undo.svg`, `tool_flood_fill.svg`,
`transform-move.svg`, `zoom-in.svg`, and `zoom-out.svg`. They are from KDE's `breeze-icons` repository,
pinned at commit `0bb831cc06393ccf43a5428df2d8a7b491569e82`; upstream is
<https://github.com/KDE/breeze-icons>. License metadata identifies LGPL-2.1; the full license text is
in `qt/licenses/BREEZE-LICENSE-LGPL-2.1.txt`, and exact upstream source paths are in
`qt/resources/breeze/ATTRIBUTION.txt`. Resource aliases are normalized in `qt/resources/icons.qrc`.

No Krita source artwork, UI assets, or Breeze assets from an unpinned source are represented as
Krita resources. The Krita-like studio arrangement is Qt UI code rather than a copy of Krita's
licensed application shell. Qt `.qrc` registration is built into `vibetoon-qt` using AUTORCC.
