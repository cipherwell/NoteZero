package com.cipherwell.notezero.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.view.View
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
 * Robolectric + Compose tests for the increment-25 **ink-inclusive page export** (PNG/PDF).
 *
 * A fake [NotePageCapture], a fake [NotePageEncoder] and a fake [NotePageExportGateway] replace
 * the live-view rasterisation, the native encoders and the SAF picker, so the security/UX
 * contract is asserted end to end without a device dialog: the explicit unencrypted warning is
 * shown first, cancel/capture-failure/write-failure/lock paths write nothing, the suggested name
 * is the sanitized `<title>-page.<ext>` name, the captured raster is recycled, and the export
 * never creates an attachment or app-private PNG sidecar. Display defaults only
 * (`@Config(sdk=[34])`, no qualifiers), per the phase contract.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NotePageExportTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private lateinit var repository: FakeNoteRepository
    private var closedCount = 0

    // ---- Fakes ---------------------------------------------------------------------------

    /** Records the capture call and hands out a fresh (small, in-memory) page bitmap. */
    private class FakePageCapture : NotePageCapture {
        var captureCalls: Int = 0
            private set
        var lastCrop: Rect? = null
            private set
        var lastBitmap: Bitmap? = null
            private set
        var fail: Boolean = false

        override fun capture(root: View, crop: Rect): Bitmap? {
            captureCalls += 1
            lastCrop = Rect(crop)
            if (fail) return null
            val bitmap = Bitmap.createBitmap(8, 12, Bitmap.Config.ARGB_8888)
            lastBitmap = bitmap
            return bitmap
        }
    }

    /** Records the flattened format and returns configurable in-memory bytes. */
    private class FakePageEncoder : NotePageEncoder {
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

        override fun encodePng(bitmap: Bitmap): ByteArray? {
            pngCalls += 1
            lastBitmap = bitmap
            lastBitmapRecycled = bitmap.isRecycled
            return pngResult?.copyOf()
        }

        override fun encodePdf(bitmap: Bitmap): ByteArray? {
            pdfCalls += 1
            lastBitmap = bitmap
            lastBitmapRecycled = bitmap.isRecycled
            return pdfResult?.copyOf()
        }
    }

    /** SAF gateway fake: no Activity; records the suggested name and the written bytes. */
    private class FakePageGateway : NotePageExportGateway {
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
            // The editor zeroes the array after the write; keep a copy for assertions.
            writtenBytes = bytes.copyOf()
            return writeResult
        }

        fun deliverPng(uri: Uri?) {
            val pending = pngPending
            pngPending = null
            pending?.invoke(uri)
        }

        fun deliverPdf(uri: Uri?) {
            val pending = pdfPending
            pdfPending = null
            pending?.invoke(uri)
        }
    }

    // ---- Fixtures ------------------------------------------------------------------------

    @Before
    fun setUp() {
        repository = FakeNoteRepository()
        closedCount = 0
    }

    private fun seed(title: String = DEFAULT_TITLE, body: String = "plain body") {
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

    private fun showEditor(
        capture: NotePageCapture = FakePageCapture(),
        encoder: NotePageEncoder = FakePageEncoder(),
        gateway: NotePageExportGateway = FakePageGateway(),
        captureBackDispatcher: ((OnBackPressedDispatcher) -> Unit)? = null,
    ): MutableState<Boolean> {
        val open = mutableStateOf(true)
        composeRule.setContent {
            NoteZeroTheme {
                if (open.value) {
                    captureBackDispatcher?.invoke(
                        LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher,
                    )
                    NoteEditorScreen(
                        repository = repository,
                        itemId = NOTE_ID,
                        onClose = {
                            closedCount += 1
                            open.value = false
                        },
                        pageCapture = capture,
                        pageExportGateway = gateway,
                        pageEncoder = encoder,
                        // Deterministic: the encode runs inline instead of on a real thread pool.
                        exportDispatcher = Dispatchers.Unconfined,
                    )
                }
            }
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("editor_more").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        return open
    }

    private fun openExportWarning() {
        composeRule.onNodeWithTag("editor_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_export_page").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_export_page_warning").assertExists()
    }

    private fun pickFormat(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }

    private fun waitForNotice() {
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("editor_export_page_notice").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun assertNotice(res: Int) {
        waitForNotice()
        composeRule.onNodeWithTag("editor_export_page_notice").assertExists()
        composeRule.onNodeWithText(context.getString(res)).assertExists()
    }

    // =========================================================================
    // Action availability
    // =========================================================================

    @Test
    fun `export page action is available in edit mode`() {
        seed()
        showEditor()

        composeRule.onNodeWithTag("editor_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_export_page").assertIsEnabled()
    }

    @Test
    fun `export page action is available in preview mode`() {
        seed()
        showEditor()

        composeRule.onNodeWithTag("editor_preview_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_export_page").assertIsEnabled()
    }

    @Test
    fun `export page action is available in draw mode`() {
        seed()
        showEditor()

        composeRule.onNodeWithTag("editor_draw_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_export_page").assertIsEnabled()
    }

    @Test
    fun `an empty note disables the export page action`() {
        seed(title = "", body = "")
        showEditor()

        composeRule.onNodeWithTag("editor_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_export_page").assertIsNotEnabled()
    }

    // =========================================================================
    // Warning gate
    // =========================================================================

    @Test
    fun `warning opens with png pdf and cancel and cancel writes nothing`() {
        val capture = FakePageCapture()
        val encoder = FakePageEncoder()
        val gateway = FakePageGateway()
        seed()
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openExportWarning()
        composeRule.onNodeWithText(context.getString(R.string.editor_export_page_warning_title))
            .assertExists()
        composeRule.onNodeWithText(context.getString(R.string.editor_export_page_warning))
            .assertExists()
        composeRule.onNodeWithTag("editor_export_page_png").assertExists()
        composeRule.onNodeWithTag("editor_export_page_pdf").assertExists()

        composeRule.onNodeWithTag("editor_export_page_cancel").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editor_export_page_warning").assertDoesNotExist()
        assertEquals("cancel must not capture the page", 0, capture.captureCalls)
        assertEquals("cancel must not open a picker", 0, gateway.pickCalls)
        assertEquals("cancel must not encode anything", 0, encoder.pngCalls + encoder.pdfCalls)
        assertEquals("cancel must not write anything", 0, gateway.writeCalls)
    }

    // =========================================================================
    // PNG / PDF export
    // =========================================================================

    @Test
    fun `png export captures the page writes the encoded bytes and recycles the raster`() {
        val capture = FakePageCapture()
        val encoder = FakePageEncoder()
        val gateway = FakePageGateway()
        seed()
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openExportWarning()
        pickFormat("editor_export_page_png")

        assertEquals(listOf("$DEFAULT_TITLE-page.png"), gateway.pngNames)
        assertEquals(1, capture.captureCalls)
        assertEquals(1, encoder.pngCalls)
        assertEquals(0, encoder.pdfCalls)
        assertEquals(1, gateway.writeCalls)
        assertEquals(gateway.destination, gateway.writtenUri)
        assertArrayEquals(PNG_BYTES, gateway.writtenBytes)
        // The encoder sees the live bitmap; the flow recycles it once flattened.
        assertNotNull(encoder.lastBitmap)
        assertTrue("the captured raster must be recycled after the write", capture.lastBitmap!!.isRecycled)
        assertNotice(R.string.editor_export_page_saved)
    }

    @Test
    fun `pdf export writes pdf bytes to the pdf suggested name`() {
        val capture = FakePageCapture()
        val encoder = FakePageEncoder()
        val gateway = FakePageGateway()
        seed()
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openExportWarning()
        pickFormat("editor_export_page_pdf")

        assertEquals(listOf("$DEFAULT_TITLE-page.pdf"), gateway.pdfNames)
        assertEquals(1, capture.captureCalls)
        assertEquals(0, encoder.pngCalls)
        assertEquals(1, encoder.pdfCalls)
        assertEquals(1, gateway.writeCalls)
        assertArrayEquals(PDF_BYTES, gateway.writtenBytes)
        assertTrue(capture.lastBitmap!!.isRecycled)
        assertNotice(R.string.editor_export_page_saved)
    }

    @Test
    fun `export in draw mode captures the current page viewport`() {
        val capture = FakePageCapture()
        val gateway = FakePageGateway()
        seed()
        showEditor(capture = capture, gateway = gateway)

        composeRule.onNodeWithTag("editor_draw_toggle").performClick()
        composeRule.waitForIdle()

        openExportWarning()
        pickFormat("editor_export_page_png")

        assertEquals(1, capture.captureCalls)
        assertEquals(1, gateway.writeCalls)
    }

    @Test
    fun `a sanitized title is used for the suggested name`() {
        val gateway = FakePageGateway()
        seed(title = "a/b:c", body = "body")
        showEditor(gateway = gateway)

        openExportWarning()
        pickFormat("editor_export_page_png")

        assertEquals(listOf("a_b_c-page.png"), gateway.pngNames)
    }

    @Test
    fun `a blank title falls back to the neutral note-page name`() {
        val gateway = FakePageGateway()
        seed(title = "   ", body = "body")
        showEditor(gateway = gateway)

        openExportWarning()
        pickFormat("editor_export_page_pdf")

        assertEquals(listOf("note-page.pdf"), gateway.pdfNames)
    }

    // =========================================================================
    // Cancel / failure / locked
    // =========================================================================

    @Test
    fun `a cancelled picker writes nothing recycles the raster and shows the cancelled notice`() {
        val capture = FakePageCapture()
        val encoder = FakePageEncoder()
        val gateway = FakePageGateway().apply { deliverImmediately = false }
        seed()
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openExportWarning()
        pickFormat("editor_export_page_png")
        assertEquals(1, capture.captureCalls)
        assertEquals(1, gateway.pngNames.size)

        gateway.deliverPng(null)
        composeRule.waitForIdle()

        assertEquals(0, encoder.pngCalls)
        assertEquals(0, gateway.writeCalls)
        assertTrue("a cancelled export must discard the raster", capture.lastBitmap!!.isRecycled)
        assertNotice(R.string.editor_export_page_cancelled)
    }

    @Test
    fun `a null capture shows the failed notice and never opens the picker`() {
        val capture = FakePageCapture().apply { fail = true }
        val encoder = FakePageEncoder()
        val gateway = FakePageGateway()
        seed()
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openExportWarning()
        pickFormat("editor_export_page_png")

        assertEquals(1, capture.captureCalls)
        assertEquals("a failed capture must not open a picker", 0, gateway.pickCalls)
        assertEquals(0, encoder.pngCalls)
        assertEquals(0, gateway.writeCalls)
        assertNotice(R.string.editor_export_page_failed)
    }

    @Test
    fun `an encoder failure shows the failed notice and writes nothing`() {
        val capture = FakePageCapture()
        val encoder = FakePageEncoder().apply { pngResult = null }
        val gateway = FakePageGateway()
        seed()
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openExportWarning()
        pickFormat("editor_export_page_png")

        assertEquals(1, encoder.pngCalls)
        assertEquals(0, gateway.writeCalls)
        assertTrue(capture.lastBitmap!!.isRecycled)
        assertNotice(R.string.editor_export_page_failed)
    }

    @Test
    fun `a write failure shows the failed notice`() {
        val gateway = FakePageGateway().apply { writeResult = false }
        seed()
        showEditor(gateway = gateway)

        openExportWarning()
        pickFormat("editor_export_page_png")

        assertEquals(1, gateway.writeCalls)
        assertNotice(R.string.editor_export_page_failed)
    }

    @Test
    fun `a vault locked while the picker is open discards the page and writes nothing`() {
        val capture = FakePageCapture()
        val encoder = FakePageEncoder()
        val gateway = FakePageGateway().apply { deliverImmediately = false }
        seed()
        showEditor(capture = capture, encoder = encoder, gateway = gateway)

        openExportWarning()
        pickFormat("editor_export_page_png")

        // The SAF picker is another activity; the vault can lock while it is up.
        repository.setStatus(VaultStatus.LOCKED)
        composeRule.waitForIdle()

        assertTrue("a lock must discard the captured page", capture.lastBitmap!!.isRecycled)

        gateway.deliverPng(gateway.destination)
        composeRule.waitForIdle()

        assertEquals("a locked vault must not encode the page", 0, encoder.pngCalls)
        assertEquals("a locked vault must not write the copy", 0, gateway.writeCalls)
        assertNotice(R.string.editor_export_page_locked)
    }

    // =========================================================================
    // Security: no attachment / sidecar, back layering
    // =========================================================================

    @Test
    fun `export creates no attachment and no vault save`() {
        val gateway = FakePageGateway()
        seed()
        showEditor(gateway = gateway)

        openExportWarning()
        pickFormat("editor_export_page_png")
        assertEquals(1, gateway.writeCalls)

        val item = repository.itemById(NOTE_ID)
        assertNotNull(item)
        assertTrue("page export must not create an attachment", item!!.attachments.isEmpty())
        assertEquals("page export must not write the vault", 0, repository.saveCount)
    }

    @Test
    fun `system back closes the warning before the editor`() {
        var dispatcher: OnBackPressedDispatcher? = null
        seed()
        val open = showEditor(captureBackDispatcher = { dispatcher = it })

        openExportWarning()

        composeRule.runOnUiThread { dispatcher!!.onBackPressed() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editor_export_page_warning").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_edit_toggle").assertExists()
        assertTrue("back during the warning must not close the editor", open.value)
        assertEquals(0, closedCount)
    }

    private companion object {
        const val NOTE_ID = "n1"
        const val DEFAULT_TITLE = "My note"
        const val FAKE_DESTINATION = "content://com.cipherwell.notezero.test/page-export"
        val PNG_BYTES = byteArrayOf(
            0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
            0x0D, 0x0A, 0x1A, 0x0A,
        )
        val PDF_BYTES = "%PDF-1.4 test".toByteArray()
    }
}
