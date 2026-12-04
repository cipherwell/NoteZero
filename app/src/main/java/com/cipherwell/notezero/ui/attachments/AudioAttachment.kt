package com.cipherwell.notezero.ui.attachments

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.cipherwell.notezero.R
import com.cipherwell.notezero.data.VaultStatus
import com.cipherwell.notezero.model.AttachmentRef
import com.cipherwell.notezero.ui.theme.NoteZeroShapes
import com.cipherwell.notezero.ui.theme.NoteZeroSpacing
import com.cipherwell.notezero.ui.theme.NoteZeroType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Pure formatting/naming arithmetic for encrypted audio attachments.
 *
 * The display name is deliberately fixed-shape (`Recording-<epoch millis>.m4a`) so no
 * user/provider input reaches the encrypted envelope, and the picker is never involved.
 * Recording duration is UI metadata only: it shapes the on-screen timer, not the stored
 * attachment, so the payload stays identical to any other encrypted attachment.
 */
object AudioFormat {

    /** MIME type stored with the encrypted attachment (`audio/mp4` for AAC in an MP4 container). */
    const val MIME_TYPE: String = "audio/mp4"

    /** File extension for the sanitized display name. */
    const val EXTENSION: String = "m4a"

    /** Sanitized, fixed-shape display name: `Recording-<timestamp>.m4a`. */
    fun fileName(timestampMs: Long): String = "Recording-$timestampMs.$EXTENSION"

    /** Compact recording timer, `m:ss` (locale-independent). */
    fun elapsed(durationMs: Long): String {
        val totalSeconds = (durationMs.coerceAtLeast(0L) / 1_000L)
        return String.format(Locale.US, "%d:%02d", totalSeconds / 60L, totalSeconds % 60L)
    }

    /** True when [mimeType] is audio and must be opened in the in-memory player. */
    fun isAudio(mimeType: String): Boolean = mimeType.startsWith("audio/", ignoreCase = true)
}

// =============================================================================
// Microphone permission seam
// =============================================================================

/**
 * Runtime `RECORD_AUDIO` permission seam. Production resolves it through the Compose
 * activity-result launcher in [rememberAudioPermission]; tests inject a fake so the
 * disclosure/denial paths are deterministic and never touch a real device prompt.
 *
 * The permission is requested only after the explicit disclosure dialog is confirmed.
 */
interface AudioPermission {
    fun isGranted(): Boolean

    fun request(onResult: (Boolean) -> Unit)
}

/** Production permission helper backed by the platform runtime-permission prompt. */
@Composable
fun rememberAudioPermission(): AudioPermission {
    val context = LocalContext.current
    val pendingCallback = remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val callback = pendingCallback.value
        pendingCallback.value = null
        callback?.invoke(granted)
    }
    return remember(context, launcher) {
        object : AudioPermission {
            override fun isGranted(): Boolean = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED

            override fun request(onResult: (Boolean) -> Unit) {
                pendingCallback.value = onResult
                launcher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
}

/** Remembers one production recorder for the lifetime of the attachment strip. */
@Composable
fun rememberAudioRecorder(): AudioRecorder {
    val context = LocalContext.current.applicationContext
    return remember(context) { MediaRecorderAudioRecorder(context) }
}

// =============================================================================
// Recording dialogs
// =============================================================================

/**
 * Explicit privacy disclosure shown before any microphone use. Recording never starts
 * from the menu directly: the user must read this and confirm.
 */
@Composable
internal fun AudioRecordDisclosureDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("audio_record_disclosure"),
        title = {
            Text(
                text = stringResource(R.string.audio_record_disclosure_title),
                style = NoteZeroType.Heading,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.audio_record_disclosure),
                style = NoteZeroType.Body,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier
                    .heightIn(min = NoteZeroSpacing.minTarget)
                    .testTag("audio_record_disclosure_confirm"),
            ) {
                Text(stringResource(R.string.audio_record_start), style = NoteZeroType.Button)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = NoteZeroSpacing.minTarget)
                    .testTag("audio_record_disclosure_cancel"),
            ) {
                Text(stringResource(R.string.common_cancel), style = NoteZeroType.Button)
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        shape = NoteZeroShapes.sheet,
    )
}

/**
 * In-progress recording dialog. Back/outside dismissal is routed to [onCancel], which
 * discards the capture — there is no path where dismissing the dialog silently saves.
 */
@Composable
internal fun AudioRecordingDialog(
    state: AudioRecorderState,
    onStop: () -> Unit,
    onCancel: () -> Unit,
) {
    val elapsed = (state as? AudioRecorderState.Recording)?.durationMs ?: 0L
    AlertDialog(
        onDismissRequest = onCancel,
        modifier = Modifier.testTag("audio_recording_dialog"),
        title = {
            Text(
                text = stringResource(R.string.audio_player_title),
                style = NoteZeroType.Heading,
            )
        },
        text = {
            Text(
                text = stringResource(R.string.audio_recording_status, AudioFormat.elapsed(elapsed)),
                style = NoteZeroType.Body,
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("audio_recording_status"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = onStop,
                modifier = Modifier
                    .heightIn(min = NoteZeroSpacing.minTarget)
                    .testTag("audio_record_stop"),
            ) {
                Text(stringResource(R.string.audio_record_stop), style = NoteZeroType.Button)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier
                    .heightIn(min = NoteZeroSpacing.minTarget)
                    .testTag("audio_record_cancel"),
            ) {
                Text(stringResource(R.string.audio_record_cancel), style = NoteZeroType.Button)
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        shape = NoteZeroShapes.sheet,
    )
}

// =============================================================================
// In-memory playback seam
// =============================================================================

/** Non-secret playback state for the audio overlay. */
enum class AudioPlayerState {
    /** No encoded bytes are loaded / the player was released. */
    IDLE,

    /** The decrypted bytes are being prepared for playback. */
    LOADING,

    /** Audio is playing. */
    PLAYING,

    /** Audio is paused at the current position. */
    PAUSED,

    /** Playback reached the end of the recording. */
    FINISHED,

    /** The decrypted bytes could not be decoded/prepared. */
    FAILED,
}

/**
 * Boundary around playback of a decrypted audio attachment. Production streams the
 * plaintext array through a [MediaDataSource] so **no decrypted temp file exists**; tests
 * inject a fake that records play/pause/stop calls.
 */
interface AudioPlayer {
    val state: StateFlow<AudioPlayerState>

    fun play()

    fun pause()

    /** Releases the platform player and zeroes the decrypted backing array. */
    fun stop()
}

/**
 * Production player: [MediaPlayer] fed by [ByteArrayMediaDataSource] over the decrypted
 * bytes. The bytes stay in memory for the whole playback and are zeroed on [stop].
 * Never writes a temp file, never logs content, and swallows platform failures as
 * [AudioPlayerState.FAILED] rather than throwing into the UI.
 */
class MediaPlayerAudioPlayer(private val bytes: ByteArray) : AudioPlayer {

    private val lock = Any()
    private val _state = MutableStateFlow<AudioPlayerState>(AudioPlayerState.LOADING)
    override val state: StateFlow<AudioPlayerState> = _state.asStateFlow()

    private var player: MediaPlayer? = null
    private var prepared = false
    private var playWhenPrepared = false
    private var released = false

    init {
        runCatching {
            val created = MediaPlayer()
            created.setDataSource(ByteArrayMediaDataSource(bytes))
            created.setOnPreparedListener {
                prepared = true
                if (playWhenPrepared) {
                    runCatching { it.start() }
                    _state.value = AudioPlayerState.PLAYING
                } else {
                    _state.value = AudioPlayerState.PAUSED
                }
            }
            created.setOnCompletionListener { _state.value = AudioPlayerState.FINISHED }
            created.setOnErrorListener { _, _, _ ->
                _state.value = AudioPlayerState.FAILED
                true
            }
            created.prepareAsync()
            player = created
        }.onFailure {
            _state.value = AudioPlayerState.FAILED
        }
    }

    override fun play() {
        synchronized(lock) {
            if (released) return
            if (!prepared) {
                playWhenPrepared = true
                return
            }
            val active = player ?: return
            runCatching {
                if (_state.value == AudioPlayerState.FINISHED) active.seekTo(0)
                active.start()
                _state.value = AudioPlayerState.PLAYING
            }.onFailure {
                _state.value = AudioPlayerState.FAILED
            }
        }
    }

    override fun pause() {
        synchronized(lock) {
            if (released || !prepared) return
            val active = player ?: return
            runCatching { active.pause() }
                .onSuccess { _state.value = AudioPlayerState.PAUSED }
                .onFailure { _state.value = AudioPlayerState.FAILED }
        }
    }

    override fun stop() {
        val active = synchronized(lock) {
            if (released) return
            released = true
            prepared = false
            playWhenPrepared = false
            val current = player
            player = null
            current
        }
        active?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        // The decrypted array must not outlive playback.
        bytes.fill(0)
        _state.value = AudioPlayerState.IDLE
    }
}

/**
 * Read-only [MediaDataSource] over a decrypted byte array. [close] is a no-op because
 * ownership of the array (and its zeroing) stays with [MediaPlayerAudioPlayer.stop].
 */
private class ByteArrayMediaDataSource(private val bytes: ByteArray) : MediaDataSource() {

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0L || position >= bytes.size) return -1
        if (buffer.size - offset < size) {
            throw IllegalArgumentException("buffer too small")
        }
        val available = minOf(size.toLong(), bytes.size - position).toInt()
        System.arraycopy(bytes, position.toInt(), buffer, offset, available)
        return available
    }

    override fun getSize(): Long = bytes.size.toLong()

    override fun close() {
        // No-op: the player owns the array lifetime.
    }
}

// =============================================================================
// Player overlay
// =============================================================================

/**
 * Full-screen in-memory audio player (`audio_player`). The caller already routed an
 * `audio/` attachment here; non-audio attachments keep using the generic viewer.
 *
 * The decrypted bytes live only in this composition: they are loaded with
 * [AttachmentController.loadBytes], streamed through [AudioPlayer], and zeroed when the
 * overlay is disposed or the vault locks. No temp/cache file is created.
 */
@Composable
fun AudioAttachmentScreen(
    controller: AttachmentController,
    noteId: String,
    attachment: AttachmentRef,
    onClose: () -> Unit,
    playerFactory: (ByteArray) -> AudioPlayer,
    modifier: Modifier = Modifier,
) {
    val vaultStatus by controller.vaultStatus.collectAsStateWithLifecycle()
    var player by remember(attachment.id) { mutableStateOf<AudioPlayer?>(null) }
    var loading by remember(attachment.id) { mutableStateOf(true) }
    var failed by remember(attachment.id) { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(attachment.id) {
        loading = true
        val bytes = controller.loadBytes(noteId, attachment.id, reportErrors = true)
        if (bytes != null) {
            player = playerFactory(bytes)
            failed = false
        } else {
            failed = true
        }
        loading = false
    }

    // Dispose: release the platform player and zero the decrypted bytes.
    val activePlayer = player
    DisposableEffect(activePlayer) {
        onDispose { activePlayer?.stop() }
    }

    // A vault lock must never leave decrypted audio playable.
    LaunchedEffect(vaultStatus) {
        if (vaultStatus != VaultStatus.UNLOCKED) {
            player?.stop()
            player = null
            onClose()
        }
    }

    // No background playback: pause on leave-foreground, stop on disposal.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player?.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    /** Releases the player (zeroing the decrypted bytes) before leaving the overlay. */
    val closePlayer: () -> Unit = {
        player?.stop()
        player = null
        onClose()
    }

    BackHandler { closePlayer() }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("audio_player"),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = NoteZeroSpacing.s,
                        end = NoteZeroSpacing.s,
                        top = NoteZeroSpacing.s,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = closePlayer,
                    modifier = Modifier
                        .size(NoteZeroSpacing.minTarget)
                        .testTag("audio_player_close"),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.audio_player_close),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = attachment.displayName,
                        style = NoteZeroType.FieldLabel,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("audio_player_title"),
                    )
                    Text(
                        text = stringResource(
                            R.string.attach_viewer_meta,
                            attachment.mimeType,
                            AttachmentFormat.size(attachment.sizeBytes),
                        ),
                        style = NoteZeroType.Caption,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(NoteZeroSpacing.l),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    loading -> CircularProgressIndicator()

                    failed -> Text(
                        text = stringResource(R.string.attach_open_error),
                        style = NoteZeroType.Callout,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("audio_player_error"),
                    )

                    else -> {
                        val currentPlayer = player
                        val playerState = currentPlayer
                            ?.state
                            ?.collectAsStateWithLifecycle()
                            ?.value
                            ?: AudioPlayerState.IDLE
                        val playing = playerState == AudioPlayerState.PLAYING
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = stringResource(R.string.audio_player_title),
                                style = NoteZeroType.Heading,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(NoteZeroSpacing.s))
                            TextButton(
                                onClick = {
                                    if (playing) currentPlayer?.pause() else currentPlayer?.play()
                                },
                                modifier = Modifier
                                    .heightIn(min = NoteZeroSpacing.minTarget)
                                    .testTag(if (playing) "audio_pause" else "audio_play"),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (playing) R.string.audio_pause else R.string.audio_play,
                                    ),
                                    style = NoteZeroType.Button,
                                )
                            }
                            if (playerState == AudioPlayerState.FAILED) {
                                Text(
                                    text = stringResource(R.string.attach_open_error),
                                    style = NoteZeroType.Caption,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
