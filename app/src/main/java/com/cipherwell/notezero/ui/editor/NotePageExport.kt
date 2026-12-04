package com.cipherwell.notezero.ui.editor

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.view.View
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.annotation.StringRes
import com.cipherwell.notezero.R
import com.cipherwell.notezero.data.NoteRepository
import com.cipherwell.notezero.ui.theme.NoteZeroSpacing
import com.cipherwell.notezero.ui.theme.NoteZeroType
import java.io.ByteArrayOutputStream
import kotlin.math.min

/**
 * Increment-25 **ink-inclusive note page export** (PNG/PDF).
 *
 * The editor's only plaintext egress for a page: the user always sees an explicit unencrypted
 * warning first, then the current page viewport (typed content, paper template and the
 * decrypted ink layer as displayed) is captured to an in-memory [Bitmap], then one SAF
 * `CreateDocument` picker chooses the destination. Nothing is written to a cache, sidecar or
 * app-private file: the only write is the user-chosen `content://` URI. The captured bitmap and
 * the encoded bytes are recycled/zeroed as soon as they are no longer needed, and nothing here
 * logs note content.
 *
 * Capture is a **viewport** capture: long notes are not stitched and, in Draw mode, the current
 * zoom/pan is included exactly as displayed. Full-note/paged export is explicitly out of scope.
 */

/** Flattened page format offered by the export warning. The MIME type is what SAF receives. */
internal enum class NotePageExportFormat(val mimeType: String, val extension: String) {
    PNG(mimeType = "image/png", extension = "png"),
    PDF(mimeType = "application/pdf", extension = "pdf"),
}

/** Non-secret outcome of one page-export attempt (never carries a title, body or ink). */
internal enum class NotePageExportOutcome {
    WRITTEN,
    CANCELLED,
    FAILED,

    /** The vault locked / the note left the index before the page could be written. */
    LOCKED,
}

/** Maps an outcome to its user-facing (content-free) string resource. */
@StringRes
internal fun notePageExportNoticeRes(outcome: NotePageExportOutcome): Int = when (outcome) {
    NotePageExportOutcome.WRITTEN -> R.string.editor_export_page_saved
    NotePageExportOutcome.CANCELLED -> R.string.editor_export_page_cancelled
    NotePageExportOutcome.FAILED -> R.string.editor_export_page_failed
    NotePageExportOutcome.LOCKED -> R.string.editor_export_page_locked
}

/**
 * Seam between the editor and the platform page rasterisation. Production draws the
 * `LocalView` root into a software bitmap and crops the tracked page bounds; Robolectric tests
 * inject a fake so the flow can be asserted without a real window.
 *
 * Must run on the main (view) thread: it paints a live view hierarchy. Never throws — returns
 * null for zero-size bounds, a recycled/failed bitmap or an OOM, and the caller discards.
 */
fun interface NotePageCapture {
    fun capture(root: View, crop: Rect): Bitmap?
}

/**
 * Production capture: paints [root] into an ARGB bitmap at its full on-screen size, then crops
 * [crop] (root-local coordinates from [captureCropInRoot]) out of it. The full-size scratch
 * bitmap is recycled; only the cropped page bitmap is returned. Nothing is cached or logged.
 */
class AndroidNotePageCapture : NotePageCapture {

    override fun capture(root: View, crop: Rect): Bitmap? {
        if (root.width <= 0 || root.height <= 0) return null
        if (crop.width() <= 0 || crop.height() <= 0) return null
        var scratch: Bitmap? = null
        return try {
            val full = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            scratch = full
            root.draw(Canvas(full))
            val bounded = Rect(crop)
            if (!bounded.intersect(0, 0, root.width, root.height)) return null
            if (bounded.width() <= 0 || bounded.height() <= 0) return null
            val page = if (bounded.left == 0 && bounded.top == 0 &&
                bounded.right == root.width && bounded.bottom == root.height
            ) {
                // The whole root is the page: hand it over instead of copying, and do not
                // recycle it in the finally block.
                scratch = null
                full
            } else {
                Bitmap.createBitmap(full, bounded.left, bounded.top, bounded.width(), bounded.height())
            }
            page
        } catch (_: Throwable) {
            null
        } finally {
            scratch?.recycle()
        }
    }
}

/**
 * Converts Compose's window-relative page bounds into root-local capture coordinates.
 *
 * `LayoutCoordinates.boundsInWindow()` is relative to the app window, while `View.draw` paints
 * the root at `(0,0)` of the capture bitmap. The root's on-screen position and its window-relative
 * position give the window origin on screen, which rebases the bounds onto the root view.
 */
internal fun captureCropInRoot(boundsInWindow: Rect, root: View): Rect {
    if (boundsInWindow.width() <= 0 || boundsInWindow.height() <= 0) return Rect()
    val rootOnScreen = IntArray(2).also(root::getLocationOnScreen)
    val rootInWindow = IntArray(2).also(root::getLocationInWindow)
    val windowOnScreenX = rootOnScreen[0] - rootInWindow[0]
    val windowOnScreenY = rootOnScreen[1] - rootInWindow[1]
    return Rect(
        boundsInWindow.left + windowOnScreenX - rootOnScreen[0],
        boundsInWindow.top + windowOnScreenY - rootOnScreen[1],
        boundsInWindow.right + windowOnScreenX - rootOnScreen[0],
        boundsInWindow.bottom + windowOnScreenY - rootOnScreen[1],
    )
}

/**
 * Seam between the page-export flow and the platform SAF `CreateDocument` picker.
 *
 * Two pick entry points because one `CreateDocument` contract has a fixed MIME type (PNG and
 * PDF are separate system pickers), plus one binary-safe write. Production wiring is
 * [rememberSafNotePageExportGateway]; Robolectric tests inject a fake so the warning gate, the
 * suggested name, the written bytes and the cancel/fail/lock paths are assertable without a
 * system activity.
 *
 * The gateway never keeps the encoded bytes: [write] receives the in-memory array exactly once
 * and only touches the user-chosen `content://` document.
 */
interface NotePageExportGateway {

    /** Opens the PNG create-document picker; [onPicked] receives the destination or null. */
    fun pickPng(name: String, onPicked: (Uri?) -> Unit)

    /** Opens the PDF create-document picker; [onPicked] receives the destination or null. */
    fun pickPdf(name: String, onPicked: (Uri?) -> Unit)

    /** Writes [bytes] to the user-chosen [uri]; false on any I/O problem (never throws). */
    fun write(uri: Uri, bytes: ByteArray): Boolean
}

/**
 * Production gateway: two SAF `CreateDocument` launchers (PNG + PDF) and a binary-safe,
 * truncating write into the returned document.
 *
 * A system picker is a separate activity, so launching it backgrounds the app; the picker is
 * bracketed exactly once with [NoteRepository.beginExternalActivity] /
 * [NoteRepository.endExternalActivity] like the other export flows, so that activity does not
 * auto-lock the vault mid-export. A vault that locked while the picker was open still fails
 * closed because the caller re-checks the session before writing.
 */
@Composable
internal fun rememberSafNotePageExportGateway(repository: NoteRepository): NotePageExportGateway {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<((Uri?) -> Unit)?>(null) }

    fun settle(uri: Uri?) {
        val callback = pending
        pending = null
        // End the deferral before handing the destination back: a vault that locked while the
        // picker was open must be seen as locked by the caller.
        repository.endExternalActivity()
        callback?.invoke(uri)
    }

    val pngLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(NotePageExportFormat.PNG.mimeType),
    ) { uri -> settle(uri) }
    val pdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(NotePageExportFormat.PDF.mimeType),
    ) { uri -> settle(uri) }

    return remember(context, repository, pngLauncher, pdfLauncher) {
        object : NotePageExportGateway {
            override fun pickPng(name: String, onPicked: (Uri?) -> Unit) {
                launch(pngLauncher, name, onPicked)
            }

            override fun pickPdf(name: String, onPicked: (Uri?) -> Unit) {
                launch(pdfLauncher, name, onPicked)
            }

            override fun write(uri: Uri, bytes: ByteArray): Boolean =
                writeNotePageExportBytes(context.contentResolver, uri, bytes)

            private fun launch(
                launcher: androidx.activity.result.ActivityResultLauncher<String>,
                name: String,
                onPicked: (Uri?) -> Unit,
            ) {
                // One picker at a time: a second request fails closed as a cancel.
                if (pending != null) {
                    onPicked(null)
                    return
                }
                pending = onPicked
                repository.beginExternalActivity()
                try {
                    launcher.launch(name)
                } catch (error: Throwable) {
                    pending = null
                    repository.endExternalActivity()
                    throw error
                }
            }
        }
    }
}

/**
 * Encodes a captured page bitmap into the flattened export bytes. Implementations must be pure
 * and in-memory (no `Context`, cache or file) and never throw; they run off the main thread.
 *
 * Injectable like the sketch export renderer: Robolectric has no native `PdfDocument`, so the
 * flow tests inject a fake while production uses [AndroidNotePageEncoder].
 */
interface NotePageEncoder {

    /** PNG bytes for the captured page, or null on failure. */
    fun encodePng(bitmap: Bitmap): ByteArray?

    /** One A4 PDF page (white/paper background, bitmap scaled to fit), or null on failure. */
    fun encodePdf(bitmap: Bitmap): ByteArray?
}

/**
 * Default encoder: `Bitmap.compress` for PNG and a native `PdfDocument` with a single A4 page
 * for PDF. Every bitmap/document is released in `finally`; no exception (including OOM) escapes
 * into the UI, and no plaintext file or cache is produced.
 */
class AndroidNotePageEncoder : NotePageEncoder {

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
        val pdf = PdfDocument()
        return try {
            val pageInfo = PdfDocument.PageInfo.Builder(
                PDF_PAGE_WIDTH_PT,
                PDF_PAGE_HEIGHT_PT,
                /* pageNumber = */ 1,
            ).create()
            val page = pdf.startPage(pageInfo)
            try {
                val canvas = page.canvas
                // Paper background first: the captured page fills the A4 sheet scaled-to-fit and
                // the margins stay paper-white instead of transparent.
                canvas.drawColor(Color.WHITE)
                val scale = min(
                    PDF_PAGE_WIDTH_PT.toFloat() / bitmap.width,
                    PDF_PAGE_HEIGHT_PT.toFloat() / bitmap.height,
                )
                val drawWidth = bitmap.width * scale
                val drawHeight = bitmap.height * scale
                val left = (PDF_PAGE_WIDTH_PT - drawWidth) / 2f
                val top = (PDF_PAGE_HEIGHT_PT - drawHeight) / 2f
                val dest = RectF(left, top, left + drawWidth, top + drawHeight)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    isAntiAlias = true
                    isFilterBitmap = true
                    isDither = true
                }
                canvas.drawBitmap(bitmap, null, dest, paint)
            } finally {
                pdf.finishPage(page)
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
    }
}

/**
 * Writes flattened page [bytes] to the user-chosen [uri]. Binary-safe: the stream is opened in
 * truncating (`"wt"`) mode, falling back to the default mode some providers require, so
 * re-exporting to the same document never leaves stale trailing bytes. Returns false on any I/O
 * problem; no exception escapes.
 */
internal fun writeNotePageExportBytes(
    resolver: ContentResolver,
    uri: Uri,
    bytes: ByteArray,
): Boolean = runCatching {
    val stream = resolver.openOutputStream(uri, "wt")
        ?: resolver.openOutputStream(uri)
        ?: return@runCatching false
    stream.use { output -> output.write(bytes) }
    true
}.getOrDefault(false)

/**
 * One captured page that has not reached the picker result yet. Holds the **only** plaintext
 * copy in memory; [discard] recycles it so a cancel, lock, failure or screen disposal never
 * leaves the raster around.
 */
internal class PendingNotePageExport(
    val format: NotePageExportFormat,
    val bitmap: Bitmap,
) {
    fun discard() {
        runCatching { bitmap.recycle() }
    }
}

/**
 * The explicit "this writes an UNENCRYPTED flattened page outside the vault" gate. Shown before
 * every export: PNG/PDF choose the format, Cancel (and Back) write nothing.
 */
@Composable
internal fun NotePageExportWarningDialog(
    onPng: () -> Unit,
    onPdf: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("editor_export_page_warning"),
        title = {
            Text(
                text = stringResource(R.string.editor_export_page_warning_title),
                style = NoteZeroType.Heading,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.editor_export_page_warning),
                style = NoteZeroType.Callout,
            )
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(NoteZeroSpacing.xs)) {
                TextButton(
                    onClick = onPng,
                    modifier = Modifier
                        .heightIn(min = NoteZeroSpacing.minTarget)
                        .testTag("editor_export_page_png"),
                ) { Text(stringResource(R.string.editor_export_page_png), style = NoteZeroType.Callout) }
                TextButton(
                    onClick = onPdf,
                    modifier = Modifier
                        .heightIn(min = NoteZeroSpacing.minTarget)
                        .testTag("editor_export_page_pdf"),
                ) { Text(stringResource(R.string.editor_export_page_pdf), style = NoteZeroType.Callout) }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("editor_export_page_cancel"),
            ) { Text(stringResource(R.string.editor_export_page_cancel)) }
        },
    )
}
