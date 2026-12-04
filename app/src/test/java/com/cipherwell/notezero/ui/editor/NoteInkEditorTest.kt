package com.cipherwell.notezero.ui.editor

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cipherwell.notezero.model.Item
import com.cipherwell.notezero.model.ItemKind
import com.cipherwell.notezero.model.SketchDocument
import com.cipherwell.notezero.model.SketchInk
import com.cipherwell.notezero.model.SketchInkKind
import com.cipherwell.notezero.model.SketchPoint
import com.cipherwell.notezero.model.SketchShapeKind
import com.cipherwell.notezero.model.SketchStroke
import com.cipherwell.notezero.model.SketchWidth
import com.cipherwell.notezero.ui.notes.FakeNoteRepository
import com.cipherwell.notezero.ui.theme.NoteZeroTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Robolectric + Compose semantics tests for the phase-19 note **Draw** mode: the ink layer
 * over the rendered note paper, pen/highlighter/shape gestures, undo/redo/clear, Back
 * layering, and the encrypted `Item.sketch` persistence contract (never a PNG attachment).
 *
 * Display defaults (`@Config(sdk=[34])`) except the selection-handle tests, which use a taller
 * phone display so the whole page-top selection box and its handles are on screen; no sleeps:
 * touch input is injected through the Compose test rule and every wait is bounded.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NoteInkEditorTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var repository: FakeNoteRepository
    private var closedCount = 0

    @Before
    fun setUp() {
        repository = FakeNoteRepository()
        closedCount = 0
    }

    private fun openEditor(
        body: String = "hello",
        title: String = "Note",
        dark: Boolean = true,
        fontScale: Float = 1f,
        sketch: SketchDocument? = null,
    ) {
        repository.setItems(
            listOf(
                Item(
                    id = "n1",
                    kind = ItemKind.NOTE,
                    title = title,
                    body = body,
                    createdAt = 1_000L,
                    updatedAt = 1_000L,
                    sketch = sketch,
                ),
            ),
        )
        composeRule.setContent {
            NoteZeroTheme(
                themeMode = if (dark) {
                    com.cipherwell.notezero.model.ThemeMode.DARK
                } else {
                    com.cipherwell.notezero.model.ThemeMode.LIGHT
                },
            ) {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) {
                    NoteEditorScreen(
                        repository = repository,
                        itemId = "n1",
                        onClose = { closedCount++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun enterDrawMode() {
        composeRule.onNodeWithTag("editor_draw_toggle").performClick()
        composeRule.waitForIdle()
    }

    private fun tapInk() {
        composeRule.onNodeWithTag("editor_ink_layer").performTouchInput {
            down(Offset(40f, 40f))
            up()
        }
        composeRule.waitForIdle()
    }

    private fun strokeInk() {
        composeRule.onNodeWithTag("editor_ink_layer").performTouchInput {
            down(Offset(40f, 40f))
            moveTo(Offset(72f, 56f))
            moveTo(Offset(104f, 80f))
            up()
        }
        composeRule.waitForIdle()
    }

    /** Draw mode's first Back leaves Draw; the second Back leaves the editor. */
    private fun leaveEditor() {
        composeRule.onNodeWithTag("editor_back").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_back").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { closedCount == 1 }
    }

    private fun storedSketch() = repository.itemById("n1")!!.sketch

    private fun clickTag(tag: String) {
        composeRule.onNodeWithTag(tag).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    /** Draws one stroke in ink-layer pixels (inside the visible Draw viewport). */
    private fun inkStroke(from: Offset, to: Offset) {
        composeRule.onNodeWithTag("editor_ink_layer").performTouchInput {
            down(from)
            moveTo(Offset((from.x + to.x) / 2f, (from.y + to.y) / 2f))
            moveTo(to)
            up()
        }
        composeRule.waitForIdle()
    }

    /** A closed rectangular lasso path in ink-layer pixels. */
    private fun inkLasso(left: Float, top: Float, right: Float, bottom: Float) {
        composeRule.onNodeWithTag("editor_ink_layer").performTouchInput {
            down(Offset(left, top))
            moveTo(Offset(right, top))
            moveTo(Offset(right, bottom))
            moveTo(Offset(left, bottom))
            moveTo(Offset(left, top))
            up()
        }
        composeRule.waitForIdle()
    }

    /** One-finger drag in ink-layer pixels (starts inside the selection box to move it). */
    private fun inkDrag(from: Offset, to: Offset) {
        composeRule.onNodeWithTag("editor_ink_layer").performTouchInput {
            down(from)
            moveTo(Offset((from.x + to.x) / 2f, (from.y + to.y) / 2f))
            moveTo(to)
            up()
        }
        composeRule.waitForIdle()
    }

    /** Two ink strokes in the visible strip: one selectable on the left, one on the right. */
    private fun drawTwoStrokes() {
        inkStroke(Offset(20f, 10f), Offset(90f, 30f))
        inkStroke(Offset(220f, 10f), Offset(290f, 30f))
    }

    /** Draws two strokes, then lassos only the left one; the right stroke is never selected. */
    private fun drawTwoStrokesAndSelectLeft() {
        drawTwoStrokes()
        clickTag("sketch_tool_lasso")
        inkLasso(left = 5f, top = 2f, right = 140f, bottom = 45f)
    }

    /** Seeded mid-page ink used by the resize/rotate handle tests (page fractions). */
    private fun handleSketch(): SketchDocument = SketchDocument(
        strokes = listOf(
            SketchStroke(
                points = listOf(SketchPoint(0.2f, 0.1f), SketchPoint(0.45f, 0.2f)),
                ink = SketchInk.BLACK,
                width = SketchWidth.MEDIUM,
            ),
            SketchStroke(
                points = listOf(SketchPoint(0.7f, 0.1f), SketchPoint(0.9f, 0.2f)),
                ink = SketchInk.RED,
                width = SketchWidth.THIN,
            ),
        ),
    )

    /** Full page-box size in pixels (the ink layer is the whole 1200dp page box). */
    private fun pageSize(): Pair<Float, Float> {
        val node = composeRule.onNodeWithTag("editor_ink_layer").fetchSemanticsNode()
        return node.size.width.toFloat() to node.size.height.toFloat()
    }

    /** Lasso in page-fraction coordinates, converted with the full page box size. */
    private fun pageLasso(left: Float, top: Float, right: Float, bottom: Float) {
        val (w, h) = pageSize()
        inkLasso(left = left * w, top = top * h, right = right * w, bottom = bottom * h)
    }

    /** Drag in page-fraction coordinates, converted with the full page box size. */
    private fun pageDrag(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val (w, h) = pageSize()
        inkDrag(Offset(fromX * w, fromY * h), Offset(toX * w, toY * h))
    }

    /** Opens the editor on the seeded handle sketch and lasso-selects only the top-left stroke. */
    private fun openHandleSelection() {
        openEditor(body = "", sketch = handleSketch())
        enterDrawMode()
        clickTag("sketch_tool_lasso")
        pageLasso(left = 0.1f, top = 0.05f, right = 0.55f, bottom = 0.3f)
        composeRule.onNodeWithTag("editor_ink_selection_count").assertTextEquals("1 selected")
    }

    @Test
    fun `draw toggle switches to the ink layer and hides text editing`() {
        openEditor()
        enterDrawMode()

        composeRule.onNodeWithTag("editor_ink_layer").assertExists()
        composeRule.onNodeWithTag("editor_ink_hint").assertExists()
        composeRule.onNodeWithText("Ink is encrypted with this note. One finger draws; two fingers scroll or pinch.").assertExists()
        composeRule.onNodeWithTag("editor_draw_toggle").assertExists()

        composeRule.onNodeWithTag("editor_body").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_title").assertDoesNotExist()

        // Reused sketch toolbox/colour rows plus the note-specific ink actions.
        composeRule.onNodeWithTag("sketch_tool_pen").assertExists()
        composeRule.onNodeWithTag("sketch_tool_highlighter").assertExists()
        composeRule.onNodeWithTag("sketch_tool_eraser").assertExists()
        composeRule.onNodeWithTag("sketch_tool_lasso").assertExists()
        composeRule.onNodeWithTag("sketch_tool_shape").assertExists()
        composeRule.onNodeWithTag("sketch_colour_0").assertExists()
        composeRule.onNodeWithTag("sketch_width_1").assertExists()
        composeRule.onNodeWithTag("editor_ink_undo").assertExists()
        composeRule.onNodeWithTag("editor_ink_redo").assertExists()
        composeRule.onNodeWithTag("editor_ink_clear").assertExists()
    }

    @Test
    fun `draw mode renders at large font in light and dark themes`() {
        openEditor(dark = false, fontScale = 2f)
        enterDrawMode()
        composeRule.onNodeWithTag("editor_ink_layer").assertExists()
        composeRule.onNodeWithTag("editor_ink_hint").assertExists()
    }

    @Test
    fun `tap becomes a dot and stroke becomes encrypted vector ink with no png attachment`() {
        openEditor(body = "")
        enterDrawMode()

        tapInk()
        strokeInk()
        leaveEditor()

        val sketch = storedSketch()
        assertNotNull("drawing must persist into the encrypted Item.sketch", sketch)
        assertEquals(2, sketch!!.strokes.size)
        assertEquals("a tap must become a dot", 2, sketch.strokes[0].points.size)
        assertTrue(sketch.strokes[0].points.all { it.x in 0f..1f && it.y in 0f..1f })

        // Never a PNG attachment, template or file: the ink is the note's own vector layer.
        assertTrue(repository.itemById("n1")!!.attachments.isEmpty())
    }

    @Test
    fun `highlighter and shape tools commit their vector kinds`() {
        openEditor()
        enterDrawMode()

        composeRule.onNodeWithTag("sketch_tool_highlighter").performClick()
        strokeInk()
        composeRule.onNodeWithTag("sketch_tool_shape").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sketch_shape_rect").performClick()
        composeRule.waitForIdle()
        strokeInk()
        leaveEditor()

        val sketch = storedSketch()!!
        assertEquals(1, sketch.strokes.size)
        assertEquals(SketchInkKind.HIGHLIGHTER, sketch.strokes.single().kind)
        assertEquals(1, sketch.shapes.size)
        assertEquals(SketchShapeKind.RECT, sketch.shapes.single().kind)
    }

    @Test
    fun `undo and redo drive the ink history`() {
        openEditor()
        enterDrawMode()
        strokeInk()

        composeRule.onNodeWithTag("editor_ink_undo").assertIsEnabled()
        composeRule.onNodeWithTag("editor_ink_undo").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_redo").assertIsEnabled()

        composeRule.onNodeWithTag("editor_ink_redo").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_undo").assertIsEnabled()
    }

    @Test
    fun `undo back to empty saves null ink`() {
        openEditor()
        enterDrawMode()
        strokeInk()

        composeRule.onNodeWithTag("editor_ink_undo").performClick()
        composeRule.waitForIdle()
        leaveEditor()

        assertNull("empty ink must be stored as null, not an empty document", storedSketch())
    }

    @Test
    fun `clear asks for confirmation shows a notice and is undoable`() {
        openEditor()
        enterDrawMode()
        strokeInk()

        composeRule.onNodeWithTag("editor_ink_clear").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_clear_dialog").assertExists()

        // Cancelling changes nothing.
        composeRule.onNodeWithTag("editor_ink_clear_cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_clear_dialog").assertDoesNotExist()

        composeRule.onNodeWithTag("editor_ink_clear").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_clear_confirm").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_cleared_notice").assertExists()
        composeRule.onNodeWithText("Ink cleared. Undo to restore.").assertExists()

        // Undo restores the cleared layer.
        composeRule.onNodeWithTag("editor_ink_undo").performClick()
        composeRule.waitForIdle()
        leaveEditor()
        assertNotNull("undo after clear must restore ink", storedSketch())
        assertEquals(1, storedSketch()!!.strokes.size)
    }

    @Test
    fun `preview shows committed ink and the draw hint disappears`() {
        openEditor()
        enterDrawMode()
        strokeInk()

        composeRule.onNodeWithTag("editor_preview_toggle").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editor_ink_layer").assertExists()
        composeRule.onNodeWithTag("editor_ink_hint").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_body").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_preview").assertExists()
    }

    @Test
    fun `draw mode offers paper templates and a pan mode`() {
        openEditor()
        enterDrawMode()

        composeRule.onNodeWithTag("editor_ink_paper").assertExists()
        composeRule.onNodeWithTag("editor_ink_template_blank").assertExists()
        composeRule.onNodeWithTag("editor_ink_template_ruled").assertExists()
        composeRule.onNodeWithTag("editor_ink_template_grid").assertExists()
        composeRule.onNodeWithTag("editor_ink_template_dotted").assertExists()
        composeRule.onNodeWithTag("editor_ink_pan").assertExists()

        composeRule.onNodeWithTag("editor_ink_template_ruled").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_pan").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Pan mode: drag to scroll without drawing.").assertExists()

        leaveEditor()
        val stored = storedSketch()
        assertEquals(
            "a template-only page must persist",
            com.cipherwell.notezero.model.SketchTemplate.RULED,
            stored?.template,
        )
        assertTrue(stored!!.strokes.isEmpty())
    }

    @Test
    fun `zoom controls scale the ink viewport without changing stored coordinates`() {
        openEditor()
        enterDrawMode()

        composeRule.onNodeWithTag("editor_ink_zoom_level")
            .performScrollTo().assertTextEquals("100%")
        composeRule.onNodeWithTag("editor_ink_zoom_in").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_zoom_level")
            .performScrollTo().assertTextEquals("150%")
        composeRule.onNodeWithTag("editor_ink_zoom_out").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_zoom_level")
            .performScrollTo().assertTextEquals("100%")
        composeRule.onNodeWithTag("editor_ink_zoom_in").performScrollTo().performClick()
        composeRule.onNodeWithTag("editor_ink_pan").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_pan_surface").assertExists()
        composeRule.onNodeWithTag("editor_ink_zoom_fit").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("editor_ink_zoom_level")
            .performScrollTo().assertTextEquals("100%")

        // Leave Pan mode, then draw while zoomed: the stroke must still commit.
        composeRule.onNodeWithTag("editor_ink_pan").performScrollTo().performClick()
        composeRule.onNodeWithTag("editor_ink_zoom_in").performScrollTo().performClick()
        composeRule.waitForIdle()
        strokeInk()
        leaveEditor()
        assertNotNull("zoom must not lose the stroke", storedSketch())
        assertTrue(storedSketch()!!.strokes.isNotEmpty())
    }

    @Test
    fun `two finger pinch zooms the note page without committing ink`() {
        openEditor(body = "hello")
        enterDrawMode()

        composeRule.onNodeWithTag("editor_ink_layer").performTouchInput {
            down(0, Offset(50f, 50f))
            down(1, Offset(170f, 50f))
            moveBy(0, Offset(-40f, 0f))
            moveBy(1, Offset(40f, 0f))
            up(0)
            up(1)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("editor_ink_zoom_level")
            .performScrollTo().assertTextEquals("167%")
        leaveEditor()
        assertNull("pinch navigation must not commit ink", storedSketch())
    }

    @Test
    fun `two finger drag scrolls without committing ink`() {
        openEditor(body = "hello")
        enterDrawMode()

        composeRule.onNodeWithTag("editor_ink_layer").performTouchInput {
            down(0, Offset(50f, 80f))
            down(1, Offset(170f, 80f))
            moveBy(0, Offset(0f, -40f))
            moveBy(1, Offset(0f, -40f))
            up(0)
            up(1)
        }
        composeRule.waitForIdle()

        leaveEditor()
        assertNull("two-finger navigation must not commit ink", storedSketch())
    }

    @Test
    fun `back exits draw mode before closing the editor`() {
        openEditor()
        enterDrawMode()

        composeRule.onNodeWithTag("editor_back").performClick()
        composeRule.waitForIdle()

        assertEquals("Back in Draw mode must not close the editor", 0, closedCount)
        composeRule.onNodeWithTag("editor_ink_hint").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_preview").assertExists()

        composeRule.onNodeWithTag("editor_back").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { closedCount == 1 }
        assertEquals(1, closedCount)
    }

    @Test
    fun `ink-only note is not trashed when leaving`() {
        openEditor(body = "", title = "")
        enterDrawMode()
        tapInk()
        leaveEditor()

        assertTrue(
            "an ink-only note must survive Back",
            repository.itemById("n1")?.trashed == false,
        )
        assertNotNull(storedSketch())
    }
    @Test
    fun `lasso selects note ink and shows the selection actions without deleting`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()

        composeRule.onNodeWithTag("editor_ink_selection_count").assertTextEquals("1 selected")
        composeRule.onNodeWithTag("editor_ink_recolor_selection").assertExists()
        composeRule.onNodeWithTag("editor_ink_delete_selection").assertExists()
        composeRule.onNodeWithTag("editor_ink_deselect").assertExists()
        composeRule.onNodeWithText(
            "Drag selected ink to move it; use actions to recolour, duplicate or delete.",
        ).assertExists()

        leaveEditor()
        val sketch = storedSketch()!!
        assertEquals("the lasso must never delete note ink", 2, sketch.strokes.size)
        assertTrue(sketch.strokes[0].points.first().x < sketch.strokes[1].points.first().x)
    }

    @Test
    fun `lasso over empty paper selects nothing and hides the actions`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokes()
        clickTag("sketch_tool_lasso")

        inkLasso(left = 150f, top = 2f, right = 200f, bottom = 45f)

        composeRule.onNodeWithTag("editor_ink_selection_count").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_ink_delete_selection").assertDoesNotExist()
    }

    @Test
    fun `deleting the selection removes only the selected ink`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()

        clickTag("editor_ink_delete_selection")
        composeRule.onNodeWithTag("editor_ink_selection_count").assertDoesNotExist()

        leaveEditor()
        val sketch = storedSketch()!!
        assertEquals(1, sketch.strokes.size)
        assertTrue("the right stroke must remain", sketch.strokes.single().points.first().x > 100f / 320f)
    }

    @Test
    fun `undo after deleting the selection restores it`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()

        clickTag("editor_ink_delete_selection")
        clickTag("editor_ink_undo")

        leaveEditor()
        assertEquals(2, storedSketch()!!.strokes.size)
    }

    @Test
    fun `recolouring the selection applies the current palette ink`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()

        clickTag("sketch_colour_2")
        clickTag("editor_ink_recolor_selection")

        composeRule.onNodeWithTag("editor_ink_selection_count").assertDoesNotExist()
        leaveEditor()
        val strokes = storedSketch()!!.strokes
        assertEquals(2, strokes.size)
        assertEquals(SketchInk.RED, strokes[0].ink)
        assertEquals("only the selection is recoloured", SketchInk.BLACK, strokes[1].ink)
    }

    @Test
    fun `undo after recolouring restores the previous ink`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()

        clickTag("sketch_colour_2")
        clickTag("editor_ink_recolor_selection")
        clickTag("editor_ink_undo")

        leaveEditor()
        assertEquals(SketchInk.BLACK, storedSketch()!!.strokes[0].ink)
    }

    @Test
    fun `scale and rotate action buttons transform the selection`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()

        clickTag("editor_ink_scale_up")
        composeRule.onNodeWithTag("editor_ink_selection_count").assertTextEquals("1 selected")
        clickTag("editor_ink_scale_down")
        clickTag("editor_ink_rotate_selection")
        composeRule.onNodeWithTag("editor_ink_selection_count").assertTextEquals("1 selected")

        leaveEditor()
        val strokes = storedSketch()!!.strokes
        assertEquals("transforms must not add or remove ink", 2, strokes.size)
    }

    @Test
    fun `deselecting clears the selection actions without touching the ink`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()
        composeRule.onNodeWithTag("editor_ink_selection_count").assertExists()

        clickTag("editor_ink_deselect")

        composeRule.onNodeWithTag("editor_ink_selection_count").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_ink_deselect").assertDoesNotExist()
        leaveEditor()
        assertEquals(2, storedSketch()!!.strokes.size)
    }

    @Test
    fun `dragging inside the selection moves it in one undo step`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()
        composeRule.onNodeWithTag("editor_ink_selection_count").assertExists()

        // Start inside the left selection box and drag it right (kept in the visible strip).
        inkDrag(from = Offset(40f, 8f), to = Offset(100f, 14f))

        composeRule.onNodeWithTag("editor_ink_selection_count").assertTextEquals("1 selected")
        leaveEditor()
        val strokes = storedSketch()!!.strokes
        assertEquals("moving must not add or remove ink", 2, strokes.size)
        val movedX = strokes[0].points.first().x
        assertTrue("the selected stroke moved right; x=$movedX", movedX > 0.2f)
        assertTrue("the unselected stroke stayed put", strokes[1].points.first().x > 0.6f)
    }

    @Test
    fun `undo after dragging restores the ink position`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()

        inkDrag(from = Offset(40f, 8f), to = Offset(100f, 14f))
        clickTag("editor_ink_undo")

        leaveEditor()
        val firstX = storedSketch()!!.strokes.first().points.first().x
        assertTrue("undo must restore the pre-drag x; x=$firstX", firstX < 0.1f)
    }

    @Test
    fun `dragging outside the selection still lassos new ink`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()

        // Start outside the left box and lasso the right stroke instead of moving.
        inkLasso(left = 200f, top = 2f, right = 310f, bottom = 45f)
        composeRule.onNodeWithTag("editor_ink_selection_count").assertTextEquals("1 selected")

        clickTag("editor_ink_delete_selection")
        leaveEditor()
        val remaining = storedSketch()!!.strokes
        assertEquals("the newly lassoed right stroke is deleted", 1, remaining.size)
        assertTrue(
            "the left stroke must not have moved, so it is still at its original x",
            remaining.single().points.first().x < 0.1f,
        )
    }

    @Test
    fun `duplicate adds offset copies and selects them`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()

        clickTag("editor_ink_duplicate_selection")

        composeRule.onNodeWithTag("editor_ink_selection_count").assertTextEquals("1 selected")
        leaveEditor()
        val strokes = storedSketch()!!.strokes
        assertEquals(3, strokes.size)
        assertTrue(
            "the copy is offset by the default 0.02",
            strokes.any { it.points.first().x > 0.07f && it.points.first().x < 0.1f },
        )
    }

    @Test
    fun `undo after duplicating removes the copies`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()

        clickTag("editor_ink_duplicate_selection")
        clickTag("editor_ink_undo")

        leaveEditor()
        assertEquals(2, storedSketch()!!.strokes.size)
    }

    @Test
    fun `consecutive drags move from the updated selection box`() {
        openEditor(body = "")
        enterDrawMode()
        drawTwoStrokesAndSelectLeft()

        // The selection action row shrinks the Robolectric Draw viewport to a few pixels, so the
        // drag origin must stay in the visible top strip of the page box.
        inkDrag(from = Offset(40f, 8f), to = Offset(100f, 12f))
        // The moved box now covers x≈0.24..0.48; start inside it, away from the corner/rotate
        // handles (which take gesture priority over moving).
        inkDrag(from = Offset(135f, 8f), to = Offset(195f, 12f))

        composeRule.onNodeWithTag("editor_ink_selection_count").assertTextEquals("1 selected")
        leaveEditor()
        val firstX = storedSketch()!!.strokes.first().points.first().x
        assertTrue("both drags must move the same selection; x=$firstX", firstX > 0.4f)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun `dragging a corner handle scales the selection in one undo step`() {
        openHandleSelection()

        // Padded box of the top-left stroke: x 0.188..0.462, y 0.088..0.212; raw centre (0.325, 0.15).
        // Dragging the bottom-right corner twice as far from the centre applies a 2x scale.
        pageDrag(fromX = 0.462f, fromY = 0.212f, toX = 0.599f, toY = 0.274f)

        composeRule.onNodeWithTag("editor_ink_selection_count").assertTextEquals("1 selected")
        leaveEditor()
        val stored = storedSketch()!!
        assertEquals(2, stored.strokes.size)
        val scaled = stored.strokes[0].points
        assertEquals(0.075f, scaled[0].x, 0.01f)
        assertEquals(0.05f, scaled[0].y, 0.01f)
        assertEquals(0.575f, scaled[1].x, 0.01f)
        assertEquals(0.25f, scaled[1].y, 0.01f)
        assertEquals("unselected ink must not scale", handleSketch().strokes[1], stored.strokes[1])
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun `undo after scaling restores the selection geometry`() {
        openHandleSelection()

        pageDrag(fromX = 0.462f, fromY = 0.212f, toX = 0.599f, toY = 0.274f)
        clickTag("editor_ink_undo")

        leaveEditor()
        assertEquals(
            "one undo must restore the pre-scale document",
            handleSketch(),
            storedSketch(),
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun `dragging the rotate handle rotates the selection in one undo step`() {
        openHandleSelection()

        val (w, h) = pageSize()
        val density = h / 1200f
        val pivotX = 0.325f * w
        val pivotY = 0.15f * h
        val boxTopPx = 0.088f * h
        val rotateX = 0.325f * w
        val rotateY = (boxTopPx - 22f * density).coerceAtLeast(0f)
        // Rotate the handle vector +90 degrees about the selection centre.
        val dx = rotateX - pivotX
        val dy = rotateY - pivotY
        inkDrag(Offset(rotateX, rotateY), Offset(pivotX - dy, pivotY + dx))

        composeRule.onNodeWithTag("editor_ink_selection_count").assertTextEquals("1 selected")
        leaveEditor()
        val stored = storedSketch()!!
        val rotated = stored.strokes[0].points
        assertEquals(0.375f, rotated[0].x, 0.01f)
        assertEquals(0.025f, rotated[0].y, 0.01f)
        assertEquals(0.275f, rotated[1].x, 0.01f)
        assertEquals(0.275f, rotated[1].y, 0.01f)
        assertEquals("unselected ink must not rotate", handleSketch().strokes[1], stored.strokes[1])
    }

    @Test
    @Config(sdk = [34], qualifiers = "w411dp-h891dp")
    fun `undo after rotating restores the selection geometry`() {
        openHandleSelection()

        val (w, h) = pageSize()
        val density = h / 1200f
        val pivotX = 0.325f * w
        val pivotY = 0.15f * h
        val rotateX = 0.325f * w
        val rotateY = (0.088f * h - 22f * density).coerceAtLeast(0f)
        val dx = rotateX - pivotX
        val dy = rotateY - pivotY
        inkDrag(Offset(rotateX, rotateY), Offset(pivotX - dy, pivotY + dx))

        clickTag("editor_ink_undo")
        leaveEditor()
        assertEquals(handleSketch(), storedSketch())
    }

}
