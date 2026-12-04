package com.cipherwell.notezero.ui.editor

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.cipherwell.notezero.model.SketchDocument
import com.cipherwell.notezero.model.SketchInk
import com.cipherwell.notezero.model.SketchShapeKind
import com.cipherwell.notezero.model.SketchWidth
import com.cipherwell.notezero.ui.sketch.SketchTool
import com.cipherwell.notezero.ui.theme.NoteZeroTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NoteInkOverlayGestureTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun twoPointerPinchReportsATransform() {
        var transforms = 0
        var strokes = 0
        compose.setContent {
            NoteZeroTheme {
                NoteInkOverlay(
                    document = SketchDocument(),
                    tool = SketchTool.PEN,
                    shapeKind = SketchShapeKind.LINE,
                    ink = SketchInk.BLACK,
                    width = SketchWidth.MEDIUM,
                    interactive = true,
                    onTwoFingerTransform = { _, _ -> transforms += 1 },
                    onStroke = { strokes += 1 },
                    onShape = { _, _ -> },
                    onErase = {},
                    onLasso = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("editor_ink_layer").performTouchInput {
            down(0, Offset(100f, 200f))
            down(1, Offset(220f, 200f))
            moveBy(0, Offset(-40f, 0f))
            moveBy(1, Offset(40f, 0f))
            up(0)
            up(1)
        }
        compose.waitForIdle()
        assertTrue("expected pinch transform, got $transforms", transforms > 0)
        assertTrue("pinch must not draw", strokes == 0)
    }
}
