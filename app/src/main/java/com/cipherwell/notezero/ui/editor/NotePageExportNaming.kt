package com.cipherwell.notezero.ui.editor

/**
 * Suggested SAF file names for the explicit ink-inclusive page export.
 *
 * Pure Kotlin (no Android imports) so the naming rules are JVM-testable: the result is display
 * data handed to the system `CreateDocument` picker, never a path. The title is trimmed, a known
 * `.png`/`.pdf` extension is dropped, path separators / reserved characters / control characters
 * become `_`, and the base is length-bounded. The output is `<title>-page.<ext>`, with
 * [NOTE_PAGE_EXPORT_FALLBACK_NAME] (`note-page`) when the title has nothing usable left.
 */

/** Maximum length of the title-derived base, before the `-page` marker and the extension. */
internal const val NOTE_PAGE_EXPORT_MAX_BASE_LENGTH: Int = 64

/** Marker appended to the title-derived base for both formats. */
internal const val NOTE_PAGE_EXPORT_NAME_SUFFIX: String = "-page"

/** Neutral base used when the title is blank after sanitisation. */
internal const val NOTE_PAGE_EXPORT_FALLBACK_BASE: String = "note"

/** Suggested `CreateDocument` name for a flattened PNG page of a note titled [title]. */
internal fun notePageExportPngName(title: String): String =
    notePageExportName(title, NotePageExportFormat.PNG)

/** Suggested `CreateDocument` name for a flattened PDF page of a note titled [title]. */
internal fun notePageExportPdfName(title: String): String =
    notePageExportName(title, NotePageExportFormat.PDF)

/** Suggested file name for [format]; the extension is appended exactly once. */
internal fun notePageExportName(title: String, format: NotePageExportFormat): String {
    val base = notePageExportBase(title)
    val suffix = "$NOTE_PAGE_EXPORT_NAME_SUFFIX.${format.extension}"
    return if (base.endsWith(suffix)) base else base + suffix
}

/**
 * Sanitized, bounded title-derived base: trims, drops one trailing `.png`/`.pdf` extension (any
 * case), replaces path separators, Windows-reserved characters and control characters with `_`,
 * bounds the result to [NOTE_PAGE_EXPORT_MAX_BASE_LENGTH] characters and falls back to
 * [NOTE_PAGE_EXPORT_FALLBACK_BASE] when nothing usable is left.
 */
internal fun notePageExportBase(title: String): String =
    sanitizedExportTitleBase(title, NOTE_PAGE_EXPORT_FALLBACK_BASE, NOTE_PAGE_EXPORT_MAX_BASE_LENGTH)

/**
 * Shared sanitisation for the flattened-export suggested names (page and whole-note exports):
 * trims, drops one trailing `.png`/`.pdf` extension (any case), replaces path separators,
 * Windows-reserved characters and control characters with `_`, bounds the result to [maxLength]
 * characters and returns [fallback] when nothing usable is left. Pure (display data only).
 */
internal fun sanitizedExportTitleBase(title: String, fallback: String, maxLength: Int): String {
    var trimmed = title.trim()
    if (trimmed.endsWith(PNG_EXTENSION, ignoreCase = true)) {
        trimmed = trimmed.dropLast(PNG_EXTENSION.length)
    } else if (trimmed.endsWith(PDF_EXTENSION, ignoreCase = true)) {
        trimmed = trimmed.dropLast(PDF_EXTENSION.length)
    }
    val sanitized = buildString(trimmed.length) {
        trimmed.forEach { character ->
            val illegal = character == '/' || character == '\\' || character == ':' ||
                character == '*' || character == '?' || character == '"' ||
                character == '<' || character == '>' || character == '|' ||
                character.isISOControl()
            append(if (illegal) '_' else character)
        }
    }.trim().trimEnd('.').take(maxLength.coerceAtLeast(1)).trim()
    return sanitized.ifEmpty { fallback }
}

private const val PNG_EXTENSION = ".png"
private const val PDF_EXTENSION = ".pdf"
