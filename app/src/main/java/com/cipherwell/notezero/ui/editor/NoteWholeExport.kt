package com.cipherwell.notezero.ui.editor

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.cipherwell.notezero.R
import com.cipherwell.notezero.ui.theme.NoteZeroSpacing
import com.cipherwell.notezero.ui.theme.NoteZeroType
import java.io.ByteArrayOutputStream
import kotlin.math.min

/**
 * Increment-27 **whole-note export/print** (scroll-stitched capture).
 *
 * The page export flattens only the current viewport; this export scrolls the rendered note from
 * top to bottom, captures one viewport tile per step into memory, and stitches the tiles into a
 * single long bitmap using an overlap so no row is missing or duplicated. The result is the whole
 * note (typed content, paper template and decrypted ink) — not a persisted page model, just a
 * viewport-stitching implementation.
 *
 * Security matches the page export: the explicit unencrypted warning comes first, everything is
 * in memory, the only file write is the user-chosen SAF URI (or the system print destination),
 * bitmaps/bytes are recycled/zeroed, lock rechecks bracket capture and write, and nothing logs
 * note content.
 *
 * Bounds: [NOTE_WHOLE_MAX_LONG_EDGE_PX] long edge and [NOTE_WHOLE_MAX_PIXELS] pixels; a longer
 * note fails with `editor_export_note_too_large` before a single tile is captured.
 */

/** What the whole-note warning offers; Print reuses the multi-page PDF encoding. */
internal enum class WholeNoteExportFormat {
    PNG,
    PDF,
    PRINT,
}

/** Non-secret outcome of one whole-note export attempt (never carries content). */
internal enum class WholeNoteExportOutcome {
    WRITTEN,
    CANCELLED,
    FAILED,
    LOCKED,
    TOO_LARGE,
}

/** Maps an outcome to its user-facing (content-free) string resource. */
@StringRes
internal fun wholeNoteExportNoticeRes(outcome: WholeNoteExportOutcome): Int = when (outcome) {
    WholeNoteExportOutcome.WRITTEN -> R.string.editor_export_note_saved
    WholeNoteExportOutcome.CANCELLED -> R.string.editor_export_note_cancelled
    WholeNoteExportOutcome.FAILED -> R.string.editor_export_note_failed
    WholeNoteExportOutcome.LOCKED -> R.string.editor_export_note_locked
    WholeNoteExportOutcome.TOO_LARGE -> R.string.editor_export_note_too_large
}

/** Maximum long edge of the stitched whole-note bitmap (pixels). */
internal const val NOTE_WHOLE_MAX_LONG_EDGE_PX: Int = 16_000

/** Maximum pixel budget of the stitched bitmap: ~64 MiB at 4 bytes per pixel. */
internal const val NOTE_WHOLE_MAX_PIXELS: Long = 16_777_216L

/** Hard ceiling on captured tiles, independent of the size check (hostile scroll feedback). */
internal const val MAX_WHOLE_NOTE_TILES: Int = 512

/** Overlap fraction of the viewport used between consecutive tiles. */
internal const val NOTE_WHOLE_OVERLAP_FRACTION: Float = 0.05f

/** Overlap bounds in pixels (the contract's suggested 24–48 px window). */
internal const val NOTE_WHOLE_MIN_OVERLAP_PX: Int = 24
internal const val NOTE_WHOLE_MAX_OVERLAP_PX: Int = 48

/**
 * One captured viewport tile: [bitmap] is exactly the visible note page area, and [offsetPx] is
 * the scroll offset (content pixels) its first row represents.
 */
internal class NoteTile(
    val bitmap: Bitmap,
    val offsetPx: Int,
)

/**
 * Stitches captured viewport [tiles] top-to-bottom into one long bitmap of [contentHeightPx] rows.
 *
 * Tiles are placed at their recorded [NoteTile.offsetPx] (content coordinates). The first tile
 * must start at row 0 and every later tile must overlap the already-covered rows (a gap fails
 * closed); only the not-yet-covered part of each tile is copied, so the overlap never duplicates
 * rows. The result is cropped to [contentHeightPx]; tiles ending below it are cropped.
 *
 * Returns null (never throws, never leaks the destination bitmap) for empty/inconsistent input,
 * a gap, a recycled/mismatched tile, a content height not fully covered, or when the result would
 * exceed [maxLongEdgePx] / [maxPixels] (including allocation failure).
 */
internal fun stitchNoteTiles(
    tiles: List<NoteTile>,
    contentHeightPx: Int,
    widthPx: Int,
    overlapPx: Int,
    maxLongEdgePx: Int = NOTE_WHOLE_MAX_LONG_EDGE_PX,
    maxPixels: Long = NOTE_WHOLE_MAX_PIXELS,
): Bitmap? {
    if (tiles.isEmpty() || contentHeightPx <= 0 || widthPx <= 0 || overlapPx < 0) return null
    if (contentHeightPx > maxLongEdgePx || widthPx > maxLongEdgePx) return null
    if (widthPx.toLong() * contentHeightPx.toLong() > maxPixels) return null
    val ordered = tiles.sortedBy { it.offsetPx }
    if (ordered.first().offsetPx != 0) return null
    if (ordered.any { tile ->
            tile.offsetPx < 0 || tile.bitmap.isRecycled ||
                tile.bitmap.width != widthPx || tile.bitmap.height <= overlapPx
        }
    ) {
        return null
    }
    var destination: Bitmap? = null
    return try {
        val stitched = Bitmap.createBitmap(widthPx, contentHeightPx, Bitmap.Config.ARGB_8888)
        destination = stitched
        // Rows are copied 1:1 with get/setPixels (not Canvas): the stitch is then identical on the
        // platform and in Robolectric, and needs no scaling/filtering semantics.
        val row = IntArray(widthPx)
        var coveredEnd = 0
        for (tile in ordered) {
            if (coveredEnd >= contentHeightPx) break
            // A tile whose top is below the covered rows would leave a gap: fail closed.
            if (tile.offsetPx > coveredEnd) return null
            val sourceTop = (coveredEnd - tile.offsetPx).coerceAtLeast(0)
            val copyHeight = min(tile.bitmap.height - sourceTop, contentHeightPx - coveredEnd)
            if (copyHeight <= 0) return null
            for (index in 0 until copyHeight) {
                tile.bitmap.getPixels(row, 0, widthPx, 0, sourceTop + index, widthPx, 1)
                stitched.setPixels(row, 0, widthPx, 0, coveredEnd + index, widthPx, 1)
            }
            coveredEnd += copyHeight
        }
        // Every content row must be covered by some tile; a short last tile fails closed.
        if (coveredEnd < contentHeightPx) return null
        destination = null
        stitched
    } catch (_: Throwable) {
        null
    } finally {
        destination?.let { runCatching { it.recycle() } }
    }
}

/**
 * Encodes a stitched whole-note bitmap. Implementations must be pure and in-memory (no Context,
 * cache or file), must never throw, and run off the main thread.
 *
 * A separate seam from [NotePageEncoder] because the whole-note PDF is **multi-page** (the long
 * bitmap is split into A4 page slices); tests inject a fake like the page encoder.
 */
interface NotePageFullEncoder {

    /** PNG bytes for the whole stitched note, or null on failure. */
    fun encodePng(bitmap: Bitmap): ByteArray?

    /** Multi-page A4 PDF with the long bitmap split into page slices, or null on failure. */
    fun encodePdf(bitmap: Bitmap): ByteArray?
}

/**
 * Default whole-note encoder: PNG compression for the long bitmap and a native `PdfDocument` with
 * one A4 page per slice for PDF. The slice height in source pixels keeps the A4 aspect ratio, so
 * each page is the note page width scaled to the paper; the last slice may be shorter (the
 * remaining paper stays white). Every document is closed in `finally`, no exception escapes, and
 * no plaintext file or cache is produced.
 */
class AndroidNotePageFullEncoder(
    private val pageWidthPt: Int = PDF_PAGE_WIDTH_PT,
    private val pageHeightPt: Int = PDF_PAGE_HEIGHT_PT,
) : NotePageFullEncoder {

    override fun encodePng(bitmap: Bitmap): ByteArray? = try {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            null
        } else {
            ByteArrayOutputStream().use { output ->
                if (bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, output)) {
                    output.toByteArray().takeIf { it.isNotEmpty() }
                } else {
                    null
                }
            }
        }
    } catch (_: Throwable) {
        null
    }

    override fun encodePdf(bitmap: Bitmap): ByteArray? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        val sliceHeightPx = ((bitmap.width.toLong() * pageHeightPt) / pageWidthPt)
            .toInt()
            .coerceAtLeast(1)
        val pageCount = ((bitmap.height.toLong() + sliceHeightPx - 1) / sliceHeightPx).toInt()
        if (pageCount <= 0 || pageCount > MAX_PDF_PAGES) return null
        val pdf = PdfDocument()
        return try {
            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                isAntiAlias = true
                isFilterBitmap = true
                isDither = true
            }
            val scale = pageWidthPt.toFloat() / bitmap.width
            for (index in 0 until pageCount) {
                val topPx = index * sliceHeightPx
                val slicePx = min(sliceHeightPx, bitmap.height - topPx)
                if (slicePx <= 0) break
                val pageInfo = PdfDocument.PageInfo.Builder(
                    pageWidthPt,
                    pageHeightPt,
                    index + 1,
                ).create()
                val page = pdf.startPage(pageInfo)
                try {
                    val canvas = page.canvas
                    // Paper background: the slice fills the page width and keeps its aspect.
                    canvas.drawColor(Color.WHITE)
                    canvas.drawBitmap(
                        bitmap,
                        Rect(0, topPx, bitmap.width, topPx + slicePx),
                        RectF(0f, 0f, pageWidthPt.toFloat(), slicePx * scale),
                        paint,
                    )
                } finally {
                    pdf.finishPage(page)
                }
            }
            ByteArrayOutputStream().use { output ->
                pdf.writeTo(output)
                output.toByteArray().takeIf { it.isNotEmpty() }
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { pdf.close() }
        }
    }

    private companion object {
        /** Lossless: the page text is raster, so compression quality has no effect on PNG. */
        const val PNG_QUALITY = 100

        /** A4 portrait in PostScript points (1/72 inch). */
        const val PDF_PAGE_WIDTH_PT = 595
        const val PDF_PAGE_HEIGHT_PT = 842

        /** Hard ceiling for one export, independent of the pixel bound above. */
        const val MAX_PDF_PAGES = 512
    }
}

/**
 * Stitched whole-note bytes held between the SAF picker launch and its result. Owns the only
 * plaintext copy until the write; [discard] zeroes it on cancel/lock/failure/disposal.
 */
internal class PendingWholeNoteExport(
    val format: WholeNoteExportFormat,
    val bytes: ByteArray,
) {
    fun discard() {
        bytes.fill(0)
    }
}

/**
 * The explicit "export the whole UNENCRYPTED note" warning. Shown before every whole-note export:
 * PNG/PDF choose a file format, Print hands the flattened multi-page PDF to the system print
 * service, Cancel (and Back) write nothing.
 */
@Composable
internal fun WholeNoteExportWarningDialog(
    onPng: () -> Unit,
    onPdf: () -> Unit,
    onPrint: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("editor_export_note_warning"),
        title = {
            Text(
                text = stringResource(R.string.editor_export_note_warning_title),
                style = NoteZeroType.Heading,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.editor_export_note_warning),
                style = NoteZeroType.Callout,
            )
        },
        confirmButton = {
            Column {
                TextButton(
                    onClick = onPng,
                    modifier = Modifier
                        .heightIn(min = NoteZeroSpacing.minTarget)
                        .testTag("editor_export_note_png"),
                ) { Text(stringResource(R.string.editor_export_note_png), style = NoteZeroType.Callout) }
                TextButton(
                    onClick = onPdf,
                    modifier = Modifier
                        .heightIn(min = NoteZeroSpacing.minTarget)
                        .testTag("editor_export_note_pdf"),
                ) { Text(stringResource(R.string.editor_export_note_pdf), style = NoteZeroType.Callout) }
                TextButton(
                    onClick = onPrint,
                    modifier = Modifier
                        .heightIn(min = NoteZeroSpacing.minTarget)
                        .testTag("editor_export_note_print"),
                ) { Text(stringResource(R.string.editor_export_note_print), style = NoteZeroType.Callout) }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("editor_export_note_cancel"),
            ) { Text(stringResource(R.string.editor_export_note_cancel)) }
        },
    )
}
