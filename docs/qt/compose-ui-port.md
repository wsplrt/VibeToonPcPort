# Compose Studio UI parity in the Qt port

This note tracks the Compose desktop shell as the visual/interaction reference for Qt. It is not a claim of complete screen parity.

## Source inventory copied to Qt

| Compose source | Qt destination / use | Result |
|---|---|---|
| `compose/desktop/src/main/resources/assets/tabler/*.svg` (15 SVGs) | `qt/resources/tabler/`, `:/tabler/` | Exact-byte copies; manifest and validation test are in `qt/resources/compose-icon-manifest.txt` and `qt/tests/compose_resources_test.py`. SVG vector elements are retained, not rasterized. |
| `compose/desktop/src/main/resources/assets/tabler/LICENSE` | `qt/licenses/TABLER-LICENSE-MIT.txt` | Preserved |
| `compose/desktop/src/main/resources/icons/vibetoon_icon.png` | `qt/resources/icons/vibetoon_icon.png`, `:/icons/vibetoon_icon.png` | QApplication and QMainWindow icon |
| `compose/desktop/src/main/resources/icons/vibetoon_icon.ico` | `qt/resources/icons/vibetoon_icon.ico`, Windows `.rc` | Executable resource icon |
| Compose `StudioPalette` in `StudioTheme.kt` | `qt/resources/themes/compose-studio.qss` | Graphite palette and common control states; loaded by QApplication |
| Catppuccin `.colors` scheme/license | Not a shell theme target | Compose documents this as the native AWT preview's tinted scheme; its Studio shell deliberately uses neutral graphite. Qt shell follows graphite, not Catppuccin. |

The Tabler icons currently replacing applicable Breeze assets are Brush, Smudge, Marker (brush glyph), Eraser, Color sampler, Save, Undo, and Redo. Open, zoom, selection, pan, and fill do not have direct matches in the 15-icon Compose desktop set; those remain represented by existing Qt actions (some still use the separately licensed Breeze set). No Compose artwork/icon is substituted with a guessed glyph.

## UI and functional scope

The Qt application keeps its native canvas host, project I/O, and timeline/model while reorganizing the editor shell around a three-column tool grid and a scrollable left Toolbox containing color, brush, fill, layer-opacity, alpha-lock, and stabilizer controls. The top row now follows Compose's Undo/Redo/Save, brush menu, opacity and size order. Timeline selection supports contiguous multi-frame ranges and synchronizes the playhead/canvas; active-cel add, duplicate, extend, shorten, and delete operations are available directly in the timeline transport. These are incremental similarities, not a claim of Compose-level visual or behavioral parity. The D3D/native child HWND path is unchanged. `QSettings` layout version is now 5; old geometry/dock state is discarded on mismatch.

### Compose-to-Qt audit (current, not a parity sign-off)

| Compose surface / behavior | Qt state after this pass | Remaining mismatch |
|---|---|---|
| Start/recent route; new/open project and image | In-window welcome route in the central stack; New/Open/Open Image actions, recent project list, Clear, Settings, Shortcuts, About, and Continue restore prior dock visibility | Recent rows and branding still differ from Compose's cards; recent list lacks project thumbnails and metadata |
| Custom titlebar, menu row, compact options row | Frameless draggable title row fixed at 38 dp with 46 dp minimize/maximize/close controls, 30 dp menu row, 1 dp separator, 48 dp options row, and 24 dp status row | Geometry and control widths follow Compose; typography, icon rendering, hover states, and cross-platform native resize behavior still need runtime verification |
| Brush menu, size/opacity quick sliders, undo/redo/save | Compact Qt options row with Undo/Redo/Save, brush preset selector, and numeric size/opacity sliders | Different control ordering/interaction; no Compose chip/menu visuals |
| Toolbox and advanced color selector | Compose-ordered six primary tools, extra Qt tools below, 40 curated swatches, interactive HSV hue-ring/SV-square picker, recent colors and RGB/HSV/alpha/hex inputs; alpha lock and stabilizer toggles | Tool glyphs use Qt resources rather than Compose vector paths; picker hue direction, edge behavior, and achromatic hue retention still need runtime verification |
| Brush preset lab | Built-in presets plus persistent named presets and XML import/export | Brush-setting undo/redo is available in the preset dock and Edit menu, but there is no QR PNG/text codec or Compose-compatible metadata schema/editing surface |
| Grouped layers, isolation, lock, rename, reorder, opacity | Hierarchical group/folder nodes with nested tree, sibling grouping/ungrouping, drag/drop reparent/reorder, context-menu reparent, inherited visibility/lock/opacity, isolated group compositing, structure undo/redo, and `.vtp` parent/group persistence | Group deletion with populated descendants still resets history; some folder property edits and drag/drop visuals differ from Compose |
| Timeline transport, FPS, loop, onion skin, frame edits | Model-backed exposure table with layer-tree-aligned nested rows, group range bars draggable to shift every descendant track atomically, merged 54×44 cel spans, full-span checkerboard thumbnails, duration labels, edge handles, live resize overlay, undoable edge drag-resize, and right-edge auto-ripple of following cels | Thumbnail source framing/resampling and ripple-neighbor preview are not yet Compose-identical; group bars shift as a unit but do not expose independent edge-resize handles (Compose also uses whole-range dragging) |
| Status bar and canvas surface | Zoom/layer/frame/tile status plus native canvas | Different labels and layout; no pixel-perfect Compose canvas backdrop/status interaction |
| Settings, shortcuts, About | Settings information dialog; shortcut editor, reset and shared-profile persistence; About | Compose pressure-response controls and settings layout are not ported; Qt's editor assigns one binding per action while Compose supports multiple alternative bindings |
| File/export | `.vtp`, flattened image/PSD read, PNG sequence and ffmpeg export | PSD is flattened; ZIP/MOV option parity, tool metadata and Compose import/export details differ |

The rendering and model capabilities are audited separately from UI parity; a similar menu or control is not proof that both implementations behave identically.

Compose's full UI is larger than a skin. Qt now has an in-window welcome/recent-project route, persistent named brush presets with XML import/export, single-chord shortcut remapping/reset, FPS and loop controls, timeline operation menu actions, and editable layer names reflected in the timeline. These are parity work, but they are not a 1:1 reproduction. Still missing or materially different: runtime-verified cross-platform behavior of the custom titlebar and resize hit-testing; pressure-response settings and multi-binding shortcut editing; compact/QR preset import-export and Compose-compatible metadata format; runtime-validated HSV picker behavior; undoable deletion of populated layer subtrees and some group property workflows; Compose-identical cel thumbnail source framing and pushed-neighbor live previews; camera rotate/flip controls and several settings/about interactions. PSD import in Qt remains a flattened raster path. No equivalence is claimed for these remaining items. The model/rendering requirements (Off/Basic/Stabilizer/Weighted, direct Off path and tail reset, Smudge tile/dirty-rect/history, `.vtp`, ffmpeg export and timeline model) are separate and have not been re-certified in this pass.

## Verification status

- Automated resource manifest check: **passed locally** (15/15 source SVGs, byte equality, valid SVG XML, qrc membership, PNG/ICO signatures, license presence).
- Runtime `QIcon` smoke test: added to CTest for all 15 SVG keys and the app PNG; HSV picker math and alpha-lock behavior tests are also added; **none could be run locally** because this environment has no Qt SDK/CMake.
- `git diff --check`: **passed locally**.
- Windows build/CTest/package smoke, visual screenshots, DPR 1.0/1.5, dock resize, real pen/Smudge tile growth, and window/taskbar/exe icon: **not verified in this work**. There are no new screenshots to claim as evidence.

## Visual review checklist (still required on Windows)

- Clean Qt profile beside Compose; compare home/editor chrome, upper toolbar and brush parameters.
- Off, Stabilizer and Smudge controls; toolbox and layer state; timeline/status.
- Resize docks and inspect at DPR 1.0 and 1.5; confirm native canvas remains correctly sized and interactive.
- Draw and Smudge, confirm tile growth and undo/redo; inspect window, taskbar and packaged executable icons.
