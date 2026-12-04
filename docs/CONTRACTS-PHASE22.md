# NoteZero — Phase-22 (increment 28) contract: note ink lasso selection

Frozen. Goal: the note lasso **selects** enclosed ink/shapes, then the owner can recolour or delete
the selection (undoable). Standalone studio lasso-delete behaviour must remain unchanged.

## Model (`ui/sketch/SketchEditorState.kt`)

Add transient selection state (not persisted, not in SketchDocument/payload):
- `selectedStrokes: Set<Int>`, `selectedShapes: Set<Int>` (indices into the document).
- `hasSelection`, `selectionCount`.
- `selectLasso(polygon: List<SketchPoint>): SketchEditorState` — uses
  `SketchGeometry.lassoSelectsStroke/lassoSelectsShape`; replaces selection; no history entry.
- `clearSelection(): SketchEditorState`.
- `deleteSelection(): SketchEditorState` — removes selected strokes/shapes, pushes one undo entry,
  clears selection.
- `recolorSelection(ink: SketchInk, width: SketchWidth): SketchEditorState` — recolours selected
  strokes/shapes, pushes one undo entry, clears selection (documented).
- Any document mutation/history step/load must clear selection to avoid stale indices (`push`,
  undo, redo, loaded, addStroke/addShape/erase/lasso/clearContent).
- Studio `lasso()` remains delete; studio UI/tests unchanged.

## Editor integration (`ui/editor/EditorViewModel.kt`, `NoteEditorScreen.kt`, `NoteInkOverlay.kt`)

- Lasso gesture in note Draw calls a new `viewModel.selectInkLasso(polygon)` instead of
  `lassoInk` (delete).
- Selection is drawn as a visible accent bounding box around selected strokes/shapes.
- Selection actions row visible when `state.ink.hasSelection`:
  - `editor_ink_selection_count` text (`%1$d selected`),
  - `editor_ink_recolor_selection` applies current palette ink + width,
  - `editor_ink_delete_selection` deletes,
  - `editor_ink_deselect`.
- Lasso hint updated (`editor_ink_selection_hint`); other tools unchanged.
- Undo after delete/recolour restores the previous document; selection is transient.
- No new permission/dependency/payload; no logging.

## Tests

- JVM `NoteInkTest`/new model tests: lasso selects without deleting; multiple/no-match; delete;
  recolour; undo/redo; selection cleared by new stroke/erase/undo/load.
- Robolectric `NoteInkEditorTest`: lasso gesture shows count/actions, delete removes, undo restores,
  recolour applies current ink, deselect clears actions; existing tests updated.
- Studio lasso-delete tests stay green.
- `assembleDebug`/tests; report counts/deviation/device-QA list.

## Non-goals

Move/drag/duplicate selection, resize/handles, cross-page selection, lasso in preview.
