package com.cipherwell.notezero.ui.sketch

import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.cipherwell.notezero.model.SketchDocument
import com.cipherwell.notezero.model.SketchInk
import com.cipherwell.notezero.model.SketchInkKind
import com.cipherwell.notezero.model.SketchPoint
import com.cipherwell.notezero.model.SketchShape
import com.cipherwell.notezero.model.SketchShapeKind
import com.cipherwell.notezero.model.SketchStroke
import com.cipherwell.notezero.model.SketchTemplate
import com.cipherwell.notezero.model.SketchWidth
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Device/emulator tests for the real flattened export encoders (PNG + PDF).
 *
 * Robolectric covers the studio flow with fakes; these tests exercise the actual platform
 * `Bitmap`/PNG encoder and `android.graphics.pdf.PdfDocument`/`PdfRenderer`: the PNG must carry a
 * real signature and decode inside the preview bound, the PDF must be accepted by the platform
 * renderer as exactly one A4 page, an empty document must fail closed (null, no file), and the
 * renderers must never create a plaintext cache/file of their own. A short-lived file under the
 * instrumentation cache dir is used only to hand the PDF bytes to `PdfRenderer` (which needs a
 * seekable descriptor) and is deleted in `finally`.
 */
@RunWith(AndroidJUnit4::class)
class SketchExportInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val renderer = AndroidSketchExportRenderer()

    private fun stroke(
        from: SketchPoint,
        to: SketchPoint,
        ink: SketchInk = SketchInk.BLACK,
        width: SketchWidth = SketchWidth.MEDIUM,
        kind: SketchInkKind = SketchInkKind.PEN,
    ): SketchStroke = SketchStroke(listOf(from, to), ink, width, kind)

    private fun document(): SketchDocument = SketchDocument(
        template = SketchTemplate.GRID,
        strokes = listOf(
            stroke(SketchPoint(0.1f, 0.2f), SketchPoint(0.8f, 0.7f)),
            stroke(
                from = SketchPoint(0.2f, 0.8f),
                to = SketchPoint(0.7f, 0.3f),
                ink = SketchInk.ORANGE,
                width = SketchWidth.BOLD,
                kind = SketchInkKind.HIGHLIGHTER,
            ),
        ),
        shapes = listOf(
            SketchShape(
                kind = SketchShapeKind.ELLIPSE,
                start = SketchPoint(0.3f, 0.3f),
                end = SketchPoint(0.9f, 0.9f),
                ink = SketchInk.BLUE,
                width = SketchWidth.THIN,
            ),
            SketchShape(
                kind = SketchShapeKind.ARROW,
                start = SketchPoint(0.1f, 0.1f),
                end = SketchPoint(0.5f, 0.4f),
                ink = SketchInk.RED,
                width = SketchWidth.MEDIUM,
            ),
        ),
    )

    @Test
    fun realRendererProducesAValidBoundedPng() {
        val png = renderer.renderPng(document())
        assertNotNull("the real export renderer must produce PNG bytes", png)
        assertTrue(png!!.size > 8)
        // Real PNG signature, not a stub array.
        assertEquals(0x89.toByte(), png[0])
        assertEquals('P'.code.toByte(), png[1])
        assertEquals('N'.code.toByte(), png[2])
        assertEquals('G'.code.toByte(), png[3])

        val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size)
        assertNotNull("the platform decoder must accept the exported PNG", bitmap)
        bitmap!!
        try {
            assertTrue(
                "bounded by the preview long edge, was ${bitmap.width}x${bitmap.height}",
                bitmap.width in 1..SketchRenderer.MAX_DIMENSION_PX &&
                    bitmap.height in 1..SketchRenderer.MAX_DIMENSION_PX,
            )
            assertTrue("A4 portrait page", bitmap.height > bitmap.width)
            assertTrue(
                "A4 ratio, was ${bitmap.width}x${bitmap.height}",
                abs(bitmap.width.toFloat() / bitmap.height - SketchDocument.PAGE_ASPECT_RATIO) < 0.01f,
            )
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun realRendererProducesOneA4PagePdf() {
        val pdf = renderer.renderPdf(document())
        assertNotNull("the real export renderer must produce PDF bytes", pdf)
        assertTrue("PDF header", pdf!!.size > 16)
        assertEquals('%'.code.toByte(), pdf[0])
        assertEquals('P'.code.toByte(), pdf[1])
        assertEquals('D'.code.toByte(), pdf[2])
        assertEquals('F'.code.toByte(), pdf[3])

        // PdfRenderer needs a seekable descriptor, so hand it the bytes through a short-lived
        // instrumentation-only file (deleted in finally; the production renderer never writes).
        val file = File(context.cacheDir, "sketch-export-test-${System.nanoTime()}.pdf")
        try {
            file.writeBytes(pdf)
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { pdfRenderer ->
                    assertEquals("one A4 page per sketch", 1, pdfRenderer.pageCount)
                    pdfRenderer.openPage(0).use { page ->
                        assertEquals(
                            AndroidSketchExportRenderer.PDF_PAGE_WIDTH_PT,
                            page.width,
                        )
                        assertEquals(
                            AndroidSketchExportRenderer.PDF_PAGE_HEIGHT_PT,
                            page.height,
                        )
                    }
                }
            }
        } finally {
            file.delete()
            assertTrue("the temporary PDF must be removed", !file.exists())
        }
    }

    @Test
    fun emptyDocumentsFailClosedForBothFormats() {
        assertNull(renderer.renderPng(SketchDocument()))
        assertNull(renderer.renderPdf(SketchDocument()))
        // A template alone is still an empty sketch: no flattened copy is produced.
        assertNull(renderer.renderPng(SketchDocument(template = SketchTemplate.GRID)))
        assertNull(renderer.renderPdf(SketchDocument(template = SketchTemplate.RULED)))
    }

    @Test
    fun aHostileMaximumSizeSketchNeverCrashesAndStaysBounded() {
        // The frozen model bounds: 2,000 strokes / 100,000 points / 500 shapes.
        val strokes = (0 until SketchDocument.MAX_STROKES).map { index ->
            SketchStroke(
                points = listOf(
                    SketchPoint(0.01f, (index % 100) / 100f),
                    SketchPoint(0.99f, 1f - (index % 100) / 100f),
                ),
                ink = SketchInk.entries[index % SketchInk.entries.size],
                width = SketchWidth.entries[index % SketchWidth.entries.size],
                kind = if (index % 2 == 0) SketchInkKind.PEN else SketchInkKind.HIGHLIGHTER,
            )
        }
        val shapes = (0 until SketchDocument.MAX_SHAPES).map { index ->
            SketchShape(
                kind = SketchShapeKind.entries[index % SketchShapeKind.entries.size],
                start = SketchPoint(0.05f, 0.05f),
                end = SketchPoint(0.9f, 0.9f),
                ink = SketchInk.PURPLE,
                width = SketchWidth.THIN,
            )
        }
        val hostile = SketchDocument(
            template = SketchTemplate.DOTTED,
            strokes = strokes,
            shapes = shapes,
        )

        val png = renderer.renderPng(hostile)
        assertNotNull("a maximum-size document still exports", png)
        val pdf = renderer.renderPdf(hostile)
        assertNotNull("a maximum-size document still exports as a PDF", pdf)
        assertTrue(pdf!!.size > 8)
    }

    @Test
    fun exportRendersInMemoryWithoutWritingPlaintextFiles() {
        val filesBefore = context.filesDir.walkTopDown().count()
        val cacheBefore = context.cacheDir.walkTopDown().count()

        assertNotNull(renderer.renderPng(document()))
        assertNotNull(renderer.renderPdf(document()))

        // The renderer has no Context by construction: it cannot create a plaintext cache file.
        assertEquals(filesBefore, context.filesDir.walkTopDown().count())
        assertEquals(cacheBefore, context.cacheDir.walkTopDown().count())
    }
}
