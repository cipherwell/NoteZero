# NoteZero

![CI](https://github.com/cipherwell/NoteZero/actions/workflows/ci.yml/badge.svg)

**Offline-first, end-to-end encrypted note-taking for Android — notes first, with the workspace
underneath.** No account. No cloud. No network permission. Your notes never leave the device
except through your own encrypted backup or an explicit unencrypted export you confirm.

> Status: **v0.3.0 audio notes (increment 32)** — 2026-12-04.
> NoteZero is now built around **one note canvas**, inspired by Notability's interaction model
> but fully local and encrypted: typed Markdown notes now carry an **encrypted vector ink layer
> drawn directly over the note** — pen, highlighter, eraser, lasso and shapes — with undo/redo,
> colour/width palette and autosave. Ink is stored inside the note's AES-256-GCM envelope
> (`Item.sketch`, payload v6), never as a PNG attachment, plaintext cache or file.
> The create menu offers **only Note and Code**; standalone **blank-PDF** and **drawing**
> creation were removed. Imported PDFs/EPUBs and existing legacy drawings remain readable,
> annotatable and exportable.
>
> Builds are green: **1649 unit tests / 0 failures / 131 classes** and **43/43 instrumented
> tests** (including the new note-ink E2E flow); signed **APK + AAB releases are byte-for-byte
> reproducible**. Product research, deliberate differences and the next note-first phases are in
> [docs/NOTABILITY-PIVOT.md](docs/NOTABILITY-PIVOT.md); contracts in
> [docs/CONTRACTS-PHASE19.md](docs/CONTRACTS-PHASE19.md); evidence in
> [docs/VERIFICATION-2026-11-15.md](docs/VERIFICATION-2026-11-15.md).

## The note canvas

![Note with pen and highlighter ink](docs/screenshots/58-note-ink-preview.png)
![Grid paper with typed text and ink](docs/screenshots/61-note-paper-grid.png)
![Pan mode scrolls the note without drawing](docs/screenshots/62-note-pan-mode.png)
![Note page zoomed to 150%](docs/screenshots/63-note-zoom-150.png)
![Page export warning](docs/screenshots/65-note-page-export-warning.png)
![Exported page PNG with ink](docs/screenshots/66-note-page-exported-png.png)
![Whole-note export warning](docs/screenshots/69-whole-note-export-warning.png)
![Whole-note long PNG with ink](docs/screenshots/70-whole-note-export-png.png)
![Ink lasso selection with actions](docs/screenshots/72-note-ink-lasso-selection.png)
![Moved and duplicated ink selection](docs/screenshots/74-note-ink-move-duplicate.png)
![Encrypted audio player](docs/screenshots/75-note-audio-player.png)
![Create menu now only offers Note and Code](docs/screenshots/60-create-sheet-note-code.png)

- **Typed note first**: the existing Markdown editor/preview remains the base layer.
- **Draw mode**: the rendered note becomes the paper and a transparent vector ink layer sits on
  top. Pen, highlighter (translucent), fingertip eraser, lasso delete, line/rect/ellipse/arrow
  shapes; 7 token-derived inks, 3 widths; undo/redo and clear-with-confirm; Back exits Draw before
  leaving the editor.
- **Encrypted ink**: normalised vector points live in the note's encrypted envelope through the
  existing `saveSketch` path and travel with encrypted backup v2. Save is debounced and flushed on
  leave; a lock/session clear discards in-memory ink; an ink-only note is not trashed as empty.
- **No PNG overlay**: the attachment add-menu drawing entry and the standalone new-drawing
  creation path are gone; the note's Attachments remains empty when you draw. Existing legacy
  drawing attachments/sketches still open.
- **Paper templates**: Blank/Ruled/Grid/Dotted render behind the typed content and ink; the
  choice is part of the encrypted ink document and survives leave/reopen. **One finger draws,
  two fingers scroll or pinch**; **Zoom out/100%/Zoom in** also scale the page (100–300%) and
  **Pan** drags the enlarged view (Pan remains the one-finger non-drawing mode).
- **Page and whole-note export/print**: overflow offers **Export page** (current viewport) and
  **Export whole note** (scroll-stitched at 100% zoom, restoring scroll/zoom afterwards), each
  behind an explicit UNENCRYPTED warning with **PNG / PDF / Print**. Whole-note PNG is one long
  image; PDF/print split it into multiple A4 pages. Edit mode switches to the rendered preview
  first; printing uses the Android system dialog with a generic “NoteZero page” job name and no
  app cache file. Captures are bounded (16,000 px / ~64 MiB); overly long notes fail with a notice.
- **Measured device QA**: created a note, selected Grid, typed Markdown, drew a pen stroke over
  the text, switched to Pan and scrolled, left and reopened — grid, ink and text all restored;
  Attachments stayed **No attachments**; no plaintext ink/cache file. Exported the inked page:
  PNG opened with the stroke; PDF verified **1 A4 page (595×842 pt)** with the same ink.

## What else is in the vault

| Area | Current behaviour |
|---|---|
| **Notes** | Markdown + live block preview, checklists, tables, locked notes, autosave/conflict handling, quick-capture shortcut/widget |
| **Security** | AES-256-GCM item envelopes, per-item AAD, locked notes/folders with re-auth, `FLAG_SECURE`, no network permission/API, encrypted SAF backup/restore, no plaintext caches |
| **Imported documents** | PDF import/read with page jump/bookmarks/annotations and flattened annotated copy; EPUB/FB2/TXT/CBZ import and readers; encrypted reading state |
| **Legacy drawings** | Existing standalone vector sketches and old PNG drawing attachments remain viewable/exportable through the explicit unencrypted warnings; **no new ones can be created** |
| **Code workspace** | File tree, multi-tab editor, quick-open, undo/find, templates, split Markdown preview |
| **Workspace** | Unified browser over notes/code/PDFs/books/legacy sketches, search, multi-select, bulk move/lock/trash |
| **Exports** | Note PDF/Markdown/HTML, sketch PNG/PDF (legacy), PDF annotated copy, backup — all explicit, warning-first, unencrypted outputs |

## Security posture

- Permissions are local-only: `USE_BIOMETRIC` and `RECORD_AUDIO` (opt-in encrypted note audio).
  The manifest removes `INTERNET`/`ACCESS_NETWORK_STATE`; the offline audit fails the build if a
  dependency or source introduces networking. Audio is never transcribed or uploaded.
- Ink is **content of the note**: inside the GCM envelope, preserved by `saveItem`, included in
  encrypted backups, never in a plaintext Room column.
- No account, telemetry, analytics, cloud AI, sync or third-party document service; imported
  files are parsed locally and rendered in memory.
- Explicit unencrypted paths (PDF/note/sketch export) always show a warning and are re-checked
  against the live vault lock before writing.

## Build

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk
./gradlew :app:assembleDebug -PallowScreenshots=true
./scripts/verify-reproducible.sh              # APK
./scripts/verify-reproducible.sh --artifact aab
```

Requires JDK 17 and the Android SDK (`compileSdk 36`); reproducible environment details in
[docs/BUILDING.md](docs/BUILDING.md).

## Docs

- [docs/NOTABILITY-PIVOT.md](docs/NOTABILITY-PIVOT.md) — studied model, removed features, roadmap
- [docs/CONTRACTS-PHASE19.md](docs/CONTRACTS-PHASE19.md) — increment 20 contract
- [docs/THREAT-MODEL.md](docs/THREAT-MODEL.md) — threat model (§3.9.11 note ink)
- [docs/DECISIONS.md](docs/DECISIONS.md) — architecture/product decisions
- [docs/TESTING.md](docs/TESTING.md) — suites, conventions, current counts
- [docs/VERIFICATION-2026-11-15.md](docs/VERIFICATION-2026-11-15.md) — measured QA evidence
- [docs/ROADMAP-ALL-IN-ONE.md](docs/ROADMAP-ALL-IN-ONE.md) — phased plan (now note-first)
- [docs/SKETCH-EXPORT.md](docs/SKETCH-EXPORT.md) — legacy sketch export flow
- [docs/PDF-LAZY-VIEWER.md](docs/PDF-LAZY-VIEWER.md) — imported PDF viewer

Notability is a trademark of Ginger Labs. NoteZero is not affiliated with or endorsed by it; the
pivot studies its interaction model only.
