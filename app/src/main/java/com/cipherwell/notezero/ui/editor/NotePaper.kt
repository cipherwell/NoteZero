package com.cipherwell.notezero.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.cipherwell.notezero.model.SketchTemplate

/** Test tag of the themed note-paper background behind the rendered note. */
internal const val NOTE_PAPER_TAG = "editor_ink_paper"

/**
 * Themed paper behind a note in Draw/Preview mode. Unlike the standalone sketch studio (which
 * always renders on white paper so its exported PNG is portable), a note follows the app theme:
 * a low-surface page with low-contrast ruled/grid/dotted guides derived from `onSurfaceVariant`.
 * The guides are painted **behind** the note text and ink; no extra data is stored — the template
 * is `SketchDocument.template`, already part of the encrypted note envelope.
 */
@Composable
internal fun NotePaperBackground(
    template: SketchTemplate,
    modifier: Modifier = Modifier,
) {
    val paper = MaterialTheme.colorScheme.surfaceContainerLowest
    val guide = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = GUIDE_ALPHA)
    Canvas(modifier.testTag(NOTE_PAPER_TAG)) {
        drawRect(color = paper)
        drawTemplateGuides(template = template, color = guide)
    }
}

/** Low-contrast paper guides; blank draws just the page colour. */
internal fun DrawScope.drawTemplateGuides(template: SketchTemplate, color: Color) {
    if (template == SketchTemplate.BLANK) return
    val width = size.width
    val height = size.height
    if (width <= 0f || height <= 0f) return
    val step = RULE_SPACING.toPx()
    val lineWidth = 1.dp.toPx()
    when (template) {
        SketchTemplate.BLANK -> Unit

        SketchTemplate.RULED -> {
            var y = step
            while (y < height) {
                drawLine(color = color, start = Offset(0f, y), end = Offset(width, y), strokeWidth = lineWidth)
                y += step
            }
        }

        SketchTemplate.GRID -> {
            var x = step
            while (x < width) {
                drawLine(color = color, start = Offset(x, 0f), end = Offset(x, height), strokeWidth = lineWidth)
                x += step
            }
            var y = step
            while (y < height) {
                drawLine(color = color, start = Offset(0f, y), end = Offset(width, y), strokeWidth = lineWidth)
                y += step
            }
        }

        SketchTemplate.DOTTED -> {
            var y = step
            while (y < height) {
                var x = step
                while (x < width) {
                    drawCircle(color = color, radius = DOT_RADIUS.toPx(), center = Offset(x, y))
                    x += step
                }
                y += step
            }
        }
    }
}

/** Opacity of the paper guides; subtle enough to read text over them in both themes. */
private const val GUIDE_ALPHA = 0.22f

private val RULE_SPACING = 30.dp
private val DOT_RADIUS = 1.dp
