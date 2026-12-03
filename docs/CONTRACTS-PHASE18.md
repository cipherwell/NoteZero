# NoteZero — Phase-18 (increment 19) contract: drawing-studio export (PNG/PDF)

Frozen for increment 19. UI/tests address these names only.

## Goal

Export the current **vector sketch** as an explicit **unencrypted** flattened PNG or PDF copy
through the system SAF `CreateDocument` picker, behind an "UNENCRYPTED copy" warning. The editable
encrypted vector `SketchDocument` and the encrypted preview remain untouched and are never written
outside the vault implicitly. No new permissions/dependencies.

Entry point: sketch studio top bar, share/export action tag `sketch_export` (contentDescription
`cd_sketch_export`), enabled when the sketch is loaded and non-empty. Warning dialog first, then
choose **PNG image** (`sketch_export_png`) or **PDF document** (`sketch_export_pdf`); cancel
(`sketch_export_cancel`) writes nothing.

## A. Export renderer (`ui/sketch/SketchExport.kt`)

```kotlin
fun interface SketchExportRenderer {
    fun renderPng(document: SketchDocument): ByteArray?
    fun renderPdf(document: SketchDocument): ByteArray?
}
```
(or two `fun interface`s; keep injectable for Robolectric)

- Default `AndroidSketchExportRenderer`:
  - **PNG**: reuse the existing `SketchRenderer` page painting at a bounded resolution
    (≤1600 px long edge, A4 aspect). Existing `SketchRenderer.renderPng` caps bytes to the
    attachment limit; for export it may use the same bound. Return null for empty/unencodable.
  - **PDF**: `android.graphics.pdf.PdfDocument`, one A4 page (595×842 pt), paper background +
    template + strokes/shapes via the **same shared page-paint helper** used by the PNG preview so
    the two exports cannot drift. Return null for empty/failure.
  - Both paths render in memory only; no file/cache; recycle bitmaps/document in `finally`; no
    logging; catch OOM/Throwable; never throw.
- Refactor `SketchRenderer` to expose a shared internal `drawPage(canvas, document, widthPx,
  heightPx)` used by PNG and PDF; public preview behaviour unchanged.
- Filename helpers: `<title base>-sketch.png` / `<title base>-sketch.pdf`, sanitized/bounded
  (reuse existing display-name bounding; no path separators), fallback "drawing" for blank titles.

## B. SAF gateway (`ui/sketch/SketchExportGateway.kt`)

- `interface SketchExportGateway { fun pickPng(name: String, onPicked: (Uri?) -> Unit); fun
  pickPdf(name: String, onPicked: (Uri?) -> Unit); fun write(uri, bytes): Boolean }`
- Production: two `ActivityResultContracts.CreateDocument("image/png")` /
  `CreateDocument("application/pdf")` launchers (a single contract has a fixed MIME), binary-safe
  truncating write. Injectable in tests.
- Bracket the picker with the existing `AttachmentController` (or equivalent repository
  begin/end external-activity API) so the SAF activity does not auto-lock the vault mid-export;
  if the bracket cannot be used, replicate the note/PDF export bracket semantics.

## C. Studio integration (`SketchStudioScreen.kt` / `SketchStudioControls.kt`)

- Add export action to `SketchTopBar` (tag `sketch_export`, contentDescription `cd_sketch_export`).
  Tapping it:
  - if `editor.document.isEmpty` → non-secret `sketch_export_empty` (no picker);
  - else show warning dialog (title `sketch_export_warning_title`, body `sketch_export_warning`,
    PNG/PDF buttons, cancel). `AlertDialog` tags: `sketch_export_dialog`,
    `sketch_export_warning`, `sketch_export_png`, `sketch_export_pdf`, `sketch_export_cancel`.
- On format choice: close warning, start SAF picker (injected gateway) with the suggested name.
- On URI: render **the current `editor.document`** (unsaved changes included) on
  `Dispatchers.Default`; before writing, re-check `repository.status == UNLOCKED` and the item is
  still alive/present. Write bytes via gateway; show `sketch_export_written`, or
  `sketch_export_failed` / `sketch_export_locked`; cancelled picker → `sketch_export_cancelled`.
  The warning/dialog state is content-free; no sketch title/content in logs.
- The editable encrypted vector/preview paths are untouched; export never writes the PNG preview
  attachment or a plaintext cache. Back during the warning closes it first.
- Keep existing tags/behaviour (`sketch_studio`, `sketch_back`, `sketch_rename`, tool/palette tags).

## D. Strings

Pre-added in `res/values/strings.xml` (now 675): `sketch_export`,
`cd_sketch_export`, `sketch_export_warning_title`, `sketch_export_warning`,
`sketch_export_png`, `sketch_export_pdf`, `sketch_export_cancel`, `sketch_export_written`,
`sketch_export_failed`, `sketch_export_locked`, `sketch_export_cancelled`,
`sketch_export_empty`. Do not edit `res/`.

## E. Tests

- JVM: filename helpers (blank/long/path chars/extension), renderer failure contract with fakes.
- Robolectric: warning flow (open/cancel/PNG/PDF), empty disabled/no picker, picker cancel, written/
  failed/locked notices, current unsaved document exported (fake renderer captures document), no
  export when locked; existing studio tests stay green. No display qualifiers; `@Config(sdk=[34])`.
- Instrumented: real PNG bytes signature, real PDF accepted by `PdfRenderer` with one A4 page,
  empty/corrupt fail-closed, no plaintext cache file.
- No new dependencies/permissions; no logging/TODO.

## F. Docs (agent)

Create `docs/SKETCH-EXPORT.md` (warning/egress, shared renderer, bounds, tags, limitations,
device-QA watch list) and add a short pointer in `docs/ROADMAP-ALL-IN-ONE.md`? **No** — Lead edits
root docs. Do not edit README/CHANGELOG/ROADMAP/TESTING/DECISIONS/THREAT-MODEL/VERIFICATION.

## G. Lead integration

Review, full suites/build/instrumented, device QA (pen+shape sketch → PNG and PDF exports, open
them, confirm files and no plaintext cache; warning/cancel/lock), screenshots, root docs,
repro/release/commit/CI/memory.
