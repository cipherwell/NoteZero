# NoteZero — Phase-24 (increment 30) contract: resize/rotate ink selection

Frozen. Extend the lasso selection with visible **corner scale handles** and a **rotate handle**,
with live preview and one undo step per gesture. Studio unchanged; selection stays transient.

## Model (`ui/sketch/SketchEditorState.kt`)

- `scaleSelection(factor: Float): SketchEditorState` — scale selected strokes/shapes around the
  selection bounds centre by `factor` (clamped to sane range, e.g. 0.25..4), clamp points/shapes
  to page 0..1, push one undo, preserve selection indices. No-op for no selection, factor≈1,
  non-finite.
- `rotateSelection(degrees: Float): SketchEditorState` — rotate selected strokes/shapes around the
  selection bounds centre, clamp, push one undo, preserve selection. No-op for no selection/0°.
- Shape rotation: rotate start/end points (axis-aligned shapes stay representable as endpoints;
  document limitation).
- Bounds helpers for selection can be reused/added pure functions.

## UI (`NoteInkOverlay.kt`, `NoteEditorScreen.kt`, `EditorViewModel.kt`)

- When selection exists (Lasso tool), draw **four corner handles** at the selection box corners
  and one **rotate handle** above the box, with accent token; handles sized for touch.
- Gesture priority for one-finger down:
  1. inside a corner handle → scale gesture (drag distance from centre maps factor; live preview),
  2. inside rotate handle → rotate gesture (angle from centre; live preview),
  3. inside selection box → move (existing),
  4. otherwise → new lasso.
- Two-finger navigation cancels a pending transform like move.
- Preview transforms selected ink and the box; commit one `onScaleSelection(factor)` /
  `onRotateSelection(degrees)` on release; no-op zero gesture.
- EditorViewModel `scaleInkSelection(factor)` / `rotateInkSelection(degrees)`.
- No new strings required (canvas semantics stay). No persistence/payload/file change.

## Tests

- Model: scale/rotate transforms only selected ink, preserves selection, one undo, clamps, no-ops,
  undo/redo.
- Robolectric: after lasso, drag corner handle changes stored document (one undo); drag rotate
  handle rotates; drags outside handles still move/lasso.
- Existing editor/selection/studio tests green.
- Verify compile/tests/assemble; report counts/deviations/device-QA list.

## Non-goals

Non-uniform 2-axis scaling, snapping, multi-select across notes/pages, persisted selection.
