package com.cipherwell.notezero.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the ink-inclusive page-export file-name helpers.
 *
 * The suggested SAF name is the only title-derived value the page-export flow exposes; it must
 * be `<title>-page.png/pdf`, bounded, path-separator-free and fall back to the neutral
 * `note-page` name for blank titles. No Android types are involved, so these run without
 * Robolectric.
 */
class NotePageExportNamingTest {

    @Test
    fun `blank titles fall back to the neutral note-page name`() {
        assertEquals("note-page.png", notePageExportPngName(""))
        assertEquals("note-page.pdf", notePageExportPdfName(""))
        assertEquals("note-page.png", notePageExportPngName("   "))
        assertEquals("note-page.pdf", notePageExportPdfName("\t\n"))
        assertEquals(NOTE_PAGE_EXPORT_FALLBACK_BASE, notePageExportBase(""))
    }

    @Test
    fun `a normal title is suffixed with the page marker and extension`() {
        assertEquals("My note-page.png", notePageExportPngName("My note"))
        assertEquals("My note-page.pdf", notePageExportPdfName("My note"))
        // Surrounding whitespace is trimmed, interior whitespace is kept.
        assertEquals("Weekly notes-page.png", notePageExportPngName("  Weekly notes  "))
    }

    @Test
    fun `path separators control and reserved characters become underscores`() {
        assertEquals("a_b_c-page.png", notePageExportPngName("a/b\\c"))
        assertEquals("notes_2026-page.pdf", notePageExportPdfName("notes\n2026"))
        assertEquals("a_b_c_d_e_f_g_h_i-page.png", notePageExportPngName("a:b*c?d\"e<f>g|h\ti"))
        // No path separator of any kind survives in the suggestion.
        val name = notePageExportPngName("../etc/passwd\u0000")
        assertFalse(name.contains('/'))
        assertFalse(name.contains('\\'))
        assertFalse(name.contains('\u0000'))
        assertEquals(".._etc_passwd_-page.png", name)
    }

    @Test
    fun `a known image or pdf extension is dropped before the page suffix`() {
        assertEquals("Scan-page.png", notePageExportPngName("Scan.png"))
        assertEquals("Scan-page.pdf", notePageExportPdfName("Scan.png"))
        assertEquals("Report-page.pdf", notePageExportPdfName("Report.PDF"))
        assertEquals("Report-page.png", notePageExportPngName("Report.pdf"))
        // Only one trailing extension is treated as an extension, the rest stays in the name.
        assertEquals("a.png-page.png", notePageExportPngName("a.png.png"))
    }

    @Test
    fun `a very long title is bounded before the page suffix is added`() {
        val title = "x".repeat(10_000)
        val png = notePageExportPngName(title)
        val pdf = notePageExportPdfName(title)

        assertEquals(NOTE_PAGE_EXPORT_MAX_BASE_LENGTH, notePageExportBase(title).length)
        assertTrue(png.endsWith("-page.png"))
        assertTrue(pdf.endsWith("-page.pdf"))
        assertEquals(NOTE_PAGE_EXPORT_MAX_BASE_LENGTH + "-page.png".length, png.length)
        assertEquals(NOTE_PAGE_EXPORT_MAX_BASE_LENGTH + "-page.pdf".length, pdf.length)
    }

    @Test
    fun `a title that is only dots falls back to the neutral name`() {
        assertEquals("note-page.png", notePageExportPngName("..."))
        assertEquals("note-page.png", notePageExportPngName("."))
    }
}
