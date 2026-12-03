package com.cipherwell.notezero.ui.editor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Backing out of the editor trashes only notes that never got content. Attachments and the
 * encrypted note ink layer are content: a note with a drawing/photo/file/ink and no text must
 * survive (device QA finding).
 */
class EditorLeaveTest {

    private fun shouldTrash(
        title: String = "",
        body: String = "",
        attachmentCount: Int = 0,
        loading: Boolean = false,
        missing: Boolean = false,
        sessionCleared: Boolean = false,
        hasInk: Boolean = false,
    ) = shouldTrashOnLeave(title, body, attachmentCount, loading, missing, sessionCleared, hasInk)

    @Test
    fun `brand-new blank note is trashed on leave`() {
        assertTrue(shouldTrash())
    }

    @Test
    fun `note with a title is kept`() {
        assertFalse(shouldTrash(title = "Shopping"))
    }

    @Test
    fun `note with a body is kept`() {
        assertFalse(shouldTrash(body = "milk"))
    }

    @Test
    fun `attachment-only note is kept`() {
        assertFalse(shouldTrash(attachmentCount = 1))
        assertFalse(shouldTrash(title = "", body = "", attachmentCount = 3))
    }

    @Test
    fun `ink-only note is kept`() {
        assertFalse(shouldTrash(hasInk = true))
        assertFalse(shouldTrash(title = "", body = "", attachmentCount = 0, hasInk = true))
    }

    @Test
    fun `ink does not keep a note that was never supposed to be saved`() {
        // A cleared session is not "empty": the vault is locked and nothing may be written.
        assertFalse(shouldTrash(hasInk = true, sessionCleared = true))
        assertFalse(shouldTrash(hasInk = true, loading = true))
        assertFalse(shouldTrash(hasInk = true, missing = true))
    }

    @Test
    fun `loading, missing or cleared-session notes are never touched`() {
        assertFalse(shouldTrash(loading = true))
        assertFalse(shouldTrash(missing = true))
        assertFalse(shouldTrash(sessionCleared = true))
    }
}
