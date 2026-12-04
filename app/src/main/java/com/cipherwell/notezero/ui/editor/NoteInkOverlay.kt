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
import com.cipherwell.notezero.ui.sketch.inkSelectionCentre
import com.cipherwell.notezero.ui.sketch.drawSketchEraserGuide
import com.cipherwell.notezero.ui.sketch.drawSketchLassoGuide
import com.cipherwell.notezero.ui.sketch.drawSketchShape
import com.cipherwell.notezero.ui.sketch.drawSketchShapeDraft
import com.cipherwell.notezero.ui.sketch.drawSketchStroke
import com.cipherwell.notezero.ui.sketch.drawSketchStrokePoints
import com.cipherwell.notezero.ui.theme.LocalNoteZeroColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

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
 * layer paints their combined accent bounding box with four corner scale handles and a rotate
 * handle. With the lasso tool active, a one-finger drag on a corner handle scales the selection,
 * on the rotate handle rotates it, inside the box moves it, and anywhere else starts a new lasso;
 * every transform shows a live preview and commits once on release via [onScaleSelection],
 * [onRotateSelection] or [onMoveSelection]. A **second pointer**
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
    onScaleSelection: ((Float) -> Unit)? = null,
    onRotateSelection: ((Float) -> Unit)? = null,
    selectedStrokes: Set<Int> = emptySet(),
    selectedShapes: Set<Int> = emptySet(),
    modifier: Modifier = Modifier,
) {
    val canvasLabel = stringResource(R.string.cd_drawing_canvas)
    val guideColor = LocalNoteZeroColors.current.accentIcon
    val selectionBounds = inkSelectionBounds(document, selectedStrokes, selectedShapes)
    val selectionCentre = inkSelectionCentre(document, selectedStrokes, selectedShapes)
    val currentOnStroke by rememberUpdatedState(onStroke)
    val currentOnShape by rememberUpdatedState(onShape)
    val currentOnErase by rememberUpdatedState(onErase)
    val currentOnLasso by rememberUpdatedState(onLasso)
    val currentOnMoveSelection by rememberUpdatedState(onMoveSelection)
    val currentOnScaleSelection by rememberUpdatedState(onScaleSelection)
    val currentOnRotateSelection by rememberUpdatedState(onRotateSelection)
    val currentOnTransform by rememberUpdatedState(onTwoFingerTransform)
    val currentSelectionBounds by rememberUpdatedState(selectionBounds)
    val currentSelectionCentre by rememberUpdatedState(selectionCentre)

    var draftStroke by remember { mutableStateOf<List<SketchPoint>>(emptyList()) }
    var draftShape by remember { mutableStateOf<Pair<SketchPoint, SketchPoint>?>(null) }
    var selectionTransform by remember { mutableStateOf<SelectionTransform?>(null) }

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
                // Read the current selection geometry at gesture start: the selection indices do
                // not change during a transform, so the box/centre must come from the latest state.
                val selectionBox = currentSelectionBounds
                val centre = currentSelectionCentre
                val pivot = centre?.let {
                    Offset(it.x * bounds.width, it.y * bounds.height)
                }
                val handles = selectionBox?.let {
                    selectionHandleCentres(
                        bounds = it,
                        widthPx = bounds.width.toFloat(),
                        heightPx = bounds.height.toFloat(),
                        rotateGapPx = ROTATE_HANDLE_GAP.toPx(),
                    )
                }
                val touchRadius = HANDLE_TOUCH_RADIUS.toPx()
                // Gesture priority: corner scale handle > rotate handle > inside box move > lasso.
                val startsScale = tool == SketchTool.LASSO &&
                    currentOnScaleSelection != null &&
                    handles != null &&
                    pivot != null &&
                    handles.corners.any { (down.position - it).getDistance() <= touchRadius }
                val startsRotate = !startsScale &&
                    tool == SketchTool.LASSO &&
                    currentOnRotateSelection != null &&
                    handles != null &&
                    pivot != null &&
                    (down.position - handles.rotate).getDistance() <= touchRadius
                val startsMove = !startsScale &&
                    !startsRotate &&
                    tool == SketchTool.LASSO &&
                    currentOnMoveSelection != null &&
                    selectionBox != null &&
                    selectionBox.contains(Offset(start.x, start.y))
                var scaling = startsScale
                var rotating = startsRotate
                var moving = startsMove
                var scaleStartDistance = 1f
                var scaleFactor = 1f
                var rotateStartAngle = 0f
                var rotateDegrees = 0f
                var moveDx = 0f
                var moveDy = 0f
                when {
                    scaling -> {
                        scaleStartDistance = (down.position - pivot!!).getDistance().coerceAtLeast(1f)
                        selectionTransform = SelectionTransform.Scale(1f)
                    }

                    rotating -> {
                        rotateStartAngle = atan2(
                            down.position.y - pivot!!.y,
                            down.position.x - pivot!!.x,
                        )
                        selectionTransform = SelectionTransform.Rotate(0f)
                    }

                    moving -> selectionTransform = SelectionTransform.Move(0f, 0f)

                    tool == SketchTool.SHAPE -> draftShape = shapeStart to shapeEnd

                    else -> draftStroke = points.toList()
                }
                var navigating = false
                var lastCentroid = Offset.Zero
                var lastSpan = 0f
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    if (pressed.size >= 2) {
                        // Two fingers navigate: cancel the draft/transform and feed pinch/pan to the
                        // page viewport instead of letting it change the ink.
                        val centroid = Offset(
                            pressed.map { it.position.x }.average().toFloat(),
                            pressed.map { it.position.y }.average().toFloat(),
                        )
                        val span = pressed.map { (it.position - centroid).getDistance() }.average().toFloat()
                        if (!navigating) {
                            navigating = true
                            draftStroke = emptyList()
                            draftShape = null
                            scaling = false
                            rotating = false
                            moving = false
                            selectionTransform = null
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
                        scaling -> {
                            val distance = (change.position - pivot!!).getDistance()
                            scaleFactor = (distance / scaleStartDistance)
                                .coerceIn(
                                    SketchEditorState.MIN_SELECTION_SCALE,
                                    SketchEditorState.MAX_SELECTION_SCALE,
                                )
                            selectionTransform = SelectionTransform.Scale(scaleFactor)
                        }

                        rotating -> {
                            val angle = atan2(
                                change.position.y - pivot!!.y,
                                change.position.x - pivot!!.x,
                            )
                            var degrees = (angle - rotateStartAngle) * 180f / PI.toFloat()
                            while (degrees > 180f) degrees -= 360f
                            while (degrees < -180f) degrees += 360f
                            rotateDegrees = degrees
                            selectionTransform = SelectionTransform.Rotate(degrees)
                        }

                        moving -> {
                            moveDx = point.x - start.x
                            moveDy = point.y - start.y
                            selectionTransform = SelectionTransform.Move(moveDx, moveDy)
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
                selectionTransform = null
                if (navigating) return@awaitEachGesture
                when {
                    // One callback on release: the whole gesture is a single undoable transform.
                    scaling -> {
                        if (abs(scaleFactor - 1f) > SketchEditorState.TRANSFORM_EPSILON) {
                            currentOnScaleSelection?.invoke(scaleFactor)
                        }
                        return@awaitEachGesture
                    }

                    rotating -> {
                        if (abs(rotateDegrees) > SketchEditorState.TRANSFORM_EPSILON) {
                            currentOnRotateSelection?.invoke(rotateDegrees)
                        }
                        return@awaitEachGesture
                    }

                    moving -> {
                        if (moveDx != 0f || moveDy != 0f) {
                            currentOnMoveSelection?.invoke(moveDx, moveDy)
                        }
                        return@awaitEachGesture
                    }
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
        val activeTransform = selectionTransform
        if (activeTransform != null && tool == SketchTool.LASSO) {
            // Live transform preview: unselected ink stays put, the selected ink and its box are
            // painted at the transformed (page-clamped) position.
            val pointTransform = activeTransform.toPointTransform(selectionCentre)
            document.strokes.forEachIndexed { index, stroke ->
                if (index !in selectedStrokes) drawSketchStroke(stroke)
            }
            document.shapes.forEachIndexed { index, shape ->
                if (index !in selectedShapes) drawSketchShape(shape)
            }
            selectedStrokes.forEach { index ->
                document.strokes.getOrNull(index)?.let { stroke ->
                    drawTransformedStroke(stroke, pointTransform)
                }
            }
            selectedShapes.forEach { index ->
                document.shapes.getOrNull(index)?.let { shape ->
                    drawTransformedShape(shape, pointTransform)
                }
            }
            previewSelectionBounds(document, selectedStrokes, selectedShapes, pointTransform)
                ?.let { bounds ->
                    drawInkSelectionBox(bounds, guideColor)
                    drawInkSelectionHandles(bounds, guideColor)
                }
        } else {
            document.strokes.forEach { drawSketchStroke(it) }
            document.shapes.forEach { drawSketchShape(it) }
            selectionBounds?.let { bounds ->
                // Transient lasso selection: one accent dashed box plus scale/rotate handles.
                drawInkSelectionBox(bounds, guideColor)
                if (tool == SketchTool.LASSO) drawInkSelectionHandles(bounds, guideColor)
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

/** One in-progress selection transform shown as a live preview until the gesture commits. */
private sealed interface SelectionTransform {
    data class Move(val dx: Float, val dy: Float) : SelectionTransform
    data class Scale(val factor: Float) : SelectionTransform
    data class Rotate(val degrees: Float) : SelectionTransform
}

/** Maps the live preview to a page-clamped point transform around the selection [pivot]. */
private fun SelectionTransform.toPointTransform(
    pivot: SketchPoint?,
): (SketchPoint) -> SketchPoint = when (this) {
    is SelectionTransform.Move -> { point ->
        SketchGeometry.clamp(SketchPoint(point.x + dx, point.y + dy))
    }

    is SelectionTransform.Scale -> { point ->
        if (pivot == null) {
            point
        } else {
            SketchGeometry.clamp(
                SketchPoint(
                    pivot.x + (point.x - pivot.x) * factor,
                    pivot.y + (point.y - pivot.y) * factor,
                ),
            )
        }
    }

    is SelectionTransform.Rotate -> { point ->
        if (pivot == null) {
            point
        } else {
            val radians = degrees * PI.toFloat() / 180f
            val cosA = cos(radians)
            val sinA = sin(radians)
            val dx = point.x - pivot.x
            val dy = point.y - pivot.y
            SketchGeometry.clamp(
                SketchPoint(
                    pivot.x + dx * cosA - dy * sinA,
                    pivot.y + dx * sinA + dy * cosA,
                ),
            )
        }
    }
}

/** Visual radius of a corner/rotate handle. */
private val HANDLE_VISUAL_RADIUS = 5.dp

/** Touch radius of a corner/rotate handle (a 32 dp target). */
private val HANDLE_TOUCH_RADIUS = 16.dp

/** Gap between the selection box top edge and the rotate handle centre. */
private val ROTATE_HANDLE_GAP = 22.dp

/** Pixel-space handle centres for a selection box. */
private data class SelectionHandles(val corners: List<Offset>, val rotate: Offset)

/**
 * Pixel-space handle centres for a normalised selection [bounds] in a canvas of
 * [widthPx]×[heightPx]: four corners plus a rotate handle above the top edge (clamped to the page
 * top when the selection touches it, so the handle stays touchable).
 */
private fun selectionHandleCentres(
    bounds: Rect,
    widthPx: Float,
    heightPx: Float,
    rotateGapPx: Float,
): SelectionHandles {
    val left = bounds.left * widthPx
    val right = bounds.right * widthPx
    val top = bounds.top * heightPx
    val bottom = bounds.bottom * heightPx
    return SelectionHandles(
        corners = listOf(
            Offset(left, top),
            Offset(right, top),
            Offset(right, bottom),
            Offset(left, bottom),
        ),
        rotate = Offset(
            x = (left + right) / 2f,
            y = (top - rotateGapPx).coerceAtLeast(0f),
        ),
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

/** Draws the four corner scale handles and the rotate handle above the box. */
private fun DrawScope.drawInkSelectionHandles(bounds: Rect, color: Color) {
    val handles = selectionHandleCentres(
        bounds = bounds,
        widthPx = size.width,
        heightPx = size.height,
        rotateGapPx = ROTATE_HANDLE_GAP.toPx(),
    )
    drawLine(
        color = color,
        start = Offset((bounds.left + bounds.right) / 2f * size.width, bounds.top * size.height),
        end = handles.rotate,
        strokeWidth = 1.dp.toPx(),
    )
    val radius = HANDLE_VISUAL_RADIUS.toPx()
    handles.corners.forEach { drawCircle(color = color, radius = radius, center = it) }
    drawCircle(color = color, radius = radius, center = handles.rotate)
}

/** Bounding box of the selected ink after [transform], padded/clamped exactly like the idle box. */
internal fun previewSelectionBounds(
    document: SketchDocument,
    selectedStrokes: Set<Int>,
    selectedShapes: Set<Int>,
    transform: (SketchPoint) -> SketchPoint,
): Rect? {
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    fun include(point: SketchPoint) {
        if (point.x < minX) minX = point.x
        if (point.y < minY) minY = point.y
        if (point.x > maxX) maxX = point.x
        if (point.y > maxY) maxY = point.y
    }
    selectedStrokes.forEach { index ->
        document.strokes.getOrNull(index)?.points?.forEach { include(transform(it)) }
    }
    selectedShapes.forEach { index ->
        document.shapes.getOrNull(index)?.let { shape ->
            include(transform(shape.start))
            include(transform(shape.end))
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

/** Draws one selected stroke after the live [transform]. */
private fun DrawScope.drawTransformedStroke(
    stroke: SketchStroke,
    transform: (SketchPoint) -> SketchPoint,
) {
    drawSketchStrokePoints(
        points = stroke.points.map(transform),
        ink = stroke.ink,
        width = stroke.width,
        kind = stroke.kind,
    )
}

/** Draws one selected shape after the live [transform]. */
private fun DrawScope.drawTransformedShape(
    shape: SketchShape,
    transform: (SketchPoint) -> SketchPoint,
) {
    drawSketchShapeDraft(
        kind = shape.kind,
        start = transform(shape.start),
        end = transform(shape.end),
        ink = shape.ink,
        width = shape.width,
    )
}
