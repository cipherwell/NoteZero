# NoteZero roadmap — "simple note-taking app, fully packed offline features underneath"

**Current direction (owner request, 2026-12-02): NoteZero is a note-first app inspired by
Notability's interaction model, fully local and encrypted.** Typed notes and encrypted vector ink
share one canvas; the app is a simple note-taking surface with deep, secure capabilities on top.
Product study, deliberate differences and phased plan: `docs/NOTABILITY-PIVOT.md`. The earlier
"all-in-one workspace" scope is subordinate: PDFs/e-books are imported/read/annotated, not authored
from blank; standalone new drawings are no longer created.

Pivot increments:
- **Increment 20 (shipped):** create menu is Note + Code only (no blank PDF / drawing creation);
  notes gain an encrypted vector **Draw mode** (pen/highlighter/eraser/lasso/shapes, colour/width,
  undo/redo, clear) stored in `Item.sketch`, no PNG overlay; legacy PDFs/drawings remain readable.
- **Increment 21 (shipped):** themed paper templates (Blank/Ruled/Grid/Dotted) behind note text
  and ink; template-only pages persist; Pan mode scrolls without drawing.
- **Increment 22 (shipped):** two-finger vertical scrolling while drawing; shared Draw/Preview
  scroll position.
- **Increment 23 (shipped):** zoom controls (100–300%), viewport Pan surface, Fit reset;
  drawing while zoomed remains normalised vector ink.
- **Increment 24 (shipped):** pinch-to-zoom + two-finger pan directly on the note page; at 100%
  the same gesture scrolls.
- **Increment 25 (shipped):** explicit-unencrypted **current-page PNG/PDF export including ink and
  paper**; edit mode exports the rendered preview; viewport capture, no plaintext cache.
- **Increment 26 (shipped):** **system Print** of the current page via an in-memory A4 PDF print
  adapter (generic job name, no cache/sidecar).
- **Increment 27 (shipped):** **whole-note export/print** via scroll-stitched capture; long PNG,
  multi-page A4 PDF/print; bounded memory and restored scroll/zoom.
- **Increment 28 (shipped):** note ink **lasso selection** with accent box, recolour/delete/deselect
  and undo/redo; selection is transient; studio lasso-delete unchanged.
- **Increment 29 (shipped):** drag selected ink to **move** with live preview/single undo; **duplicate**
  selection (copies selected); no-ops at bounds.
- **Increment 30 (shipped):** **resize** via corner handles and **rotate** via handle with live
  preview and one undo per gesture; clamped/no-op transforms.
- **Increment 31 (shipped):** accessible **Scale up / Scale down / Rotate** selection buttons for
  TalkBack/keyboard/non-handle use.
- **Increment 32 (shipped):** **encrypted audio notes** — disclosure + RECORD_AUDIO, AAC/M4A
  encrypted attachment, in-memory playback, no network/transcription/playback cache.
- **Next:** fixed page geometry that keeps ink stable when typed content reflows; imported PDFs
  as note pages; offline handwriting search/OCR; accessibility; F-Droid.

Guiding rules:
- **Notes first.** The app opens on the Notes list; the workspace surfaces (Library, readers,
  drawing, files) are one tap away, never forced.
- **Offline + encrypted by default.** Every new surface must obey the existing invariants: no network
  permission/APIs, AES-256-GCM item envelopes, AAD binding, locked-vault masking, FLAG_SECURE, no
  plaintext caches/metadata/logs, no new permissions.
- **One item model.** Books, PDFs and notes are vault items with encrypted attachments + encrypted
  `readingState`; the library, locks, trash, backup, search and export rules apply unchanged.
- **Honest scope.** Annotation, not fake PDF text editing; DRM books are refused with a clear error.

## Phase 10 — Library + reading foundation (increment 10, this cycle)

Deliver:
1. **Library** screen (from Notes top bar): one shelf with All / Books / PDFs / Drawings filters,
   covers/type badges, progress and Continue, document import (EPUB + PDF) through SAF, rename /
   lock / trash / export actions reused from the notes rules.
2. **EPUB reader** (EPUB 2/3, dependency-free engine): chapter navigation with TOC, in-book search,
   bookmarks, appearance (font size, line height, margins, paper/sepia/dark), tap zones, progress,
   resume exactly where left off.
3. **PDF reader upgrade**: page slider/jump, bookmarks, progress/resume, document title/metadata
   row; keeps the existing encrypted-attachment viewer.
4. **Encrypted reading state** (`ItemCodec` v4): position, fraction, total, bookmarks, book
   author/language; travels with backup; repository-owned (autosave cannot roll it back).
5. Security proof: parser hardening (bounded ZIP/XML, XXE off, DRM refusal, fuzz-ish tests), no
   plaintext cover/thumbnail cache, FLAG_SECURE, library titles behind lock; reproducible artifact.

## Phase 11 — PDF annotation & document editing (annotation layer + flattened export shipped, increment 11)

- Ink and highlighter layer over PDF pages, rectangle/underline highlights, text notes/sticky notes,
  colour palette + width, eraser, undo/redo; all stored encrypted (`ReadingState`/new annotation
  payload v5) keyed by page + normalised coordinates.
- Page tools: bookmark panel with thumbnails, rotate/delete/insert-blank page, page reorder; export
  a **flattened PDF copy** through the explicit plaintext-export flow (rendered pages + annotations;
  original untouched).
- Honest labelling: no text-object editing; scanned PDFs remain images; optional text extraction /
  search deferred to a vetted library decision (PDFBox audit) — if added, it ships behind the same
  in-memory, no-cache rules.
- Tests: annotation model/layer codecs, renderer round trips, flattened export validated with
  external tools, instrumented real-PdfRenderer acceptance, device QA with a real PDF.
- **Shipped in increment 11:** encrypted annotation layer (ink/highlighter/rectangle highlights/
  sticky notes/eraser/undo-redo, payload v5), annotate-mode UI, flattened annotated-copy export,
  codec/fuzz/UI/instrumented tests, docs + VERIFICATION §16.
- **Shipped in increment 16:** page tools (rotate/delete/reorder/insert blank) that save a new
  encrypted flattened copy, with annotation rotation/reorder handling, 100-page/1600px/pixel-budget
  bounds, plan/UI/instrumented tests and device QA.
- **Shipped in increment 17:** in-memory page thumbnails in the Pages overview, bookmark rows and
  page-tools rows (lazy, bounded, no cache), with numeric fallback and viewer/page-tools tests.
  **Still queued:** text-layer search/extraction (needs a vetted PDF text engine) and rendering
  sticky-note text into flattened copies.
- **Shipped in increment 18:** full-document lazy PDF viewer (one open `PdfPageSession`, per-page
  on-demand rendering, all-page jump/bookmark/annotate, all-page thumbnails and annotated export,
  unlinked ephemeral PDF). The old 8-page viewer cap is gone.

## Phase 12 — Drawing studio (legacy: creation removed in increment 20; viewing/export retained)

> In the note-first pivot the standalone drawing studio is **legacy**: new drawings cannot be
> created from the create sheet or the Library. Existing sketches and their export flow remain
> readable/exportable. New ink lives inside notes (`Item.sketch` on NOTE items).

- Standalone sketch documents (encrypted PNG/vector layer) in the Library's Drawings filter.
- Professional notebook tools learned from Goodnotes: pen/pencil/highlighter/eraser/lasso, shapes
  (line/rect/ellipse/arrow), colour palette + custom colour (token-bound), width presets, paper
  templates (blank/ruled/grid/dot/A4-letter), undo/redo, zoom/pan canvas, palm rejection heuristics,
  stylus pressure when the device reports it.
- Notes/PDF annotation can reuse the same canvas surface (shared stroke model + renderer).
- Preserve the existing no-plaintext rule: renders stay in memory, imported as encrypted PNG.
- **Shipped in increment 12:** standalone encrypted vector sketches (`ItemKind.SKETCH_FILE`,
  payload v6), the full studio (pen/highlighter/eraser/lasso/shapes, templates, colours/widths,
  undo/redo, clear, zoom/pan, rename, autosave + back-flush), in-memory encrypted preview
  pipeline, Library "New drawing" integration, codec/geometry/editor/renderer/studio/library
  tests and document QA.
- **Shipped in increment 19:** explicit unencrypted PNG/PDF sketch export through SAF (warning
  first, shared page renderer, lock/session re-checks, no plaintext cache). **Still queued:**
  layers, pressure/tilt curves, brush textures, per-element selection/move, and a shared stroke
  surface with note drawings/PDF annotations.

## Phase 13 — "IDE" file workspace (shipped, increment 13)

- Unified file browser across all item kinds (notes, code, PDFs, books, drawings) with folders,
  multi-select move/trash/export, sort/filter, storage/quota view.
- Workspace-wide search across titles/notes/code/book text (EPUB text searchable in memory) with
  type facets and recent filters.
- Code workspace polish: multi-tab recent files, split Markdown preview, project-level symbol-ish
  search (offline lexers only), file templates; keep no LSP/network/AI.
- **Shipped in increment 13:** universal Workspace ("Files") over every item kind with type
  filters, unified offline search/snippets, sort, storage summary, multi-select bulk
  move/lock/trash (confirmation + fail-closed), type-aware openers/deep links, fail-closed lock
  masking + re-auth, 41 workspace tests and shell routing.
- **Shipped in increment 15:** code-workspace multi-file tabs (drafts/undo preserved), quick-open
  switcher, new-file templates and split Markdown preview on wide layouts, plus a line-number
  render fix. **Still queued:** offline symbol search beyond content search, content-level
  EPUB/PDF text search (needs a vetted text engine), multi-select export and disk-usage view.

## Phase 14 — More formats, reading comfort, release polish (formats shipped, increment 14)

- Formats: TXT/FB2/CBZ (comics) first (cheap, offline parsers), then evaluate MOBI/AZW3 (own
  parser; DRM-locked files refused); DjVu/DOCX out of scope unless a vetted engine is chosen.
- **Shipped in increment 14:** content-detected TXT/FB2/CBZ support with a shared `BookContent`
  reader (EPUB/FB2/TXT TOC/search/bookmarks/appearance/progress), a paged CBZ comic reader with
  encrypted bookmarks/resume, format-aware Library import/labels, 107 engine tests + 25 UI tests
  and device QA. **Still queued:** MOBI/AZW3 evaluation, TTS, hyphenation, per-book appearance
  overrides, reading statistics, translations, accessibility pass, F-Droid window.
- Reader comfort: TTS via platform engine (optional, offline voices), hyphenation, per-book
  appearance overrides, statistics, OPDS explicitly **not** (network invariant).
- Translations, accessibility pass, F-Droid publication window (2027-02-15), store assets.

## Acceptance per phase

Every phase must ship: green unit + instrumented suites, a reproducible signed APK/AAB, updated
RESEARCH/ROADMAP/DECISIONS/CONTRACTS, VERIFICATION section with measured evidence, device QA on
the Pixel (Android 17, font scale 1.15) and a clean offline/security check (no network permission,
FLAG_SECURE, no plaintext caches, 0 crashes).
