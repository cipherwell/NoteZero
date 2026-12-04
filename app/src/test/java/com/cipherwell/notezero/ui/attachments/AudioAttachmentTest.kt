package com.cipherwell.notezero.ui.attachments

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.cipherwell.notezero.data.VaultStatus
import com.cipherwell.notezero.model.AttachmentRef
import com.cipherwell.notezero.ui.UiTestBase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric coverage for encrypted audio notes (increment 32).
 *
 * Every seam is injected: [FakeAudioRecorder] stands in for the microphone, [FakeAudioPlayer]
 * for MediaPlayer and [FakeAudioPermission] for the runtime prompt, so the whole disclosure →
 * permission → record → stop → encrypted-import → in-memory playback path is deterministic
 * and no real audio device, temp file or decrypted export is involved.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudioAttachmentTest : UiTestBase() {

    private lateinit var repository: FakeAttachmentRepository
    private lateinit var controller: AttachmentController
    private lateinit var controllerScope: CoroutineScope
    private lateinit var recorder: FakeAudioRecorder
    private lateinit var permission: FakeAudioPermission

    @Before
    fun setUpAudio() {
        repository = FakeAttachmentRepository()
        controllerScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        controller = AttachmentController(
            repository = repository,
            scope = controllerScope,
            ioDispatcher = UnconfinedTestDispatcher(),
        )
        recorder = FakeAudioRecorder()
        permission = FakeAudioPermission(granted = true)
        repository.seedNote("n1", body = "plain body")
    }

    @After
    fun tearDownAudio() {
        controllerScope.cancel()
    }

    private fun setStrip(
        attachments: List<AttachmentRef> = emptyList(),
    ) {
        setThemedContent {
            AttachmentStrip(
                controller = controller,
                noteId = "n1",
                attachments = attachments,
                onOpen = {},
                recorder = recorder,
                audioPermission = permission,
            )
        }
        composeRule.waitForIdle()
    }

    private fun openDisclosure() {
        composeRule.onNodeWithTag("attachment_add").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("attachment_record_audio").performClick()
        composeRule.waitForIdle()
    }

    private fun confirmDisclosure() {
        composeRule.onNodeWithTag("audio_record_disclosure").assertExists()
        composeRule.onNodeWithTag("audio_record_disclosure_confirm").performClick()
        composeRule.waitForIdle()
    }

    private fun startRecordingThroughUi() {
        setStrip()
        openDisclosure()
        confirmDisclosure()
        composeRule.onNodeWithTag("audio_recording_dialog").assertExists()
        assertEquals(1, recorder.startCalls)
    }

    // =========================================================================
    // Disclosure + permission
    // =========================================================================

    @Test
    fun `record audio menu opens the disclosure before touching the microphone`() {
        setStrip()
        openDisclosure()

        composeRule.onNodeWithTag("audio_record_disclosure").assertExists()
        composeRule.onNodeWithText("Record audio?").assertExists()
        // The menu tap alone must not start capture or ask for permission.
        assertEquals(0, recorder.startCalls)
        assertEquals(0, permission.requestCalls)
    }

    @Test
    fun `permission denial shows the non-secret notice and records nothing`() {
        permission = FakeAudioPermission(granted = false, grantOnRequest = false)
        setStrip()
        openDisclosure()
        confirmDisclosure()

        assertEquals(1, permission.requestCalls)
        assertEquals(0, recorder.startCalls)
        composeRule.onNodeWithTag("audio_record_permission_denied").assertExists()
        composeRule.onNodeWithTag("audio_recording_dialog").assertDoesNotExist()
        assertEquals(0, repository.importCalls)
    }

    @Test
    fun `permission granted at the prompt starts recording`() {
        permission = FakeAudioPermission(granted = false, grantOnRequest = true)
        setStrip()
        openDisclosure()
        confirmDisclosure()

        assertEquals(1, permission.requestCalls)
        assertEquals(1, recorder.startCalls)
        composeRule.onNodeWithTag("audio_recording_dialog").assertExists()
    }

    // =========================================================================
    // Stop → encrypted import
    // =========================================================================

    @Test
    fun `stop imports exactly one encrypted audio attachment and deletes the temp capture`() {
        startRecordingThroughUi()

        composeRule.onNodeWithTag("audio_recording_status")
            .assertTextContains("0:00", substring = true)
        composeRule.onNodeWithTag("audio_record_stop").performClick()
        composeRule.waitForIdle()

        assertEquals(1, recorder.stopCalls)
        // The fake deletes its ephemeral capture on stop: nothing is left to persist.
        assertFalse(recorder.tempFilePresent)

        val imported = repository.item("n1")!!.attachments
        assertEquals(1, imported.size)
        val ref = imported.single()
        assertEquals("audio/mp4", ref.mimeType)
        assertTrue(ref.displayName.matches(Regex("Recording-\\d+\\.m4a")))
        assertEquals(recorder.recordingBytes.size.toLong(), ref.sizeBytes)
        assertNotNull(repository.blob("n1", ref.id))
        assertEquals(1, repository.importCalls)

        // The caller-owned recording array is zeroed after the encrypted import.
        val returned = recorder.lastStopBytes!!
        assertArrayEquals(ByteArray(recorder.recordingBytes.size), returned)
        composeRule.onNodeWithTag("audio_recording_dialog").assertDoesNotExist()
    }

    @Test
    fun `cancel discards the recording without importing anything`() {
        startRecordingThroughUi()

        composeRule.onNodeWithTag("audio_record_cancel").performClick()
        composeRule.waitForIdle()

        assertEquals(1, recorder.cancelCalls)
        assertEquals(0, recorder.stopCalls)
        assertFalse(recorder.tempFilePresent)
        assertEquals(0, repository.importCalls)
        assertTrue(repository.item("n1")!!.attachments.isEmpty())
        composeRule.onNodeWithTag("audio_recording_dialog").assertDoesNotExist()
    }

    @Test
    fun `vault lock cancels an active recording`() {
        startRecordingThroughUi()

        repository.setStatus(VaultStatus.LOCKED)
        composeRule.waitForIdle()

        assertTrue(recorder.cancelCalls >= 1)
        assertFalse(recorder.tempFilePresent)
        composeRule.onNodeWithTag("audio_recording_dialog").assertDoesNotExist()
        assertEquals(0, repository.importCalls)
    }

    @Test
    fun `disposing the editor cancels an active recording`() {
        val visible = mutableStateOf(true)
        setThemedContent {
            if (visible.value) {
                AttachmentStrip(
                    controller = controller,
                    noteId = "n1",
                    attachments = emptyList(),
                    onOpen = {},
                    recorder = recorder,
                    audioPermission = permission,
                )
            }
        }
        composeRule.waitForIdle()
        openDisclosure()
        confirmDisclosure()
        composeRule.onNodeWithTag("audio_recording_dialog").assertExists()

        visible.value = false
        composeRule.waitForIdle()

        assertTrue(recorder.cancelCalls >= 1)
        assertFalse(recorder.tempFilePresent)
        assertEquals(0, repository.importCalls)
    }

    // =========================================================================
    // In-memory playback
    // =========================================================================

    @Test
    fun `audio attachment opens the in-memory player and supports play pause close`() {
        val audio = repository.seedAttachment(
            noteId = "n1",
            displayName = "Recording-1.m4a",
            mimeType = "audio/mp4",
            bytes = FAKE_M4A,
        )
        var player: FakeAudioPlayer? = null
        var closed = false
        val visible = mutableStateOf(true)
        setThemedContent {
            if (visible.value) {
                AttachmentViewerScreen(
                    controller = controller,
                    noteId = "n1",
                    attachment = audio,
                    onClose = {
                        closed = true
                        visible.value = false
                    },
                    playerFactory = { bytes ->
                        FakeAudioPlayer(bytes).also { player = it }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("audio_player").assertExists()
        composeRule.waitUntil(timeoutMillis = 5_000) { player != null }
        val active = player!!
        assertArrayEquals(FAKE_M4A, active.data)
        // Decrypted bytes came through controller.loadBytes, not a temp file.
        assertEquals(1, repository.attachmentBytesCalls)

        composeRule.onNodeWithTag("audio_play").performClick()
        composeRule.waitForIdle()
        assertEquals(1, active.playCalls)

        composeRule.onNodeWithTag("audio_pause").assertExists().performClick()
        composeRule.waitForIdle()
        assertEquals(1, active.pauseCalls)

        composeRule.onNodeWithTag("audio_player_close").performClick()
        composeRule.waitForIdle()
        assertEquals(1, active.stopCalls)
        assertTrue(closed)
        composeRule.onNodeWithTag("audio_player").assertDoesNotExist()
    }

    @Test
    fun `vault lock stops playback and closes the player`() {
        val audio = repository.seedAttachment(
            noteId = "n1",
            displayName = "Recording-2.m4a",
            mimeType = "audio/mp4",
            bytes = FAKE_M4A,
        )
        var player: FakeAudioPlayer? = null
        var closed = false
        val visible = mutableStateOf(true)
        setThemedContent {
            if (visible.value) {
                AttachmentViewerScreen(
                    controller = controller,
                    noteId = "n1",
                    attachment = audio,
                    onClose = {
                        closed = true
                        visible.value = false
                    },
                    playerFactory = { bytes -> FakeAudioPlayer(bytes).also { player = it } },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 5_000) { player != null }
        val active = player!!

        repository.setStatus(VaultStatus.LOCKED)
        composeRule.waitForIdle()

        assertTrue(active.stopCalls >= 1)
        assertTrue(closed)
        composeRule.onNodeWithTag("audio_player").assertDoesNotExist()
    }

    @Test
    fun `non-audio attachments keep the generic viewer`() {
        val report = repository.seedAttachment(
            noteId = "n1",
            displayName = "report.pdf",
            mimeType = "application/pdf",
            bytes = byteArrayOf(1, 2, 3, 4),
        )
        setThemedContent {
            AttachmentViewerScreen(
                controller = controller,
                noteId = "n1",
                attachment = report,
                onClose = {},
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("attachment_viewer").assertExists()
        composeRule.onNodeWithTag("audio_player").assertDoesNotExist()
    }

    private companion object {
        /** Tiny in-memory AAC/MPEG_4-shaped payload; never decoded in these tests. */
        val FAKE_M4A: ByteArray = byteArrayOf(
            0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x4D, 0x34, 0x41, 0x20,
        )
    }
}

/** Deterministic recorder double: tracks lifecycle calls and ephemeral-capture cleanup. */
private class FakeAudioRecorder(
    val recordingBytes: ByteArray = byteArrayOf(0x00, 0x00, 0x00, 0x18, 0x66, 0x74),
) : AudioRecorder {

    private val _state = MutableStateFlow<AudioRecorderState>(AudioRecorderState.Idle)
    override val state: StateFlow<AudioRecorderState> = _state.asStateFlow()

    var startCalls: Int = 0
        private set
    var stopCalls: Int = 0
        private set
    var cancelCalls: Int = 0
        private set

    /** Stands in for the app-private cache file; must be false after stop/cancel. */
    var tempFilePresent: Boolean = false
        private set

    /** The exact array handed to the caller, so tests can assert it is zeroed. */
    var lastStopBytes: ByteArray? = null
        private set

    override suspend fun start(): Boolean {
        startCalls += 1
        tempFilePresent = true
        _state.value = AudioRecorderState.Recording(0L)
        return true
    }

    override suspend fun stop(): ByteArray? {
        stopCalls += 1
        tempFilePresent = false
        val bytes = recordingBytes.copyOf()
        lastStopBytes = bytes
        _state.value = AudioRecorderState.Finished
        return bytes
    }

    override fun cancel() {
        cancelCalls += 1
        tempFilePresent = false
        _state.value = AudioRecorderState.Idle
    }
}

/** Deterministic runtime-permission double; [grantOnRequest] models the user's answer. */
private class FakeAudioPermission(
    private var granted: Boolean,
    private val grantOnRequest: Boolean = granted,
) : AudioPermission {

    var requestCalls: Int = 0
        private set

    override fun isGranted(): Boolean = granted

    override fun request(onResult: (Boolean) -> Unit) {
        requestCalls += 1
        if (grantOnRequest) granted = true
        onResult(granted)
    }
}

/** Deterministic playback double that keeps the decrypted array it was handed. */
private class FakeAudioPlayer(val data: ByteArray) : AudioPlayer {

    private val _state = MutableStateFlow(AudioPlayerState.PAUSED)
    override val state: StateFlow<AudioPlayerState> = _state.asStateFlow()

    var playCalls: Int = 0
        private set
    var pauseCalls: Int = 0
        private set
    var stopCalls: Int = 0
        private set

    override fun play() {
        playCalls += 1
        _state.value = AudioPlayerState.PLAYING
    }

    override fun pause() {
        pauseCalls += 1
        _state.value = AudioPlayerState.PAUSED
    }

    private var stopped = false

    override fun stop() {
        if (stopped) return
        stopped = true
        stopCalls += 1
        _state.value = AudioPlayerState.IDLE
    }
}
