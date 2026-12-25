# Qt Studio shell layout

The shell follows a Krita-style workspace organization while keeping the DXGI canvas and
`CanvasPipeline` out of the shell helpers:

- Top: application menu, compact main toolbar, then a `Tool Options` toolbar for size, opacity,
  flow, blend mode, smoothing and Smudge controls.
- Left: narrow icon-only Toolbox with accessible names/tooltips.
- Center: the existing DXGI canvas host.
- Right: tabified `Layers`, `Brushes / presets`, `Colors / palette`, and `Tool Settings` docks.
  Detailed brush settings remain inside a resizable scroll area; horizontal scrolling is enabled
  when a narrow dock cannot fit the full settings grid.
- Bottom: a compact, movable/floatable/closable Timeline dock.
- Diagnostics are an opt-in dock, hidden by default. The normal status bar contains only zoom,
  active layer, frame and tile count.

`StudioShell` owns the dark shell styling and versioned `QMainWindow` state helpers. The
`MainWindow` is the composition root for menus, tools, docks and model wiring; the shell contains
no renderer lifecycle calls. Dock and toolbar object names are stable. Layout version `2` is stored
in `QSettings`; when an older/missing version is detected, the previous geometry and dock state are
removed before defaults are restored. Brush settings continue to persist as `BrushPreset` XML.

## Icons and provenance

The shell bundles Breeze icon SVGs as Qt resources under `:/breeze/`. They are from KDE's
`breeze-icons` repository, pinned at commit `0bb831cc06393ccf43a5428df2d8a7b491569e82`; upstream is
<https://github.com/KDE/breeze-icons>. License metadata identifies LGPL-2.1; the full license text is
in `qt/licenses/BREEZE-LICENSE-LGPL-2.1.txt`, and exact upstream paths are in
`qt/resources/breeze/ATTRIBUTION.txt`. Resource aliases are normalized in `qt/resources/icons.qrc`.
No Krita source artwork, UI assets or application-shell code is presented as bundled Krita content.
