package com.cipherwell.notezero.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.view.View
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cipherwell.notezero.R
import com.cipherwell.notezero.data.VaultStatus
import com.cipherwell.notezero.model.Item
import com.cipherwell.notezero.model.ItemKind
import com.cipherwell.notezero.ui.notes.FakeNoteRepository
import com.cipherwell.notezero.ui.theme.NoteZeroTheme
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Robolectric + Compose tests for the increment-27 **whole-note export/print** (scroll-stitched).
 *
 * Fake [NotePageCapture] tiles, a fake [NotePageFullEncoder], a fake SAF gateway and a fake print
 * gateway replace the live-view scrolling, native encoders and system dialogs, so the flow can be
 * asserted end to end: the explicit unencrypted warning comes first, the captured viewport tiles
 * are stitched into the whole note, PNG/PDF/Print receive the flattened bytes, the too-large and
 * locked paths write nothing, scroll/zoom/mode are restored, and no attachment or app cache is
 * created. The frame waiter is a no-op so the tiled flow is deterministic (no display qualifiers,
 * `@Config(sdk=[34])` only).
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NoteWholeExportTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private lateinit var repository: FakeNoteRepository

    // ---- Fakes ---------------------------------------------------------------------------

    /** Captures one viewport tile per call as an (uninteresting, white) bitmap of the crop size. */
    private class FakeWholeCapture : NotePageCapture {
        val crops: MutableList<Rect> = mutableListOf()
        val bitmaps: MutableList<Bitmap> = mutableListOf()
        var fail: Boolean = false
        var onCapture: (() -> Unit)? = null

        override fun capture(root: View, crop: Rect): Bitmap? {
            crops += Rect(crop)
            onCapture?.invoke()
            if (fail) return null
            val width = crop.width().coerceAtLeast(1)
            val height = crop.height().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            bitmaps += bitmap
            return bitmap
        }
    }

    /** Records which stitched bitmap reached the encoder and returns configurable bytes. */
    private class FakeWholeEncoder : NotePageFullEncoder {
        var pngCalls: Int = 0
            private set
        var pdfCalls: Int = 0
            private set
        var lastBitmap: Bitmap? = null
            private set
        var lastBitmapRecycled: Boolean = false
            private set
        var pngResult: ByteArray? = PNG_BYTES.copyOf()
        var pdfResult: ByteArray? = PDF_BYTES.copyOf()

        /** Test hook: runs inline just before the encode (e.g. to simulate a vault lock). */
        var beforeEncode: (() -> Unit)? = null

        override fun encodePng(bitmap: Bitmap): ByteArray? {
            pngCalls += 1
            lastBitmap = bitmap
            lastBitmapRecycled = bitmap.isRecycled
            beforeEncode?.invoke()
            return pngResult?.copyOf()
        }

        override fun encodePdf(bitmap: Bitmap): ByteArray? {
            pdfCalls += 1
            lastBitmap = bitmap
            lastBitmapRecycled = bitmap.isRecycled
            beforeEncode?.invoke()
            return pdfResult?.copyOf()
        }
    }

    /** SAF gateway fake: records the suggested name and the written bytes. */
    private class FakeWholeGateway : NotePageExportGateway {
        val pngNames: MutableList<String> = mutableListOf()
        val pdfNames: MutableList<String> = mutableListOf()
        var pngPending: ((Uri?) -> Unit)? = null
        var pdfPending: ((Uri?) -> Unit)? = null
        var deliverImmediately: Boolean = true
        var destination: Uri? = Uri.parse(FAKE_DESTINATION)
        var writeResult: Boolean = true
        var writeCalls: Int = 0
            private set
        var writtenUri: Uri? = null
            private set
        var writtenBytes: ByteArray? = null
            private set

        val pickCalls: Int get() = pngNames.size + pdfNames.size

        override fun pickPng(name: String, onPicked: (Uri?) -> Unit) {
            pngNames += name
            if (deliverImmediately) onPicked(destination) else pngPending = onPicked
        }

        override fun pickPdf(name: String, onPicked: (Uri?) -> Unit) {
            pdfNames += name
            if (deliverImmediately) onPicked(destination) else pdfPending = onPicked
        }

        override fun write(uri: Uri, bytes: ByteArray): Boolean {
            writeCalls += 1
            writtenUri = uri
            // The flow zeroes the array after the write; keep a copy for assertions.
            writtenBytes = bytes.copyOf()
            return writeResult
        }

        fun deliverPng(uri: Uri?) {
            val pending = pngPending
            pngPending = null
            pending?.invoke(uri)
        }
    }

    /** Print gateway fake: records the job name and the multi-page PDF bytes. */
    private class FakeWholePrint : NotePagePrintGateway {
        val jobNames: MutableList<String> = mutableListOf()
        val printedBytes: MutableList<ByteArray> = mutableListOf()
        var printCalls: Int = 0
            private set
        var result: Boolean = true

        override fun print(jobName: String, pdfBytes: ByteArray): Boolean {
            printCalls += 1
            jobNames += jobName
            printedBytes += pdfBytes.copyOf()
            return result
        }
    }

    // ---- Fixtures ------------------------------------------------------------------------

    private fun seed(body: String = "plain body", title: String = DEFAULT_TITLE) {
        repository.setItems(
            listOf(
                Item(
                    id = NOTE_ID,
                    kind = ItemKind.NOTE,
                    title = title,
                    body = body,
                    createdAt = 1_000L,
                    updatedAt = 1_000L,
                ),
            ),
        )
    }

    @Before
    fun setUp() {
        repository = FakeNoteRepository()
    }

    private fun showEditor(
        capture: FakeWholeCapture = FakeWholeCapture(),
        encoder: NotePageFullEncoder = FakeWholeEncoder(),
        gateway: NotePageExportGateway = FakeWholeGateway(),
        printGateway: NotePagePrintGateway = FakeWholePrint(),
        maxLongEdgePx: Int = NOTE_WHOLE_MAX_LONG_EDGE_PX,
        initialMode: EditorModeForTest = EditorModeForTest.PREVIEW,
    ) {
        composeRule.setContent {
            NoteZeroTheme {
                NoteEditorScreen(
                    repository = repository,
                    itemId = NOTE_ID,
                    onClose = {},
                    pageCapture = capture,
                    pageExportGateway = gateway,
                    pagePrintGateway = printGateway,
                    wholeNoteEncoder = encoder,
                    wholePageMaxLongEdgePx = maxLongEdgePx,
                    // Deterministic: no display frame clock between capture steps.
                    wholeNoteAwaitFrame = {},
                    exportDispatcher = Dispatchers.Unconfined,
                )
            }
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("editor_more").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        if (initialMode == EditorModeForTest.PREVIEW) {
            composeRule.onNodeWithTag("editor_preview_toggle").performClick()
            composeRule.waitForIdle()
        }
    }

    private fun openNoteWarning() {
        composeRule.onNodeWithTag("editor_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_export_note").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_export_note_warning").assertExists()
    }

    private fun pickFormat(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }

    private fun waitForTag(tag: String) {
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun assertNotice(res: Int) {
        waitForTag("editor_export_note_notice")
        composeRule.onNodeWithTag("editor_export_note_notice").assertExists()
        composeRule.onNodeWithText(context.getString(res)).assertExists()
    }

    private fun waitForWrite(gateway: FakeWholeGateway) {
        composeRule.waitUntil(5_000) { gateway.writeCalls >= 1 }
    }

    // =========================================================================
    // Action / warning
    // =========================================================================

    @Test
    fun `whole-note export action is available and opens the unencrypted warning`() {
        seed()
        showEditor()

        composeRule.onNodeWithTag("editor_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_export_note").assertExists()

        openNoteWarning()
        composeRule.onNodeWithText(context.getString(R.string.editor_export_note_warning_title))
            .assertExists()
        composeRule.onNodeWithText(context.getString(R.string.editor_export_note_warning)).assertExists()
        composeRule.onNodeWithTag("editor_export_note_png").assertExists()
        composeRule.onNodeWithTag("editor_export_note_pdf").assertExists()
        composeRule.onNodeWithTag("editor_export_note_print").assertExists()
    }

    @Test
    fun `warning cancel captures nothing and writes nothing`() {
        val capture = FakeWholeCapture()
        val encoder = FakeWholeEncoder()
        val gateway = FakeWholeGateway()
        seed()
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openNoteWarning()
        composeRule.onNodeWithTag("editor_export_note_cancel").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editor_export_note_warning").assertDoesNotExist()
        assertEquals(0, capture.crops.size)
        assertEquals(0, encoder.pngCalls + encoder.pdfCalls)
        assertEquals(0, gateway.pickCalls)
        assertEquals(0, gateway.writeCalls)
    }

    // =========================================================================
    // PNG / PDF / Print
    // =========================================================================

    @Test
    fun `png export stitches the captured tiles and writes the full-note name`() {
        val capture = FakeWholeCapture()
        val encoder = FakeWholeEncoder()
        val gateway = FakeWholeGateway()
        seed()
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openNoteWarning()
        pickFormat("editor_export_note_png")
        waitForWrite(gateway)

        assertEquals(listOf("$DEFAULT_TITLE-note.png"), gateway.pngNames)
        assertTrue("at least one viewport tile must be captured", capture.crops.isNotEmpty())
        assertEquals(1, encoder.pngCalls)
        assertEquals(0, encoder.pdfCalls)
        assertArrayEquals(PNG_BYTES, gateway.writtenBytes)
        // The stitched long bitmap is released after the encode; every tile after the loop.
        assertTrue(encoder.lastBitmap!!.isRecycled)
        assertTrue(capture.bitmaps.all { it.isRecycled })
        assertNotice(R.string.editor_export_note_saved)
    }

    @Test
    fun `pdf export writes multi-page pdf bytes to the full-note pdf name`() {
        val capture = FakeWholeCapture()
        val encoder = FakeWholeEncoder()
        val gateway = FakeWholeGateway()
        seed()
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openNoteWarning()
        pickFormat("editor_export_note_pdf")
        waitForWrite(gateway)

        assertEquals(listOf("$DEFAULT_TITLE-note.pdf"), gateway.pdfNames)
        assertEquals(1, encoder.pdfCalls)
        assertEquals(0, encoder.pngCalls)
        assertArrayEquals(PDF_BYTES, gateway.writtenBytes)
        assertTrue(encoder.lastBitmap!!.isRecycled)
        assertNotice(R.string.editor_export_note_saved)
    }

    @Test
    fun `print opens the system dialog with the multi-page pdf and writes no file`() {
        val capture = FakeWholeCapture()
        val encoder = FakeWholeEncoder()
        val gateway = FakeWholeGateway()
        val printGateway = FakeWholePrint()
        seed()
        showEditor(
            capture = capture,
            encoder = encoder,
            gateway = gateway,
            printGateway = printGateway,
        )

        openNoteWarning()
        pickFormat("editor_export_note_print")
        composeRule.waitUntil(5_000) { printGateway.printCalls >= 1 }

        assertEquals(listOf(NOTE_PAGE_PRINT_JOB_NAME), printGateway.jobNames)
        assertEquals(1, encoder.pdfCalls)
        assertArrayEquals(PDF_BYTES, printGateway.printedBytes.single())
        assertEquals("printing must not open a SAF picker", 0, gateway.pickCalls)
        assertEquals("printing must not write a file itself", 0, gateway.writeCalls)
        composeRule.onNodeWithTag("editor_export_note_notice").assertDoesNotExist()
    }

    // =========================================================================
    // Too-large / lock / failure
    // =========================================================================

    @Test
    fun `a note over the whole-page bound fails too-large before any capture`() {
        val capture = FakeWholeCapture()
        val gateway = FakeWholeGateway()
        seed()
        showEditor(capture = capture, gateway = gateway, maxLongEdgePx = 8)

        openNoteWarning()
        pickFormat("editor_export_note_png")

        assertNotice(R.string.editor_export_note_too_large)
        assertEquals("nothing may be captured for an oversized note", 0, capture.crops.size)
        assertEquals(0, gateway.pickCalls)
        assertEquals(0, gateway.writeCalls)
    }

    @Test
    fun `a vault locked while flattening discards the bytes and writes nothing`() {
        val capture = FakeWholeCapture()
        val encoder = FakeWholeEncoder().apply {
            beforeEncode = { repository.setStatus(VaultStatus.LOCKED) }
        }
        val gateway = FakeWholeGateway()
        seed()
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openNoteWarning()
        pickFormat("editor_export_note_png")

        assertNotice(R.string.editor_export_note_locked)
        assertEquals("a locked vault must not open the picker", 0, gateway.pickCalls)
        assertEquals(0, gateway.writeCalls)
        assertTrue(encoder.lastBitmap!!.isRecycled)
    }

    @Test
    fun `a capture failure fails and writes nothing`() {
        val capture = FakeWholeCapture().apply { fail = true }
        val gateway = FakeWholeGateway()
        seed()
        showEditor(capture = capture, gateway = gateway)

        openNoteWarning()
        pickFormat("editor_export_note_png")

        assertNotice(R.string.editor_export_note_failed)
        assertEquals(0, gateway.pickCalls)
        assertEquals(0, gateway.writeCalls)
    }

    @Test
    fun `a cancelled picker writes nothing and shows the cancelled notice`() {
        val capture = FakeWholeCapture()
        val gateway = FakeWholeGateway().apply { deliverImmediately = false }
        seed()
        showEditor(capture = capture, gateway = gateway)

        openNoteWarning()
        pickFormat("editor_export_note_png")
        composeRule.waitUntil(5_000) { gateway.pngNames.size == 1 }

        gateway.deliverPng(null)
        composeRule.waitForIdle()

        assertEquals(0, gateway.writeCalls)
        assertNotice(R.string.editor_export_note_cancelled)
    }

    // =========================================================================
    // Restoration / security
    // =========================================================================

    @Test
    fun `export from edit switches to preview for capture and restores edit mode`() {
        val capture = FakeWholeCapture()
        val gateway = FakeWholeGateway()
        seed()
        showEditor(capture = capture, gateway = gateway, initialMode = EditorModeForTest.EDIT)

        // Measure the preview scroll state once, then go back to Edit (production re-lays out
        // after switching modes; the injected no-op frame waiter skips that in the test).
        composeRule.onNodeWithTag("editor_preview_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_edit_toggle").performClick()
        composeRule.waitForIdle()

        openNoteWarning()
        pickFormat("editor_export_note_png")
        waitForWrite(gateway)

        assertTrue(capture.crops.isNotEmpty())
        // The reader's mode is restored after the capture.
        composeRule.onNodeWithTag("editor_body").assertExists()
    }

    @Test
    fun `draw-mode zoom and pan are restored after a whole-note capture`() {
        val capture = FakeWholeCapture()
        val gateway = FakeWholeGateway()
        seed()
        showEditor(capture = capture, gateway = gateway, initialMode = EditorModeForTest.EDIT)

        composeRule.onNodeWithTag("editor_draw_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_zoom_in").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_zoom_in").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_zoom_level").assertTextContains("225%", substring = true)

        openNoteWarning()
        pickFormat("editor_export_note_png")
        waitForWrite(gateway)

        // Back in Draw, at the reader's previous zoom (forced to 100% only during capture).
        composeRule.onNodeWithTag("editor_ink_layer").assertExists()
        composeRule.onNodeWithTag("editor_ink_zoom_level").assertTextContains("225%", substring = true)
    }

    @Test
    fun `a long note captures several stitched tiles`() {
        val capture = FakeWholeCapture()
        val encoder = FakeWholeEncoder()
        val gateway = FakeWholeGateway()
        val longBody = buildString {
            repeat(120) { index ->
                appendLine("Paragraph $index with enough text to fill a rendered line of the note.")
                appendLine()
            }
        }
        seed(body = longBody)
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openNoteWarning()
        pickFormat("editor_export_note_png")
        waitForWrite(gateway)

        assertTrue(
            "a long note must be captured as several viewport tiles, got ${capture.crops.size}",
            capture.crops.size >= 2,
        )
        val stitched = encoder.lastBitmap
        assertNotNull(stitched)
        assertTrue(
            "the stitched bitmap must be taller than one viewport tile",
            stitched!!.height > capture.crops.first().height(),
        )
        assertTrue(capture.bitmaps.all { it.isRecycled })
    }

    @Test
    fun `whole-note export creates no attachment and no vault save`() {
        val gateway = FakeWholeGateway()
        seed()
        showEditor(gateway = gateway)

        openNoteWarning()
        pickFormat("editor_export_note_png")
        waitForWrite(gateway)

        val item = repository.itemById(NOTE_ID)
        assertNotNull(item)
        assertTrue("whole-note export must not create an attachment", item!!.attachments.isEmpty())
        assertEquals("whole-note export must not write the vault", 0, repository.saveCount)
    }

    /** Initial editor surface used by [showEditor] (Preview has a measured scroll viewport). */
    private enum class EditorModeForTest { EDIT, PREVIEW }

    private companion object {
        const val NOTE_ID = "n1"
        const val DEFAULT_TITLE = "My note"
        const val FAKE_DESTINATION = "content://com.cipherwell.notezero.test/whole-note"
        val PNG_BYTES = byteArrayOf(
            0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
            0x0D, 0x0A, 0x1A, 0x0A,
        )
        val PDF_BYTES = "%PDF-1.7 whole note".toByteArray()
    }
}
