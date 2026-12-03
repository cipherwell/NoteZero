package com.cipherwell.notezero.ui.sketch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the flattened-export file-name helpers.
 *
 * The suggested SAF name is the only title-derived value the export flow exposes; it must be
 * bounded, extension-correct, path-separator-free and must fall back to a neutral name for blank
 * titles. No Android types are involved, so these run without Robolectric.
 */
class SketchExportNamingTest {

    @Test
    fun `blank titles fall back to the neutral drawing name`() {
        assertEquals("drawing-sketch.png", sketchExportPngName(""))
        assertEquals("drawing-sketch.pdf", sketchExportPdfName(""))
        assertEquals("drawing-sketch.png", sketchExportPngName("   "))
        assertEquals("drawing-sketch.pdf", sketchExportPdfName("\t\n"))
        assertEquals(SKETCH_EXPORT_FALLBACK_BASE, sketchExportBase(""))
    }

    @Test
    fun `a normal title is suffixed with the sketch marker and extension`() {
        assertEquals("My sketch-sketch.png", sketchExportPngName("My sketch"))
        assertEquals("My sketch-sketch.pdf", sketchExportPdfName("My sketch"))
        // Surrounding whitespace is trimmed, interior whitespace is kept.
        assertEquals("Weekly notes-sketch.png", sketchExportPngName("  Weekly notes  "))
    }

    @Test
    fun `path separators and control characters become underscores`() {
        assertEquals("a_b_c-sketch.png", sketchExportPngName("a/b\\c"))
        assertEquals("notes_2026-sketch.pdf", sketchExportPdfName("notes\n2026"))
        // No path separator of any kind survives in the suggestion.
        val name = sketchExportPngName("../etc/passwd\u0000")
        assertFalse(name.contains('/'))
        assertFalse(name.contains('\\'))
        assertFalse(name.contains('\u0000'))
        assertEquals(".._etc_passwd_-sketch.png", name)
    }

    @Test
    fun `a known image or pdf extension is dropped before the sketch suffix`() {
        assertEquals("Scan-sketch.png", sketchExportPngName("Scan.png"))
        assertEquals("Scan-sketch.pdf", sketchExportPdfName("Scan.png"))
        assertEquals("Report-sketch.pdf", sketchExportPdfName("Report.PDF"))
        assertEquals("Report-sketch.png", sketchExportPngName("Report.pdf"))
        // Only one trailing extension is treated as an extension, the rest stays part of the name.
        assertEquals("a.png-sketch.png", sketchExportPngName("a.png.png"))
    }

    @Test
    fun `a very long title is bounded before the suffix is added`() {
        val title = "x".repeat(10_000)
        val png = sketchExportPngName(title)
        val pdf = sketchExportPdfName(title)

        val suffix = SKETCH_EXPORT_NAME_SUFFIX + SKETCH_EXPORT_PNG_EXTENSION
        assertTrue("bounded base, was ${png.length}", png.length <= SKETCH_EXPORT_MAX_BASE_LENGTH + suffix.length)
        assertEquals(SKETCH_EXPORT_MAX_BASE_LENGTH, sketchExportBase(title).length)
        assertTrue(png.endsWith("-sketch.png"))
        assertTrue(pdf.endsWith("-sketch.pdf"))
    }

    @Test
    fun `the bounded base never ends with a dangling space on both formats`() {
        val base = sketchExportBase("y".repeat(SKETCH_EXPORT_MAX_BASE_LENGTH) + "   tail")
        assertEquals(SKETCH_EXPORT_MAX_BASE_LENGTH, base.length)
        assertEquals(base, base.trim())
    }

    @Test
    fun `the fallback is used when only whitespace remains after sanitising`() {
        assertEquals(SKETCH_EXPORT_FALLBACK_BASE, sketchExportBase("   "))
        assertEquals("drawing-sketch.pdf", sketchExportPdfName(""))
        // Non-blank sanitised text (even punctuation) is kept: it is the user's own title.
        assertEquals("___", sketchExportBase("///"))
    }

    @Test
    fun `the constants describe the frozen suffix scheme`() {
        assertEquals("-sketch", SKETCH_EXPORT_NAME_SUFFIX)
        assertEquals(".png", SKETCH_EXPORT_PNG_EXTENSION)
        assertEquals(".pdf", SKETCH_EXPORT_PDF_EXTENSION)
        assertEquals(64, SKETCH_EXPORT_MAX_BASE_LENGTH)
        assertEquals("drawing", SKETCH_EXPORT_FALLBACK_BASE)
    }
}
