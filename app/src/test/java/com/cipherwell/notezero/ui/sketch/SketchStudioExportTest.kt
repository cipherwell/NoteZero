package com.cipherwell.notezero.ui.sketch

import android.content.Context
import android.net.Uri
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cipherwell.notezero.R
import com.cipherwell.notezero.data.VaultStatus
import com.cipherwell.notezero.model.Item
import com.cipherwell.notezero.model.ItemKind
import com.cipherwell.notezero.model.SketchDocument
import com.cipherwell.notezero.model.SketchInk
import com.cipherwell.notezero.model.SketchPoint
import com.cipherwell.notezero.model.SketchStroke
import com.cipherwell.notezero.model.SketchWidth
import com.cipherwell.notezero.ui.FakeNoteRepository
import com.cipherwell.notezero.ui.UiTestBase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Robolectric tests for the drawing-studio flattened export (PNG/PDF).
 *
 * A fake [SketchExportRenderer] and a fake [SketchExportGateway] replace the native encoders and
 * the SAF picker, so the security/UX contract is asserted end to end without touching a device
 * dialog: the warning is shown before anything is rendered, the studio flattens the **current**
 * (unsaved-included) document, the suggested name is the bounded sketch name, the vault/item are
 * re-checked after the picker, and cancelled/failed/locked exports write nothing. No display
 * qualifiers and `@Config(sdk = [34])` only, per the phase contract.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SketchStudioExportTest : UiTestBase() {

    private val context: Context = ApplicationProvider.getApplicationContext()

    // ---- Fakes ---------------------------------------------------------------------------

    /** Records which document the studio flattened and returns configurable bytes. */
    private class FakeRenderer : SketchExportRenderer {
        var pngCalls: Int = 0
            private set
        var pdfCalls: Int = 0
            private set
        var pngDocument: SketchDocument? = null
            private set
        var pdfDocument: SketchDocument? = null
            private set
        var pngResult: ByteArray? = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte())
        var pdfResult: ByteArray? = "%PDF-1.4 test".toByteArray()

        override fun renderPng(document: SketchDocument): ByteArray? {
            pngCalls += 1
            pngDocument = document
            // The studio zeroes the array after the user-chosen write; hand out a copy so the
            // fake's fixture stays intact for assertions.
            return pngResult?.copyOf()
        }

        override fun renderPdf(document: SketchDocument): ByteArray? {
            pdfCalls += 1
            pdfDocument = document
            return pdfResult?.copyOf()
        }
    }

    /** SAF gateway fake: no Activity; records the suggested name and the written bytes. */
    private class FakeGateway : SketchExportGateway {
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
            if (deliverImmediately) {
                onPicked(destination)
            } else {
                pngPending = onPicked
            }
        }

        override fun pickPdf(name: String, onPicked: (Uri?) -> Unit) {
            pdfNames += name
            if (deliverImmediately) {
                onPicked(destination)
            } else {
                pdfPending = onPicked
            }
        }

        override fun write(uri: Uri, bytes: ByteArray): Boolean {
            writeCalls += 1
            writtenUri = uri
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

    private fun lineStroke(
        from: SketchPoint = SketchPoint(0.2f, 0.2f),
        to: SketchPoint = SketchPoint(0.5f, 0.5f),
    ): SketchStroke = SketchStroke(
        points = listOf(from, to),
        ink = SketchInk.BLACK,
        width = SketchWidth.MEDIUM,
    )

    private fun repository(
        withSketch: Boolean = true,
        title: String = DEFAULT_TITLE,
    ): FakeNoteRepository {
        val repository = FakeNoteRepository(
            initialStatus = VaultStatus.UNLOCKED,
            initialPassword = FakeNoteRepository.STRONG_PASSWORD,
        )
        repository.seedItem(
            Item(
                id = SKETCH_ID,
                kind = ItemKind.SKETCH_FILE,
                title = title,
                body = "",
                createdAt = 1_000L,
                updatedAt = 1_000L,
                version = 1,
                sketch = if (withSketch) {
                    SketchDocument(strokes = listOf(lineStroke()))
                } else {
                    null
                },
            ),
        )
        return repository
    }

    private fun waitForTag(tag: String) {
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun showStudio(
        repository: FakeNoteRepository,
        renderer: SketchExportRenderer = FakeRenderer(),
        gateway: SketchExportGateway = FakeGateway(),
        captureBackDispatcher: ((OnBackPressedDispatcher) -> Unit)? = null,
    ): MutableState<Boolean> {
        val open = mutableStateOf(true)
        setThemedContent {
            if (open.value) {
                captureBackDispatcher?.invoke(
                    LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher,
                )
                SketchStudioScreen(
                    repository = repository,
                    itemId = SKETCH_ID,
                    previewMaxDimensionPx = TEST_PREVIEW_EDGE_PX,
                    exportRenderer = renderer,
                    exportGateway = gateway,
                    // Deterministic: the export render runs inline instead of on a real thread pool.
                    exportDispatcher = Dispatchers.Unconfined,
                    onClose = { open.value = false },
                )
            }
        }
        waitForTag("sketch_page")
        composeRule.waitForIdle()
        return open
    }

    /** One-finger drag across the page, committing an (as yet unsaved) stroke. */
    private fun drawStroke() {
        composeRule.onNodeWithTag("sketch_page").performTouchInput {
            val widthPx = width.toFloat()
            val heightPx = height.toFloat()
            down(position = Offset(widthPx * 0.2f, heightPx * 0.3f))
            moveTo(position = Offset(widthPx * 0.4f, heightPx * 0.45f))
            moveTo(position = Offset(widthPx * 0.6f, heightPx * 0.6f))
            up()
        }
        composeRule.waitForIdle()
    }

    private fun openWarningAndPick(tag: String) {
        composeRule.onNodeWithTag("sketch_export").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sketch_export_dialog").assertExists()
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }

    private fun assertNotice(res: Int) {
        composeRule.onNodeWithTag("sketch_export_notice").assertExists()
        composeRule.onNodeWithText(context.getString(res)).assertExists()
    }

    // =========================================================================
    // Warning gate
    // =========================================================================

    @Test
    fun `export action opens the unencrypted warning and cancel writes nothing`() {
        val gateway = FakeGateway()
        val renderer = FakeRenderer()
        showStudio(repository(), renderer = renderer, gateway = gateway)

        composeRule.onNodeWithTag("sketch_export").assertExists().assertIsEnabled()
        composeRule.onNodeWithContentDescription(
            context.getString(R.string.cd_sketch_export),
        ).assertExists()

        composeRule.onNodeWithTag("sketch_export").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sketch_export_dialog").assertExists()
        composeRule.onNodeWithTag("sketch_export_warning").assertExists()
        composeRule.onNodeWithTag("sketch_export_png").assertExists()
        composeRule.onNodeWithTag("sketch_export_pdf").assertExists()

        composeRule.onNodeWithTag("sketch_export_cancel").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sketch_export_dialog").assertDoesNotExist()
        assertEquals("cancel must not open a picker", 0, gateway.pickCalls)
        assertEquals("cancel must not render anything", 0, renderer.pngCalls + renderer.pdfCalls)
        assertEquals("cancel must not write anything", 0, gateway.writeCalls)
    }

    @Test
    fun `an empty sketch shows the empty notice and never opens a picker`() {
        val gateway = FakeGateway()
        showStudio(repository(withSketch = false), gateway = gateway)

        composeRule.onNodeWithTag("sketch_export").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sketch_export_dialog").assertDoesNotExist()
        assertNotice(R.string.sketch_export_empty)
        assertEquals(0, gateway.pickCalls)
        assertEquals(0, gateway.writeCalls)
    }

    // =========================================================================
    // PNG / PDF export
    // =========================================================================

    @Test
    fun `png export flattens the current unsaved document and writes it`() {
        val repository = repository()
        val renderer = FakeRenderer()
        val gateway = FakeGateway()
        showStudio(repository, renderer = renderer, gateway = gateway)

        // A second stroke exists only in the editor at this point (autosave is debounced).
        drawStroke()

        openWarningAndPick("sketch_export_png")

        assertEquals(listOf("$DEFAULT_TITLE-sketch.png"), gateway.pngNames)
        assertEquals(1, renderer.pngCalls)
        assertEquals(0, renderer.pdfCalls)
        val exported = renderer.pngDocument
        assertNotNull(exported)
        assertEquals(
            "export must flatten the current editor document, unsaved stroke included",
            2,
            exported!!.strokes.size,
        )
        assertEquals(1, gateway.writeCalls)
        assertEquals(gateway.destination, gateway.writtenUri)
        assertArrayEquals(renderer.pngResult, gateway.writtenBytes)
        assertNotice(R.string.sketch_export_written)
    }

    @Test
    fun `pdf export writes pdf bytes to the pdf suggested name`() {
        val renderer = FakeRenderer()
        val gateway = FakeGateway()
        showStudio(repository(), renderer = renderer, gateway = gateway)

        openWarningAndPick("sketch_export_pdf")

        assertEquals(listOf("$DEFAULT_TITLE-sketch.pdf"), gateway.pdfNames)
        assertEquals(0, renderer.pngCalls)
        assertEquals(1, renderer.pdfCalls)
        assertNotNull(renderer.pdfDocument)
        assertEquals(1, gateway.writeCalls)
        assertArrayEquals(renderer.pdfResult, gateway.writtenBytes)
        assertNotice(R.string.sketch_export_written)
    }

    @Test
    fun `a blank title falls back to the neutral drawing file name`() {
        val gateway = FakeGateway()
        showStudio(repository(title = "   "), gateway = gateway)

        openWarningAndPick("sketch_export_png")

        assertEquals(listOf("drawing-sketch.png"), gateway.pngNames)
    }

    // =========================================================================
    // Cancel / failure / locked
    // =========================================================================

    @Test
    fun `a cancelled picker writes nothing and shows the cancelled notice`() {
        val renderer = FakeRenderer()
        val gateway = FakeGateway().apply { deliverImmediately = false }
        showStudio(repository(), renderer = renderer, gateway = gateway)

        openWarningAndPick("sketch_export_png")
        assertEquals(1, gateway.pngNames.size)
        assertNull(gateway.writtenBytes)

        gateway.deliverPng(null)
        composeRule.waitForIdle()

        assertNotice(R.string.sketch_export_cancelled)
        assertEquals(0, renderer.pngCalls)
        assertEquals(0, gateway.writeCalls)
    }

    @Test
    fun `a renderer failure shows the failed notice and writes nothing`() {
        val renderer = FakeRenderer().apply { pngResult = null }
        val gateway = FakeGateway()
        showStudio(repository(), renderer = renderer, gateway = gateway)

        openWarningAndPick("sketch_export_png")

        assertEquals(1, renderer.pngCalls)
        assertEquals(0, gateway.writeCalls)
        assertNotice(R.string.sketch_export_failed)
    }

    @Test
    fun `a write failure shows the failed notice`() {
        val renderer = FakeRenderer()
        val gateway = FakeGateway().apply { writeResult = false }
        showStudio(repository(), renderer = renderer, gateway = gateway)

        openWarningAndPick("sketch_export_png")

        assertEquals(1, gateway.writeCalls)
        assertNotice(R.string.sketch_export_failed)
    }

    @Test
    fun `a vault locked while the picker is open discards the export`() {
        val repository = repository()
        val renderer = FakeRenderer()
        val gateway = FakeGateway().apply { deliverImmediately = false }
        showStudio(repository, renderer = renderer, gateway = gateway)

        openWarningAndPick("sketch_export_png")

        // The SAF picker is another activity; the vault can lock (idle/background) while it is up.
        runBlocking { repository.lock() }
        composeRule.waitForIdle()

        gateway.deliverPng(gateway.destination)
        composeRule.waitForIdle()

        assertNotice(R.string.sketch_export_locked)
        assertEquals("a locked vault must not render the page", 0, renderer.pngCalls)
        assertEquals("a locked vault must not write the copy", 0, gateway.writeCalls)
    }

    // =========================================================================
    // Back
    // =========================================================================

    @Test
    fun `system back closes the warning before the studio`() {
        var dispatcher: OnBackPressedDispatcher? = null
        val open = showStudio(
            repository(),
            captureBackDispatcher = { dispatcher = it },
        )

        composeRule.onNodeWithTag("sketch_export").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sketch_export_dialog").assertExists()

        composeRule.runOnUiThread { dispatcher!!.onBackPressed() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sketch_export_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("sketch_studio").assertExists()
        assertTrue("back during the warning must not close the studio", open.value)
    }

    private companion object {
        const val SKETCH_ID = "sketch-1"
        const val DEFAULT_TITLE = "My sketch"
        const val TEST_PREVIEW_EDGE_PX = 64
        const val FAKE_DESTINATION = "content://com.cipherwell.notezero.test/sketch-export"
    }
}
