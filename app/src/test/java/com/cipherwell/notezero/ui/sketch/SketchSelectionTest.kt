package com.cipherwell.notezero.ui.sketch

import com.cipherwell.notezero.model.SketchDocument
import com.cipherwell.notezero.model.SketchInk
import com.cipherwell.notezero.model.SketchPoint
import com.cipherwell.notezero.model.SketchShape
import com.cipherwell.notezero.model.SketchShapeKind
import com.cipherwell.notezero.model.SketchStroke
import com.cipherwell.notezero.model.SketchTemplate
import com.cipherwell.notezero.model.SketchWidth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for the phase-22 transient lasso selection in [SketchEditorState]: selecting is
 * non-destructive, delete/recolour are single undoable document edits, and every document
 * mutation or history/load step clears the (index-fragile) selection.
 */
class SketchSelectionTest {

    private fun stroke(y: Float, ink: SketchInk = SketchInk.BLACK, width: SketchWidth = SketchWidth.MEDIUM) =
        SketchStroke(
            points = listOf(SketchPoint(0.2f, y), SketchPoint(0.4f, y)),
            ink = ink,
            width = width,
        )

    private fun shape(x: Float, ink: SketchInk = SketchInk.BLACK, width: SketchWidth = SketchWidth.MEDIUM) =
        SketchShape(
            kind = SketchShapeKind.RECT,
            start = SketchPoint(x, x),
            end = SketchPoint(x + 0.1f, x + 0.1f),
            ink = ink,
            width = width,
        )

    private fun document() = SketchDocument(
        strokes = listOf(stroke(0.2f), stroke(0.3f), stroke(0.8f)),
        shapes = listOf(shape(0.45f), shape(0.85f)),
    )

    private fun square(left: Float, top: Float, right: Float, bottom: Float): List<SketchPoint> = listOf(
        SketchPoint(left, top),
        SketchPoint(right, top),
        SketchPoint(right, bottom),
        SketchPoint(left, bottom),
    )

    private fun fullPage(): List<SketchPoint> = square(0f, 0f, 1f, 1f)

    @Test
    fun `lasso selects enclosed ink without deleting it or pushing history`() {
        val editor = SketchEditorState(document = document())

        val selected = editor.selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))

        assertEquals(listOf(0, 1), selected.selectedStrokes.toList())
        assertEquals(listOf(0), selected.selectedShapes.toList())
        assertEquals(3, selected.selectionCount)
        assertTrue(selected.hasSelection)
        assertEquals("selecting must not delete ink", editor.document, selected.document)
        assertEquals("selecting must not create an undo entry", emptyList<SketchDocument>(), selected.undoStack)
        assertFalse(selected.canUndo)
    }

    @Test
    fun `no enclosed ink clears the previous selection`() {
        val editor = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.5f, 0.5f))
        assertTrue(editor.hasSelection)

        val outside = editor.selectLasso(square(0.6f, 0.6f, 0.95f, 0.95f))

        assertTrue("no far stroke is enclosed", outside.selectedStrokes.isEmpty())
        assertEquals("only the far shape is enclosed", setOf(1), outside.selectedShapes)
        assertEquals(editor.document, outside.document)

        val empty = outside.selectLasso(square(0.0f, 0.0f, 0.05f, 0.05f))
        assertFalse(empty.hasSelection)
        assertEquals(0, empty.selectionCount)
    }

    @Test
    fun `lasso replaces the previous selection and undersized polygons clear it`() {
        val editor = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))
        assertEquals(3, editor.selectionCount)

        val replaced = editor.selectLasso(square(0.1f, 0.1f, 0.25f, 0.25f))
        assertEquals(setOf(0), replaced.selectedStrokes)
        assertTrue(replaced.selectedShapes.isEmpty())
        assertEquals(1, replaced.selectionCount)

        val cleared = editor.selectLasso(listOf(SketchPoint(0.1f, 0.1f), SketchPoint(0.4f, 0.4f)))
        assertFalse(cleared.hasSelection)
        assertSame("an empty selection stays reference-stable", cleared, cleared.clearSelection())
    }

    @Test
    fun `delete selection removes only selected ink as one undo entry`() {
        val editor = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))

        val deleted = editor.deleteSelection()

        assertEquals(1, deleted.document.strokes.size)
        assertEquals(0.8f, deleted.document.strokes.single().points.first().y)
        assertEquals(1, deleted.document.shapes.size)
        assertEquals(0.85f, deleted.document.shapes.single().start.x)
        assertFalse(deleted.hasSelection)
        assertEquals(1, deleted.undoStack.size)

        val undone = deleted.undo()
        assertEquals(3, undone.document.strokes.size)
        assertEquals(2, undone.document.shapes.size)
        assertFalse(undone.hasSelection)

        val redone = undone.redo()
        assertEquals(1, redone.document.strokes.size)
        assertEquals(1, redone.document.shapes.size)
    }

    @Test
    fun `recolour selection applies ink and width then clears the selection`() {
        val editor = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))

        val recoloured = editor.recolorSelection(SketchInk.RED, SketchWidth.BOLD)

        assertEquals(1, recoloured.undoStack.size)
        assertFalse("recolour clears the selection after the mutation", recoloured.hasSelection)
        val expectedStrokes = editor.document.strokes.mapIndexed { index, stroke ->
            if (index < 2) stroke.copy(ink = SketchInk.RED, width = SketchWidth.BOLD) else stroke
        }
        val expectedShapes = editor.document.shapes.mapIndexed { index, shape ->
            if (index == 0) shape.copy(ink = SketchInk.RED, width = SketchWidth.BOLD) else shape
        }
        assertEquals(expectedStrokes, recoloured.document.strokes)
        assertEquals(expectedShapes, recoloured.document.shapes)

        val undone = recoloured.undo()
        assertEquals(SketchInk.BLACK, undone.document.strokes[0].ink)
        assertEquals(SketchWidth.MEDIUM, undone.document.strokes[1].width)
        assertEquals(SketchInk.BLACK, undone.document.shapes[0].ink)
    }

    @Test
    fun `selection is cleared by every document mutation history step and load`() {
        val selected = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))
        assertTrue(selected.hasSelection)

        assertFalse(selected.addStroke(listOf(SketchPoint(0.9f, 0.1f), SketchPoint(0.95f, 0.15f))).hasSelection)
        assertFalse(selected.addShape(SketchPoint(0.9f, 0.1f), SketchPoint(0.95f, 0.15f)).hasSelection)
        assertFalse(selected.erase(listOf(SketchPoint(0.2f, 0.2f))).hasSelection)
        assertFalse(selected.lasso(square(0.1f, 0.1f, 0.55f, 0.55f)).hasSelection)
        assertFalse(selected.clearContent().hasSelection)
        assertFalse(selected.setTemplate(SketchTemplate.RULED).hasSelection)
        assertFalse(selected.loaded(document()).hasSelection)

        // A no-op undo on a selection-only state changes nothing; a real history step clears it.
        assertSame(selected, selected.undo())
        val withHistory = SketchEditorState(document = document())
            .addStroke(listOf(SketchPoint(0.05f, 0.95f), SketchPoint(0.1f, 0.95f)))
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))
        assertTrue(withHistory.hasSelection && withHistory.canUndo)
        assertFalse(withHistory.undo().hasSelection)
        val afterUndo = withHistory.undo()
        val withRedo = afterUndo
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))
        assertTrue(withRedo.hasSelection && withRedo.canRedo)
        assertFalse(withRedo.redo().hasSelection)
    }


    @Test
    fun `move selection translates selected ink keeps indices and is one undo step`() {
        val editor = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))
        assertTrue(editor.hasSelection)

        val moved = editor.moveSelection(0.05f, -0.1f)

        assertEquals("one undo entry for the whole move", 1, moved.undoStack.size)
        assertEquals("move keeps the same indices", editor.selectedStrokes, moved.selectedStrokes)
        assertEquals(editor.selectedShapes, moved.selectedShapes)
        assertEquals(0.25f, moved.document.strokes[0].points.first().x, 1e-6f)
        assertEquals(0.1f, moved.document.strokes[0].points.first().y, 1e-6f)
        assertEquals("unselected ink must not move", editor.document.strokes[2], moved.document.strokes[2])
        assertEquals(0.5f, moved.document.shapes[0].start.x, 1e-6f)
        assertEquals(0.35f, moved.document.shapes[0].start.y, 1e-6f)
        assertEquals(0.85f, moved.document.shapes[1].start.x, 1e-6f)

        val undone = moved.undo()
        assertEquals(editor.document, undone.document)
        assertFalse(undone.hasSelection)

        val redone = undone.redo()
        assertEquals(moved.document, redone.document)
        assertFalse(redone.hasSelection)
    }

    @Test
    fun `move selection clamps to the page and is a no-op when nothing moves`() {
        val editor = SketchEditorState(document = document())
            .selectLasso(fullPage())
        val moved = editor.moveSelection(0.9f, 0.9f)

        moved.document.strokes.forEach { stroke ->
            stroke.points.forEach { point ->
                assertEquals(1f, point.x, 1e-6f)
                assertEquals(1f, point.y, 1e-6f)
            }
        }
        moved.document.shapes.forEach { shape ->
            assertEquals(1f, shape.start.x, 1e-6f)
            assertEquals(1f, shape.end.y, 1e-6f)
        }
        assertEquals(editor.selectionCount, moved.selectionCount)
        assertEquals(1, moved.undoStack.size)

        val noSelection = SketchEditorState(document = document())
        assertSame(noSelection, noSelection.moveSelection(0.1f, 0.1f))
        assertSame(editor, editor.moveSelection(0f, 0f))
        assertSame(editor, editor.moveSelection(Float.NaN, 0.1f))

        // Already pinned to the bottom-right corner: a further move adds no undo step.
        val atEdge = SketchEditorState(
            document = SketchDocument(
                strokes = listOf(
                    SketchStroke(
                        points = listOf(SketchPoint(1f, 1f), SketchPoint(1f, 1f)),
                        ink = SketchInk.BLACK,
                        width = SketchWidth.MEDIUM,
                    ),
                ),
            ),
        ).selectLasso(square(-0.1f, -0.1f, 1.1f, 1.1f))
        assertTrue(atEdge.hasSelection)
        assertSame(atEdge, atEdge.moveSelection(0.2f, 0.2f))
    }

    @Test
    fun `duplicate selection appends offset copies selects them and is one undo step`() {
        val editor = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))

        val duplicated = editor.duplicateSelection()

        assertEquals(5, duplicated.document.strokes.size)
        assertEquals(3, duplicated.document.shapes.size)
        assertEquals("the copies are the new selection", setOf(3, 4), duplicated.selectedStrokes)
        assertEquals(setOf(2), duplicated.selectedShapes)
        assertEquals(3, duplicated.selectionCount)
        assertEquals(1, duplicated.undoStack.size)
        assertEquals("originals keep their geometry", editor.document.strokes[0], duplicated.document.strokes[0])
        assertEquals(
            0.2f + 0.02f,
            duplicated.document.strokes[3].points.first().x,
            1e-6f,
        )
        assertEquals(
            0.2f + 0.02f,
            duplicated.document.strokes[3].points.first().y,
            1e-6f,
        )
        assertEquals(0.45f + 0.02f, duplicated.document.shapes[2].start.x, 1e-6f)

        val undone = duplicated.undo()
        assertEquals(editor.document, undone.document)
        assertFalse(undone.hasSelection)

        val redone = undone.redo()
        assertEquals(duplicated.document, redone.document)
    }

    @Test
    fun `duplicate selection clamps the offset and no-ops without a selection`() {
        val editor = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))

        val duplicated = editor.duplicateSelection(offsetX = 0.9f, offsetY = 0.9f)
        val copies = duplicated.document.strokes.drop(editor.document.strokes.size)
        assertEquals(2, copies.size)
        copies.forEach { stroke ->
            stroke.points.forEach { point ->
                assertEquals(1f, point.x, 1e-6f)
                assertEquals(1f, point.y, 1e-6f)
            }
        }

        val noSelection = SketchEditorState(document = document())
        assertSame(noSelection, noSelection.duplicateSelection())
        assertSame(editor, editor.duplicateSelection(Float.NaN, 0.02f))
    }


    @Test
    fun `scale selection transforms selected ink around its centre and preserves indices`() {
        val editor = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))

        // Raw selection bounds span x 0.2..0.55 and y 0.2..0.55, so the centre is (0.375, 0.375).
        val scaled = editor.scaleSelection(2f)

        assertEquals(1, scaled.undoStack.size)
        assertEquals(editor.selectedStrokes, scaled.selectedStrokes)
        assertEquals(editor.selectedShapes, scaled.selectedShapes)
        assertEquals(0.025f, scaled.document.strokes[0].points.first().x, 1e-5f)
        assertEquals(0.025f, scaled.document.strokes[0].points.first().y, 1e-5f)
        assertEquals(0.425f, scaled.document.strokes[1].points.last().x, 1e-5f)
        assertEquals("unselected ink must not scale", editor.document.strokes[2], scaled.document.strokes[2])
        assertEquals(0.525f, scaled.document.shapes[0].start.x, 1e-5f)
        assertEquals("the other shape is not selected", editor.document.shapes[1], scaled.document.shapes[1])

        val undone = scaled.undo()
        assertEquals(editor.document, undone.document)
        assertFalse(undone.hasSelection)

        val redone = undone.redo()
        assertEquals(scaled.document, redone.document)
    }

    @Test
    fun `scale selection clamps the factor and no-ops for trivial input`() {
        val editor = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))

        val maxed = editor.scaleSelection(100f)
        assertEquals(0f, maxed.document.strokes[0].points.first().x, 1e-5f)
        assertEquals(0f, maxed.document.strokes[0].points.first().y, 1e-5f)
        assertEquals(1, maxed.undoStack.size)
        assertEquals(editor.selectionCount, maxed.selectionCount)

        val shrunk = editor.scaleSelection(0.01f)
        assertEquals(
            "shrinking clamps to the minimum factor",
            SketchEditorState.MIN_SELECTION_SCALE,
            0.25f,
            0f,
        )
        assertEquals(0.33125f, shrunk.document.strokes[0].points.first().x, 1e-4f)
        assertEquals(0.33125f, shrunk.document.strokes[0].points.first().y, 1e-4f)

        val noSelection = SketchEditorState(document = document())
        assertSame(noSelection, noSelection.scaleSelection(2f))
        assertSame(editor, editor.scaleSelection(1f))
        assertSame(editor, editor.scaleSelection(1.0005f))
        assertSame(editor, editor.scaleSelection(Float.NaN))
    }

    @Test
    fun `rotate selection rotates selected ink around its centre and preserves indices`() {
        val editor = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))

        val rotated = editor.rotateSelection(90f)

        assertEquals(1, rotated.undoStack.size)
        assertEquals(editor.selectedStrokes, rotated.selectedStrokes)
        assertEquals(editor.selectedShapes, rotated.selectedShapes)
        // (0.2, 0.2) about (0.375, 0.375) -> (0.55, 0.2).
        assertEquals(0.55f, rotated.document.strokes[0].points.first().x, 1e-5f)
        assertEquals(0.2f, rotated.document.strokes[0].points.first().y, 1e-5f)
        assertEquals("unselected ink must not rotate", editor.document.strokes[2], rotated.document.strokes[2])
        assertEquals(0.3f, rotated.document.shapes[0].start.x, 1e-5f)
        assertEquals(0.45f, rotated.document.shapes[0].start.y, 1e-5f)

        val undone = rotated.undo()
        assertEquals(editor.document, undone.document)
        val redone = undone.redo()
        assertEquals(rotated.document, redone.document)
    }

    @Test
    fun `rotate selection clamps to the page and no-ops for trivial input`() {
        val wide = SketchEditorState(
            document = SketchDocument(
                strokes = listOf(
                    SketchStroke(
                        points = listOf(SketchPoint(0.05f, 0.9f), SketchPoint(0.95f, 0.9f)),
                        ink = SketchInk.BLACK,
                        width = SketchWidth.MEDIUM,
                    ),
                ),
            ),
        ).selectLasso(square(0f, 0.8f, 1f, 1f))

        val rotated = wide.rotateSelection(90f)
        val points = rotated.document.strokes.single().points
        assertEquals(0.45f, points[0].y, 1e-5f)
        assertEquals("rotated points outside the page are clamped", 1f, points[1].y, 1e-5f)

        val editor = SketchEditorState(document = document())
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))
        val noSelection = SketchEditorState(document = document())
        assertSame(noSelection, noSelection.rotateSelection(90f))
        assertSame(editor, editor.rotateSelection(0f))
        assertSame(editor, editor.rotateSelection(360f))
        assertSame(editor, editor.rotateSelection(-720f))
        assertSame(editor, editor.rotateSelection(Float.NaN))
    }

    @Test
    fun `selection centre is the raw bounds midpoint and ignores stale indices`() {
        val document = document()
        assertEquals(
            SketchPoint(0.375f, 0.375f),
            inkSelectionCentre(document, setOf(0, 1), setOf(0)),
        )
        assertEquals(
            "stale indices do not move the centre",
            inkSelectionCentre(document, setOf(0, 1), setOf(0)),
            inkSelectionCentre(document, setOf(0, 1, 99), setOf(0, 99)),
        )
        assertNull(inkSelectionCentre(document, emptySet(), emptySet()))
        assertNull(inkSelectionCentre(document, setOf(99), setOf(99)))
    }

    @Test
    fun `selection is transient and never part of the document`() {
        val base = document()
        val selected = SketchEditorState(document = base)
            .selectLasso(square(0.1f, 0.1f, 0.55f, 0.55f))

        assertEquals(base, selected.document)
        assertEquals(
            "selection must not leak into the persisted document",
            SketchDocument(strokes = base.strokes, shapes = base.shapes, template = base.template),
            selected.document,
        )
        assertEquals(SketchEditorState(document = base), selected.copy(
            selectedStrokes = emptySet(),
            selectedShapes = emptySet(),
        ))
    }

    @Test
    fun `stale selection indices are ignored safely`() {
        val editor = SketchEditorState(
            document = SketchDocument(strokes = listOf(stroke(0.2f))),
            selectedStrokes = setOf(0, 9),
        )

        assertEquals(2, editor.selectionCount)
        val deleted = editor.deleteSelection()
        assertEquals(0, deleted.document.strokes.size)
        assertEquals(1, deleted.undoStack.size)
        assertFalse(deleted.hasSelection)
    }
}
