# Sketch export (flattened PNG / PDF)

Status: Phase-18 increment 19. Contract: [`CONTRACTS-PHASE18.md`](CONTRACTS-PHASE18.md).

The drawing studio can export the **current vector sketch** as an explicit, **unencrypted**
flattened copy through the system SAF `CreateDocument` picker:

- **PNG image** — one A4-portrait bitmap, long edge ≤ 1600 px, encoded in memory.
- **PDF document** — one A4 page, 595 × 842 pt, painted through the same page helper as the PNG.

This is the studio's **only plaintext egress**. The editable encrypted `SketchDocument` (vector)
and the encrypted `sketch-*.png` preview attachment are never modified, replaced or written
outside the vault by this flow. No new permissions and no new dependencies.

## Egress warning

`sketch_export` in the studio top bar never opens a picker directly. It first shows the
content-free warning dialog:

- title `sketch_export_warning_title` ("Write an UNENCRYPTED copy?")
- body `sketch_export_warning` (anyone with the file can read it; the editable encrypted drawing
  stays in NoteZero)
- `sketch_export_png` / `sketch_export_pdf` choose the format, `sketch_export_cancel` (or Back)
  closes the warning and writes nothing.

Only after PNG/PDF is chosen does the SAF picker open, with a suggested name derived from the
item title: `<title base>-sketch.png` / `<title base>-sketch.pdf`. The title base is trimmed,
one trailing `.png`/`.pdf` extension is dropped, path separators/control characters become `_`,
the base is bounded to 64 characters, and a blank title falls back to `drawing`.

On an empty sketch the action shows the non-secret `sketch_export_empty` line and opens no
picker, so no empty file is ever created.

## Renderer sharing and bounds

`SketchRenderer.drawPage(canvas, document, widthPx, heightPx)` is the single page-paint helper:
paper → template (blank/ruled/grid/dotted) → strokes → shapes, in deterministic order. It is
`internal` and free of `Context`, files and logging.

- `AndroidSketchExportRenderer.renderPng` delegates to the existing preview renderer at
  `SketchRenderer.MAX_DIMENSION_PX` (1600 px long edge), so the export bitmap and the studio
  preview cannot drift; the attachment byte cap still applies.
- `AndroidSketchExportRenderer.renderPdf` builds a `PdfDocument` with one
  `PageInfo` of 595 × 842 pt and paints it through the same `drawPage` helper (the only
  difference is the point coordinate space).
- Both methods render **in memory only**, return `null` on empty/failed input, never throw
  (including `OutOfMemoryError`), recycle bitmaps and close/recycle the `PdfDocument` in
  `finally`. The studio zeroes the returned byte array right after the user-chosen write.
- `SketchExportRenderer` is a seam: Robolectric/instrumented tests inject fakes; the default is
  `AndroidSketchExportRenderer`. Nothing is ever written to a cache or plaintext app file.

The flattened bytes are encoded from the **current `SketchEditorState.document`** (unsaved
strokes/shapes included), not from the last autosaved vector, and never from the preview
attachment.

## SAF gateway and lock bracket

`SketchExportGateway` (`pickPng`, `pickPdf`, `write`) is the platform seam. Production
`rememberSafSketchExportGateway(repository)` uses two
`ActivityResultContracts.CreateDocument` launchers (`image/png`, `application/pdf` — one
contract has a fixed MIME, hence two launchers) and a binary-safe, truncating content-resolver
write (`"wt"`, falling back to the default mode).

`CreateDocument` is a separate activity, so each pick launched from the unlocked vault is
bracketed exactly once with the repository's
`beginExternalActivity()`/`endExternalActivity()` deferral — the same semantics as attachment
and annotated-PDF export — so the picker does not auto-lock the vault mid-export. If the
launcher cannot be started, the bracket is settled and the studio shows
`sketch_export_failed`.

Security order on the result path:

1. picker returns a URI (or null → `sketch_export_cancelled`, nothing rendered);
2. re-check `repository.status == UNLOCKED` **and** the item still exists (otherwise
   `sketch_export_locked`, nothing rendered);
3. render the current document off the main thread (`exportDispatcher`, production
   `Dispatchers.Default`);
4. re-check `UNLOCKED` + item present again (a lock that landed during the render drops the
   bytes, `sketch_export_locked`);
5. `gateway.write(uri, bytes)` → `sketch_export_written` or `sketch_export_failed`;
6. zero the byte array.

A vault that locks while the picker is open therefore discards the copy with a non-secret
notice instead of writing decrypted content (audit F6 semantics). Notices are content-free: no
title, sketch content or path is logged.

## Frozen tags

Actions/dialog (contract):

| Tag | Meaning |
| --- | --- |
| `sketch_export` | top-bar export action (`cd_sketch_export` content description) |
| `sketch_export_dialog` | warning dialog |
| `sketch_export_warning` | warning body text |
| `sketch_export_png` | PNG choice |
| `sketch_export_pdf` | PDF choice |
| `sketch_export_cancel` | cancel, writes nothing |

Notices (new, non-secret status lines; strings frozen): the line carries
`sketch_export_notice` and shows `sketch_export_empty`, `sketch_export_written`,
`sketch_export_failed`, `sketch_export_locked` or `sketch_export_cancelled`. Existing studio
tags (`sketch_studio`, `sketch_back`, `sketch_rename`, page/tool/palette tags) are unchanged.

## Limitations

- A sketch is a single fixed A4-portrait page; the export is always one page. There is no
  multi-page sketch, no page-range choice, no PNG DPI/scale option and no SVG/vector export.
- The PDF is a flattened raster-free vector-style paint of the Android `Canvas` drawing
  commands — good for viewing/printing, but it is not a tagged, accessible or searchable PDF
  (no text layer; there is no text in a sketch).
- PNG is re-encoded at the preview bound (≤1600 px); it is not the editable vector.
- Export always writes a **new** user-chosen document; re-exporting to the same SAF document is
  truncated (`wt`) rather than appended.
- The suggested name is display data only; the provider may rename/replace it.
- `PdfDocument`/SAF behaviour differs slightly per OEM/Android version; see the device-QA list.
- No backup/restore or sync of exported files: they are outside the vault by design.
- Nothing is exported implicitly: closing the studio, autosave and the preview attachment are
  untouched.

## Device-QA watch list

Run on a physical device with a stylus and at least one OEM-diverse emulator:

1. Pen + highlighter + each shape (line/rect/ellipse/arrow) with every template: export PNG and
   PDF, open both; confirm strokes/template/paper match the studio preview.
2. Unsaved stroke added immediately before export is present in the exported file.
3. Warning: cancel button and system Back each write nothing and leave the studio open.
4. Empty sketch: export shows `sketch_export_empty`, no SAF picker appears.
5. Picker cancel (`Back` from the SAF screen): `sketch_export_cancelled`, no file created.
6. SAF picker open past the idle auto-lock: returning must show `sketch_export_locked` and write
   nothing (no decrypted bytes on disk).
7. Export to a provider that reuses the same document (Google Drive/Downloads): second export
   replaces the content (no trailing stale bytes).
8. Blank / very long / path-character titles: suggested name is bounded and safe.
9. After export, confirm the encrypted item and its `sketch-*.png` preview are unchanged and that
   `filesDir`/`cacheDir` gained no plaintext sketch file.
10. PDF opens as exactly one A4 page in the platform viewer (`PdfRenderer.pageCount == 1`,
    595 × 842 pt).
