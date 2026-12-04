package com.cipherwell.notezero.ui.editor

import androidx.compose.ui.geometry.Offset
import com.cipherwell.notezero.data.VaultStatus
import com.cipherwell.notezero.model.Item
import com.cipherwell.notezero.model.ItemKind
import com.cipherwell.notezero.model.SketchDocument
import com.cipherwell.notezero.model.SketchInk
import com.cipherwell.notezero.model.SketchInkKind
import com.cipherwell.notezero.model.SketchPoint
import com.cipherwell.notezero.model.SketchShape
import com.cipherwell.notezero.model.SketchShapeKind
import com.cipherwell.notezero.model.SketchStroke
import com.cipherwell.notezero.model.SketchTemplate
import com.cipherwell.notezero.model.SketchWidth
import com.cipherwell.notezero.ui.notes.FakeNoteRepository
import com.cipherwell.notezero.ui.sketch.SketchEditorState
import com.cipherwell.notezero.ui.sketch.SketchGeometry
import com.cipherwell.notezero.ui.sketch.SketchTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure JVM tests for the phase-19 note ink layer: the `EditorViewModel` ink state machine,
 * its `SketchEditorState` bounds and the repository-owned `saveSketch` round trip.
 *
 * No crypto, no Compose: the fake repository mirrors the real ownership rules (sketch is
 * preserved by `saveItem`, cleared to `null` when empty, rejected while locked).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NoteInkTest {

    private lateinit var dispatcher: TestDispatcher
    private lateinit var repository: FakeNoteRepository

    @Before
    fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        repository = FakeNoteRepository()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun seed(ink: SketchDocument? = null, body: String = "hello", title: String = "Title"): Item {
        val item = Item(
            id = "n1",
            kind = ItemKind.NOTE,
            title = title,
            body = body,
            createdAt = 1_000L,
            updatedAt = 1_000L,
            sketch = ink,
        )
        repository.setItems(listOf(item))
        return item
    }

    private fun strokeAt(y: Float): SketchDocument = SketchDocument(
        strokes = listOf(
            SketchStroke(
                points = listOf(SketchPoint(0.2f, y), SketchPoint(0.8f, y)),
                ink = SketchInk.RED,
                width = SketchWidth.BOLD,
            ),
        ),
    )

    private fun squarePolygon(): List<SketchPoint> = listOf(
        SketchPoint(0.1f, 0.1f),
        SketchPoint(0.9f, 0.1f),
        SketchPoint(0.9f, 0.9f),
        SketchPoint(0.1f, 0.9f),
    )

    private fun fullPagePolygon(): List<SketchPoint> = listOf(
        SketchPoint(0f, 0f),
        SketchPoint(1f, 0f),
        SketchPoint(1f, 1f),
        SketchPoint(0f, 1f),
    )

    @Test
    fun `pen stroke commits with current ink and width`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.addInkStroke(listOf(SketchPoint(0.1f, 0.1f), SketchPoint(0.5f, 0.6f)))

        val document = viewModel.state.value.ink.document
        assertEquals(1, document.strokes.size)
        val stroke = document.strokes.single()
        assertEquals(SketchInkKind.PEN, stroke.kind)
        assertEquals(SketchInk.BLACK, stroke.ink)
        assertEquals(SketchWidth.MEDIUM, stroke.width)
        assertTrue(viewModel.state.value.inkDirty)
    }

    @Test
    fun `a single tap becomes a two point dot`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.addInkStroke(listOf(SketchPoint(0.4f, 0.4f)))

        val stroke = viewModel.state.value.ink.document.strokes.single()
        assertEquals(2, stroke.points.size)
        assertTrue(SketchEditorState.isDot(stroke))
    }

    @Test
    fun `highlighter tool commits a highlighter stroke`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkTool(SketchTool.HIGHLIGHTER)
        viewModel.selectInkColor(SketchInk.BLUE)
        assertFalse(
            "selecting a tool/colour alone must not dirty the ink",
            viewModel.state.value.inkDirty,
        )
        viewModel.addInkStroke(listOf(SketchPoint(0.2f, 0.3f), SketchPoint(0.7f, 0.3f)))

        val stroke = viewModel.state.value.ink.document.strokes.single()
        assertEquals(SketchInkKind.HIGHLIGHTER, stroke.kind)
        assertEquals(SketchInk.BLUE, stroke.ink)
    }

    @Test
    fun `shape tool commits the selected shape kind`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkShapeKind(SketchShapeKind.RECT)
        viewModel.addInkShape(SketchPoint(0.2f, 0.2f), SketchPoint(0.6f, 0.7f))

        val shape = viewModel.state.value.ink.document.shapes.single()
        assertEquals(SketchShapeKind.RECT, shape.kind)
        assertEquals(SketchTool.SHAPE, viewModel.state.value.ink.tool)
    }

    @Test
    fun `eraser removes only the strokes near the drag path`() = runTest(dispatcher) {
        val near = strokeAt(0.5f)
        val far = strokeAt(0.95f)
        seed(ink = SketchDocument(strokes = near.strokes + far.strokes))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.eraseInk(listOf(SketchPoint(0.5f, 0.5f), SketchPoint(0.55f, 0.5f)))

        val remaining = viewModel.state.value.ink.document.strokes
        assertEquals(1, remaining.size)
        assertEquals(0.95f, remaining.single().points.first().y)
    }

    @Test
    fun `note lasso selects enclosed ink without deleting it`() = runTest(dispatcher) {
        seed(
            ink = SketchDocument(
                strokes = strokeAt(0.5f).strokes + strokeAt(0.98f).strokes,
            ),
        )
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkLasso(squarePolygon())

        val ink = viewModel.state.value.ink
        assertEquals("the lasso must not delete note ink", 2, ink.document.strokes.size)
        assertEquals(1, ink.selectionCount)
        assertEquals(setOf(0), ink.selectedStrokes)
        assertTrue(ink.hasSelection)
        assertFalse("a transient selection must not dirty the ink", viewModel.state.value.inkDirty)
        assertFalse("a transient selection must not create history", ink.canUndo)

        viewModel.deselectInk()
        assertFalse(viewModel.state.value.ink.hasSelection)
        assertEquals(2, viewModel.state.value.ink.document.strokes.size)
    }

    @Test
    fun `selected ink can be recoloured with the palette and undone`() = runTest(dispatcher) {
        seed(ink = strokeAt(0.5f))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkLasso(squarePolygon())
        assertTrue(viewModel.state.value.ink.hasSelection)
        viewModel.selectInkColor(SketchInk.BLUE)
        viewModel.recolorInkSelection()

        val recoloured = viewModel.state.value.ink
        assertEquals(1, recoloured.document.strokes.size)
        assertEquals(SketchInk.BLUE, recoloured.document.strokes.single().ink)
        assertFalse("recolour clears the selection after mutating", recoloured.hasSelection)
        assertTrue(viewModel.state.value.inkDirty)

        viewModel.undoInk()
        val restored = viewModel.state.value.ink
        assertEquals(SketchInk.RED, restored.document.strokes.single().ink)
        assertEquals(SketchWidth.BOLD, restored.document.strokes.single().width)
        assertFalse(restored.hasSelection)
    }

    @Test
    fun `delete selection is one undo entry and restores on undo`() = runTest(dispatcher) {
        seed(
            ink = SketchDocument(
                strokes = strokeAt(0.5f).strokes + strokeAt(0.98f).strokes,
            ),
        )
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkLasso(squarePolygon())
        viewModel.deleteInkSelection()

        val deleted = viewModel.state.value.ink
        assertEquals(1, deleted.document.strokes.size)
        assertEquals(0.98f, deleted.document.strokes.single().points.first().y)
        assertFalse(deleted.hasSelection)
        assertEquals("delete selection is a single undo step", 1, deleted.undoStack.size)

        viewModel.undoInk()
        assertEquals(2, viewModel.state.value.ink.document.strokes.size)
        assertFalse(viewModel.state.value.ink.hasSelection)
    }

    @Test
    fun `selection is cleared by ink mutations history and lock`() = runTest(dispatcher) {
        seed(ink = SketchDocument(strokes = strokeAt(0.5f).strokes))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkLasso(squarePolygon())
        assertTrue(viewModel.state.value.ink.hasSelection)
        viewModel.addInkStroke(listOf(SketchPoint(0.6f, 0.9f), SketchPoint(0.7f, 0.9f)))
        assertFalse("a new stroke invalidates the indices", viewModel.state.value.ink.hasSelection)

        viewModel.selectInkLasso(squarePolygon())
        assertTrue(viewModel.state.value.ink.hasSelection)
        viewModel.eraseInk(listOf(SketchPoint(0.5f, 0.5f), SketchPoint(0.55f, 0.5f)))
        assertFalse("erase invalidates the indices", viewModel.state.value.ink.hasSelection)

        viewModel.selectInkLasso(fullPagePolygon())
        assertTrue("the remaining stroke is selectable", viewModel.state.value.ink.hasSelection)
        viewModel.undoInk()
        assertFalse("undo invalidates the indices", viewModel.state.value.ink.hasSelection)

        viewModel.selectInkLasso(fullPagePolygon())
        assertTrue(viewModel.state.value.ink.hasSelection)
        repository.setStatus(VaultStatus.LOCKED)
        advanceUntilIdle()
        assertFalse("lock drops the transient selection", viewModel.state.value.ink.hasSelection)
    }


    @Test
    fun `moving the ink selection is one dirty undoable edit that keeps the selection`() = runTest(dispatcher) {
        seed(ink = SketchDocument(strokes = strokeAt(0.5f).strokes + strokeAt(0.9f).strokes))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkLasso(squarePolygon())
        val selectedBefore = viewModel.state.value.ink.selectedStrokes
        viewModel.moveInkSelection(0.05f, 0.05f)

        val moved = viewModel.state.value.ink
        assertEquals(1, moved.undoStack.size)
        assertEquals(selectedBefore, moved.selectedStrokes)
        assertEquals(0.25f, moved.document.strokes.first().points.first().x, 1e-6f)
        assertEquals(0.55f, moved.document.strokes.first().points.first().y, 1e-6f)
        assertEquals(0.9f, moved.document.strokes.last().points.first().y, 1e-6f)
        assertTrue("a move is a persisted document edit", viewModel.state.value.inkDirty)

        viewModel.undoInk()
        assertEquals(0.2f, viewModel.state.value.ink.document.strokes.first().points.first().x, 1e-6f)
        assertFalse(viewModel.state.value.ink.hasSelection)
    }

    @Test
    fun `duplicating the ink selection appends copies selects them and is undoable`() = runTest(dispatcher) {
        seed(ink = SketchDocument(strokes = strokeAt(0.5f).strokes))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkLasso(squarePolygon())
        viewModel.duplicateInkSelection()

        val duplicated = viewModel.state.value.ink
        assertEquals(2, duplicated.document.strokes.size)
        assertEquals(setOf(1), duplicated.selectedStrokes)
        assertEquals(0.22f, duplicated.document.strokes[1].points.first().x, 1e-6f)
        assertEquals(0.52f, duplicated.document.strokes[1].points.first().y, 1e-6f)
        assertTrue(viewModel.state.value.inkDirty)
        assertEquals(1, duplicated.undoStack.size)

        viewModel.undoInk()
        assertEquals(1, viewModel.state.value.ink.document.strokes.size)
        assertFalse(viewModel.state.value.ink.hasSelection)
    }


    @Test
    fun `scaling the ink selection is one dirty undoable edit around its centre`() = runTest(dispatcher) {
        seed(ink = SketchDocument(strokes = strokeAt(0.5f).strokes))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkLasso(squarePolygon())
        viewModel.scaleInkSelection(2f)

        val scaled = viewModel.state.value.ink
        assertEquals(1, scaled.undoStack.size)
        assertEquals(setOf(0), scaled.selectedStrokes)
        // The stroke spans x 0.2..0.8 at y=0.5; its centre is (0.5, 0.5).
        assertEquals(0f, scaled.document.strokes.single().points.first().x, 1e-5f)
        assertEquals(1f, scaled.document.strokes.single().points.last().x, 1e-5f)
        assertEquals(0.5f, scaled.document.strokes.single().points.first().y, 1e-5f)
        assertTrue("a scale is a persisted document edit", viewModel.state.value.inkDirty)

        viewModel.undoInk()
        assertEquals(0.2f, viewModel.state.value.ink.document.strokes.single().points.first().x, 1e-5f)
        assertFalse(viewModel.state.value.ink.hasSelection)
    }

    @Test
    fun `rotating the ink selection is one dirty undoable edit around its centre`() = runTest(dispatcher) {
        seed(ink = SketchDocument(strokes = strokeAt(0.5f).strokes))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkLasso(squarePolygon())
        viewModel.rotateInkSelection(90f)

        val rotated = viewModel.state.value.ink
        assertEquals(1, rotated.undoStack.size)
        assertEquals(setOf(0), rotated.selectedStrokes)
        val points = rotated.document.strokes.single().points
        assertEquals(0.5f, points.first().x, 1e-5f)
        assertEquals(0.2f, points.first().y, 1e-5f)
        assertEquals(0.5f, points.last().x, 1e-5f)
        assertEquals(0.8f, points.last().y, 1e-5f)
        assertTrue(viewModel.state.value.inkDirty)

        viewModel.undoInk()
        assertEquals(0.2f, viewModel.state.value.ink.document.strokes.single().points.first().x, 1e-5f)
    }

    @Test
    fun `selection is transient and never persisted`() = runTest(dispatcher) {
        seed(ink = SketchDocument(strokes = strokeAt(0.5f).strokes))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkLasso(squarePolygon())
        assertTrue(viewModel.saveInkOnLeave())

        val stored = repository.itemById("n1")!!.sketch!!
        assertEquals(
            "selection must not change the saved document",
            SketchDocument(strokes = strokeAt(0.5f).strokes),
            stored,
        )
    }

    @Test
    fun `undo and redo step through whole document snapshots`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.addInkStroke(listOf(SketchPoint(0.1f, 0.1f), SketchPoint(0.3f, 0.3f)))
        viewModel.addInkStroke(listOf(SketchPoint(0.6f, 0.6f), SketchPoint(0.8f, 0.8f)))
        assertEquals(2, viewModel.state.value.ink.document.strokes.size)

        viewModel.undoInk()
        assertEquals(1, viewModel.state.value.ink.document.strokes.size)
        assertTrue(viewModel.state.value.ink.canRedo)

        viewModel.redoInk()
        assertEquals(2, viewModel.state.value.ink.document.strokes.size)
    }

    @Test
    fun `clear content is undoable`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.addInkStroke(listOf(SketchPoint(0.1f, 0.1f), SketchPoint(0.3f, 0.3f)))
        viewModel.clearInk()
        assertTrue(viewModel.state.value.ink.document.isEmpty)

        viewModel.undoInk()
        assertEquals(1, viewModel.state.value.ink.document.strokes.size)
    }

    @Test
    fun `committed points are clamped to the normalised content box`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.addInkStroke(
            listOf(
                SketchPoint(-0.5f, 2.5f),
                SketchPoint(1.5f, -1.5f),
                SketchPoint(0.5f, 0.5f),
            ),
        )

        val points = viewModel.state.value.ink.document.strokes.single().points
        assertTrue(points.isNotEmpty())
        points.forEach { point ->
            assertTrue("x=${point.x}", point.x in 0f..1f)
            assertTrue("y=${point.y}", point.y in 0f..1f)
        }
        // The same normalisation the overlay uses for raw pointer pixels.
        val normalised = SketchGeometry.normalise(150f, 250f, 300, 500)
        assertEquals(0.5f, normalised.x)
        assertEquals(0.5f, normalised.y)
    }

    @Test
    fun `ink is loaded once from item sketch and saved back on leave`() = runTest(dispatcher) {
        seed(ink = strokeAt(0.3f))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        assertEquals(1, viewModel.state.value.ink.document.strokes.size)
        assertFalse(viewModel.state.value.inkDirty)

        viewModel.addInkStroke(listOf(SketchPoint(0.1f, 0.8f), SketchPoint(0.2f, 0.85f)))
        assertTrue(viewModel.saveInkOnLeave())

        val saved = repository.itemById("n1")!!.sketch!!
        assertEquals(2, saved.strokes.size)
        assertEquals(SketchWidth.BOLD, saved.strokes[0].width)
        assertEquals(SketchWidth.MEDIUM, saved.strokes[1].width)
    }

    @Test
    fun `paper template is content and persists even without strokes`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.selectInkTemplate(SketchTemplate.RULED)
        assertEquals(SketchTemplate.RULED, viewModel.state.value.ink.document.template)
        assertTrue("template change must dirty the page", viewModel.state.value.inkDirty)
        assertTrue(viewModel.saveInkOnLeave())

        val saved = repository.itemById("n1")!!.sketch
        assertEquals(SketchTemplate.RULED, saved?.template)
        assertTrue(saved?.strokes?.isEmpty() == true)
    }

    @Test
    fun `template reset to blank clears a template only page`() = runTest(dispatcher) {
        seed(ink = SketchDocument(template = SketchTemplate.GRID))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()
        assertEquals(SketchTemplate.GRID, viewModel.state.value.ink.document.template)

        viewModel.selectInkTemplate(SketchTemplate.BLANK)
        assertTrue(viewModel.saveInkOnLeave())
        assertNull(repository.itemById("n1")!!.sketch)
    }

    @Test
    fun `ink saves are debounced and coalesced`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.addInkStroke(listOf(SketchPoint(0.1f, 0.1f), SketchPoint(0.2f, 0.2f)))
        advanceTimeBy(EditorViewModel.INK_SAVE_DEBOUNCE_MS - 1)
        assertNull("ink must not be written before the debounce", repository.itemById("n1")!!.sketch)

        viewModel.addInkStroke(listOf(SketchPoint(0.6f, 0.6f), SketchPoint(0.7f, 0.7f)))
        advanceTimeBy(EditorViewModel.INK_SAVE_DEBOUNCE_MS + 1)
        advanceUntilIdle()

        val saved = repository.itemById("n1")!!.sketch!!
        assertEquals(2, saved.strokes.size)
        assertFalse(viewModel.state.value.inkDirty)
    }

    @Test
    fun `clearing the last ink saves null`() = runTest(dispatcher) {
        seed(ink = strokeAt(0.4f))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.clearInk()
        assertTrue(viewModel.saveInkOnLeave())

        assertNull(
            "empty ink must clear the stored sketch instead of persisting an empty document",
            repository.itemById("n1")!!.sketch,
        )
    }

    @Test
    fun `ink-only note has content even with an empty title and body`() = runTest(dispatcher) {
        seed(body = "", title = "")
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.addInkStroke(listOf(SketchPoint(0.3f, 0.3f)))

        val state = viewModel.state.value
        assertTrue(state.title.isBlank())
        assertTrue(state.body.isBlank())
        assertFalse("ink must count as content", state.ink.document.isEmpty)
    }

    @Test
    fun `vault lock drops in-memory ink without writing`() = runTest(dispatcher) {
        val original = strokeAt(0.25f)
        seed(ink = original)
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.addInkStroke(listOf(SketchPoint(0.1f, 0.9f), SketchPoint(0.2f, 0.9f)))
        assertTrue(viewModel.state.value.inkDirty)

        repository.setStatus(VaultStatus.LOCKED)
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(state.sessionCleared)
        assertTrue(state.ink.document.isEmpty)
        assertFalse(state.inkDirty)
        // Nothing was persisted and the last stored version is unchanged.
        assertEquals(original, repository.itemById("n1")!!.sketch)
        assertFalse(viewModel.saveInkOnLeave())
    }

    @Test
    fun `ink save is skipped while the vault is locked`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        repository.setStatus(VaultStatus.LOCKED)
        advanceUntilIdle()
        // The ink state was dropped on lock, so nothing can be written afterwards.
        viewModel.addInkStroke(listOf(SketchPoint(0.5f, 0.5f)))
        assertTrue(viewModel.state.value.ink.document.isEmpty)
        assertNull(repository.itemById("n1")!!.sketch)
    }

    @Test
    fun `empty ink does not create a sketch and does not dirty`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.clearInk()
        assertFalse(viewModel.state.value.inkDirty)
        assertTrue(viewModel.flushInk())
        assertNull(repository.itemById("n1")!!.sketch)
        assertNotEquals(
            SaveStatus.ERROR,
            viewModel.state.value.inkSaveStatus,
        )
    }

    @Test
    fun `model bounds reject overlong input instead of crashing`() = runTest(dispatcher) {
        seed()
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        repeat(SketchDocument.MAX_STROKES + 25) { index ->
            viewModel.addInkStroke(
                listOf(
                    SketchPoint(index % 10 / 10f, 0.5f),
                    SketchPoint((index % 10 + 1) / 10f, 0.6f),
                ),
            )
        }

        assertEquals(
            SketchDocument.MAX_STROKES,
            viewModel.state.value.ink.document.strokes.size,
        )
    }

    @Test
    fun `overlay helpers map tools and reject shape taps`() {
        assertEquals(SketchInkKind.PEN, inkStrokeKind(SketchTool.PEN))
        assertEquals(SketchInkKind.HIGHLIGHTER, inkStrokeKind(SketchTool.HIGHLIGHTER))
        assertEquals(SketchInkKind.PEN, inkStrokeKind(SketchTool.ERASER))

        assertFalse(shouldCommitInkShape(SketchPoint(0.5f, 0.5f), SketchPoint(0.5f, 0.5f)))
        assertTrue(shouldCommitInkShape(SketchPoint(0.2f, 0.2f), SketchPoint(0.6f, 0.6f)))
    }

    @Test
    fun `selection bounding box wraps the selected ink and ignores stale indices`() {
        val document = SketchDocument(
            strokes = strokeAt(0.5f).strokes + strokeAt(0.9f).strokes,
            shapes = listOf(
                SketchShape(
                    kind = SketchShapeKind.RECT,
                    start = SketchPoint(0.1f, 0.1f),
                    end = SketchPoint(0.3f, 0.3f),
                    ink = SketchInk.GREEN,
                    width = SketchWidth.THIN,
                ),
            ),
        )

        val bounds = inkSelectionBounds(document, setOf(0), setOf(0))!!
        assertEquals(0.1f - INK_SELECTION_PADDING, bounds.left, 0.0001f)
        assertEquals(0.8f + INK_SELECTION_PADDING, bounds.right, 0.0001f)
        assertEquals(0.1f - INK_SELECTION_PADDING, bounds.top, 0.0001f)
        assertEquals(0.5f + INK_SELECTION_PADDING, bounds.bottom, 0.0001f)

        assertEquals(
            "stale indices must be ignored, not crash the box",
            inkSelectionBounds(document, setOf(0), emptySet()),
            inkSelectionBounds(document, setOf(0, 99), emptySet()),
        )
        assertNull(inkSelectionBounds(document, emptySet(), emptySet()))
        assertNull(inkSelectionBounds(document, setOf(99), setOf(99)))

        val translated = previewSelectionBounds(document, setOf(0), setOf(0)) { point ->
            SketchPoint(point.x + 0.1f, point.y - 0.05f)
        }!!
        assertEquals(bounds.left + 0.1f, translated.left, 0.0001f)
        assertEquals(bounds.top - 0.05f, translated.top, 0.0001f)
        val clamped = previewSelectionBounds(document, setOf(0), setOf(0)) { point ->
            SketchPoint(point.x + 0.9f, point.y + 0.9f)
        }!!
        assertEquals(1f, clamped.right, 0.0001f)
        assertEquals(1f, clamped.bottom, 0.0001f)
    }

    @Test
    fun `existing shapes survive a stroke edit`() = runTest(dispatcher) {
        val shape = SketchShape(
            kind = SketchShapeKind.ARROW,
            start = SketchPoint(0.1f, 0.1f),
            end = SketchPoint(0.4f, 0.4f),
            ink = SketchInk.GREEN,
            width = SketchWidth.THIN,
        )
        seed(ink = SketchDocument(shapes = listOf(shape)))
        val viewModel = EditorViewModel(repository, "n1")
        advanceUntilIdle()

        viewModel.addInkStroke(listOf(SketchPoint(0.5f, 0.5f), SketchPoint(0.6f, 0.6f)))
        assertEquals(1, viewModel.state.value.ink.document.shapes.size)
        assertEquals(1, viewModel.state.value.ink.document.strokes.size)
    }
}
