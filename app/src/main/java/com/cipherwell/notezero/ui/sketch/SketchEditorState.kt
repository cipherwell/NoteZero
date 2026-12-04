package com.cipherwell.notezero.ui.sketch

import com.cipherwell.notezero.model.SketchDocument
import com.cipherwell.notezero.model.SketchInk
import com.cipherwell.notezero.model.SketchInkKind
import com.cipherwell.notezero.model.SketchPoint
import com.cipherwell.notezero.model.SketchShape
import com.cipherwell.notezero.model.SketchShapeKind
import com.cipherwell.notezero.model.SketchStroke
import com.cipherwell.notezero.model.SketchTemplate
import com.cipherwell.notezero.model.SketchWidth
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Active drawing tool in the studio toolbar. */
enum class SketchTool {
    PEN,
    HIGHLIGHTER,
    ERASER,
    LASSO,
    SHAPE,
}

/**
 * Immutable editing state of one standalone sketch: the [document] itself, the tool
 * selections for the *next* stroke and a bounded undo/redo history.
 *
 * Every committed mutation goes through a private `push`: the previous document is appended to
 * [undoStack] (bounded to [MAX_HISTORY] steps) and [redoStack] is cleared, so undo/redo works
 * on whole document snapshots while the immutable [SketchDocument] shares the untouched lists.
 * Nothing in this class uses Android, Compose or logging — it is a plain state machine that the
 * Robolectric studio tests and the pure JVM editor tests exercise through the screen.
 *
 * Bounds: input that would make [SketchDocument]'s constructor throw (stroke/shape/point limits,
 * non-finite or out-of-page samples) is *dropped* instead of being written; the studio can
 * therefore never crash the save path by drawing beyond the frozen model bounds.
 *
 * Selection ([selectedStrokes]/[selectedShapes]) is transient and deliberately outside
 * [SketchDocument]: it holds indices into the current document, is never persisted and is
 * cleared by every document mutation, history step and load so a stale index can never point at
 * a different stroke after an edit.
 */
data class SketchEditorState(
    val document: SketchDocument = SketchDocument(),
    val tool: SketchTool = SketchTool.PEN,
    val shapeKind: SketchShapeKind = SketchShapeKind.LINE,
    val ink: SketchInk = SketchInk.BLACK,
    val width: SketchWidth = SketchWidth.MEDIUM,
    val undoStack: List<SketchDocument> = emptyList(),
    val redoStack: List<SketchDocument> = emptyList(),
    val selectedStrokes: Set<Int> = emptySet(),
    val selectedShapes: Set<Int> = emptySet(),
) {

    val canUndo: Boolean get() = undoStack.isNotEmpty()

    val canRedo: Boolean get() = redoStack.isNotEmpty()

    val isEmpty: Boolean get() = document.isEmpty

    /** True while a lasso selection owns at least one stroke or shape. */
    val hasSelection: Boolean get() = selectedStrokes.isNotEmpty() || selectedShapes.isNotEmpty()

    /** Number of selected strokes plus shapes (the editor's "N selected" count). */
    val selectionCount: Int get() = selectedStrokes.size + selectedShapes.size

    /** Ink kind used by the next freehand stroke. */
    val inkKind: SketchInkKind
        get() = if (tool == SketchTool.HIGHLIGHTER) SketchInkKind.HIGHLIGHTER else SketchInkKind.PEN

    fun withTool(value: SketchTool): SketchEditorState = copy(tool = value)

    /** Selecting a shape from the menu also activates the shape tool. */
    fun withShapeKind(value: SketchShapeKind): SketchEditorState =
        copy(tool = SketchTool.SHAPE, shapeKind = value)

    fun withInk(value: SketchInk): SketchEditorState = copy(ink = value)

    fun withWidth(value: SketchWidth): SketchEditorState = copy(width = value)

    /** Replaces the loaded document (studio open) and resets the history and selection. */
    fun loaded(document: SketchDocument): SketchEditorState =
        copy(
            document = document,
            undoStack = emptyList(),
            redoStack = emptyList(),
            selectedStrokes = emptySet(),
            selectedShapes = emptySet(),
        )

    /** Paper template switch; undoable like any other page mutation. */
    fun setTemplate(template: SketchTemplate): SketchEditorState {
        if (document.template == template) return this
        return push(document.copy(template = template))
    }

    /**
     * Commits one freehand stroke. Samples are clamped, near-duplicates dropped, a single tap
     * becomes a two-point dot, and a stroke that would exceed the model bounds is ignored.
     */
    fun addStroke(points: List<SketchPoint>): SketchEditorState {
        if (document.strokes.size >= SketchDocument.MAX_STROKES) return this
        val cleaned = normalisePoints(points)
        if (cleaned.size < SketchDocument.MIN_POINTS_PER_STROKE) return this
        if (totalPoints() + cleaned.size > SketchDocument.MAX_TOTAL_POINTS) return this
        val stroke = SketchStroke(
            points = cleaned,
            ink = ink,
            width = width,
            kind = inkKind,
        )
        return push(document.copy(strokes = document.strokes + stroke))
    }

    /** Commits one two-point shape with the currently selected shape kind/ink/width. */
    fun addShape(start: SketchPoint, end: SketchPoint): SketchEditorState {
        if (document.shapes.size >= SketchDocument.MAX_SHAPES) return this
        val shape = SketchShape(
            kind = shapeKind,
            start = SketchGeometry.clamp(start),
            end = SketchGeometry.clamp(end),
            ink = ink,
            width = width,
        )
        return push(document.copy(shapes = document.shapes + shape))
    }

    /** Eraser gesture: removes every stroke/shape near the drag path (undoable). */
    fun erase(eraserPath: List<SketchPoint>): SketchEditorState {
        if (eraserPath.isEmpty()) return this
        val next = SketchGeometry.erase(document, eraserPath)
        return if (next === document) this else push(next)
    }

    /** Lasso gesture: removes every stroke/shape enclosed by the free-path polygon (undoable). */
    fun lasso(polygon: List<SketchPoint>): SketchEditorState {
        if (polygon.size < SketchGeometry.LASSO_MIN_POINTS) return this
        val next = SketchGeometry.lasso(document, polygon)
        return if (next === document) this else push(next)
    }

    /**
     * Lasso gesture in the non-destructive editor: replaces the selection with every stroke and
     * shape enclosed by [polygon]. Nothing is deleted, no history entry is pushed (the contract
     * keeps selection transient) and an undersized polygon simply clears the selection.
     */
    fun selectLasso(polygon: List<SketchPoint>): SketchEditorState {
        if (polygon.size < SketchGeometry.LASSO_MIN_POINTS) return clearSelection()
        val strokes = document.strokes.indices
            .filterTo(LinkedHashSet()) { SketchGeometry.lassoSelectsStroke(document.strokes[it], polygon) }
        val shapes = document.shapes.indices
            .filterTo(LinkedHashSet()) { SketchGeometry.lassoSelectsShape(document.shapes[it], polygon) }
        if (strokes == selectedStrokes && shapes == selectedShapes) return this
        return copy(selectedStrokes = strokes, selectedShapes = shapes)
    }

    /** Drops the transient selection without touching the document or history. */
    fun clearSelection(): SketchEditorState = if (hasSelection) {
        copy(selectedStrokes = emptySet(), selectedShapes = emptySet())
    } else {
        this
    }

    /**
     * Removes the selected strokes/shapes as one undoable document mutation. The selection is
     * cleared by [push] because the indices are no longer meaningful afterwards.
     */
    fun deleteSelection(): SketchEditorState {
        if (!hasSelection) return this
        val strokes = document.strokes.filterIndexed { index, _ -> index !in selectedStrokes }
        val shapes = document.shapes.filterIndexed { index, _ -> index !in selectedShapes }
        val next = document.copy(strokes = strokes, shapes = shapes)
        return if (next == document) clearSelection() else push(next)
    }

    /**
     * Recolours the selected strokes/shapes as one undoable document mutation and clears the
     * selection afterwards (documented contract: the owner re-selects to apply another colour).
     */
    fun recolorSelection(ink: SketchInk, width: SketchWidth): SketchEditorState {
        if (!hasSelection) return this
        val strokes = document.strokes.mapIndexed { index, stroke ->
            if (index in selectedStrokes) stroke.copy(ink = ink, width = width) else stroke
        }
        val shapes = document.shapes.mapIndexed { index, shape ->
            if (index in selectedShapes) shape.copy(ink = ink, width = width) else shape
        }
        val next = document.copy(strokes = strokes, shapes = shapes)
        return if (next == document) clearSelection() else push(next)
    }

    /**
     * Translates every selected stroke point and shape endpoint by ([dx], [dy]) as one undoable
     * document mutation. Points are clamped into the page independently, so a selection pushed
     * against an edge stops there. The (unchanged) selection indices are re-applied after the
     * push because [push] clears them for every mutation; the editor keeps showing the moved box.
     */
    fun moveSelection(dx: Float, dy: Float): SketchEditorState {
        if (!hasSelection) return this
        if (!dx.isFinite() || !dy.isFinite()) return this
        if (dx == 0f && dy == 0f) return this
        val strokes = document.strokes.mapIndexed { index, stroke ->
            if (index in selectedStrokes) {
                stroke.copy(points = stroke.points.map { translate(it, dx, dy) })
            } else {
                stroke
            }
        }
        val shapes = document.shapes.mapIndexed { index, shape ->
            if (index in selectedShapes) {
                shape.copy(start = translate(shape.start, dx, dy), end = translate(shape.end, dx, dy))
            } else {
                shape
            }
        }
        val next = document.copy(strokes = strokes, shapes = shapes)
        // Fully clamped against the page edge: nothing visibly moved, so do not add an undo step.
        if (next == document) return this
        return push(next).copy(
            selectedStrokes = selectedStrokes,
            selectedShapes = selectedShapes,
        )
    }

    /**
     * Copies the selected strokes/shapes, offsets the copies by ([offsetX], [offsetY]) (clamped
     * into the page), appends them as one undoable document mutation and selects the copies.
     * Input that would exceed the frozen [SketchDocument] bounds is dropped instead of throwing.
     */
    fun duplicateSelection(offsetX: Float = 0.02f, offsetY: Float = 0.02f): SketchEditorState {
        if (!hasSelection) return this
        if (!offsetX.isFinite() || !offsetY.isFinite()) return this
        val strokeIndices = selectedStrokes.filter { it in document.strokes.indices }.sorted()
        val shapeIndices = selectedShapes.filter { it in document.shapes.indices }.sorted()
        if (strokeIndices.isEmpty() && shapeIndices.isEmpty()) return clearSelection()
        if (document.strokes.size + strokeIndices.size > SketchDocument.MAX_STROKES) return this
        if (document.shapes.size + shapeIndices.size > SketchDocument.MAX_SHAPES) return this
        val strokeCopies = strokeIndices.map { index ->
            val stroke = document.strokes[index]
            stroke.copy(points = stroke.points.map { translate(it, offsetX, offsetY) })
        }
        val copiedPoints = strokeCopies.sumOf { it.points.size }
        val totalPoints = document.strokes.sumOf { it.points.size } + copiedPoints
        if (totalPoints > SketchDocument.MAX_TOTAL_POINTS) return this
        val shapeCopies = shapeIndices.map { index ->
            val shape = document.shapes[index]
            shape.copy(
                start = translate(shape.start, offsetX, offsetY),
                end = translate(shape.end, offsetX, offsetY),
            )
        }
        val next = document.copy(
            strokes = document.strokes + strokeCopies,
            shapes = document.shapes + shapeCopies,
        )
        return push(next).copy(
            selectedStrokes = strokeCopies.indices
                .mapTo(LinkedHashSet()) { document.strokes.size + it },
            selectedShapes = shapeCopies.indices
                .mapTo(LinkedHashSet()) { document.shapes.size + it },
        )
    }

    /**
     * Uniformly scales every selected stroke/shape around the selection bounds centre as one
     * undoable document mutation. [factor] is clamped to [MIN_SELECTION_SCALE]..[MAX_SELECTION_SCALE]
     * and every transformed point is clamped into the page, so a selection growing past an edge is
     * clipped rather than written out of bounds. The selection indices are re-applied after [push].
     */
    fun scaleSelection(factor: Float): SketchEditorState {
        if (!hasSelection) return this
        if (!factor.isFinite()) return this
        val clamped = factor.coerceIn(MIN_SELECTION_SCALE, MAX_SELECTION_SCALE)
        if (abs(clamped - 1f) < TRANSFORM_EPSILON) return this
        val centre = inkSelectionCentre(document, selectedStrokes, selectedShapes) ?: return this
        return transformSelection { point ->
            SketchGeometry.clamp(
                SketchPoint(
                    centre.x + (point.x - centre.x) * clamped,
                    centre.y + (point.y - centre.y) * clamped,
                ),
            )
        }
    }

    /**
     * Rotates every selected stroke/shape around the selection bounds centre by [degrees] as one
     * undoable document mutation. Points are clamped into the page afterwards; shape endpoints are
     * rotated as points (axis-aligned shapes stay representable, the model documents the limit).
     */
    fun rotateSelection(degrees: Float): SketchEditorState {
        if (!hasSelection) return this
        if (!degrees.isFinite()) return this
        var normalised = degrees % 360f
        if (normalised > 180f) normalised -= 360f
        if (normalised < -180f) normalised += 360f
        if (abs(normalised) < TRANSFORM_EPSILON) return this
        val centre = inkSelectionCentre(document, selectedStrokes, selectedShapes) ?: return this
        val radians = normalised * PI.toFloat() / 180f
        val cosA = cos(radians)
        val sinA = sin(radians)
        return transformSelection { point ->
            val dx = point.x - centre.x
            val dy = point.y - centre.y
            SketchGeometry.clamp(
                SketchPoint(
                    centre.x + dx * cosA - dy * sinA,
                    centre.y + dx * sinA + dy * cosA,
                ),
            )
        }
    }

    /** Applies [transform] to the selected ink only; one undo entry, selection re-applied after push. */
    private fun transformSelection(transform: (SketchPoint) -> SketchPoint): SketchEditorState {
        val strokes = document.strokes.mapIndexed { index, stroke ->
            if (index in selectedStrokes) {
                stroke.copy(points = stroke.points.map(transform))
            } else {
                stroke
            }
        }
        val shapes = document.shapes.mapIndexed { index, shape ->
            if (index in selectedShapes) {
                shape.copy(start = transform(shape.start), end = transform(shape.end))
            } else {
                shape
            }
        }
        val next = document.copy(strokes = strokes, shapes = shapes)
        // A transform that changes nothing (e.g. a symmetric shape rotated about its centre where
        // every point clamps back to the same place) must not add an undo step.
        if (next == document) return this
        return push(next).copy(
            selectedStrokes = selectedStrokes,
            selectedShapes = selectedShapes,
        )
    }

    private fun translate(point: SketchPoint, dx: Float, dy: Float): SketchPoint =
        SketchGeometry.clamp(SketchPoint(point.x + dx, point.y + dy))

    /** Clears the page content but keeps the paper template; undoable. */
    fun clearContent(): SketchEditorState {
        if (document.isEmpty) return this
        return push(document.copy(strokes = emptyList(), shapes = emptyList()))
    }

    fun undo(): SketchEditorState {
        if (undoStack.isEmpty()) return this
        val previous = undoStack.last()
        return copy(
            document = previous,
            undoStack = undoStack.dropLast(1),
            redoStack = (listOf(document) + redoStack).take(MAX_HISTORY),
            selectedStrokes = emptySet(),
            selectedShapes = emptySet(),
        )
    }

    fun redo(): SketchEditorState {
        if (redoStack.isEmpty()) return this
        val next = redoStack.first()
        return copy(
            document = next,
            undoStack = (undoStack + document).takeLast(MAX_HISTORY),
            redoStack = redoStack.drop(1),
            selectedStrokes = emptySet(),
            selectedShapes = emptySet(),
        )
    }

    /**
     * Sanitises raw pointer samples into a valid stroke point list: clamp into the page, drop
     * non-finite coordinates, collapse samples that barely moved (invisible at any export
     * resolution), cap the per-stroke budget and turn a single tap into a two-point dot.
     */
    private fun normalisePoints(raw: List<SketchPoint>): List<SketchPoint> {
        val cleaned = ArrayList<SketchPoint>(minOf(raw.size, SketchDocument.MAX_POINTS_PER_STROKE))
        for (point in raw) {
            if (cleaned.size >= SketchDocument.MAX_POINTS_PER_STROKE) break
            if (!point.x.isFinite() || !point.y.isFinite()) continue
            val clamped = SketchGeometry.clamp(point)
            val last = cleaned.lastOrNull()
            if (last != null &&
                abs(clamped.x - last.x) < MIN_POINT_DISTANCE &&
                abs(clamped.y - last.y) < MIN_POINT_DISTANCE
            ) {
                continue
            }
            cleaned += clamped
        }
        if (cleaned.size == 1) {
            // A tap is a dot: duplicate the sample so the model's 2-point minimum holds and
            // the renderer can draw the point as a round cap.
            cleaned += cleaned.first()
        }
        return cleaned
    }

    private fun totalPoints(): Int = document.strokes.sumOf { it.points.size }

    private fun push(next: SketchDocument): SketchEditorState = copy(
        document = next,
        undoStack = (undoStack + document).takeLast(MAX_HISTORY),
        redoStack = emptyList(),
        selectedStrokes = emptySet(),
        selectedShapes = emptySet(),
    )

    companion object {
        /** Undo depth; the contract requires at least 50 steps. */
        const val MAX_HISTORY: Int = 100

        /** Samples closer than this (normalised) add nothing visible at export resolution. */
        const val MIN_POINT_DISTANCE: Float = 0.0015f

        /** Distance under which a two-sample stroke is treated as a tap/dot. */
        const val DOT_RADIUS: Float = 0.002f

        /** Smallest / largest uniform scale the resize gesture can apply. */
        const val MIN_SELECTION_SCALE: Float = 0.25f
        const val MAX_SELECTION_SCALE: Float = 4f

        /** Scale/rotation deltas below this are treated as no-ops (no undo entry). */
        const val TRANSFORM_EPSILON: Float = 0.001f

        /** True when a committed stroke is a tap dot (renderer draws a filled circle for it). */
        fun isDot(stroke: SketchStroke): Boolean {
            if (stroke.points.isEmpty()) return false
            val first = stroke.points.first()
            return stroke.points.all {
                hypot(it.x - first.x, it.y - first.y) <= DOT_RADIUS
            }
        }
    }
}

/**
 * Raw (unpadded) normalised centre of the bounded selected ink, or null when the selection is
 * empty or every index is stale. The scale/rotate gestures and the model both pivot around this
 * centre, so the live preview matches the committed transform.
 */
internal fun inkSelectionCentre(
    document: SketchDocument,
    selectedStrokes: Set<Int>,
    selectedShapes: Set<Int>,
): SketchPoint? {
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    fun include(x: Float, y: Float) {
        if (x < minX) minX = x
        if (y < minY) minY = y
        if (x > maxX) maxX = x
        if (y > maxY) maxY = y
    }
    selectedStrokes.forEach { index ->
        document.strokes.getOrNull(index)?.points?.forEach { include(it.x, it.y) }
    }
    selectedShapes.forEach { index ->
        document.shapes.getOrNull(index)?.let { shape ->
            include(shape.start.x, shape.start.y)
            include(shape.end.x, shape.end.y)
        }
    }
    if (minX > maxX || minY > maxY) return null
    return SketchPoint((minX + maxX) / 2f, (minY + maxY) / 2f)
}
