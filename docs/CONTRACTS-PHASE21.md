# NoteZero — Phase-21 (increment 27) contract: whole-note export/print

Frozen. Goal: export/print the **whole note** (typed content + paper + encrypted ink), not only the
current viewport, without a new document model. Current-page export from Phase 20 remains.

## Behaviour

- New editor overflow action **Export whole note** (`editor_export_note`), available when loaded and
  non-empty (Edit switches to the rendered Preview first; Preview/Draw use their layout).
- Warning dialog `editor_export_note_warning` with **PNG**, **PDF**, **Print**, **Cancel**; explicit
  UNENCRYPTED warning every time.
- **Full-note capture**:
  1. Save the current `ScrollState.value`, `zoom` and `pan`; force zoom 100%/pan origin for stable
     page width; if Edit, switch Preview first.
  2. Scroll to top, capture the visible note page viewport via the existing
     `NotePageCapture` seam, advance by `viewportHeight - overlap`, capture again, until the scroll
     range ends. Capture enough tiles to cover `viewportHeight + scrollState.maxValue` content.
  3. Stitch tiles top-to-bottom into one in-memory bitmap using an overlap (e.g. 24–48 px) so no
     row is missing/duplicated; crop the final height to the computed content height. Restore
     scroll/zoom/pan in a `finally`.
  4. Bound the result: max long edge (e.g. 16,000 px) and/or ~64 MiB; otherwise fail with
     `editor_export_note_too_large` and write nothing.
- PNG: long stitched bitmap.
- PDF: **multi-page A4** (split the long bitmap into A4 page slices at its width; each page
  scaled/fit on white paper). Print: same multi-page PDF via the existing print gateway.
- Names `<title>-note.png/pdf`, fallback `note-note`? use fallback `note`; sanitized/bounded.
- Security: no plaintext cache/file; SAF and print as Phase 20 (external-activity bracket, lock
  rechecks before capture and before write, recycle/zero bitmaps/bytes, no logging). Full-note
  capture is a viewport-stitching implementation, not a persisted page model.
- Failure/cancel/lock notices use `editor_export_note_*` strings; current-page export unaffected.

## Seams/tests

- Extend `NotePageEncoder` with multi-page PDF support (or a `NotePageFullEncoder`) so Robolectric
  can fake it; production splits into A4 pages.
- New pure `stitchNoteTiles(tiles: List<Tile>, contentHeight, width, overlap) -> Bitmap?` helper
  testable on JVM/Robolectric with small bitmaps; test gaps/overlap/bottom crop/cap.
- Robolectric flow with fake capture/encoder/gateway/print: action visible, warning/cancel, PNG/PDF/
  print writes, too-large path, lock path, no attachment/cache, scroll/zoom restored. Keep all
  existing page-export/editor tests green.
- `assembleDebug`/tests; report exact counts/deviation/device-QA watch list.

## Non-goals

Persisted pagination/fixed page geometry, OCR, audio.
