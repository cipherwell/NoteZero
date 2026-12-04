package com.cipherwell.notezero.ui.editor

import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import com.cipherwell.notezero.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cipherwell.notezero.data.NoteRepository
import com.cipherwell.notezero.data.VaultStatus
import com.cipherwell.notezero.model.AttachmentRef
import com.cipherwell.notezero.model.BlockDocument
import com.cipherwell.notezero.model.ItemKind
import com.cipherwell.notezero.model.MarkdownBlockCodec
import com.cipherwell.notezero.model.SketchTemplate
import com.cipherwell.notezero.ui.attachments.AttachmentController
import com.cipherwell.notezero.ui.attachments.AttachmentStrip
import com.cipherwell.notezero.ui.attachments.AttachmentViewerScreen
import com.cipherwell.notezero.ui.locks.LockBiometricPrompt
import com.cipherwell.notezero.ui.locks.LockTargetKind
import com.cipherwell.notezero.ui.locks.LockVisibility
import com.cipherwell.notezero.ui.locks.LockedNoteGate
import com.cipherwell.notezero.ui.locks.LockedTarget
import com.cipherwell.notezero.ui.locks.ReauthDialog
import com.cipherwell.notezero.ui.locks.rememberLockReauthController
import com.cipherwell.notezero.ui.sketch.SketchInkRow
import com.cipherwell.notezero.ui.sketch.SketchToolRow
import com.cipherwell.notezero.ui.sketch.SketchTool
import com.cipherwell.notezero.ui.theme.LocalNoteZeroColors
import com.cipherwell.notezero.ui.theme.NoteZeroSpacing
import com.cipherwell.notezero.ui.theme.NoteZeroType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Markdown note editor: source editing with a live block preview, autosave (≈800 ms
 * debounce) and an explicit save when leaving. The preview is rendered from
 * [MarkdownBlockCodec]; checklist taps rewrite the Markdown source (no side table).
 *
 * Phase 19 adds a third **Draw** mode next to Edit/Preview: the rendered note is the paper
 * background and a transparent encrypted vector ink layer overlays the content
 * ([NoteInkOverlay] inside [MarkdownPreview]'s scroll content). Ink reuses the studio's
 * `SketchEditorState`/`SketchCanvasDrawing`/palette and is persisted (debounced) through the
 * repository-owned `NoteRepository.saveSketch` — never as a PNG attachment, cache or file.
 * Back leaves Draw mode first. Text editing, the keyboard and table actions are disabled
 * while drawing.
 *
 * The attachment strip sits between the title and the body. Its [AttachmentController]
 * owns the encrypted import/view/export/delete flow and brackets every system picker
 * with the repository's external-activity deferral; tests may inject one, otherwise the
 * screen creates and closes its own.
 *
 * All decrypted content stays in [EditorViewModel] memory; this composable never logs it.
 *
 * Export egress is explicit and warns every time: the overflow menu offers the current
 * **page** export (flattened PNG/PDF/print of the visible viewport) and the **whole note** export
 * (the note is scrolled top-to-bottom, its viewport tiles are stitched in memory, then written as
 * one long PNG or a multi-page A4 PDF, or printed). Both are in-memory only, bracketed SAF/print
 * activities, lock-rechecked before capture and before write, and recycle/zero every bitmap/byte.
 *
 * Locked-content gate (decision #15): if the note is locked and this session has not
 * re-authenticated for it, the editor renders [LockedNoteGate] **before** creating the
 * [EditorViewModel] — the note's title/body are never loaded into editor state while it is
 * masked, and re-arming the lock from anywhere re-renders the gate immediately.
 */
private const val MIN_ZOOM = 1f
private const val MAX_ZOOM = 3f
private const val ZOOM_STEP = 1.5f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteEditorScreen(
    repository: NoteRepository,
    itemId: String,
    onClose: () -> Unit,
    attachmentController: AttachmentController? = null,
    /** Injectable only for tests; production uses the device presence prompt. */
    biometricPrompt: LockBiometricPrompt? = null,
    /** Page rasterisation seam for the ink-inclusive page export; tests inject a fake. */
    pageCapture: NotePageCapture = remember { AndroidNotePageCapture() },
    /** SAF destination picker + write for the page export; tests inject a fake. */
    pageExportGateway: NotePageExportGateway = rememberSafNotePageExportGateway(repository),
    /** Flattened page encoder; tests inject a fake (Robolectric has no native PDF encoder). */
    pageEncoder: NotePageEncoder = remember { AndroidNotePageEncoder() },
    /** System print dialog seam for the page export; tests inject a fake. */
    pagePrintGateway: NotePagePrintGateway = rememberSystemNotePagePrintGateway(repository),
    /** Whole-note stitched bitmap encoder (multi-page PDF); tests inject a fake. */
    wholeNoteEncoder: NotePageFullEncoder = remember { AndroidNotePageFullEncoder() },
    /** Max long edge of the stitched whole-note bitmap; exposed so tests can force the cap. */
    wholePageMaxLongEdgePx: Int = NOTE_WHOLE_MAX_LONG_EDGE_PX,
    /** Max pixel budget of the stitched whole-note bitmap; exposed for the same reason. */
    wholePageMaxPixels: Long = NOTE_WHOLE_MAX_PIXELS,
    /**
     * Suspends until the next Compose frame between whole-note capture steps, so a mode/zoom/
     * scroll change is laid out before the next tile. Production uses the frame clock; tests pass
     * a no-op so the stitched flow is deterministic without a real display.
     */
    wholeNoteAwaitFrame: suspend () -> Unit = { withFrameNanos { } },
    /** Dispatcher for the page encode; capture itself must paint the view on the main thread. */
    exportDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val items by repository.items.collectAsStateWithLifecycle()
    val verifiedLockedIds by repository.verifiedLockedIds.collectAsStateWithLifecycle()
    val reauth = rememberLockReauthController(repository, biometricPrompt)
    val lockedGate = items.firstOrNull { it.id == itemId }?.locked == true &&
        itemId !in verifiedLockedIds
    if (lockedGate) {
        LockedNoteGate(
            onReveal = { reauth.request(LockedTarget(itemId, LockTargetKind.NOTE)) },
            onClose = onClose,
        )
        ReauthDialog(reauth)
        return
    }

    val viewModel: EditorViewModel = viewModel(
        key = "editor_$itemId",
        factory = EditorViewModelFactory(repository, itemId),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val ownedAttachmentController = remember(repository) { AttachmentController(repository) }
    val attachmentsController = attachmentController ?: ownedAttachmentController
    DisposableEffect(ownedAttachmentController) {
        onDispose { ownedAttachmentController.close() }
    }

    val attachments: List<AttachmentRef> = remember(items, itemId) {
        // A locked+unverified note never reaches this branch (gated above), so this list
        // only ever contains attachment names the session is allowed to see.
        items.firstOrNull { it.id == itemId }?.attachments.orEmpty()
    }
    var viewingAttachment by remember { mutableStateOf<AttachmentRef?>(null) }

    var editorMode by rememberSaveable { mutableStateOf(EditorMode.EDIT) }
    var monospace by rememberSaveable { mutableStateOf(false) }
    var showTableDialog by rememberSaveable { mutableStateOf(false) }
    var showInkClearDialog by rememberSaveable { mutableStateOf(false) }
    var inkClearedNotice by remember { mutableStateOf(false) }
    var panMode by rememberSaveable { mutableStateOf(false) }
    // One scroll position shared by Draw and Preview, so two-finger Draw scrolling and mode
    // switches keep the note's place.
    val noteScrollState = rememberScrollState()
    var zoom by rememberSaveable { mutableStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val drawing = editorMode == EditorMode.DRAW

    // ---- Ink-inclusive page export (increment 25) --------------------------------
    // The page bounds are tracked in window coordinates and rebased onto the root view for
    // the capture; the captured bitmap lives only in memory until it reaches the
    // user-chosen SAF destination. Nothing here logs title/body/ink.
    val rootView = LocalView.current
    var pageCrop by remember { mutableStateOf(Rect()) }
    val trackPageBounds = Modifier.onGloballyPositioned { coordinates ->
        val bounds = coordinates.boundsInWindow()
        pageCrop = captureCropInRoot(
            Rect(
                bounds.left.roundToInt(),
                bounds.top.roundToInt(),
                bounds.right.roundToInt(),
                bounds.bottom.roundToInt(),
            ),
            rootView,
        )
    }
    var exportWarningOpen by remember(itemId) { mutableStateOf(false) }
    var exportNotice by remember(itemId) { mutableStateOf<NotePageExportOutcome?>(null) }
    var pendingExport by remember(itemId) { mutableStateOf<PendingNotePageExport?>(null) }
    // True while the captured bitmap is being flattened off the main thread: a lock must not
    // recycle it mid-encode (the encode finishes microseconds later and discards it itself).
    var exportEncoding by remember(itemId) { mutableStateOf(false) }
    // Whole-note (scroll-stitched) export state. The stitched bytes held between the SAF picker
    // launch and its result are the only plaintext copy; tests inject the capture/encoder fakes.
    var wholeNoteWarningOpen by remember(itemId) { mutableStateOf(false) }
    var wholeNoteNotice by remember(itemId) { mutableStateOf<WholeNoteExportOutcome?>(null) }
    var pendingWholeNote by remember(itemId) { mutableStateOf<PendingWholeNoteExport?>(null) }
    var wholeNoteBusy by remember(itemId) { mutableStateOf(false) }
    val vaultStatus by repository.status.collectAsStateWithLifecycle()

    /**
     * True only when the flattened page may still be produced/written: the vault is UNLOCKED,
     * the note is still in the index and its content is revealed to this session. The SAF
     * picker is a separate activity, so a lock (idle/background) can land while it is open;
     * "locked ⇒ no plaintext output" is re-checked before capture and before writing.
     */
    fun canExportPageNow(): Boolean {
        if (repository.status.value != VaultStatus.UNLOCKED) return false
        val item = repository.items.value.firstOrNull { it.id == itemId } ?: return false
        return !LockVisibility.isItemMasked(item, repository.verifiedLockedIds.value)
    }

    /** Releases the captured raster (the only plaintext copy) and forgets the pending export. */
    fun discardPending(pending: PendingNotePageExport) {
        pending.discard()
        if (pendingExport === pending) pendingExport = null
    }

    /** Picker returned: flatten the captured page in memory and write it to the chosen URI. */
    fun handleExportDestination(pending: PendingNotePageExport, uri: Uri?) {
        if (pendingExport !== pending) {
            // The vault locked (or the screen was disposed) while the picker was open: the
            // page was already discarded and nothing may be written.
            return
        }
        if (uri == null) {
            discardPending(pending)
            exportNotice = NotePageExportOutcome.CANCELLED
            return
        }
        scope.launch {
            if (!canExportPageNow()) {
                discardPending(pending)
                exportNotice = NotePageExportOutcome.LOCKED
                return@launch
            }
            exportEncoding = true
            val bytes = try {
                // PNG compression / PDF layout are CPU work; the captured bitmap is immutable.
                withContext(exportDispatcher) {
                    when (pending.format) {
                        NotePageExportFormat.PNG -> pageEncoder.encodePng(pending.bitmap)
                        NotePageExportFormat.PDF -> pageEncoder.encodePdf(pending.bitmap)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            } finally {
                exportEncoding = false
            }
            // The page has been flattened: release the plaintext raster before touching disk.
            discardPending(pending)
            if (bytes == null || bytes.isEmpty()) {
                exportNotice = NotePageExportOutcome.FAILED
                return@launch
            }
            if (!canExportPageNow()) {
                bytes.fill(0)
                exportNotice = NotePageExportOutcome.LOCKED
                return@launch
            }
            val written = try {
                pageExportGateway.write(uri, bytes)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            } finally {
                // The flattened plaintext page must not linger past the user-chosen write.
                bytes.fill(0)
            }
            exportNotice = if (written) {
                NotePageExportOutcome.WRITTEN
            } else {
                NotePageExportOutcome.FAILED
            }
        }
    }

    /**
     * Captures the tracked page viewport (paper + rendered text + ink, exactly as displayed —
     * Draw includes the current zoom/pan) into memory. Returns null and sets [failureOutcome]
     * when the view cannot be rasterised, so every caller fails closed.
     */
    fun capturePageBitmap(failureOutcome: NotePageExportOutcome): Bitmap? {
        // Capture happens before the picker/dialog: this bitmap is the page exactly as shown;
        // long notes are a viewport, not stitched.
        val bitmap = try {
            pageCapture.capture(rootView, Rect(pageCrop))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            bitmap?.let { runCatching { it.recycle() } }
            exportNotice = failureOutcome
            return null
        }
        return bitmap
    }

    /** Warning confirmed with a format: capture the page viewport, then open the SAF picker. */
    fun startPageExport(format: NotePageExportFormat) {
        exportWarningOpen = false
        exportNotice = null
        if (!canExportPageNow()) {
            exportNotice = NotePageExportOutcome.LOCKED
            return
        }
        if (pendingExport != null) {
            // One page export at a time: a second request fails closed instead of mixing rasters.
            exportNotice = NotePageExportOutcome.FAILED
            return
        }
        val bitmap = capturePageBitmap(NotePageExportOutcome.FAILED) ?: return
        val pending = PendingNotePageExport(format, bitmap)
        pendingExport = pending
        val name = notePageExportName(viewModel.state.value.title, format)
        val onPicked: (Uri?) -> Unit = { uri -> handleExportDestination(pending, uri) }
        try {
            when (format) {
                NotePageExportFormat.PNG -> pageExportGateway.pickPng(name, onPicked)
                NotePageExportFormat.PDF -> pageExportGateway.pickPdf(name, onPicked)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // No SAF handler / launcher failure: no destination, nothing written.
            discardPending(pending)
            exportNotice = NotePageExportOutcome.FAILED
        }
    }

    /**
     * Warning confirmed with Print: flatten the captured page to one A4 PDF in memory, then hand
     * it to the system print dialog (an explicit, user-triggered plaintext egress). The bytes are
     * zeroed as soon as the gateway has accepted them; the gateway owns its own copy for the
     * asynchronous print write. A lock before launch discards everything and prints nothing.
     */
    fun startPagePrint() {
        exportWarningOpen = false
        exportNotice = null
        if (!canExportPageNow()) {
            exportNotice = NotePageExportOutcome.LOCKED
            return
        }
        if (pendingExport != null) {
            // One page export at a time: a second request fails closed instead of mixing rasters.
            exportNotice = NotePageExportOutcome.PRINT_FAILED
            return
        }
        val bitmap = capturePageBitmap(NotePageExportOutcome.PRINT_FAILED) ?: return
        val pending = PendingNotePageExport(NotePageExportFormat.PDF, bitmap)
        pendingExport = pending
        scope.launch {
            if (!canExportPageNow()) {
                discardPending(pending)
                exportNotice = NotePageExportOutcome.LOCKED
                return@launch
            }
            exportEncoding = true
            val bytes = try {
                // Printing always flattens to one A4 PDF page (the print document format).
                withContext(exportDispatcher) { pageEncoder.encodePdf(pending.bitmap) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            } finally {
                exportEncoding = false
            }
            // The flat page is in memory: release the captured raster before the print dialog.
            discardPending(pending)
            if (bytes == null || bytes.isEmpty()) {
                exportNotice = NotePageExportOutcome.PRINT_FAILED
                return@launch
            }
            if (!canExportPageNow()) {
                bytes.fill(0)
                exportNotice = NotePageExportOutcome.LOCKED
                return@launch
            }
            val launched = try {
                // The gateway copies the bytes before returning; print() may write them later.
                pagePrintGateway.print(NOTE_PAGE_PRINT_JOB_NAME, bytes)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            } finally {
                bytes.fill(0)
            }
            if (!launched) {
                exportNotice = NotePageExportOutcome.PRINT_FAILED
            }
        }
    }

    /** Releases whole-note pending bytes (the only plaintext copy) and forgets the pending export. */
    fun discardWholeNotePending(pending: PendingWholeNoteExport) {
        pending.discard()
        if (pendingWholeNote === pending) pendingWholeNote = null
    }

    /** SAF picker returned for a whole-note export: re-check the session, then write once. */
    fun handleWholeNoteDestination(pending: PendingWholeNoteExport, uri: Uri?) {
        if (pendingWholeNote !== pending) {
            // Locked or disposed while the picker was open: the bytes were already zeroed.
            return
        }
        if (uri == null) {
            discardWholeNotePending(pending)
            wholeNoteNotice = WholeNoteExportOutcome.CANCELLED
            return
        }
        scope.launch {
            if (!canExportPageNow()) {
                discardWholeNotePending(pending)
                wholeNoteNotice = WholeNoteExportOutcome.LOCKED
                return@launch
            }
            val bytes = pending.bytes
            val written = try {
                pageExportGateway.write(uri, bytes)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            } finally {
                // The flattened whole note must not linger past the user-chosen write.
                bytes.fill(0)
            }
            discardWholeNotePending(pending)
            wholeNoteNotice = if (written) {
                WholeNoteExportOutcome.WRITTEN
            } else {
                WholeNoteExportOutcome.FAILED
            }
        }
    }

    /** Captures one viewport-sized tile of the note page; null on failure (caller fails closed). */
    fun captureWholeNoteTile(): Bitmap? {
        val bitmap = try {
            pageCapture.capture(rootView, Rect(pageCrop))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        return if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            bitmap?.let { runCatching { it.recycle() } }
            null
        } else {
            bitmap
        }
    }

    /**
     * Whole-note export/print: scrolls the rendered note from top to bottom, captures one viewport
     * tile per step, stitches them with an overlap into one long bitmap, then writes PNG / draws a
     * multi-page A4 PDF (SAF) or opens the system print dialog with that PDF. Edit mode switches to
     * Preview first; the saved scroll/zoom/pan (and mode) are restored in `finally`.
     *
     * Security: one tile loop in memory only, re-checked session before capture and before write,
     * tiles/stitched bitmap recycled on every path, pending bytes zeroed on cancel/lock/failure.
     */
    fun startWholeNoteExport(format: WholeNoteExportFormat) {
        wholeNoteWarningOpen = false
        wholeNoteNotice = null
        if (!canExportPageNow()) {
            wholeNoteNotice = WholeNoteExportOutcome.LOCKED
            return
        }
        if (wholeNoteBusy || pendingWholeNote != null) {
            // One whole-note export at a time: fail closed instead of mixing captures.
            wholeNoteNotice = WholeNoteExportOutcome.FAILED
            return
        }
        wholeNoteBusy = true
        scope.launch {
            val savedMode = editorMode
            val savedScroll = noteScrollState.value
            val savedZoom = zoom
            val savedPan = pan
            val tiles = ArrayList<NoteTile>()
            var stitched: Bitmap? = null
            try {
                // Edit has no rendered page: switch to the Preview layout and let it lay out.
                if (editorMode == EditorMode.EDIT) {
                    editorMode = EditorMode.PREVIEW
                    wholeNoteAwaitFrame()
                }
                // Stable page geometry for the capture: full width, no zoom/pan, at the top.
                zoom = 1f
                pan = Offset.Zero
                noteScrollState.scrollTo(0)
                wholeNoteAwaitFrame()

                if (!canExportPageNow()) {
                    wholeNoteNotice = WholeNoteExportOutcome.LOCKED
                    return@launch
                }
                val viewportWidth = pageCrop.width()
                val viewportHeight = pageCrop.height()
                if (viewportWidth <= 0 || viewportHeight <= 0) {
                    wholeNoteNotice = WholeNoteExportOutcome.FAILED
                    return@launch
                }
                // The scrollable page box is the viewport plus the remaining scroll range.
                val contentHeight = viewportHeight + noteScrollState.maxValue
                if (contentHeight <= 0) {
                    wholeNoteNotice = WholeNoteExportOutcome.FAILED
                    return@launch
                }
                // Bound before capturing a single pixel: nothing is written for an oversized note.
                if (contentHeight > wholePageMaxLongEdgePx ||
                    viewportWidth > wholePageMaxLongEdgePx ||
                    viewportWidth.toLong() * contentHeight.toLong() > wholePageMaxPixels
                ) {
                    wholeNoteNotice = WholeNoteExportOutcome.TOO_LARGE
                    return@launch
                }

                val overlap = (viewportHeight * NOTE_WHOLE_OVERLAP_FRACTION).roundToInt()
                    .coerceIn(NOTE_WHOLE_MIN_OVERLAP_PX, NOTE_WHOLE_MAX_OVERLAP_PX)
                    .coerceAtMost(viewportHeight - 1)
                    .coerceAtLeast(0)
                val step = (viewportHeight - overlap).coerceAtLeast(1)
                var captured = 0
                while (true) {
                    if (!canExportPageNow()) {
                        wholeNoteNotice = WholeNoteExportOutcome.LOCKED
                        return@launch
                    }
                    val tile = captureWholeNoteTile()
                    if (tile == null) {
                        wholeNoteNotice = WholeNoteExportOutcome.FAILED
                        return@launch
                    }
                    tiles += NoteTile(tile, noteScrollState.value)
                    captured += 1
                    if (noteScrollState.value >= noteScrollState.maxValue ||
                        noteScrollState.value + viewportHeight >= contentHeight
                    ) {
                        break
                    }
                    if (captured >= MAX_WHOLE_NOTE_TILES) {
                        wholeNoteNotice = WholeNoteExportOutcome.TOO_LARGE
                        return@launch
                    }
                    noteScrollState.scrollTo(
                        (noteScrollState.value + step).coerceAtMost(noteScrollState.maxValue),
                    )
                    wholeNoteAwaitFrame()
                }

                stitched = try {
                    // Stitching copies pixels in memory; keep it off the main thread.
                    withContext(exportDispatcher) {
                        stitchNoteTiles(
                            tiles = tiles,
                            contentHeightPx = contentHeight,
                            widthPx = viewportWidth,
                            overlapPx = overlap,
                            maxLongEdgePx = wholePageMaxLongEdgePx,
                            maxPixels = wholePageMaxPixels,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
                val longBitmap = stitched
                if (longBitmap == null) {
                    wholeNoteNotice = WholeNoteExportOutcome.FAILED
                    return@launch
                }

                val bytes = try {
                    withContext(exportDispatcher) {
                        when (format) {
                            WholeNoteExportFormat.PNG -> wholeNoteEncoder.encodePng(longBitmap)
                            WholeNoteExportFormat.PDF,
                            WholeNoteExportFormat.PRINT,
                            -> wholeNoteEncoder.encodePdf(longBitmap)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                } finally {
                    // The long raster has served its purpose; release it before any egress.
                    runCatching { longBitmap.recycle() }
                    if (stitched === longBitmap) stitched = null
                }
                if (bytes == null || bytes.isEmpty()) {
                    wholeNoteNotice = WholeNoteExportOutcome.FAILED
                    return@launch
                }
                if (!canExportPageNow()) {
                    bytes.fill(0)
                    wholeNoteNotice = WholeNoteExportOutcome.LOCKED
                    return@launch
                }

                when (format) {
                    WholeNoteExportFormat.PNG, WholeNoteExportFormat.PDF -> {
                        val pending = PendingWholeNoteExport(format, bytes)
                        pendingWholeNote = pending
                        val extension = if (format == WholeNoteExportFormat.PNG) "png" else "pdf"
                        val name = noteWholeExportName(viewModel.state.value.title, extension)
                        val onPicked: (Uri?) -> Unit = { uri ->
                            handleWholeNoteDestination(pending, uri)
                        }
                        try {
                            if (format == WholeNoteExportFormat.PNG) {
                                pageExportGateway.pickPng(name, onPicked)
                            } else {
                                pageExportGateway.pickPdf(name, onPicked)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            discardWholeNotePending(pending)
                            wholeNoteNotice = WholeNoteExportOutcome.FAILED
                        }
                    }

                    WholeNoteExportFormat.PRINT -> {
                        val launched = try {
                            // The gateway copies the bytes before returning; print writes later.
                            pagePrintGateway.print(NOTE_PAGE_PRINT_JOB_NAME, bytes)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            false
                        } finally {
                            bytes.fill(0)
                        }
                        if (!launched) {
                            wholeNoteNotice = WholeNoteExportOutcome.FAILED
                        }
                    }
                }
            } finally {
                tiles.forEach { tile -> runCatching { tile.bitmap.recycle() } }
                stitched?.let { bitmap -> runCatching { bitmap.recycle() } }
                // Restore the reader's place and page geometry on every exit path.
                zoom = savedZoom
                pan = savedPan
                editorMode = savedMode
                runCatching { noteScrollState.scrollTo(savedScroll) }
                wholeNoteBusy = false
            }
        }
    }

    // A lock while the SAF picker is open must discard the captured page immediately. During an
    // in-flight encode the coroutine discards it itself once the flatten returns.
    LaunchedEffect(vaultStatus) {
        if (vaultStatus != VaultStatus.UNLOCKED) {
            if (!exportEncoding) {
                pendingExport?.let { pending ->
                    discardPending(pending)
                    exportNotice = NotePageExportOutcome.LOCKED
                }
            }
            pendingWholeNote?.let { pending ->
                discardWholeNotePending(pending)
                wholeNoteNotice = WholeNoteExportOutcome.LOCKED
            }
        }
    }
    DisposableEffect(itemId) {
        onDispose {
            pendingExport?.discard()
            pendingExport = null
            pendingWholeNote?.discard()
            pendingWholeNote = null
        }
    }

    // The body field keeps its own TextFieldValue so the table helpers can insert/edit at
    // the real cursor (a plain String value would always append at the end). External body
    // changes (load, undo/redo, checklist taps in preview, conflict reload) re-sync the
    // text while keeping the cursor inside the new text.
    var bodyField by remember { mutableStateOf(TextFieldValue(state.body, TextRange(state.body.length))) }
    LaunchedEffect(state.body) {
        if (bodyField.text != state.body) {
            val cursor = if (bodyField.text.isEmpty()) {
                state.body.length
            } else {
                bodyField.selection.start.coerceIn(0, state.body.length)
            }
            bodyField = TextFieldValue(state.body, TextRange(cursor))
        }
    }

    fun applyTableResult(result: MarkdownTableEdit.Result?) {
        if (result == null) return
        val cursor = result.cursor.coerceIn(0, result.text.length)
        bodyField = TextFieldValue(result.text, TextRange(cursor))
        viewModel.updateBody(result.text)
    }

    fun leave() {
        scope.launch {
            viewModel.saveOnLeave()
            // Ink is content too: flush the latest layer before the screen closes so a fast
            // back gesture never loses the last stroke.
            viewModel.saveInkOnLeave()
            val current = viewModel.state.value
            if (shouldTrashOnLeave(
                    title = current.title,
                    body = current.body,
                    attachmentCount = attachments.size,
                    loading = current.loading,
                    missing = current.missing,
                    sessionCleared = current.sessionCleared,
                    hasInk = !current.ink.document.isEmpty,
                )
            ) {
                // Never leave a brand-new empty note behind after quick capture is abandoned.
                // A cleared session is not "empty": the vault is locked and must not be touched.
                repository.trashItem(itemId)
            }
            onClose()
        }
    }

    // Back is layered: the export warnings first, then leaving Draw mode, then the editor.
    fun requestBack() {
        if (exportWarningOpen) {
            exportWarningOpen = false
        } else if (wholeNoteWarningOpen) {
            wholeNoteWarningOpen = false
        } else if (editorMode == EditorMode.DRAW) {
            editorMode = EditorMode.PREVIEW
        } else {
            leave()
        }
    }

    BackHandler { requestBack() }

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = { requestBack() },
                        modifier = Modifier.testTag("editor_back"),
                    ) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back_to_notes))
                    }
                },
                title = {
                    Text(
                        text = saveStateLabel(state),
                        style = NoteZeroType.Caption,
                        color = if (state.conflict || state.saveStatus == SaveStatus.ERROR) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.testTag("editor_save_state"),
                    )
                },
                actions = {
                    var menuOpen by remember { mutableStateOf(false) }
                    // Direct table action, available only while text editing: Draw mode is
                    // the ink surface and must not expose text/table actions.
                    if (editorMode == EditorMode.EDIT) {
                        TextButton(
                            onClick = { showTableDialog = true },
                            enabled = !state.loading && !state.sessionCleared,
                            modifier = Modifier
                                .heightIn(min = NoteZeroSpacing.minTarget)
                                .testTag("editor_insert_table"),
                        ) {
                            Text(stringResource(R.string.editor_insert_table), style = NoteZeroType.Caption)
                        }
                    }
                    IconButton(
                        onClick = { menuOpen = true },
                        modifier = Modifier.testTag("editor_more"),
                    ) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.cd_editor_actions))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.common_undo), style = NoteZeroType.Callout) },
                            enabled = state.canUndo,
                            onClick = {
                                menuOpen = false
                                viewModel.undo()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.common_redo), style = NoteZeroType.Callout) },
                            enabled = state.canRedo,
                            onClick = {
                                menuOpen = false
                                viewModel.redo()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (monospace || state.kind == ItemKind.CODE_FILE) {
                                        stringResource(R.string.editor_font_proportional)
                                    } else {
                                        stringResource(R.string.editor_font_monospace)
                                    },
                                    style = NoteZeroType.Callout,
                                )
                            },
                            enabled = editorMode == EditorMode.EDIT,
                            onClick = {
                                menuOpen = false
                                monospace = !monospace
                            },
                        )
                        // Ink-inclusive page export: a flattened PNG/PDF of the page as shown,
                        // always behind the explicit unencrypted warning. Available in every
                        // mode (Edit/Preview/Draw) once the note is loaded and has content.
                        val pageHasContent = state.title.isNotBlank() ||
                            state.body.isNotBlank() || !state.ink.document.isEmpty
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(R.string.editor_export_page),
                                    style = NoteZeroType.Callout,
                                )
                            },
                            enabled = !state.loading && !state.missing &&
                                !state.sessionCleared && pageHasContent,
                            modifier = Modifier.testTag("editor_export_page"),
                            onClick = {
                                menuOpen = false
                                exportNotice = null
                                // Export always captures the rendered page (text + paper + ink),
                                // not the raw Markdown source field. Edit mode switches to the
                                // preview first; Preview/Draw keep their current rendering.
                                if (editorMode == EditorMode.EDIT) {
                                    editorMode = EditorMode.PREVIEW
                                }
                                exportWarningOpen = true
                            },
                        )
                        // Whole-note export/print: scroll-stitches the rendered note (typed
                        // content + paper + ink) behind the same explicit unencrypted warning.
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(R.string.editor_export_note),
                                    style = NoteZeroType.Callout,
                                )
                            },
                            enabled = !state.loading && !state.missing &&
                                !state.sessionCleared && pageHasContent && !wholeNoteBusy,
                            modifier = Modifier.testTag("editor_export_note"),
                            onClick = {
                                menuOpen = false
                                wholeNoteNotice = null
                                wholeNoteWarningOpen = true
                            },
                        )
                        // Table row/column helpers operate on the table under the caret; they
                        // are unavailable in preview mode and when the caret is outside one.
                        val tableAtCaret = MarkdownTableEdit.tableAt(bodyField.text, bodyField.selection.start)
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_table_add_row), style = NoteZeroType.Callout) },
                            enabled = editorMode == EditorMode.EDIT && tableAtCaret != null,
                            modifier = Modifier.testTag("editor_table_add_row"),
                            onClick = {
                                menuOpen = false
                                applyTableResult(MarkdownTableEdit.addRow(bodyField.text, bodyField.selection.start))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_table_remove_row), style = NoteZeroType.Callout) },
                            enabled = editorMode == EditorMode.EDIT && tableAtCaret?.cursorOnHeaderOrDelimiter == false,
                            modifier = Modifier.testTag("editor_table_remove_row"),
                            onClick = {
                                menuOpen = false
                                applyTableResult(MarkdownTableEdit.removeRow(bodyField.text, bodyField.selection.start))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_table_add_column), style = NoteZeroType.Callout) },
                            enabled = editorMode == EditorMode.EDIT && tableAtCaret != null,
                            modifier = Modifier.testTag("editor_table_add_column"),
                            onClick = {
                                menuOpen = false
                                applyTableResult(MarkdownTableEdit.addColumn(bodyField.text, bodyField.selection.start))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.editor_table_remove_column), style = NoteZeroType.Callout) },
                            enabled = editorMode == EditorMode.EDIT && (tableAtCaret?.columnCount ?: 0) > 1,
                            modifier = Modifier.testTag("editor_table_remove_column"),
                            onClick = {
                                menuOpen = false
                                applyTableResult(MarkdownTableEdit.removeColumn(bodyField.text, bodyField.selection.start))
                            },
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Non-secret page-export status (written/failed/locked/cancelled). Shown above the
            // content so a lock that discarded the export is still explained on the cleared
            // session placeholder; it never carries a title, body or ink.
            exportNotice?.let { notice ->
                Text(
                    text = stringResource(notePageExportNoticeRes(notice)),
                    style = NoteZeroType.Caption,
                    color = if (notice == NotePageExportOutcome.FAILED ||
                        notice == NotePageExportOutcome.LOCKED ||
                        notice == NotePageExportOutcome.PRINT_FAILED
                    ) {
                        LocalNoteZeroColors.current.dangerText
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = NoteZeroSpacing.l, vertical = NoteZeroSpacing.xs)
                        .testTag("editor_export_page_notice"),
                )
            }
            // Non-secret whole-note export status, same policy as the page notice above.
            wholeNoteNotice?.let { notice ->
                Text(
                    text = stringResource(wholeNoteExportNoticeRes(notice)),
                    style = NoteZeroType.Caption,
                    color = if (notice == WholeNoteExportOutcome.FAILED ||
                        notice == WholeNoteExportOutcome.LOCKED ||
                        notice == WholeNoteExportOutcome.TOO_LARGE
                    ) {
                        LocalNoteZeroColors.current.dangerText
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = NoteZeroSpacing.l, vertical = NoteZeroSpacing.xs)
                        .testTag("editor_export_note_notice"),
                )
            }
            when {
                state.loading -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }

                state.missing -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.editor_note_unavailable),
                        style = NoteZeroType.Body,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                state.sessionCleared -> Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("editor_session_cleared"),
                    contentAlignment = Alignment.Center,
                ) {
                    // Non-secret placeholder: the vault locked/re-armed while this editor was
                    // alive, so the draft, undo history and conflict state were dropped. A new
                    // session reloads the note; nothing decrypted is on screen (audit F1).
                    Text(
                        text = stringResource(R.string.common_session_cleared),
                        style = NoteZeroType.Body,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                else -> {
                    if (drawing) {
                        if (state.title.isNotBlank()) {
                            Text(
                                text = state.title,
                                style = NoteZeroType.Heading,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = NoteZeroSpacing.l, vertical = NoteZeroSpacing.s),
                            )
                        }
                    } else {
                        OutlinedTextField(
                            value = state.title,
                            onValueChange = viewModel::updateTitle,
                            placeholder = { Text(stringResource(R.string.common_title), style = NoteZeroType.Heading) },
                            singleLine = true,
                            textStyle = NoteZeroType.Heading,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = NoteZeroSpacing.l, vertical = NoteZeroSpacing.s)
                                .testTag("editor_title"),
                        )
                    }

                    // Draw mode focuses the paper: the strip (non-ink content) stays in
                    // Edit/Preview, keeping room for the ink canvas on small screens.
                    if (!drawing) {
                        AttachmentStrip(
                            controller = attachmentsController,
                            noteId = itemId,
                            attachments = attachments,
                            onOpen = { viewingAttachment = it },
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = NoteZeroSpacing.l),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(NoteZeroSpacing.s),
                    ) {
                        FilterChip(
                            selected = editorMode == EditorMode.EDIT,
                            onClick = { editorMode = EditorMode.EDIT },
                            label = { Text(stringResource(R.string.common_edit), style = NoteZeroType.Caption) },
                            modifier = Modifier.testTag("editor_edit_toggle"),
                        )
                        FilterChip(
                            selected = editorMode == EditorMode.PREVIEW,
                            onClick = { editorMode = EditorMode.PREVIEW },
                            label = { Text(stringResource(R.string.common_preview), style = NoteZeroType.Caption) },
                            modifier = Modifier.testTag("editor_preview_toggle"),
                        )
                        FilterChip(
                            selected = drawing,
                            onClick = {
                                inkClearedNotice = false
                                editorMode = EditorMode.DRAW
                            },
                            label = { Text(stringResource(R.string.editor_draw_toggle), style = NoteZeroType.Caption) },
                            modifier = Modifier.testTag("editor_draw_toggle"),
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = stringResource(R.string.editor_count, state.wordCount, state.characterCount),
                            style = NoteZeroType.Caption,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("editor_count"),
                        )
                    }

                    if (state.conflict) {
                        ConflictBanner(
                            onKeepMine = {
                                viewModel.overwriteWithLocalDraft()
                                editorMode = EditorMode.EDIT
                            },
                            onReload = {
                                viewModel.reloadLatest()
                                editorMode = EditorMode.EDIT
                            },
                        )
                    }

                    when (editorMode) {
                        EditorMode.DRAW -> {
                            Text(
                                text = stringResource(
                                    when {
                                        panMode -> R.string.editor_ink_pan_hint
                                        state.ink.tool == SketchTool.LASSO ||
                                            state.ink.hasSelection -> R.string.editor_ink_selection_hint
                                        else -> R.string.editor_ink_hint
                                    },
                                ),
                                style = NoteZeroType.Caption,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = NoteZeroSpacing.l, vertical = NoteZeroSpacing.xs)
                                    .testTag("editor_ink_hint"),
                            )
                            if (state.inkSaveStatus == SaveStatus.ERROR) {
                                Text(
                                    text = stringResource(R.string.editor_ink_save_failed),
                                    style = NoteZeroType.Caption,
                                    color = LocalNoteZeroColors.current.dangerText,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = NoteZeroSpacing.l, vertical = NoteZeroSpacing.xs)
                                        .testTag("editor_ink_save_error"),
                                )
                            }
                            if (inkClearedNotice) {
                                Text(
                                    text = stringResource(R.string.editor_ink_cleared),
                                    style = NoteZeroType.Caption,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = NoteZeroSpacing.l, vertical = NoteZeroSpacing.xs)
                                        .testTag("editor_ink_cleared_notice"),
                                )
                            }
                            if (state.ink.hasSelection) {
                                InkSelectionActions(
                                    count = state.ink.selectionCount,
                                    onRecolor = {
                                        inkClearedNotice = false
                                        viewModel.recolorInkSelection()
                                    },
                                    onDuplicate = {
                                        inkClearedNotice = false
                                        viewModel.duplicateInkSelection()
                                    },
                                    onScaleUp = {
                                        inkClearedNotice = false
                                        viewModel.scaleInkSelection(1.25f)
                                    },
                                    onScaleDown = {
                                        inkClearedNotice = false
                                        viewModel.scaleInkSelection(0.8f)
                                    },
                                    onRotate = {
                                        inkClearedNotice = false
                                        viewModel.rotateInkSelection(15f)
                                    },
                                    onDelete = {
                                        inkClearedNotice = false
                                        viewModel.deleteInkSelection()
                                    },
                                    onDeselect = {
                                        inkClearedNotice = false
                                        viewModel.deselectInk()
                                    },
                                )
                            }
                            SketchToolRow(
                                tool = state.ink.tool,
                                onToolSelected = { tool ->
                                    panMode = false
                                    viewModel.selectInkTool(tool)
                                },
                                onShapeSelected = { kind ->
                                    panMode = false
                                    viewModel.selectInkShapeKind(kind)
                                },
                            )
                            SketchInkRow(
                                ink = state.ink.ink,
                                width = state.ink.width,
                                onInk = viewModel::selectInkColor,
                                onWidth = viewModel::selectInkWidth,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = NoteZeroSpacing.m),
                                horizontalArrangement = Arrangement.spacedBy(NoteZeroSpacing.xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.editor_ink_template_label),
                                    style = NoteZeroType.Caption,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                SketchTemplate.entries.forEach { template ->
                                    FilterChip(
                                        selected = state.ink.document.template == template,
                                        onClick = {
                                            inkClearedNotice = false
                                            viewModel.selectInkTemplate(template)
                                        },
                                        label = {
                                            Text(
                                                text = noteTemplateLabel(template),
                                                style = NoteZeroType.Caption,
                                            )
                                        },
                                        modifier = Modifier
                                            .heightIn(min = NoteZeroSpacing.minTarget)
                                            .testTag(noteTemplateTag(template)),
                                    )
                                }
                                FilterChip(
                                    selected = panMode,
                                    onClick = { panMode = !panMode },
                                    label = { Text(stringResource(R.string.editor_ink_pan), style = NoteZeroType.Caption) },
                                    modifier = Modifier
                                        .heightIn(min = NoteZeroSpacing.minTarget)
                                        .testTag("editor_ink_pan"),
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = NoteZeroSpacing.m),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(NoteZeroSpacing.xs),
                            ) {
                                TextButton(
                                    onClick = {
                                        inkClearedNotice = false
                                        viewModel.undoInk()
                                    },
                                    enabled = state.ink.canUndo,
                                    modifier = Modifier.testTag("editor_ink_undo"),
                                ) {
                                    Text(stringResource(R.string.sketch_undo), style = NoteZeroType.Caption)
                                }
                                TextButton(
                                    onClick = {
                                        inkClearedNotice = false
                                        viewModel.redoInk()
                                    },
                                    enabled = state.ink.canRedo,
                                    modifier = Modifier.testTag("editor_ink_redo"),
                                ) {
                                    Text(stringResource(R.string.sketch_redo), style = NoteZeroType.Caption)
                                }
                                TextButton(
                                    onClick = { showInkClearDialog = true },
                                    enabled = !state.ink.isEmpty,
                                    modifier = Modifier.testTag("editor_ink_clear"),
                                ) {
                                    Text(stringResource(R.string.editor_ink_clear), style = NoteZeroType.Caption)
                                }
                                TextButton(
                                    onClick = {
                                        zoom = (zoom / ZOOM_STEP).coerceIn(MIN_ZOOM, MAX_ZOOM)
                                        if (zoom == MIN_ZOOM) pan = Offset.Zero
                                    },
                                    enabled = zoom > MIN_ZOOM,
                                    modifier = Modifier.testTag("editor_ink_zoom_out"),
                                ) {
                                    Text(stringResource(R.string.sketch_zoom_out), style = NoteZeroType.Caption)
                                }
                                Text(
                                    text = "${(zoom * 100).roundToInt()}%",
                                    style = NoteZeroType.Caption,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("editor_ink_zoom_level"),
                                )
                                TextButton(
                                    onClick = {
                                        zoom = (zoom * ZOOM_STEP).coerceIn(MIN_ZOOM, MAX_ZOOM)
                                    },
                                    enabled = zoom < MAX_ZOOM,
                                    modifier = Modifier.testTag("editor_ink_zoom_in"),
                                ) {
                                    Text(stringResource(R.string.sketch_zoom_in), style = NoteZeroType.Caption)
                                }
                                TextButton(
                                    onClick = {
                                        zoom = MIN_ZOOM
                                        pan = Offset.Zero
                                    },
                                    modifier = Modifier.testTag("editor_ink_zoom_fit"),
                                ) {
                                    Text(stringResource(R.string.sketch_zoom_reset), style = NoteZeroType.Caption)
                                }
                            }
                            val document = remember(state.body) {
                                runCatching { MarkdownBlockCodec.parse(state.body) }
                                    .getOrDefault(BlockDocument(emptyList()))
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .clipToBounds()
                                    .testTag("editor_ink_viewport")
                                    .then(trackPageBounds),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer(
                                            scaleX = zoom,
                                            scaleY = zoom,
                                            translationX = pan.x,
                                            translationY = pan.y,
                                            transformOrigin = TransformOrigin(0f, 0f),
                                        ),
                                ) {
                                    MarkdownPreview(
                                        document = document,
                                        onToggleCheckItem = viewModel::toggleChecklistItem,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .testTag("editor_preview"),
                                        scrollState = noteScrollState,
                                        pageBackground = {
                                            NotePaperBackground(
                                                template = state.ink.document.template,
                                                modifier = Modifier.matchParentSize(),
                                            )
                                        },
                                        inkOverlay = {
                                            NoteInkOverlay(
                                                document = state.ink.document,
                                                tool = state.ink.tool,
                                                shapeKind = state.ink.shapeKind,
                                                ink = state.ink.ink,
                                                width = state.ink.width,
                                                interactive = !panMode,
                                                onTwoFingerTransform = { factor, panDelta ->
                                                    val nextZoom = (zoom * factor)
                                                        .coerceIn(MIN_ZOOM, MAX_ZOOM)
                                                    if (nextZoom == MIN_ZOOM) {
                                                        zoom = MIN_ZOOM
                                                        pan = Offset.Zero
                                                        noteScrollState.dispatchRawDelta(-panDelta.y)
                                                    } else {
                                                        zoom = nextZoom
                                                        pan += panDelta
                                                    }
                                                },
                                                onStroke = { points ->
                                                    inkClearedNotice = false
                                                    viewModel.addInkStroke(points)
                                                },
                                                onShape = { start, end ->
                                                    inkClearedNotice = false
                                                    viewModel.addInkShape(start, end)
                                                },
                                                onErase = { path ->
                                                    inkClearedNotice = false
                                                    viewModel.eraseInk(path)
                                                },
                                                onLasso = { polygon ->
                                                    inkClearedNotice = false
                                                    viewModel.selectInkLasso(polygon)
                                                },
                                                onMoveSelection = { dx, dy ->
                                                    inkClearedNotice = false
                                                    viewModel.moveInkSelection(dx, dy)
                                                },
                                                onScaleSelection = { factor ->
                                                    inkClearedNotice = false
                                                    viewModel.scaleInkSelection(factor)
                                                },
                                                onRotateSelection = { degrees ->
                                                    inkClearedNotice = false
                                                    viewModel.rotateInkSelection(degrees)
                                                },
                                                selectedStrokes = state.ink.selectedStrokes,
                                                selectedShapes = state.ink.selectedShapes,
                                                modifier = Modifier.matchParentSize(),
                                            )
                                        },
                                    )
                                }
                                if (panMode && zoom > MIN_ZOOM) {
                                    Box(
                                        modifier = Modifier
                                            .matchParentSize()
                                            .pointerInput(zoom) {
                                                detectDragGestures { change, dragAmount ->
                                                    change.consume()
                                                    pan += dragAmount
                                                }
                                            }
                                            .testTag("editor_ink_pan_surface"),
                                    )
                                }
                            }
                        }

                        EditorMode.PREVIEW -> {
                            val document = remember(state.body) {
                                runCatching { MarkdownBlockCodec.parse(state.body) }
                                    .getOrDefault(BlockDocument(emptyList()))
                            }
                            val hasPaper = !state.ink.document.isEmpty ||
                                state.ink.document.template != SketchTemplate.BLANK
                            MarkdownPreview(
                                document = document,
                                onToggleCheckItem = viewModel::toggleChecklistItem,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .testTag("editor_preview")
                                    .then(trackPageBounds),
                                scrollState = noteScrollState,
                                pageBackground = if (hasPaper) {
                                    {
                                        NotePaperBackground(
                                            template = state.ink.document.template,
                                            modifier = Modifier.matchParentSize(),
                                        )
                                    }
                                } else {
                                    null
                                },
                                inkOverlay = if (state.ink.document.isEmpty) {
                                    null
                                } else {
                                    {
                                        NoteInkOverlay(
                                            document = state.ink.document,
                                            tool = state.ink.tool,
                                            shapeKind = state.ink.shapeKind,
                                            ink = state.ink.ink,
                                            width = state.ink.width,
                                            interactive = false,
                                            onStroke = {},
                                            onShape = { _, _ -> },
                                            onErase = {},
                                            onLasso = {},
                                            modifier = Modifier.matchParentSize(),
                                        )
                                    }
                                },
                            )
                        }

                        EditorMode.EDIT -> {
                            TextField(
                                value = bodyField,
                                onValueChange = { value ->
                                    bodyField = value
                                    viewModel.updateBody(value.text)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .testTag("editor_body")
                                    .then(trackPageBounds),
                                textStyle = if (monospace || state.kind == ItemKind.CODE_FILE) {
                                    NoteZeroType.Mono
                                } else {
                                    NoteZeroType.Body
                                },
                                placeholder = {
                                    Text(
                                        stringResource(R.string.editor_body_placeholder),
                                        style = NoteZeroType.Callout,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                ),
                            )
                        }
                    }
                }
            }
        }

    }
    // Full-screen viewer overlay: covers the editor; it is not a second route.
    val openAttachment = viewingAttachment
    if (openAttachment != null && attachments.any { it.id == openAttachment.id }) {
        AttachmentViewerScreen(
            controller = attachmentsController,
            noteId = itemId,
            attachment = openAttachment,
            onClose = { viewingAttachment = null },
        )
    }

    if (showTableDialog) {
        TableInsertDialog(
            onDismiss = { showTableDialog = false },
            onConfirm = { rows, cols, headers ->
                showTableDialog = false
                applyTableResult(
                    MarkdownTableEdit.insertTable(
                        text = bodyField.text,
                        selectionStart = bodyField.selection.start,
                        selectionEnd = bodyField.selection.end,
                        rows = rows,
                        cols = cols,
                        headers = headers,
                    ),
                )
            },
        )
    }

    if (exportWarningOpen) {
        NotePageExportWarningDialog(
            onPng = { startPageExport(NotePageExportFormat.PNG) },
            onPdf = { startPageExport(NotePageExportFormat.PDF) },
            onPrint = { startPagePrint() },
            onDismiss = { exportWarningOpen = false },
        )
    }

    if (wholeNoteWarningOpen) {
        WholeNoteExportWarningDialog(
            onPng = { startWholeNoteExport(WholeNoteExportFormat.PNG) },
            onPdf = { startWholeNoteExport(WholeNoteExportFormat.PDF) },
            onPrint = { startWholeNoteExport(WholeNoteExportFormat.PRINT) },
            onDismiss = { wholeNoteWarningOpen = false },
        )
    }

    if (showInkClearDialog) {
        AlertDialog(
            onDismissRequest = { showInkClearDialog = false },
            modifier = Modifier.testTag("editor_ink_clear_dialog"),
            title = { Text(stringResource(R.string.editor_ink_clear), style = NoteZeroType.Heading) },
            text = { Text(stringResource(R.string.editor_ink_clear_confirm), style = NoteZeroType.Body) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showInkClearDialog = false
                        viewModel.clearInk()
                        inkClearedNotice = true
                    },
                    modifier = Modifier.testTag("editor_ink_clear_confirm"),
                ) {
                    Text(stringResource(R.string.editor_ink_clear), style = NoteZeroType.Button)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showInkClearDialog = false },
                    modifier = Modifier.testTag("editor_ink_clear_cancel"),
                ) {
                    Text(stringResource(R.string.common_cancel), style = NoteZeroType.Button)
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            shape = com.cipherwell.notezero.ui.theme.NoteZeroShapes.sheet,
        )
    }
    } // end of the editor's overlay Box
}

/** Editor surface modes; Draw is the phase-19 encrypted ink layer over the note paper. */
private enum class EditorMode {
    EDIT,
    PREVIEW,
    DRAW,
}

@Composable
private fun ConflictBanner(
    onKeepMine: () -> Unit,
    onReload: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NoteZeroSpacing.l, vertical = NoteZeroSpacing.xs)
            .testTag("editor_conflict_banner"),
        shape = com.cipherwell.notezero.ui.theme.NoteZeroShapes.row,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(modifier = Modifier.padding(NoteZeroSpacing.m)) {
            Text(
                text = stringResource(R.string.editor_conflict_title),
                style = NoteZeroType.Callout,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Row(
                modifier = Modifier.heightIn(min = NoteZeroSpacing.minTarget),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onKeepMine,
                    modifier = Modifier.testTag("conflict_keep_mine"),
                ) { Text(stringResource(R.string.common_keep_my_edits)) }
                Spacer(Modifier.width(NoteZeroSpacing.s))
                TextButton(
                    onClick = onReload,
                    modifier = Modifier.testTag("conflict_reload"),
                ) { Text(stringResource(R.string.common_reload_latest)) }
            }
        }
    }
}

@Composable
private fun saveStateLabel(state: EditorViewModel.EditorState): String = when {
    state.loading -> stringResource(R.string.common_loading)
    state.sessionCleared -> stringResource(R.string.common_session_cleared_short)
    state.missing -> stringResource(R.string.editor_save_missing)
    state.conflict -> stringResource(R.string.common_conflict)
    state.saveStatus == SaveStatus.SAVING -> stringResource(R.string.common_saving)
    state.saveStatus == SaveStatus.ERROR -> stringResource(R.string.editor_save_error)
    state.dirty -> stringResource(R.string.common_unsaved_changes)
    state.saveStatus == SaveStatus.SAVED -> stringResource(R.string.common_saved)
    else -> stringResource(R.string.common_saved)
}

/**
 * True when backing out of the editor should move the note to the trash: the note never got
 * any content. Attachments and the encrypted ink layer count as content — an
 * attachment-only or ink-only note with no title/body must be kept (device QA: content-only
 * notes were silently trashed on back).
 */
@Composable
private fun noteTemplateLabel(template: SketchTemplate): String = when (template) {
    SketchTemplate.BLANK -> stringResource(R.string.sketch_template_blank)
    SketchTemplate.RULED -> stringResource(R.string.sketch_template_ruled)
    SketchTemplate.GRID -> stringResource(R.string.sketch_template_grid)
    SketchTemplate.DOTTED -> stringResource(R.string.sketch_template_dotted)
}

private fun noteTemplateTag(template: SketchTemplate): String = when (template) {
    SketchTemplate.BLANK -> "editor_ink_template_blank"
    SketchTemplate.RULED -> "editor_ink_template_ruled"
    SketchTemplate.GRID -> "editor_ink_template_grid"
    SketchTemplate.DOTTED -> "editor_ink_template_dotted"
}

/**
 * Selection chrome for the note ink lasso: the selected-item count plus the only actions the
 * transient selection allows (recolour with the current palette ink/width, duplicate, delete,
 * deselect). Recolour/duplicate/delete are undoable document edits; none of this state is persisted.
 */
@Composable
private fun InkSelectionActions(
    count: Int,
    onRecolor: () -> Unit,
    onDuplicate: () -> Unit,
    onScaleUp: () -> Unit,
    onScaleDown: () -> Unit,
    onRotate: () -> Unit,
    onDelete: () -> Unit,
    onDeselect: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = NoteZeroSpacing.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NoteZeroSpacing.xs),
    ) {
        Text(
            text = stringResource(R.string.editor_ink_selection_count, count),
            style = NoteZeroType.Caption,
            color = LocalNoteZeroColors.current.accentText,
            modifier = Modifier.testTag("editor_ink_selection_count"),
        )
        TextButton(
            onClick = onRecolor,
            modifier = Modifier.testTag("editor_ink_recolor_selection"),
        ) {
            Text(stringResource(R.string.editor_ink_recolor_selection), style = NoteZeroType.Caption)
        }
        TextButton(
            onClick = onDuplicate,
            modifier = Modifier.testTag("editor_ink_duplicate_selection"),
        ) {
            Text(stringResource(R.string.editor_ink_duplicate_selection), style = NoteZeroType.Caption)
        }
        TextButton(
            onClick = onScaleUp,
            modifier = Modifier.testTag("editor_ink_scale_up"),
        ) {
            Text(stringResource(R.string.editor_ink_scale_up), style = NoteZeroType.Caption)
        }
        TextButton(
            onClick = onScaleDown,
            modifier = Modifier.testTag("editor_ink_scale_down"),
        ) {
            Text(stringResource(R.string.editor_ink_scale_down), style = NoteZeroType.Caption)
        }
        TextButton(
            onClick = onRotate,
            modifier = Modifier.testTag("editor_ink_rotate_selection"),
        ) {
            Text(stringResource(R.string.editor_ink_rotate_selection), style = NoteZeroType.Caption)
        }
        TextButton(
            onClick = onDelete,
            modifier = Modifier.testTag("editor_ink_delete_selection"),
        ) {
            Text(stringResource(R.string.editor_ink_delete_selection), style = NoteZeroType.Caption)
        }
        TextButton(
            onClick = onDeselect,
            modifier = Modifier.testTag("editor_ink_deselect"),
        ) {
            Text(stringResource(R.string.editor_ink_deselect), style = NoteZeroType.Caption)
        }
    }
}

internal fun shouldTrashOnLeave(
    title: String,
    body: String,
    attachmentCount: Int,
    loading: Boolean,
    missing: Boolean,
    sessionCleared: Boolean,
    hasInk: Boolean = false,
): Boolean = !loading && !missing && !sessionCleared &&
    title.isBlank() && body.isBlank() && attachmentCount == 0 && !hasInk
