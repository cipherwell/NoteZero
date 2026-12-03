package com.cipherwell.notezero.ui.sketch

/**
 * Suggested SAF file names for the explicit flattened sketch export.
 *
 * Pure Kotlin (no Android imports) so the naming rules are JVM-testable: the result is display
 * data handed to the system `CreateDocument` picker, never a path. The title is bounded,
 * path separators and control characters become `_`, a known image/PDF extension is dropped so
 * `<title>-sketch.png` never becomes `foo.png-sketch.png`, and a blank title falls back to
 * [SKETCH_EXPORT_FALLBACK_BASE]. No sketch content other than the user-visible title is used.
 */

/** Fallback base name when the sketch title is blank or only whitespace. */
internal const val SKETCH_EXPORT_FALLBACK_BASE: String = "drawing"

/** Maximum length of the title-derived base, before the `-sketch.<ext>` suffix. */
internal const val SKETCH_EXPORT_MAX_BASE_LENGTH: Int = 64

/** Suffix appended to the title-derived base for both export formats. */
internal const val SKETCH_EXPORT_NAME_SUFFIX: String = "-sketch"

internal const val SKETCH_EXPORT_PNG_EXTENSION: String = ".png"

internal const val SKETCH_EXPORT_PDF_EXTENSION: String = ".pdf"

/** Suggested `CreateDocument` name for a flattened PNG copy of a sketch titled [title]. */
internal fun sketchExportPngName(title: String): String =
    sketchExportBase(title) + SKETCH_EXPORT_NAME_SUFFIX + SKETCH_EXPORT_PNG_EXTENSION

/** Suggested `CreateDocument` name for a flattened PDF copy of a sketch titled [title]. */
internal fun sketchExportPdfName(title: String): String =
    sketchExportBase(title) + SKETCH_EXPORT_NAME_SUFFIX + SKETCH_EXPORT_PDF_EXTENSION

/**
 * Sanitized, bounded base name derived from [title]: trims, drops one trailing `.png`/`.pdf`
 * extension (any case), replaces path separators and ISO control characters with `_`, bounds the
 * result to [SKETCH_EXPORT_MAX_BASE_LENGTH] characters and falls back to
 * [SKETCH_EXPORT_FALLBACK_BASE] when nothing usable is left.
 */
internal fun sketchExportBase(title: String): String {
    var trimmed = title.trim()
    if (trimmed.endsWith(SKETCH_EXPORT_PNG_EXTENSION, ignoreCase = true)) {
        trimmed = trimmed.dropLast(SKETCH_EXPORT_PNG_EXTENSION.length)
    } else if (trimmed.endsWith(SKETCH_EXPORT_PDF_EXTENSION, ignoreCase = true)) {
        trimmed = trimmed.dropLast(SKETCH_EXPORT_PDF_EXTENSION.length)
    }
    val sanitized = StringBuilder(trimmed.length)
    for (character in trimmed) {
        sanitized.append(
            when {
                character == '/' || character == '\\' || character.isISOControl() -> '_'
                else -> character
            },
        )
    }
    val bounded = sanitized.toString().trim().take(SKETCH_EXPORT_MAX_BASE_LENGTH).trim()
    return bounded.ifEmpty { SKETCH_EXPORT_FALLBACK_BASE }
}
