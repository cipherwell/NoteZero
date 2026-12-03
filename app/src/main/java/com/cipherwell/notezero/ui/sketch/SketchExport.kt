package com.cipherwell.notezero.ui.sketch

import android.graphics.pdf.PdfDocument
import com.cipherwell.notezero.model.SketchDocument
import java.io.ByteArrayOutputStream

/**
 * Seam between the drawing studio and the two flattened export encoders.
 *
 * The studio calls exactly one method per explicit export, off the main thread. Implementations
 * must be pure and in-memory: no `Context`, no file, no cache directory and no logging. Both
 * methods return null when the document has no content or the encoding fails, and never throw
 * (hostile/oversized input is bounded by the frozen [SketchDocument] model). Tests inject a fake
 * so the warning/SAF/lock flow can be asserted without a native PDF encoder.
 */
interface SketchExportRenderer {

    /** Flattened PNG bytes, bounded like the preview renderer, or null on empty/failure. */
    fun renderPng(document: SketchDocument): ByteArray?

    /** A one-A4-page PDF of the flattened page, or null on empty/failure. */
    fun renderPdf(document: SketchDocument): ByteArray?
}

/**
 * Default export renderer: the preview PNG path and a native `PdfDocument` that both paint the
 * page through the same [SketchRenderer.drawPage] helper, so the bitmap and the PDF cannot drift.
 *
 * Security: everything is encoded into a heap array and handed straight to the user-chosen SAF
 * destination. The PNG bitmaps are recycled and the PDF document is closed in `finally`, and no
 * exception (including `OutOfMemoryError`) escapes into the UI.
 */
class AndroidSketchExportRenderer : SketchExportRenderer {

    override fun renderPng(document: SketchDocument): ByteArray? = try {
        SketchRenderer.renderPng(document, SketchRenderer.MAX_DIMENSION_PX)
    } catch (_: Throwable) {
        // The preview path is bounded and guarded already; this is the never-throw belt.
        null
    }

    override fun renderPdf(document: SketchDocument): ByteArray? {
        if (document.isEmpty) return null
        val pdf = PdfDocument()
        return try {
            val pageInfo = PdfDocument.PageInfo.Builder(
                PDF_PAGE_WIDTH_PT,
                PDF_PAGE_HEIGHT_PT,
                /* pageNumber = */ 1,
            ).create()
            val page = pdf.startPage(pageInfo)
            try {
                SketchRenderer.drawPage(
                    canvas = page.canvas,
                    document = document,
                    widthPx = PDF_PAGE_WIDTH_PT,
                    heightPx = PDF_PAGE_HEIGHT_PT,
                )
            } finally {
                pdf.finishPage(page)
            }
            ByteArrayOutputStream().use { out ->
                pdf.writeTo(out)
                out.toByteArray().takeIf { it.isNotEmpty() }
            }
        } catch (_: Throwable) {
            null
        } finally {
            try {
                pdf.close()
            } catch (_: Throwable) {
                // Closing an already-failed document is best effort; the export already failed.
            }
        }
    }

    companion object {
        /** A4 portrait width in PostScript points (1/72 inch). */
        const val PDF_PAGE_WIDTH_PT: Int = 595

        /** A4 portrait height in PostScript points (1/72 inch). */
        const val PDF_PAGE_HEIGHT_PT: Int = 842
    }
}
