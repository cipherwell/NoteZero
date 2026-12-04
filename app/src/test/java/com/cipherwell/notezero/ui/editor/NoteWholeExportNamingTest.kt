package com.cipherwell.notezero.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the whole-note export file-name helpers.
 *
 * The suggested SAF name is the only title-derived value the whole-note flow exposes; it must be
 * `<title>-note.png/pdf`, bounded and path-separator-free, with the neutral `note.png/pdf` fallback
 * for blank titles.
 */
class NoteWholeExportNamingTest {

    @Test
    fun `blank titles fall back to the neutral note name`() {
        assertEquals("note.png", noteWholeExportPngName(""))
        assertEquals("note.pdf", noteWholeExportPdfName(""))
        assertEquals("note.png", noteWholeExportPngName("   "))
        assertEquals("note.pdf", noteWholeExportPdfName("\t\n"))
    }

    @Test
    fun `a normal title is suffixed with the note marker and extension`() {
        assertEquals("My note-note.png", noteWholeExportPngName("My note"))
        assertEquals("My note-note.pdf", noteWholeExportPdfName("My note"))
        assertEquals("Weekly notes-note.png", noteWholeExportPngName("  Weekly notes  "))
    }

    @Test
    fun `path separators and control characters become underscores`() {
        assertEquals("a_b_c-note.png", noteWholeExportPngName("a/b\\c"))
        assertEquals("notes_2026-note.pdf", noteWholeExportPdfName("notes\n2026"))
        val name = noteWholeExportPngName("../etc/passwd\u0000")
        assertFalse(name.contains('/'))
        assertFalse(name.contains('\\'))
        assertFalse(name.contains('\u0000'))
        assertEquals(".._etc_passwd_-note.png", name)
    }

    @Test
    fun `a known image or pdf extension is dropped before the note suffix`() {
        assertEquals("Scan-note.png", noteWholeExportPngName("Scan.png"))
        assertEquals("Scan-note.pdf", noteWholeExportPdfName("Scan.png"))
        assertEquals("Report-note.pdf", noteWholeExportPdfName("Report.PDF"))
    }

    @Test
    fun `a very long title is bounded before the note suffix is added`() {
        val title = "x".repeat(10_000)
        val png = noteWholeExportPngName(title)

        assertTrue(png.endsWith("-note.png"))
        assertEquals(NOTE_WHOLE_EXPORT_MAX_BASE_LENGTH + "-note.png".length, png.length)
    }

    @Test
    fun `a title that is only dots falls back to the neutral name`() {
        assertEquals("note.png", noteWholeExportPngName("..."))
        assertEquals("note.pdf", noteWholeExportPdfName("."))
    }
}
