package com.cipherwell.notezero.ui.editor

/**
 * Suggested SAF file names for the explicit whole-note export.
 *
 * Pure Kotlin (no Android imports) so the rules are JVM-testable: the result is display data
 * handed to the system `CreateDocument` picker, never a path. A usable title becomes
 * `<title>-note.png/pdf`; a blank title falls back to the neutral [NOTE_WHOLE_EXPORT_FALLBACK_NAME]
 * (`note.png`/`note.pdf`). The title is sanitized/bounded by the shared export-title helper.
 */

/** Maximum length of the title-derived base, before the `-note` marker and the extension. */
internal const val NOTE_WHOLE_EXPORT_MAX_BASE_LENGTH: Int = 64

/** Marker appended to the title-derived base for both whole-note formats. */
internal const val NOTE_WHOLE_EXPORT_NAME_SUFFIX: String = "-note"

/** Neutral file name (without extension) used when the title has nothing usable left. */
internal const val NOTE_WHOLE_EXPORT_FALLBACK_NAME: String = "note"

/** Suggested `CreateDocument` name for the flattened PNG of a whole note titled [title]. */
internal fun noteWholeExportPngName(title: String): String = noteWholeExportName(title, "png")

/** Suggested `CreateDocument` name for the flattened PDF of a whole note titled [title]. */
internal fun noteWholeExportPdfName(title: String): String = noteWholeExportName(title, "pdf")

/** Suggested file name for a whole-note export; the extension is appended exactly once. */
internal fun noteWholeExportName(title: String, extension: String): String {
    val base = sanitizedExportTitleBase(
        title = title,
        fallback = "",
        maxLength = NOTE_WHOLE_EXPORT_MAX_BASE_LENGTH,
    )
    return if (base.isEmpty()) {
        "$NOTE_WHOLE_EXPORT_FALLBACK_NAME.${extension.lowercase()}"
    } else {
        base + NOTE_WHOLE_EXPORT_NAME_SUFFIX + "." + extension.lowercase()
    }
}
