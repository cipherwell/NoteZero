package com.cipherwell.notezero.ui.sketch

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.cipherwell.notezero.data.NoteRepository

/**
 * Seam between the flattened sketch export and the platform SAF `CreateDocument` picker.
 *
 * Two entry points because a single `CreateDocument` contract has a fixed MIME type: PNG and PDF
 * are separate system pickers. Production wiring is [rememberSafSketchExportGateway]; Robolectric
 * tests inject a fake so the warning dialog, the suggested name, the exported bytes and the
 * cancelled/failed paths can be asserted without launching a system activity.
 *
 * Security: the gateway never holds the rendered bytes; [write] is handed the in-memory array
 * exactly once, after the destination is known, and only [write] touches the chosen
 * `content://` document.
 */
interface SketchExportGateway {

    /** Opens the PNG create-document picker; [onPicked] receives the destination or null. */
    fun pickPng(name: String, onPicked: (Uri?) -> Unit)

    /** Opens the PDF create-document picker; [onPicked] receives the destination or null. */
    fun pickPdf(name: String, onPicked: (Uri?) -> Unit)

    /** Writes [bytes] to the user-chosen [uri]; false on any I/O problem (never throws). */
    fun write(uri: Uri, bytes: ByteArray): Boolean
}

internal const val SKETCH_EXPORT_PNG_MIME_TYPE: String = "image/png"
internal const val SKETCH_EXPORT_PDF_MIME_TYPE: String = "application/pdf"

/**
 * Production gateway: two SAF `CreateDocument` launchers (PNG + PDF) plus a binary-safe,
 * truncating write into the returned `content://` document.
 *
 * Lock handling — a system picker is a separate activity, so launching it backgrounds the app.
 * The picker is bracketed exactly once with [NoteRepository.beginExternalActivity] /
 * [NoteRepository.endExternalActivity], the same deferral the attachment and PDF export flows
 * use, so the SAF activity does not auto-lock the vault mid-export. If the launcher cannot be
 * started (no SAF handler) the bracket is settled and the failure is rethrown so the studio can
 * show its non-secret failure notice.
 */
@Composable
internal fun rememberSafSketchExportGateway(repository: NoteRepository): SketchExportGateway {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<((Uri?) -> Unit)?>(null) }

    fun settle(uri: Uri?) {
        val callback = pending
        pending = null
        // End the bracket before handing the destination back, exactly like the attachment and
        // PDF export flows: a vault that locked while the picker was open must fail closed.
        repository.endExternalActivity()
        callback?.invoke(uri)
    }

    val pngLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(SKETCH_EXPORT_PNG_MIME_TYPE),
    ) { uri -> settle(uri) }
    val pdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(SKETCH_EXPORT_PDF_MIME_TYPE),
    ) { uri -> settle(uri) }

    return remember(context, repository, pngLauncher, pdfLauncher) {
        object : SketchExportGateway {
            override fun pickPng(name: String, onPicked: (Uri?) -> Unit) {
                launch(pngLauncher, name, onPicked)
            }

            override fun pickPdf(name: String, onPicked: (Uri?) -> Unit) {
                launch(pdfLauncher, name, onPicked)
            }

            override fun write(uri: Uri, bytes: ByteArray): Boolean =
                writeSketchExportBytes(context.contentResolver, uri, bytes)

            private fun launch(
                launcher: androidx.activity.result.ActivityResultLauncher<String>,
                name: String,
                onPicked: (Uri?) -> Unit,
            ) {
                if (pending != null) return
                pending = onPicked
                repository.beginExternalActivity()
                try {
                    launcher.launch(name)
                } catch (error: Throwable) {
                    // No SAF handler / launcher already used: settle the deferral and rethrow so
                    // the caller reports a plain failure instead of leaving the bracket armed.
                    pending = null
                    repository.endExternalActivity()
                    throw error
                }
            }
        }
    }
}

/**
 * Writes pre-rendered flattened sketch [bytes] to the user-chosen [uri]. Binary-safe and
 * truncating (`"wt"`, falling back to the default mode some providers require) so re-exporting
 * to the same document never leaves stale trailing bytes. Returns false on any I/O problem; no
 * exception escapes into the UI.
 */
internal fun writeSketchExportBytes(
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
