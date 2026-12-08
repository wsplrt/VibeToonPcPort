# Sprint 9 — window chrome, frameless drag and the HSV picker

Manual Windows acceptance of build `609c6a9` found three UX defects: the window buttons drifted
away from the top-right corner, the frameless drag stuttered and crawled, and the HSV picker reset
the chosen hue as soon as the inner saturation/value square was touched. This sprint fixes the root
cause of each one. Renderer, model, export and JNI contracts are untouched.

## 1. Title bar layout and window buttons

`StudioTitleBar` put the document label and a trailing `Spacer` both at `weight(1f)`, so the two
weighted children split the free space and dragged the button cluster toward the middle of the bar.

- The brand/document group is now a single weighted child that fills the space in front of the
  buttons; the label inside it keeps `weight(1f, fill = false)` only so long names ellipsize.
- The minimise / maximise-restore / close cluster is the last child of the bar with a fixed 46 dp
  width per button and no trailing spacer, so it stays flush against the right edge at every window
  width, on every DPI.
- The maximise button draws a restore glyph (two overlapping rectangles) while the window is
  maximised, and the maximise state is read from `Frame.extendedState` instead of a private flag
  that could desynchronise after a Win+Up or a double-click.

## 2. Frameless drag in screen coordinates

The old handler moved the window by `dragAmount` — the pointer delta in *window-local* coordinates,
truncated to whole pixels. Moving the window changed the local coordinate of the same physical
pointer, which fed back into the next delta (stutter), and sub-pixel deltas were rounded to zero
(the window crept, then jumped).

- `onDragStart` records the window's screen location and the absolute pointer position from
  `java.awt.MouseInfo.getPointerInfo().location`.
- Every drag update sets `window.location = draggedWindowLocation(anchorWindow, anchorPointer, pointerNow)`,
  i.e. `start + (now - startPointer)` purely in screen space. No window-local coordinate is read
  during the drag, so the feedback loop is impossible and a one-pixel pointer move moves the window
  one pixel.
- A maximised window is not dragged (`isMaximizedState`), so dragging can never fight the OS
  maximise state.
- The pure helpers `draggedWindowLocation` and `isMaximizedState` are unit-tested
  (`StudioTitleBarTest`): screen-space delta, repeatability from the same anchor, one-pixel moves
  and maximised-state detection.

## 3. HSV picker keeps the chosen hue

Two independent bugs reset the hue:

1. The gesture lambda captured the `color` value from the composition in which `pointerInput` was
   installed. Because the key was only `enabled`, the detector never restarted, so dragging in the
   square applied `copy(saturation, value)` to a *stale* colour — the hue from before the ring click
   (initially 0°, red). The picker now reads the newest colour through `rememberUpdatedState`, so
   each edit copies onto the current state and only touches the fields it owns.
2. The hit test asked "is the pointer outside 0.78·r?" before testing the square, but the square's
   half-width is 0.76·r, so its corners lie outside that radius and were treated as ring drags. The
   hit test now tests the square first (`colorDragModeFor`) and the mode is locked for the whole
   gesture, so pulling the pointer past the square edge clamps the value instead of jumping to a
   hue edit.

Additional rules:

- The ring writes only `hue`, the square writes only `saturation`/`value`; the ARGB colour is always
  derived from the `(hue, saturation, value)` state.
- `StudioColor.withHueFallback(previousHue)` keeps the previous hue whenever a converted RGB colour
  is achromatic (grey, white, black have no hue in HSV). It is applied to the HEX field, the palette
  swatches, the recent colours and the eyedropper, so sampling a grey pixel no longer snaps the ring
  to red.
- The HEX field tracks focus: it mirrors every colour change except while the user is typing, so
  partial input is never rewritten under the cursor.
- Pure math (`colorDragModeFor`, `hueForPoint`, `saturationValueForPoint`) lives in
  `ColorPickerMath.kt` and is unit-tested in `StudioColorTest`: square corners win over the ring,
  endpoints map to 0/1, out-of-bounds drags clamp, and grey samples keep the hue.

## Tests

- `StudioTitleBarTest`: screen-space drag math, repeatability, one-pixel moves, maximised state.
- `StudioColorTest`: hue survives saturation/value edits, achromatic fallback, square/ring hit test,
  coordinate mapping and clamping, HEX parsing with hue fallback.
- Existing model, export, dock and native suites are unchanged.

## Explicit limitations

- Dragging a maximised frameless window does not restore it first (it simply does not move); use the
  restore button or a double-click.
- The picker has no alpha channel and no numeric HSV entry — only HEX and the live RGB label.
- Everything here is verified by unit tests and Windows CI screenshots; real mouse feel, Windows Ink
  pen dragging of the title bar, multi-monitor DPI transitions and physical GPU behaviour still need
  a real Windows PC.

## Local verification performed

- `g++` policy tests (`PaintBackupPolicy`, `PaintUndoBudget`, `PointerPolicy`, `DesktopStrokeSampler`).
- `python3 -m unittest discover -s tools/windows -p "test_*.py"` (15 tests).
- `git diff --check`, brace/paren sweep over the touched Kotlin files; Kotlin compilation is
  verified by the Windows CI `:desktop:test` job.
