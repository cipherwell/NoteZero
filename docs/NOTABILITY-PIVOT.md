# NoteZero product pivot — note-first, Notability-inspired

Date: 2026-12-02. Status: direction set; first slice shipped in increment 20.

NoteZero is not affiliated with Notability or Ginger Labs. This document records what we studied,
what we deliberately copy at the interaction level, and what we deliberately do differently:
**everything stays local and encrypted; no account, network, cloud sync, or cloud AI.**

## What we studied

- Notability positions itself as “notes that help you think”: **handwritten notes, typing, audio,
  imported documents and study material on one note canvas**, rather than separate “PDF”,
  “drawing” and “text” document types.
- Its writing/sketching model is page-based: paper templates (rule/grid/dot), a toolbox with
  pen/highlighter/eraser, custom ink colours and widths, pressure/dashed styles, lasso, ruler and
  shapes. Highlights are translucent ink that can be edited/erased like ink.
- Notes can mix typed text and text boxes with handwriting, images/media, and imported PDFs;
  the library holds notes, note covers/templates and imports; audio recordings and transcripts
  attach to notes.
- The support documentation also exposes the interaction vocabulary we want to match: toolbox,
  templates, highlighter, eraser, text boxes, content manager, focus mode, audio recordings,
  imported PDFs with smart highlighter.

Sources (studied 2026-12-02):
- <https://notability.com/>
- <https://support.gingerlabs.com/en-us/collections/19711121-features>
- <https://support.gingerlabs.com/en-us/collections/19714068-writing-and-sketching>
- <https://support.gingerlabs.com/en-us/articles/16300200-highlighter>
- <https://support.gingerlabs.com/en-us/articles/16300189-eraser>
- <https://support.gingerlabs.com/en-us/articles/16300260-text-and-text-boxes>
- <https://support.gingerlabs.com/en-us/articles/16300179-custom-templates-and-note-background>
- <https://support.gingerlabs.com/en-us/collections/19714072-adding-audio-recordings>
- <https://support.gingerlabs.com/en-us/articles/16299999-getting-started-with-notability-on-android>

## What changes in NoteZero

### Removed
- **Creating a blank PDF** from the create sheet. PDFs remain imported/readable/annotatable
  documents, not a document type the user authors from nothing.
- **Creating a standalone drawing** (and the library “new drawing” shortcut). Existing legacy
  drawings remain readable/exportable; new ink belongs to notes.
- **PNG drawings pasted onto a note** as an attachment described as “drawing on the note”. Ink is
  now a first-class encrypted vector layer of the note itself.

### Note canvas (increment 20)
- Notes remain Markdown/typed content first, but gain a **Draw** mode: the rendered note is the
  paper, with a transparent vector ink layer over it.
- Toolbox: pen, highlighter, eraser, lasso, shapes; seven ink colours, three widths, undo/redo,
  clear. In-progress strokes and guides render vector-crisp.
- Ink lives inside the **encrypted note envelope** (`Item.sketch`, existing payload v6) and is
  backed up with the note. No PNG, no plaintext file/cache, no new permission.
- Ink-only notes are not treated as empty and are kept.

### Planned next phases (note-first)
1. **Page canvas** — page templates (rule/grid/dot/custom), fixed page geometry, zoom/pan and
   two-finger scroll while drawing, so ink stays where it was written when text reflows.
   *Increment 21:* themed Blank/Ruled/Grid/Dotted templates ship behind note text/ink; template
   choice is encrypted content and persists; Pan mode scrolls without drawing. *Increment 22:*
   two-finger vertical scrolling while the pen remains active. *Increment 23:* zoom controls
   (100–300%), viewport Pan and Fit reset; drawing while zoomed still writes normalised ink.
   *Increment 24:* pinch-to-zoom and two-finger pan directly on the page. *Increment 25:* explicit
   unencrypted current-page PNG/PDF export including ink/paper (viewport capture). *Increment 26:*
   system Print of that page via an in-memory A4 print adapter (generic job name). *Increment 27:*
   whole-note scroll-stitched PNG and multi-page A4 PDF/print with restored scroll/zoom.
   *Increment 28:* lasso selection with recolour/delete and undo (selection is transient).
   *Increment 29:* drag selected ink to move (live preview/single undo) and duplicate selection.
   *Increment 30:* resize via corner handles and rotate via handle with live preview/one undo.
   *Increment 31:* accessible Scale up/down/Rotate buttons in the selection row. *Increment 32:*
   encrypted local audio notes (mic permission, memory playback, no cloud transcription).
   Remaining: fixed page geometry/no-reflow; multi-page selection; imported PDFs as pages.
2. **Toolbox depth** — lasso selection/move/recolour, straight-line/ruler/shape previews, pressure
   curves, per-note ink defaults, note covers/templates.
3. **Media and audio** — encrypted image/scan insertion, audio recording + playback pinned to
   note positions; no cloud transcription by default.
4. **Imported documents** — imported PDFs become note backgrounds/pages with the existing ink
   layer, smart highlighter for PDF text, outlines, export/print with ink.
5. **Find and study** — offline full-text note search; optional on-device handwriting OCR/indexing
   (never a cloud call); accessible keyboard/VoiceOver/TalkBack equivalents.
6. **Security polish** — per-note lock already exists; extend lock to ink export/print warnings,
   screenshots, and a "no network, no telemetry, no account" store listing.

## Security invariants (unchanged, now stricter)

- Ink is content of the note: encrypted with AES-256-GCM in the item envelope, preserved by
  `saveItem`, included in encrypted backups, never in a plaintext Room column.
- No new network permission or SDK; no PDF/drawing sidecar files; no PNG overlay.
- The editor never logs title/body/ink; lock/session-clear discards in-memory ink; save failures
  are non-secret.
- Existing PDF readers/annotations stay; their explicit unencrypted export warnings are unchanged.
- Reproducible builds and the existing threat model remain in force; update the threat model with
  the ink layer in increment 20 (§3.9.11).

## What Notability does that we intentionally do not (yet)

- Cloud sync/collaboration, accounts, subscriptions, cloud AI summaries/quizzes/chat, YouTube
  link-to-note. These conflict with NoteZero's offline/no-account promise; any future “smart”
  feature must run on-device and be opt-in.
- Live transcription/recording upload. Audio recording (increment 22+) will be local/encrypted.
