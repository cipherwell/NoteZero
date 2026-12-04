# NoteZero — Phase-25 (increment 32) contract: encrypted audio notes

Frozen. Goal: record short audio into the encrypted vault from the note editor and play it back
in memory. No network, no transcription, no background recording.

## Permission/manifest

- Add `android.permission.RECORD_AUDIO` to the main manifest plus
  `<uses-feature android:name="android.hardware.microphone" android:required="false"/>`.
- Keep INTERNET/ACCESS_NETWORK_STATE stripped; update `OfflineGuaranteeTest`/docs to allow exactly
  USE_BIOMETRIC + RECORD_AUDIO (no network). Runtime permission requested only after an explicit
  disclosure dialog; denial shows a non-secret notice.
- No foreground service; stop/discard recording when the editor leaves the foreground/locks.

## Recorder seam (`ui/attachments/AudioRecorder.kt`)

- `interface AudioRecorder { val state: StateFlow<...>; suspend fun start(): Boolean; suspend fun stop(): ByteArray?; fun cancel() }`
  with states idle/recording(durationMs)/finished/failed.
- Production `MediaRecorderAudioRecorder`: AAC mono MPEG_4 to an app-private `cacheDir` temp file
  (documented ephemeral plaintext, deleted immediately on stop/cancel/error), max duration 10 min
  and max bytes <= AttachmentLimits.MAX_ATTACHMENT_BYTES; stop reads bytes, zeroes/deletes temp;
  never throws; no logging.
- Injectable fake for tests.

## Import (`AttachmentController`)

- Add `importAudio(noteId: String, m4aBytes: ByteArray, durationMs: Long)` using the existing
  `importSource` path: MIME `audio/mp4`, sanitized display name `Recording-<timestamp>.m4a`,
  declared size; zero the caller's bytes after use; local guards/count/quota as other imports.
- No new data model/payload: audio is a normal encrypted attachment.

## UI (`AttachmentStrip.kt` + new `AudioAttachment.kt`)

- Attachment add menu: **Record audio** (`attachment_record_audio`). Tap → disclosure dialog
  (`audio_record_disclosure`) → runtime permission if needed → recording dialog
  (`audio_recording_dialog`) with elapsed time (`audio_recording_status`), **Stop and save**
  (`audio_record_stop`), **Cancel** (`audio_record_cancel`). Stop imports encrypted attachment;
  cancel/discard writes nothing. Permission denial shows `audio_record_permission_denied`.
- Audio attachment chips (MIME audio/*) open an in-memory **player** overlay (`audio_player`)
  loaded via `controller.loadBytes` + a `MediaDataSource` over the byte array (`AudioPlayer` seam);
  play/pause/close tags; no decrypted temp file. Delete/other attachments unchanged.
- Handle lock/background/editor disposal: cancel recording and stop player; no plaintext leftover.

## Tests

- Fake recorder/player; Robolectric: disclosure+permission denied path; record/stop imports one
  audio attachment with m4a MIME/name; cancel/discard no import; playback opens player and calls
  play/pause/close; no temp/cache file remains; lock cancels. Manifest/offline test updated.
- Compile-only androidTest optional. Existing attachment/editor tests green.
- Verify compile/tests/assemble; report counts/deviations/device-QA list. No device/repro/git/root
  docs.

## Non-goals

Transcription, waveform editing, background/lock-screen recording, audio within book/PDF readers.
