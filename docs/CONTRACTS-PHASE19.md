# NoteZero — Phase-19 (increment 20) contract: note-first pivot

Frozen for increment 20. Product direction: **Notability-style note-first app** — typed notes
with an encrypted vector ink layer directly on the note, not a flattened PNG attachment.
Research summary and roadmap live in `docs/NOTABILITY-PIVOT.md` (Lead writes it).

## Goal A — remove standalone creation entry points

The UI must no longer offer creating a **blank PDF** or a **drawing**:

- Notes "+" create sheet: only **Note** and **Code**; remove `create_drawing` and `create_pdf`
  options/params (`onCreateDrawing`, `onCreatePdf`), and update call sites/tests.
- Library: remove the "New drawing" menu entry (`library_new_sketch`) and the Drawings-shelf FAB
  (`library_new_sketch_fab`) and their call paths. Existing drawings/PDFs remain viewable
  (legacy content); importing PDFs/e-books stays.
- Note editor: remove the attachment-strip **"Draw"** entry and `DrawingCanvasScreen` PNG flow,
  including `startDrawing`/`onStartDrawingConsumed` and `openDrawingOnStart` plumbing. Existing
  drawing attachment chips remain viewable. No app code creates a PNG drawing overlay anymore.
- Keep `ItemKind.PDF_FILE`/`SKETCH_FILE`, blank-PDF/vector-sketch model code and existing
  documents working read/export for legacy items; only the **creation options** disappear.
- Update affected tests/tags/E2E; no new strings required for removal (old strings may remain
  unused; do not delete translations).

## Goal B — encrypted vector ink directly on notes

### Storage (no new file, no PNG)
- Reuse the existing repository-owned **`Item.sketch`** field (`ItemCodec` payload v6) as the
  note's encrypted vector ink layer. No schema/payload bump is needed. Add repository/re-model
  doc comments clarifying: for `ItemKind.NOTE` it is the note ink overlay; for
  `ItemKind.SKETCH_FILE` it stays the standalone sketch document.
- Persist through the existing `NoteRepository.saveSketch(itemId, sketch)`; it already works for
  any item and `saveItem` preserves the stored sketch. Backup v2 already includes it.
  Ink is content: encrypted inside the note envelope, never a plaintext row/file/cache.
- Empty ink clears to `null`. On lock/session clear, discard in-memory ink state. Existing notes
  decode with `sketch = null`.

### Editor UI
- Add a **Draw** mode alongside Edit/Preview in the note editor (`editor_draw_toggle`). In Draw
  mode the rendered note (MarkdownPreview) is the paper background and a transparent ink canvas
  overlays the note content; text editing/keyboard/table actions are disabled. An always-visible
  caption `editor_ink_hint` explains ink is encrypted with the note.
- Toolbox (reuse sketch model/helpers; frozen tags):
  - tools reuse `sketch_tool_pen`, `sketch_tool_highlighter`, `sketch_tool_eraser`,
    `sketch_tool_lasso`, `sketch_tool_shape` (+ shape menu tags),
  - colours/widths reuse `sketch_ink_*`, `sketch_width_*` rows,
  - `editor_ink_undo`, `editor_ink_redo`; `editor_ink_clear` with confirm dialog
    (`editor_ink_clear_dialog`, `editor_ink_clear_confirm`), notice `editor_ink_cleared`,
  - save failure line tag `editor_ink_save_error`.
- Ink layer tag `editor_ink_layer`; it draws committed pen/highlighter strokes, shapes and the
  in-progress eraser/lasso guides with the same vector helpers as the studio
  (`SketchCanvasDrawing`). A single tap becomes a dot; drawing is bounded by `SketchDocument`
  limits; undo/redo bounded by `SketchEditorState`.
- Coordinates are normalized to the **rendered note content box** (width/height), with
  `SketchGeometry.normalise`; the overlay lives inside `MarkdownPreview`'s scrolling content so
  ink scrolls with the note. If the typed body reflows, ink positions are relative to the content
  box (documented limitation; page-anchored ink is a later phase).
- Toolbar/toolbox must remain usable at large font and in dark/light themes; use existing tokens.
- In Draw mode: Back exits Draw mode first, then the editor; switching to Preview leaves ink
  visible over the note preview. No INK created by or stored as a PNG attachment.

### Save/lifecycle
- Load `item.sketch` once when the note loads; debounce ink saves (≥400 ms) through
  `saveSketch`; track a dirty flag. On leave, flush the latest ink before `onClose`; if the note
  body+title+attachments are empty but **ink is non-empty**, do **not** trash the note (extend
  `shouldTrashOnLeave` with `hasInk` or equivalent; update tests). Vault lock/session-clear drops
  the in-memory ink and never writes.
- Save failures are non-secret (`editor_ink_save_failed`), no title/body/ink logging. No new
  permissions/dependencies. No plaintext cache/file anywhere.

### Tests (agent B)
- JVM/Robolectric `NoteInk`/editor tests: draw pen dot/stroke, highlighter kind, shape, eraser,
  lasso, undo/redo, clear+undo, normalized bounds, empty->null, load/save round trip via
  FakeNoteRepository/saveSketch, leave flushes, ink-only note not trashed, lock/session-clear
  discards, Draw mode hides text field/tables, Back exits Draw first, existing editor tests green.
  Robolectric `@Config(sdk=[34])` only; no display qualifiers.
- Instrumented optional but compile: touch-draw on the ink layer persists encrypted and no PNG
  attachment is created; real repo round trip. Do not run device tests (Lead does).

## Goal C — docs (agents)
- Agent A: none (Lead writes product docs).
- Agent B: short implementation notes may be appended to `docs/CONTRACTS-PHASE19.md` only; no root
  docs. Lead writes `docs/NOTABILITY-PIVOT.md`, README/CHANGELOG/ROADMAP/THREAT/VERIFICATION.

## Non-goals for this increment
Pages/pagination, audio recording, handwriting OCR/search, PDF-import redesign, selection/move,
finger pan/zoom in Draw mode (two-finger/scroll comes next), note export including ink, deleting
legacy PDF/drawing readers. Roadmap them in NOTABILITY-PIVOT.
