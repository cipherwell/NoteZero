# NoteZero — Phase-23 (increment 29) contract: move/duplicate note ink selection

Frozen. Extend the Phase-22 lasso selection:
- **Drag selected ink** to move it.
- **Duplicate** selected ink.
Both single undoable steps; selection remains transient; studio unchanged.

## Model (`ui/sketch/SketchEditorState.kt`)

- `moveSelection(dx: Float, dy: Float): SketchEditorState`:
  - Translate every selected stroke point and shape start/end by (dx,dy), clamped with
    `SketchGeometry.clamp` (page bounds 0..1); push one undo entry; keep the same selection
    indices (re-apply selection after push if push clears it).
  - No-op if no selection or delta is zero.
- `duplicateSelection(offsetX: Float = 0.02f, offsetY: Float = 0.02f): SketchEditorState`:
  - Copy selected strokes/shapes with the offset (clamped), append to the document; push one
    undo entry; select the copies (new indices); no-op if no selection.
- Both transient selection only; no payload/file changes.

## Editor/UI (`NoteEditorScreen`, `NoteInkOverlay`, `EditorViewModel`)

- `EditorViewModel.moveInkSelection(dx,dy)` and `duplicateInkSelection()`.
- Overlay:
  - when a selection exists and the Lasso tool is active, a **one-finger drag starting inside the
    selection bounding box** moves it instead of starting a new lasso;
  - live preview translates the selected ink while dragging; on release call
    `onMoveSelection(dx,dy)` once (single undo);
  - drawing/empty-space drags still lasso-select;
  - use the existing accent box around the moved preview.
- Selection action row gains **Duplicate** (`editor_ink_duplicate_selection`) beside Recolour/
  Delete/Deselect; update hint text (`editor_ink_selection_hint` pre-updated).
- No new permissions/deps/payload; selection/move are transient and never autosaved.

## Tests

- Model: move translates/clamps/preserves selection/one undo; duplicate appends/selects copies/
  undo; no-op cases; undo/redo.
- Robolectric: lasso-select then drag inside box moves (stored document changed once); drag
  outside box starts a new lasso/sets selection; duplicate button adds copies; undo restores.
- Existing lasso/editor/studio tests green.
- `assembleDebug`/tests; report counts/deviations/device-QA list.

## Non-goals

Resize/rotate handles, multi-select across pages, drag-to-duplicate, selection persistence.
