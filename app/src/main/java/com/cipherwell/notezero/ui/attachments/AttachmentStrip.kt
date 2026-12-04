package com.cipherwell.notezero.ui.attachments

import com.cipherwell.notezero.R
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cipherwell.notezero.data.VaultStatus
import com.cipherwell.notezero.model.AttachmentRef
import com.cipherwell.notezero.ui.components.common.NzIconButton
import com.cipherwell.notezero.ui.theme.LocalNoteZeroColors
import com.cipherwell.notezero.ui.theme.NoteZeroShapes
import com.cipherwell.notezero.ui.theme.NoteZeroSpacing
import com.cipherwell.notezero.ui.theme.NoteZeroType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Attachment row shown between the note title and the body.
 *
 * Images are decrypted and decoded **in memory only** — [AttachmentImages] never writes
 * a thumbnail/cache file, so there is no plaintext preview on disk. Non-image files show
 * a type badge, name and size. Every action goes through [AttachmentController], which
 * brackets the system pickers with the repository's external-activity deferral.
 *
 * Phase 19 removed the PNG drawing entry: note ink now lives in the note's encrypted vector
 * ink layer (`Item.sketch`), never as a flattened attachment. Existing drawing attachment
 * chips imported by older versions stay viewable here like any other file.
 *
 * Accessibility: 48dp targets, image thumbnails carry the display name as their content
 * description, and errors are announced politely (the text itself carries the meaning,
 * never colour alone).
 *
 * Encrypted audio (increment 32): **Record audio** is gated behind an explicit disclosure
 * dialog and only then a runtime microphone-permission prompt. Stop imports the encoded
 * bytes through [AttachmentController.importAudio] (encrypted, zeroed afterwards); cancel
 * or dismissing the recording dialog discards without importing. Recording is cancelled on
 * background/lock/disposal, so no plaintext capture outlives the editor.
 */
@Composable
fun AttachmentStrip(
    controller: AttachmentController,
    noteId: String,
    attachments: List<AttachmentRef>,
    onOpen: (AttachmentRef) -> Unit,
    modifier: Modifier = Modifier,
    recorder: AudioRecorder = rememberAudioRecorder(),
    audioPermission: AudioPermission = rememberAudioPermission(),
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val recorderState by recorder.state.collectAsStateWithLifecycle()
    val vaultStatus by controller.vaultStatus.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var menuOpen by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<AttachmentRef?>(null) }
    var disclosureOpen by remember { mutableStateOf(false) }
    var recordingOpen by remember { mutableStateOf(false) }
    var permissionDenied by remember { mutableStateOf(false) }
    var recordFailed by remember { mutableStateOf(false) }

    /** Starts capture; callers have already cleared the disclosure/permission gates. */
    val startRecording: () -> Unit = {
        permissionDenied = false
        recordFailed = false
        scope.launch {
            if (recorder.start()) {
                recordingOpen = true
            } else {
                recordFailed = true
            }
        }
    }

    /** Discards the in-flight capture; nothing is imported and no temp data survives. */
    val cancelRecording: () -> Unit = {
        recordingOpen = false
        recorder.cancel()
    }

    /** Finalizes capture and imports the encrypted attachment exactly once. */
    val stopRecording: () -> Unit = {
        val durationMs = (recorder.state.value as? AudioRecorderState.Recording)?.durationMs ?: 0L
        scope.launch {
            val bytes = recorder.stop()
            recordingOpen = false
            if (bytes == null) {
                recordFailed = true
            } else {
                controller.importAudio(noteId, bytes, durationMs)
            }
        }
    }

    // Backgrounding or disposing the editor must never keep the microphone active.
    DisposableEffect(lifecycleOwner, recorder) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                recordingOpen = false
                recorder.cancel()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            recorder.cancel()
        }
    }

    // A vault lock discards any in-progress recording immediately (no plaintext capture).
    LaunchedEffect(vaultStatus) {
        if (vaultStatus != VaultStatus.UNLOCKED) {
            recordingOpen = false
            disclosureOpen = false
            recorder.cancel()
        }
    }

    // A recorder-side failure closes the dialog and explains it without leaking content.
    LaunchedEffect(recorderState) {
        if (recordingOpen && recorderState is AudioRecorderState.Failed) {
            recordingOpen = false
            recordFailed = true
        }
    }

    val photoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) {
            controller.onPickerCancelled()
        } else {
            controller.onPickerResult(noteId, AttachmentSourceResolver.fromUri(context, uri))
        }
    }
    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) {
            controller.onPickerCancelled()
        } else {
            controller.onPickerResult(noteId, AttachmentSourceResolver.fromUri(context, uri))
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("note_attachments"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = NoteZeroSpacing.l, end = NoteZeroSpacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.attach_title),
                style = NoteZeroType.FieldLabel,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(NoteZeroSpacing.s))
            Text(
                text = statusLabel(state, attachments.size),
                style = NoteZeroType.Caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("attachment_status"),
            )
            Box {
                NzIconButton(
                    icon = Icons.Filled.Add,
                    contentDescription = stringResource(R.string.cd_attach_add),
                    onClick = { menuOpen = true },
                    modifier = Modifier.testTag("attachment_add"),
                )
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.attach_photo), style = NoteZeroType.Callout) },
                        modifier = Modifier.testTag("attachment_add_photo"),
                        onClick = {
                            menuOpen = false
                            // PickVisualMedia needs no storage/camera permission.
                            if (controller.beginPicker(AttachmentPick.PHOTO)) {
                                // A missing picker activity must release the bracket too.
                                runCatching {
                                    photoLauncher.launch(
                                        PickVisualMediaRequest(
                                            ActivityResultContracts.PickVisualMedia.ImageOnly,
                                        ),
                                    )
                                }.onFailure { controller.onPickerCancelled() }
                            }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.attach_file), style = NoteZeroType.Callout) },
                        modifier = Modifier.testTag("attachment_add_file"),
                        onClick = {
                            menuOpen = false
                            if (controller.beginPicker(AttachmentPick.FILE)) {
                                runCatching { fileLauncher.launch(arrayOf("*/*")) }
                                    .onFailure { controller.onPickerCancelled() }
                            }
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.attach_record_audio),
                                style = NoteZeroType.Callout,
                            )
                        },
                        modifier = Modifier.testTag("attachment_record_audio"),
                        onClick = {
                            menuOpen = false
                            // Disclosure first; the microphone is never touched from the menu.
                            disclosureOpen = true
                        },
                    )
                }
            }
        }

        if (attachments.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp),
                contentPadding = PaddingValues(
                    start = NoteZeroSpacing.l,
                    end = NoteZeroSpacing.l,
                    top = NoteZeroSpacing.xs,
                    bottom = NoteZeroSpacing.xs,
                ),
                horizontalArrangement = Arrangement.spacedBy(NoteZeroSpacing.s),
            ) {
                items(attachments, key = { it.id }) { ref ->
                    AttachmentChip(
                        controller = controller,
                        noteId = noteId,
                        ref = ref,
                        onOpen = { onOpen(ref) },
                        onDelete = { pendingDelete = ref },
                    )
                }
            }
        }

        if (state is AttachmentUiState.Error) {
            Text(
                text = (state as AttachmentUiState.Error).message,
                style = NoteZeroType.Caption,
                color = LocalNoteZeroColors.current.dangerText,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NoteZeroSpacing.l, vertical = NoteZeroSpacing.xs)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("attachment_error"),
            )
        }

        if (permissionDenied) {
            Text(
                text = stringResource(R.string.audio_record_permission_denied),
                style = NoteZeroType.Caption,
                color = LocalNoteZeroColors.current.dangerText,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NoteZeroSpacing.l, vertical = NoteZeroSpacing.xs)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("audio_record_permission_denied"),
            )
        }
        if (recordFailed) {
            Text(
                text = stringResource(R.string.audio_record_failed),
                style = NoteZeroType.Caption,
                color = LocalNoteZeroColors.current.dangerText,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NoteZeroSpacing.l, vertical = NoteZeroSpacing.xs)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("audio_record_failed"),
            )
        }
    }

    val target = pendingDelete
    if (target != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            modifier = Modifier.testTag("attachment_delete_dialog"),
            title = { Text(stringResource(R.string.attach_remove_title), style = NoteZeroType.Heading) },
            text = {
                Text(
                    text = stringResource(R.string.attach_remove_message, target.displayName),
                    style = NoteZeroType.Body,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        controller.delete(noteId, target.id)
                    },
                    modifier = Modifier
                        .heightIn(min = NoteZeroSpacing.minTarget)
                        .testTag("attachment_delete_confirm"),
                ) {
                    Text(
                        text = stringResource(R.string.common_delete),
                        style = NoteZeroType.Button,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDelete = null },
                    modifier = Modifier
                        .heightIn(min = NoteZeroSpacing.minTarget)
                        .testTag("attachment_delete_cancel"),
                ) {
                    Text(stringResource(R.string.common_cancel), style = NoteZeroType.Button)
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            shape = NoteZeroShapes.sheet,
        )
    }

    if (disclosureOpen) {
        AudioRecordDisclosureDialog(
            onDismiss = { disclosureOpen = false },
            onConfirm = {
                disclosureOpen = false
                if (audioPermission.isGranted()) {
                    startRecording()
                } else {
                    audioPermission.request { granted ->
                        if (granted) startRecording() else permissionDenied = true
                    }
                }
            },
        )
    }

    if (recordingOpen) {
        AudioRecordingDialog(
            state = recorderState,
            onStop = stopRecording,
            onCancel = cancelRecording,
        )
    }
}

@Composable
private fun AttachmentChip(
    controller: AttachmentController,
    noteId: String,
    ref: AttachmentRef,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .width(200.dp)
            .heightIn(min = 56.dp)
            .clip(NoteZeroShapes.row)
            .clickable(onClick = onOpen)
            .testTag("attachment_item_${ref.id}"),
        shape = NoteZeroShapes.row,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(NoteZeroSpacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AttachmentThumbnail(controller = controller, noteId = noteId, ref = ref)
            Spacer(Modifier.width(NoteZeroSpacing.s))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = ref.displayName,
                    style = NoteZeroType.Caption,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = AttachmentFormat.size(ref.sizeBytes),
                    style = NoteZeroType.Caption,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            NzIconButton(
                icon = Icons.Filled.Delete,
                contentDescription = stringResource(R.string.cd_attach_delete),
                onClick = onDelete,
                modifier = Modifier.testTag("attachment_delete"),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AttachmentThumbnail(
    controller: AttachmentController,
    noteId: String,
    ref: AttachmentRef,
) {
    val bitmap by produceState<Bitmap?>(initialValue = null, ref.id, noteId) {
        // Audio chips show a type badge: there is no image to decode, and decrypting the
        // whole recording just to fail a bitmap decode would put plaintext in the heap.
        if (AudioFormat.isAudio(ref.mimeType)) {
            value = null
            return@produceState
        }
        val bytes = controller.loadBytes(noteId, ref.id)
        value = if (bytes != null) {
            withContext(Dispatchers.Default) {
                AttachmentImages.decode(bytes, AttachmentImages.THUMBNAIL_TARGET_PX)
            }
        } else {
            null
        }
    }
    val decoded = bitmap
    val shape = RoundedCornerShape(NoteZeroSpacing.s)
    if (decoded != null) {
        Image(
            bitmap = decoded.asImageBitmap(),
            contentDescription = ref.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(44.dp)
                .clip(shape)
                .testTag("attachment_thumbnail"),
        )
    } else {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = typeBadge(ref),
                style = NoteZeroType.Caption,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** Short badge for the non-image (or not-yet-decoded) placeholder. */
private fun typeBadge(ref: AttachmentRef): String {
    val extension = ref.displayName.substringAfterLast('.', missingDelimiterValue = "")
    return when {
        extension.isNotBlank() && extension.length <= 4 -> extension.uppercase()
        ref.mimeType.startsWith("image/") -> "IMG"
        else -> "FILE"
    }
}

@Composable
private fun statusLabel(state: AttachmentUiState, count: Int): String = when {
    state is AttachmentUiState.Importing -> stringResource(R.string.attach_importing)
    state is AttachmentUiState.Error -> stringResource(R.string.attach_error)
    count > 0 -> pluralStringResource(R.plurals.attach_count, count, count)
    else -> stringResource(R.string.attach_none)
}
