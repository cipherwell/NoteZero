package com.cipherwell.notezero.ui.attachments

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.cipherwell.notezero.data.AttachmentLimits
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Non-secret recorder state.
 *
 * [Recording.durationMs] is the elapsed wall-clock time since [AudioRecorder.start] (capped
 * at the 10 minute maximum); it is display/import metadata only and is never persisted in
 * the encrypted attachment payload.
 */
sealed interface AudioRecorderState {
    /** No recording has been started, or the last one was cancelled/released. */
    data object Idle : AudioRecorderState

    /** Microphone capture is running. */
    data class Recording(val durationMs: Long) : AudioRecorderState

    /** Capture completed and the encoded bytes are ready to be read exactly once. */
    data object Finished : AudioRecorderState

    /** Capture could not start, or the result exceeded the size limit. */
    data object Failed : AudioRecorderState
}

/**
 * Boundary around microphone capture so the recording UI is testable without a device.
 *
 * Contract:
 *  - [start] returns false (never throws) when capture cannot begin; the caller then shows
 *    a non-secret failure notice.
 *  - [stop] finalizes the capture and returns the encoded AAC/MPEG_4 bytes exactly once;
 *    the caller owns (and zeroes) that array. Returns null on failure.
 *  - [cancel] discards an in-flight capture and writes nothing.
 *
 * Implementations must never log audio, bytes or file paths.
 */
interface AudioRecorder {
    val state: StateFlow<AudioRecorderState>

    suspend fun start(): Boolean

    suspend fun stop(): ByteArray?

    fun cancel()

    companion object {
        /** Hard cap for one recording (10 minutes). */
        const val MAX_RECORDING_DURATION_MS: Long = 10L * 60L * 1_000L
    }
}

/**
 * Production recorder: AAC mono MPEG_4 written to an **app-private cache temp file**.
 *
 * The temp file is ephemeral plaintext (the OGG/AAC encoder needs a file sink); it exists
 * only between a successful [start] and the matching [stop]/[cancel], and every path
 * (stop, cancel, start failure, oversize result) overwrites it with zeros and deletes it
 * before returning. [stop] reads the encoded bytes into memory and hands them back; the
 * caller encrypts those bytes through [AttachmentController.importAudio], which zeroes the
 * array. No persistent file and no decrypted copy on disk survives the operation.
 *
 * Safety: every Android call is wrapped in `runCatching`, so a revoked permission, a busy
 * microphone or an encoder failure turns into `false`/`null` instead of an exception, and
 * nothing is ever logged.
 */
class MediaRecorderAudioRecorder(
    context: Context,
    private val maxDurationMs: Long = AudioRecorder.MAX_RECORDING_DURATION_MS,
) : AudioRecorder {

    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private var recorder: MediaRecorder? = null
    private var tempFile: File? = null
    private var ticker: Job? = null
    private var startedAtElapsedMs: Long = 0L

    private val _state = MutableStateFlow<AudioRecorderState>(AudioRecorderState.Idle)
    override val state: StateFlow<AudioRecorderState> = _state.asStateFlow()

    override suspend fun start(): Boolean = withContext(Dispatchers.Main.immediate) {
        synchronized(lock) {
            if (recorder != null) return@synchronized false
            val file = runCatching {
                File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, appContext.cacheDir)
            }.getOrNull()
            if (file == null) {
                failStart()
                return@synchronized false
            }
            val created = runCatching { newMediaRecorder(appContext) }.getOrNull()
            if (created == null) {
                wipeAndDelete(file)
                failStart()
                return@synchronized false
            }
            val configured = runCatching {
                created.setAudioSource(MediaRecorder.AudioSource.MIC)
                created.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                created.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                created.setAudioChannels(1)
                created.setAudioSamplingRate(AUDIO_SAMPLE_RATE_HZ)
                created.setAudioEncodingBitRate(AUDIO_BIT_RATE_BPS)
                created.setOutputFile(file.absolutePath)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    created.setMaxFileSize(AttachmentLimits.MAX_ATTACHMENT_BYTES)
                }
                created.setMaxDuration(maxDurationMs.toInt())
                created.prepare()
                created.start()
            }
            if (configured.isFailure) {
                runCatching { created.reset() }
                runCatching { created.release() }
                wipeAndDelete(file)
                failStart()
                return@synchronized false
            }
            recorder = created
            tempFile = file
            startedAtElapsedMs = SystemClock.elapsedRealtime()
            _state.value = AudioRecorderState.Recording(0L)
            ticker = scope.launch { tickDuration() }
            true
        }
    }

    override suspend fun stop(): ByteArray? {
        var mediaRecorder: MediaRecorder? = null
        var file: File? = null
        synchronized(lock) {
            ticker?.cancel()
            ticker = null
            mediaRecorder = recorder
            recorder = null
            file = tempFile
            tempFile = null
        }
        val stopped = mediaRecorder
        if (stopped != null) {
            withContext(Dispatchers.Main.immediate) {
                // A MediaRecorder that auto-stopped at the duration/size cap can make
                // stop() throw; the file is already finalized in that case.
                runCatching { stopped.stop() }
                runCatching { stopped.release() }
            }
        }
        val encodedFile = file
        if (encodedFile == null) {
            _state.value = AudioRecorderState.Idle
            return null
        }
        val bytes = withContext(Dispatchers.IO) {
            val read = runCatching { encodedFile.readBytes() }.getOrNull()
            wipeAndDelete(encodedFile)
            read
        }
        if (bytes == null || bytes.isEmpty() ||
            bytes.size.toLong() > AttachmentLimits.MAX_ATTACHMENT_BYTES
        ) {
            bytes?.fill(0)
            _state.value = AudioRecorderState.Failed
            return null
        }
        _state.value = AudioRecorderState.Finished
        return bytes
    }

    override fun cancel() {
        var mediaRecorder: MediaRecorder? = null
        var file: File? = null
        synchronized(lock) {
            ticker?.cancel()
            ticker = null
            mediaRecorder = recorder
            recorder = null
            file = tempFile
            tempFile = null
        }
        _state.value = AudioRecorderState.Idle
        val discard = Runnable {
            mediaRecorder?.let {
                // release() discards the in-progress capture; no bytes are produced.
                runCatching { it.reset() }
                runCatching { it.release() }
            }
            file?.let { wipeAndDelete(it) }
        }
        // MediaRecorder is thread-affine: its lifecycle must run on the Looper thread that
        // created it (the main thread, where start() runs).
        if (Looper.myLooper() == Looper.getMainLooper()) {
            discard.run()
        } else {
            runCatching { Handler(Looper.getMainLooper()).post(discard) }
        }
    }

    private suspend fun tickDuration() {
        while (currentCoroutineContext().isActive) {
            delay(TICK_INTERVAL_MS)
            val startedAt = synchronized(lock) { startedAtElapsedMs }
            val elapsed = (SystemClock.elapsedRealtime() - startedAt)
                .coerceIn(0L, maxDurationMs)
            val reachedCap = elapsed >= maxDurationMs
            _state.value = if (reachedCap) {
                AudioRecorderState.Finished
            } else {
                AudioRecorderState.Recording(elapsed)
            }
            if (reachedCap) return
        }
    }

    private fun failStart() {
        _state.value = AudioRecorderState.Failed
    }

    private fun wipeAndDelete(file: File) {
        runCatching {
            val length = file.length()
            if (file.exists() && length > 0L && length <= AttachmentLimits.MAX_ATTACHMENT_BYTES) {
                FileOutputStream(file).use { out ->
                    out.write(ByteArray(length.toInt()))
                    out.flush()
                }
            }
        }
        runCatching { file.delete() }
    }

    private fun newMediaRecorder(context: Context): MediaRecorder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }

    private companion object {
        const val TEMP_PREFIX = "notezero-audio-"
        const val TEMP_SUFFIX = ".m4a"
        const val AUDIO_SAMPLE_RATE_HZ = 44_100
        const val AUDIO_BIT_RATE_BPS = 64_000
        const val TICK_INTERVAL_MS = 200L
    }
}
