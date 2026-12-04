package com.cipherwell.notezero.ui.editor

import com.cipherwell.notezero.R
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cipherwell.notezero.model.SketchDocument
import com.cipherwell.notezero.model.SketchInk
import com.cipherwell.notezero.model.SketchInkKind
import com.cipherwell.notezero.model.SketchPoint
import com.cipherwell.notezero.model.SketchShape
import com.cipherwell.notezero.model.SketchShapeKind
import com.cipherwell.notezero.model.SketchStroke
import com.cipherwell.notezero.model.SketchWidth
import com.cipherwell.notezero.ui.sketch.SketchEditorState
import com.cipherwell.notezero.ui.sketch.SketchGeometry
import com.cipherwell.notezero.ui.sketch.SketchTool
import com.cipherwell.notezero.ui.sketch.drawSketchEraserGuide
import com.cipherwell.notezero.ui.sketch.drawSketchLassoGuide
import com.cipherwell.notezero.ui.sketch.drawSketchShape
import com.cipherwell.notezero.ui.sketch.drawSketchShapeDraft
import com.cipherwell.notezero.ui.sketch.drawSketchStroke
import com.cipherwell.notezero.ui.sketch.drawSketchStrokePoints
import com.cipherwell.notezero.ui.theme.LocalNoteZeroColors

/** Semantics tag of the transparent vector ink layer drawn over the rendered note. */
internal const val NOTE_INK_LAYER_TAG = "editor_ink_layer"

/**
 * Transparent vector ink layer over the rendered note paper (Markdown preview).
 *
 * The layer is sized to the **rendered content box** it is placed in and normalises every
 * pointer sample through [SketchGeometry.normalise], so the same encrypted [SketchDocument]
 * renders at any device size/font scale. Drawing reuses the studio's vector helpers
 * (`SketchCanvasDrawing`) and `SketchEditorState` bounds; this file owns only the gesture
 * translation and the in-progress draft preview.
 *
 * [interactive] is false in Preview mode: committed ink is still painted but the layer never
 * consumes pointer input, so the preview keeps scrolling and checklist taps. In Draw mode one
 * pointer draws (pen/highlighter/eraser/lasso/shape); a tap becomes a dot. The lasso only
 * selects: [selectedStrokes]/[selectedShapes] are transient indices into [document] and the
 * layer paints their combined accent bounding box. With the lasso tool active, a one-finger drag
 * that starts inside that box moves the selection with a live preview (one commit via
 * [onMoveSelection] on release); drags elsewhere still lasso-select. A **second pointer**
 * cancels the draft and turns the gesture into two-finger navigation: pinch distance drives
 * [onTwoFingerTransform] (zoom factor + centroid pan), so drawing and navigation share one page.
 *
 * Nothing here logs and no pixel data leaves memory: only normalised points are handed to the
 * ViewModel, which persists the document inside the note's encrypted envelope.
 */
@Composable
internal fun NoteInkOverlay(
    document: SketchDocument,
    tool: SketchTool,
    shapeKind: SketchShapeKind,
    ink: SketchInk,
    width: SketchWidth,
    interactive: Boolean,
    onTwoFingerTransform: ((Float, Offset) -> Unit)? = null,
    onStroke: (List<SketchPoint>) -> Unit,
    onShape: (SketchPoint, SketchPoint) -> Unit,
    onErase: (List<SketchPoint>) -> Unit,
    onLasso: (List<SketchPoint>) -> Unit,
    onMoveSelection: ((Float, Float) -> Unit)? = null,
    selectedStrokes: Set<Int> = emptySet(),
    selectedShapes: Set<Int> = emptySet(),
    modifier: Modifier = Modifier,
) {
    val canvasLabel = stringResource(R.string.cd_drawing_canvas)
    val guideColor = LocalNoteZeroColors.current.accentIcon
    val selectionBounds = inkSelectionBounds(document, selectedStrokes, selectedShapes)
    val currentOnStroke by rememberUpdatedState(onStroke)
    val currentOnShape by rememberUpdatedState(onShape)
    val currentOnErase by rememberUpdatedState(onErase)
    val currentOnLasso by rememberUpdatedState(onLasso)
    val currentOnMoveSelection by rememberUpdatedState(onMoveSelection)
    val currentOnTransform by rememberUpdatedState(onTwoFingerTransform)
    val currentSelectionBounds by rememberUpdatedState(selectionBounds)

    var draftStroke by remember { mutableStateOf<List<SketchPoint>>(emptyList()) }
    var draftShape by remember { mutableStateOf<Pair<SketchPoint, SketchPoint>?>(null) }
    var movePreview by remember { mutableStateOf<Offset?>(null) }

    val drawModifier = if (interactive) {
        modifier.pointerInput(tool) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                val bounds = size
                val start = SketchGeometry.normalise(
                    down.position.x,
                    down.position.y,
                    bounds.width,
                    bounds.height,
                )
                val points = ArrayList<SketchPoint>()
                points += start
                val shapeStart = start
                var shapeEnd = start
                // Read the current box at gesture start: after a move the selection indices are
                // unchanged, so the geometry must come from the latest state, not a captured copy.
                val selectionBox = currentSelectionBounds
                val startsMove = tool == SketchTool.LASSO &&
                    currentOnMoveSelection != null &&
                    selectionBox != null &&
                    selectionBox.contains(Offset(start.x, start.y))
                var moving = startsMove
                var moveDx = 0f
                var moveDy = 0f
                if (startsMove) {
                    movePreview = Offset.Zero
                } else if (tool == SketchTool.SHAPE) {
                    draftShape = shapeStart to shapeEnd
                } else {
                    draftStroke = points.toList()
                }
                var navigating = false
                var lastCentroid = Offset.Zero
                var lastSpan = 0f
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    if (pressed.size >= 2) {
                        // Two fingers navigate: cancel the draft and feed pinch/pan to the page
                        // viewport instead of letting it become ink.
                        val centroid = Offset(
                            pressed.map { it.position.x }.average().toFloat(),
                            pressed.map { it.position.y }.average().toFloat(),
                        )
                        val span = pressed.map { (it.position - centroid).getDistance() }.average().toFloat()
                        if (!navigating) {
                            navigating = true
                            draftStroke = emptyList()
                            draftShape = null
                            moving = false
                            movePreview = null
                            lastCentroid = centroid
                            lastSpan = span
                        } else {
                            val factor = if (lastSpan > 0.5f) span / lastSpan else 1f
                            val pan = centroid - lastCentroid
                            if (factor != 1f || pan != Offset.Zero) {
                                currentOnTransform?.invoke(factor, pan)
                            }
                            lastCentroid = centroid
                            lastSpan = span
                        }
                        event.changes.forEach { it.consume() }
                        continue
                    }
                    if (navigating) {
                        event.changes.forEach { it.consume() }
                        continue
                    }
                    val change = event.changes.firstOrNull { it.id == down.id }
                        ?: event.changes.firstOrNull { it.pressed }
                    if (change == null || !change.pressed) break
                    change.consume()
                    val point = SketchGeometry.normalise(
                        change.position.x,
                        change.position.y,
                        bounds.width,
                        bounds.height,
                    )
                    when {
                        moving -> {
                            moveDx = point.x - start.x
                            moveDy = point.y - start.y
                            movePreview = Offset(moveDx, moveDy)
                        }

                        tool == SketchTool.SHAPE -> {
                            shapeEnd = point
                            draftShape = shapeStart to shapeEnd
                        }

                        else -> {
                            points += point
                            draftStroke = points.toList()
                        }
                    }
                }
                draftStroke = emptyList()
                draftShape = null
                movePreview = null
                if (navigating) return@awaitEachGesture
                if (moving) {
                    // One commit on release: the whole drag is a single undoable move.
                    if (moveDx != 0f || moveDy != 0f) {
                        currentOnMoveSelection?.invoke(moveDx, moveDy)
                    }
                    return@awaitEachGesture
                }
                when (tool) {
                    SketchTool.SHAPE -> if (shouldCommitInkShape(shapeStart, shapeEnd)) {
                        currentOnShape(shapeStart, shapeEnd)
                    }

                    SketchTool.ERASER -> if (points.isNotEmpty()) currentOnErase(points)

                    SketchTool.LASSO ->
                        if (points.size >= SketchGeometry.LASSO_MIN_POINTS) currentOnLasso(points)

                    SketchTool.PEN, SketchTool.HIGHLIGHTER ->
                        if (points.isNotEmpty()) currentOnStroke(points)
                }
            }
        }
    } else {
        modifier
    }

    Canvas(
        modifier = drawModifier
            .testTag(NOTE_INK_LAYER_TAG)
            .semantics { contentDescription = canvasLabel },
    ) {
        val previewDelta = movePreview
        if (previewDelta != null && tool == SketchTool.LASSO) {
            // Live move preview: everything except the selection stays put, the selected ink is
            // painted at the dragged (page-clamped) position under the same accent box.
            document.strokes.forEachIndexed { index, stroke ->
                if (index !in selectedStrokes) drawSketchStroke(stroke)
            }
            document.shapes.forEachIndexed { index, shape ->
                if (index !in selectedShapes) drawSketchShape(shape)
            }
            selectedStrokes.forEach { index ->
                document.strokes.getOrNull(index)?.let { stroke ->
                    drawTranslatedStroke(stroke, previewDelta)
                }
            }
            selectedShapes.forEach { index ->
                document.shapes.getOrNull(index)?.let { shape ->
                    drawTranslatedShape(shape, previewDelta)
                }
            }
            selectionBounds?.let { bounds ->
                drawInkSelectionBox(translateSelectionBounds(bounds, previewDelta), guideColor)
            }
        } else {
            document.strokes.forEach { drawSketchStroke(it) }
            document.shapes.forEach { drawSketchShape(it) }
            selectionBounds?.let { bounds ->
                // Transient lasso selection: one accent dashed box around every selected item.
                drawInkSelectionBox(bounds, guideColor)
            }
        }
        if (draftStroke.isNotEmpty() && tool != SketchTool.ERASER && tool != SketchTool.LASSO) {
            drawSketchStrokePoints(
                points = draftStroke,
                ink = ink,
                width = width,
                kind = inkStrokeKind(tool),
            )
        }
        draftShape?.let { (start, end) ->
            drawSketchShapeDraft(
                kind = shapeKind,
                start = start,
                end = end,
                ink = ink,
                width = width,
            )
        }
        if (tool == SketchTool.ERASER && draftStroke.isNotEmpty()) {
            drawSketchEraserGuide(draftStroke, guideColor)
        }
        if (tool == SketchTool.LASSO && draftStroke.isNotEmpty()) {
            drawSketchLassoGuide(draftStroke, guideColor)
        }
    }
}

/** Ink flavour for the next freehand stroke (highlighter is translucent and wider). */
internal fun inkStrokeKind(tool: SketchTool): SketchInkKind =
    if (tool == SketchTool.HIGHLIGHTER) SketchInkKind.HIGHLIGHTER else SketchInkKind.PEN

/**
 * True when a shape drag has enough extent to commit: a tap on the shape tool is ignored
 * instead of writing a zero-length shape. Mirrors the studio's dot threshold.
 */
internal fun shouldCommitInkShape(start: SketchPoint, end: SketchPoint): Boolean {
    val dx = end.x - start.x
    val dy = end.y - start.y
    return dx * dx + dy * dy > INK_DOT_RADIUS_SQUARED
}

/** Squared normalised distance under which a two-point shape is treated as a tap. */
private const val INK_DOT_RADIUS_SQUARED: Float =
    SketchEditorState.DOT_RADIUS * SketchEditorState.DOT_RADIUS

/** Normalised breathing room between the selected ink and its accent bounding box. */
internal const val INK_SELECTION_PADDING: Float = 0.012f

/**
 * Normalised bounding box of the selected strokes/shapes, padded so the accent box never sits
 * on top of the ink. Returns null when the selection is empty or every index is stale (indices
 * that no longer exist in the document are ignored instead of crashing the render).
 */
internal fun inkSelectionBounds(
    document: SketchDocument,
    selectedStrokes: Set<Int>,
    selectedShapes: Set<Int>,
): Rect? {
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
    return Rect(
        left = (minX - INK_SELECTION_PADDING).coerceAtLeast(0f),
        top = (minY - INK_SELECTION_PADDING).coerceAtLeast(0f),
        right = (maxX + INK_SELECTION_PADDING).coerceAtMost(1f),
        bottom = (maxY + INK_SELECTION_PADDING).coerceAtMost(1f),
    )
}

/** Draws the padded selection box in the layer's pixel space. */
private fun DrawScope.drawInkSelectionBox(bounds: Rect, color: Color) {
    drawRect(
        color = color,
        topLeft = Offset(bounds.left * size.width, bounds.top * size.height),
        size = Size(bounds.width * size.width, bounds.height * size.height),
        style = Stroke(
            width = 2.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(
                floatArrayOf(6.dp.toPx(), 4.dp.toPx()),
            ),
        ),
    )
}

/** Offsets the selection box for the live drag preview, clipped to the page. */
internal fun translateSelectionBounds(bounds: Rect, delta: Offset): Rect = Rect(
    left = (bounds.left + delta.x).coerceIn(0f, 1f),
    top = (bounds.top + delta.y).coerceIn(0f, 1f),
    right = (bounds.right + delta.x).coerceIn(0f, 1f),
    bottom = (bounds.bottom + delta.y).coerceIn(0f, 1f),
)

/** Draws one selected stroke translated by the live drag delta (page-clamped like the model). */
private fun DrawScope.drawTranslatedStroke(stroke: SketchStroke, delta: Offset) {
    val points = stroke.points.map { point ->
        SketchGeometry.clamp(SketchPoint(point.x + delta.x, point.y + delta.y))
    }
    drawSketchStrokePoints(points = points, ink = stroke.ink, width = stroke.width, kind = stroke.kind)
}

/** Draws one selected shape translated by the live drag delta (page-clamped like the model). */
private fun DrawScope.drawTranslatedShape(shape: SketchShape, delta: Offset) {
    drawSketchShapeDraft(
        kind = shape.kind,
        start = SketchGeometry.clamp(SketchPoint(shape.start.x + delta.x, shape.start.y + delta.y)),
        end = SketchGeometry.clamp(SketchPoint(shape.end.x + delta.x, shape.end.y + delta.y)),
        ink = shape.ink,
        width = shape.width,
    )
}
