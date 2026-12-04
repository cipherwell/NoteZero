# NoteZero — Phase-20 (increment 25) contract: ink-inclusive note page export

Frozen. Goal: let the owner export/print the **current note page view** including the rendered
typed content, paper template and encrypted ink layer — behind an explicit unencrypted warning.
Full-note pagination/export is explicitly out of scope (residual roadmap).

## Behaviour

- New editor overflow action **Export page** (`editor_export_page`): available in Edit/Preview/Draw
  once the note is loaded and non-empty; in Draw it captures the current page viewport as shown
  (including ink/paper; zoom/pan included).
- Warning dialog first (title `editor_export_page_warning_title`, body
  `editor_export_page_warning`), with **PNG image** (`editor_export_page_png`), **PDF document**
  (`editor_export_page_pdf`), **Cancel** (`editor_export_page_cancel`).
- Format choice → capture the note page viewport to a Bitmap **in memory**, then SAF
  `CreateDocument` for `image/png` / `application/pdf`; suggested name `<note-title>-page.png/pdf`
  sanitized/bounded, fallback `note-page`.
- Capture area: the rendered note page (Markdown preview + ink/paper), not the app chrome. It is a
  **viewport capture**; long notes are not stitched (document this).
- PNG: bitmap.compress. PDF: one A4 page, bitmap scaled to fit, white/paper background.
- Security/order:
  - No plaintext cache/sidecar/file; the only write is the user-chosen SAF URI.
  - Re-check vault `UNLOCKED` and item present before capture and before write; discard/recycle on
    lock/cancel/failure.
  - Bracket SAF with `beginExternalActivity`/`endExternalActivity` like other exports.
  - Zero/recycle bitmap and byte arrays after write; no title/body/ink logging.
  - Warning is explicit and every time; no silent egress.
- Strings pre-added in `res/values/strings.xml` (now 695); do not edit res/.
- Tags: `editor_export_page`, `editor_export_page_warning` dialog, `editor_export_page_png`,
  `editor_export_page_pdf`, `editor_export_page_cancel`, notice `editor_export_page_notice`.
- Existing note export (Markdown/HTML/PDF text), PDF/sketch export and their warnings unchanged.

## Implementation guidance

- New `ui/editor/NotePageExport.kt` with injectable seams so Robolectric tests need no real view:
  - `NotePageCapture` interface `capture(root: View, crop: Rect): Bitmap?`; production draws the
    `LocalView` root into a Bitmap and crops the preview bounds (coords from
    `onGloballyPositioned` `boundsInWindow` adjusted by root location on screen).
  - `NotePageExportGateway` interface `pickPng(name,onPicked)`, `pickPdf(name,onPicked)`,
    `write(uri,bytes): Boolean`; production two `CreateDocument` launchers + binary-safe truncating
    write, bracket begin/endExternalActivity.
- Integrate with `NoteEditorScreen`:
  - add overflow item + warning dialog + notice line;
  - track preview bounds via `Modifier.onGloballyPositioned`;
  - capture/write in a coroutine; PNG/PDF bytes produced off main; recheck lock;
  - capture should include the ink overlay/paper; in Draw it may include zoom/pan as displayed.
- Tests (Robolectric `@Config(sdk=[34])`, no display qualifiers): fake capture/gateway; action
  visible; warning open/cancel; PNG/PDF write bytes; picker cancel; failure/locked paths;
  sanitized name; no attachment created; no ink logging. Compile-only androidTest optional.
- `assembleDebug` + tests green; report counts.

## Non-goals

Full-note/paged PDF export, print intent/PrintManager, audio/media, fixed page geometry, OCR.


## Addendum — system Print (increment 26)

Add a **Print** option to the same explicit unencrypted page-export warning:
- New string `editor_export_page_print` ("Print"), `editor_export_page_print_failed`; tag
  `editor_export_page_print`.
- After choosing Print, capture/encode the page to a one-page A4 PDF in memory, then open the
  Android system print dialog via an injectable `NotePagePrintGateway` (production `PrintManager`
  + `PrintDocumentAdapter` writing the supplied PDF bytes directly to the print destination; no
  app cache/sidecar file). Bracket the system dialog with begin/endExternalActivity; a lock
  before launch discards the bytes; failures show `editor_export_page_print_failed`.
- No new permission. The print service receives the explicit user-triggered PDF; no logging and no
  title/body/ink in the adapter name beyond the already-visible suggested title? Use a generic
  job name ("NoteZero page") to avoid leaking content metadata to print services.
- Tests with a fake print gateway: warning has Print; PDF bytes passed once; cancel/failure/lock
  paths; no attachment/cache. Native PrintManager is device-only.
