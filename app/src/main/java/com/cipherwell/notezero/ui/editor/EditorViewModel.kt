package com.cipherwell.notezero.ui.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.cipherwell.notezero.data.NoteRepository
import com.cipherwell.notezero.data.VaultStatus
import com.cipherwell.notezero.model.ItemKind
import com.cipherwell.notezero.model.SketchDocument
import com.cipherwell.notezero.model.SketchInk
import com.cipherwell.notezero.model.SketchPoint
import com.cipherwell.notezero.model.SketchTemplate
import com.cipherwell.notezero.model.SketchShapeKind
import com.cipherwell.notezero.model.SketchWidth
import com.cipherwell.notezero.ui.sketch.SketchEditorState
import com.cipherwell.notezero.ui.sketch.SketchTool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Autosave lifecycle exposed to the editor chrome. */
enum class SaveStatus {
    /** Nothing has been changed yet. */
    IDLE,

    /** Local edits exist and the debounce timer is running. */
    PENDING,

    /** A save is in flight. */
    SAVING,

    /** The latest draft is persisted. */
    SAVED,

    /** The last save attempt failed; the draft is still in memory (dirty). */
    ERROR,

    /** The note changed underneath us; the user must choose how to resolve it. */
    CONFLICT,
}

/**
 * Draft state + autosave for a single note.
 *
 * Security: the decrypted title/body never leave this ViewModel's in-memory state; it is
 * never logged. Persistence only happens through [NoteRepository.saveItem], which
 * re-encrypts on the data layer. Because the Activity-scoped ViewModel outlives the screen,
 * it cannot rely on being dropped: it watches [NoteRepository.status] and
 * [NoteRepository.verifiedLockedIds] and wipes the draft, undo/redo history, conflict and
 * find state the moment the vault is no longer UNLOCKED or the note loses its session
 * verification (decision #15). A new session reloads the draft from the repository index,
 * so nothing decrypted survives a lock (audit finding F1).
 *
 * Autosave: every edit restarts a [debounceMs] timer (~800 ms) that persists the draft.
 * Leaving the screen calls [saveOnLeave], which flushes immediately (force = true) so no
 * edit is lost when navigating back.
 *
 * Version conflict: we remember the title/body we loaded. If the repository copy changed
 * underneath us (someone else wrote the note — another surface of the app, a restore,
 * etc.), autosave stops and sets [SaveStatus.CONFLICT]. The user can overwrite with the
 * local draft or reload the repository version. Content-only comparison is deliberate:
 * pin/favourite/tag/folder changes bump the stored version but must not look like a
 * conflicting body edit.
 */
class EditorViewModel(
    private val repository: NoteRepository,
    val itemId: String,
    private val debounceMs: Long = AUTOSAVE_DEBOUNCE_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    data class Snapshot(val title: String, val body: String)

    data class EditorState(
        val loading: Boolean = true,
        val missing: Boolean = false,
        val title: String = "",
        val body: String = "",
        val kind: ItemKind = ItemKind.NOTE,
        val dirty: Boolean = false,
        val saveStatus: SaveStatus = SaveStatus.IDLE,
        val canUndo: Boolean = false,
        val canRedo: Boolean = false,
        val conflict: Boolean = false,
        val lastSavedAt: Long? = null,
        val successfulSaves: Int = 0,
        /**
         * True after the vault locked/re-armed while this (Activity-scoped) ViewModel was
         * alive: every decrypted field above has been dropped and the screen must not render
         * a draft. A new session reloads the note (see [loadDraft]).
         */
        val sessionCleared: Boolean = false,
        /**
         * The note's encrypted vector ink layer: document, active tool and bounded undo/redo
         * (`SketchEditorState`). Loaded once from `Item.sketch`, persisted through the
         * repository-owned `saveSketch`, and dropped on lock/session clear.
         */
        val ink: SketchEditorState = SketchEditorState(),
        /** True while the in-memory ink differs from the last loaded/saved sketch. */
        val inkDirty: Boolean = false,
        /** Ink autosave lifecycle; independent from the text [saveStatus]. */
        val inkSaveStatus: SaveStatus = SaveStatus.IDLE,
    ) {
        val wordCount: Int get() = TextMetrics.wordCount(body)
        val characterCount: Int get() = TextMetrics.characterCount(body)
    }

    private val _state = MutableStateFlow(EditorState())
    val state: StateFlow<EditorState> = _state.asStateFlow()

    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()
    private val saveMutex = Mutex()
    private var autosaveJob: Job? = null

    /** Ink is saved through a separate mutex/timer so a text save never blocks it. */
    private val inkSaveMutex = Mutex()
    private var inkAutosaveJob: Job? = null

    /** Title/body as last loaded from or written to the repository. */
    private var baseTitle: String = ""
    private var baseBody: String = ""

    /** Ink document as last loaded from or written to the repository. */
    private var baseInkDocument: SketchDocument = SketchDocument()

    init {
        viewModelScope.launch { loadDraft() }
        viewModelScope.launch {
            // The ViewModel lives in the Activity's ViewModelStore, so "dropped with the
            // ViewModel" would only happen on Activity destruction. Watch the session instead:
            // a lock, a re-arm of the lock flag or any status change away from UNLOCKED wipes
            // the decrypted draft immediately; a later unlock reloads it from the index.
            combine(repository.status, repository.verifiedLockedIds) { status, verified ->
                status to verified
            }.collect { (status, verified) ->
                val item = repository.items.value.firstOrNull { it.id == itemId }
                val hidden = item?.locked == true && itemId !in verified
                if (status != VaultStatus.UNLOCKED || hidden) {
                    clearDecryptedState()
                } else if (_state.value.sessionCleared) {
                    loadDraft()
                }
            }
        }
    }

    /** Loads the decrypted note from the repository index (init and post-session reload). */
    private suspend fun loadDraft() {
        val item = repository.items.value.firstOrNull { it.id == itemId }
            ?: repository.items.first().firstOrNull { it.id == itemId }
        if (item == null) {
            _state.value = _state.value.copy(
                loading = false,
                missing = true,
                sessionCleared = false,
            )
            return
        }
        baseTitle = item.title
        baseBody = item.body
        baseInkDocument = item.sketch ?: SketchDocument()
        undoStack.clear()
        redoStack.clear()
        autosaveJob?.cancel()
        inkAutosaveJob?.cancel()
        inkAutosaveJob = null
        _state.value = EditorState(
            loading = false,
            title = item.title,
            body = item.body,
            kind = item.kind,
            lastSavedAt = item.updatedAt.takeIf { it > 0L },
            ink = SketchEditorState().loaded(baseInkDocument),
        )
    }

    /**
     * Drops every decrypted value (title/body, undo/redo snapshots, conflict flag, base copy)
     * and cancels the debounce. The screen renders a non-secret "session ended" placeholder
     * until a new session reloads the note. Nothing here is persisted.
     */
    private fun clearDecryptedState() {
        if (_state.value.sessionCleared) return
        autosaveJob?.cancel()
        autosaveJob = null
        inkAutosaveJob?.cancel()
        inkAutosaveJob = null
        undoStack.clear()
        redoStack.clear()
        baseTitle = ""
        baseBody = ""
        baseInkDocument = SketchDocument()
        _state.value = EditorState(
            loading = false,
            kind = _state.value.kind,
            sessionCleared = true,
        )
    }

    // ---- Editing -------------------------------------------------------------

    fun updateTitle(value: String) {
        val current = _state.value
        mutate(title = value, body = current.body)
    }

    fun updateBody(value: String) {
        val current = _state.value
        mutate(title = current.title, body = value)
    }

    private fun mutate(title: String, body: String) {
        val current = _state.value
        if (current.loading || current.missing || current.sessionCleared) return
        if (title == current.title && body == current.body) return
        pushUndo(Snapshot(current.title, current.body))
        redoStack.clear()
        _state.value = current.copy(
            title = title,
            body = body,
            dirty = true,
            saveStatus = SaveStatus.PENDING,
            canUndo = undoStack.isNotEmpty(),
            canRedo = false,
        )
        scheduleAutosave()
    }

    fun undo() {
        val current = _state.value
        if (current.loading || current.missing || current.sessionCleared) return
        val previous = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(Snapshot(current.title, current.body))
        _state.value = current.copy(
            title = previous.title,
            body = previous.body,
            dirty = true,
            saveStatus = SaveStatus.PENDING,
            canUndo = undoStack.isNotEmpty(),
            canRedo = true,
        )
        scheduleAutosave()
    }

    fun redo() {
        val current = _state.value
        if (current.loading || current.missing || current.sessionCleared) return
        val next = redoStack.removeLastOrNull() ?: return
        pushUndo(Snapshot(current.title, current.body))
        _state.value = current.copy(
            title = next.title,
            body = next.body,
            dirty = true,
            saveStatus = SaveStatus.PENDING,
            canUndo = undoStack.isNotEmpty(),
            canRedo = redoStack.isNotEmpty(),
        )
        scheduleAutosave()
    }

    /** Flips the [index]-th checklist item in the Markdown source (preview tap). */
    fun toggleChecklistItem(index: Int) {
        val current = _state.value
        if (current.loading || current.missing || current.sessionCleared) return
        val updated = ChecklistMarkdown.toggle(current.body, index)
        if (updated != current.body) updateBody(updated)
    }

    // ---- Ink layer -----------------------------------------------------------

    /**
     * Applies a pure [SketchEditorState] transition to the ink layer. Tool/palette changes do
     * not dirty the ink; document changes schedule the debounced [flushInk]. Input that the
     * sketch model bounds reject is dropped by `SketchEditorState` itself, so a hostile or
     * overlong gesture can never make the save path throw.
     */
    private fun updateInk(transform: (SketchEditorState) -> SketchEditorState) {
        val current = _state.value
        if (current.loading || current.missing || current.sessionCleared) return
        val next = transform(current.ink)
        if (next == current.ink) return
        val dirty = next.document !== baseInkDocument && next.document != baseInkDocument
        _state.value = current.copy(
            ink = next,
            inkDirty = dirty,
            inkSaveStatus = when {
                dirty -> SaveStatus.PENDING
                // Reverting to the last-saved ink clears a previous save error.
                current.inkSaveStatus == SaveStatus.ERROR -> SaveStatus.IDLE
                else -> current.inkSaveStatus
            },
        )
        if (dirty) scheduleInkAutosave() else inkAutosaveJob?.cancel()
    }

    /**
     * Applies a transient ink-state change that cannot touch the document (e.g. lasso selection).
     * It neither dirties the ink nor cancels a pending autosave, because the persisted document is
     * unchanged and the selection is never saved.
     */
    private fun updateInkTransient(transform: (SketchEditorState) -> SketchEditorState) {
        val current = _state.value
        if (current.loading || current.missing || current.sessionCleared) return
        val next = transform(current.ink)
        if (next == current.ink) return
        _state.value = current.copy(ink = next)
    }

    fun selectInkTool(tool: SketchTool) = updateInk { it.withTool(tool) }

    fun selectInkShapeKind(kind: SketchShapeKind) = updateInk { it.withShapeKind(kind) }

    fun selectInkColor(ink: SketchInk) = updateInk { it.withInk(ink) }

    fun selectInkWidth(width: SketchWidth) = updateInk { it.withWidth(width) }

    /** Paper template is part of the encrypted ink document; undoable like other page edits. */
    fun selectInkTemplate(template: SketchTemplate) = updateInk { it.setTemplate(template) }

    /** Commits one freehand pen/highlighter stroke; a single tap becomes a dot. */
    fun addInkStroke(points: List<SketchPoint>) = updateInk { it.addStroke(points) }

    fun addInkShape(start: SketchPoint, end: SketchPoint) = updateInk { it.addShape(start, end) }

    fun eraseInk(path: List<SketchPoint>) = updateInk { it.erase(path) }

    /** Lasso in the note editor only selects: the destructive studio lasso stays in the studio. */
    fun selectInkLasso(polygon: List<SketchPoint>) = updateInkTransient { it.selectLasso(polygon) }

    fun deselectInk() = updateInkTransient { it.clearSelection() }

    /** Deletes the selected ink as one undoable document change; selection clears with it. */
    fun deleteInkSelection() = updateInk { it.deleteSelection() }

    /** Recolours the selection with the palette colour/width currently chosen in the toolbox. */
    fun recolorInkSelection() = updateInk { it.recolorSelection(it.ink, it.width) }

    /** Drag-moves the selected ink by a normalised delta; one autosaved undoable document edit. */
    fun moveInkSelection(dx: Float, dy: Float) = updateInk { it.moveSelection(dx, dy) }

    /** Duplicates the selected ink (offset copies) and selects the copies; undoable. */
    fun duplicateInkSelection() = updateInk { it.duplicateSelection() }

    /** Uniformly scales the selected ink around the selection centre; one undoable edit. */
    fun scaleInkSelection(factor: Float) = updateInk { it.scaleSelection(factor) }

    /** Rotates the selected ink around the selection centre; one undoable edit. */
    fun rotateInkSelection(degrees: Float) = updateInk { it.rotateSelection(degrees) }

    fun clearInk() = updateInk { it.clearContent() }

    fun undoInk() = updateInk { it.undo() }

    fun redoInk() = updateInk { it.redo() }

    // ---- Saving --------------------------------------------------------------

    private fun scheduleAutosave() {
        if (_state.value.conflict) return
        autosaveJob?.cancel()
        autosaveJob = viewModelScope.launch {
            delay(debounceMs)
            flush(force = false)
        }
    }

    /**
     * Persists the current draft. Returns true when the draft is on disk afterwards.
     * When [force] is true, a version conflict is overwritten with the local draft.
     */
    suspend fun flush(force: Boolean = false): Boolean = saveMutex.withLock {
        val current = _state.value
        if (current.loading || current.missing || current.sessionCleared) return@withLock false
        if (!current.dirty && !force) return@withLock true
        if (repository.status.value != VaultStatus.UNLOCKED) return@withLock false

        val repositoryItem = repository.items.value.firstOrNull { it.id == itemId }
        if (repositoryItem == null) {
            _state.value = current.copy(missing = true, saveStatus = SaveStatus.ERROR)
            return@withLock false
        }

        if (!force && (repositoryItem.title != baseTitle || repositoryItem.body != baseBody)) {
            _state.value = current.copy(conflict = true, saveStatus = SaveStatus.CONFLICT)
            return@withLock false
        }

        _state.value = current.copy(saveStatus = SaveStatus.SAVING)
        return@withLock try {
            val saved = repository.saveItem(
                repositoryItem.copy(title = current.title, body = current.body),
            )
            baseTitle = saved.title
            baseBody = saved.body
            val latest = _state.value
            val stillDirty = latest.title != saved.title || latest.body != saved.body
            _state.value = latest.copy(
                dirty = stillDirty,
                saveStatus = if (stillDirty) SaveStatus.PENDING else SaveStatus.SAVED,
                conflict = false,
                lastSavedAt = clock(),
                successfulSaves = latest.successfulSaves + 1,
            )
            if (stillDirty) scheduleAutosave()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (locked: IllegalStateException) {
            // Auto-lock can win the race between the UNLOCKED check and the repository mutex
            // (the VMK is wiped under it). That is not a retryable save error: drop the draft
            // instead of leaving plaintext on screen or crashing (audit findings F1/F10).
            if (repository.status.value != VaultStatus.UNLOCKED) {
                clearDecryptedState()
                false
            } else {
                _state.value = _state.value.copy(saveStatus = SaveStatus.ERROR, dirty = true)
                false
            }
        } catch (error: Exception) {
            _state.value = _state.value.copy(saveStatus = SaveStatus.ERROR, dirty = true)
            false
        }
    }

    /**
     * Flush used when leaving the editor: cancels the debounce and writes the draft
     * immediately. A clean draft is a no-op so merely opening and closing a note does
     * not bump its edited time.
     */
    suspend fun saveOnLeave(): Boolean {
        autosaveJob?.cancel()
        val current = _state.value
        if (current.sessionCleared) return false
        if (!current.dirty) return true
        return flush(force = true)
    }

    // ---- Ink saving ----------------------------------------------------------

    private fun scheduleInkAutosave() {
        inkAutosaveJob?.cancel()
        inkAutosaveJob = viewModelScope.launch {
            delay(INK_SAVE_DEBOUNCE_MS)
            flushInk()
        }
    }

    /**
     * Persists the ink layer through the repository-owned `saveSketch` (empty ink clears to
     * `null`). Returns true when the current ink is on disk afterwards. Never writes while the
     * vault is not UNLOCKED; a lock race drops the in-memory ink instead of retrying.
     */
    suspend fun flushInk(): Boolean = inkSaveMutex.withLock {
        val current = _state.value
        if (current.loading || current.missing || current.sessionCleared) return@withLock false
        if (!current.inkDirty) {
            if (current.inkSaveStatus == SaveStatus.ERROR) {
                _state.value = current.copy(inkSaveStatus = SaveStatus.IDLE)
            }
            return@withLock true
        }
        if (repository.status.value != VaultStatus.UNLOCKED) return@withLock false

        _state.value = _state.value.copy(inkSaveStatus = SaveStatus.SAVING)
        return@withLock try {
            val document = current.ink.document
            // A template-only page still carries content (the selected paper), so it must not
            // be cleared just because there are no strokes yet.
            val saved = repository.saveSketch(
                itemId,
                document.takeUnless { it.isEmpty && it.template == SketchTemplate.BLANK },
            )
            if (!saved) {
                _state.value = _state.value.copy(
                    inkSaveStatus = SaveStatus.ERROR,
                    inkDirty = true,
                )
                false
            } else {
                baseInkDocument = document
                val latest = _state.value
                val stillDirty = latest.ink.document !== baseInkDocument &&
                    latest.ink.document != baseInkDocument
                _state.value = latest.copy(
                    inkDirty = stillDirty,
                    inkSaveStatus = if (stillDirty) SaveStatus.PENDING else SaveStatus.SAVED,
                )
                if (stillDirty) scheduleInkAutosave()
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (locked: IllegalStateException) {
            if (repository.status.value != VaultStatus.UNLOCKED) {
                clearDecryptedState()
                false
            } else {
                _state.value = _state.value.copy(
                    inkSaveStatus = SaveStatus.ERROR,
                    inkDirty = true,
                )
                false
            }
        } catch (error: Exception) {
            _state.value = _state.value.copy(
                inkSaveStatus = SaveStatus.ERROR,
                inkDirty = true,
            )
            false
        }
    }

    /** Leave-time ink flush: cancels the debounce and writes the latest ink immediately. */
    suspend fun saveInkOnLeave(): Boolean {
        inkAutosaveJob?.cancel()
        val current = _state.value
        if (current.sessionCleared) return false
        if (!current.inkDirty) return true
        return flushInk()
    }

    /** Conflict resolution: keep the local draft and overwrite the repository copy. */
    fun overwriteWithLocalDraft() {
        autosaveJob?.cancel()
        if (_state.value.sessionCleared) return
        viewModelScope.launch { flush(force = true) }
    }

    /** Conflict resolution: discard local edits and take the repository copy. */
    fun reloadLatest() {
        autosaveJob?.cancel()
        if (_state.value.sessionCleared) return
        viewModelScope.launch {
            val item = repository.items.value.firstOrNull { it.id == itemId } ?: return@launch
            baseTitle = item.title
            baseBody = item.body
            undoStack.clear()
            redoStack.clear()
            _state.value = _state.value.copy(
                title = item.title,
                body = item.body,
                dirty = false,
                conflict = false,
                saveStatus = SaveStatus.IDLE,
                canUndo = false,
                canRedo = false,
                lastSavedAt = item.updatedAt.takeIf { it > 0L },
            )
        }
    }

    private fun pushUndo(snapshot: Snapshot) {
        undoStack.addLast(snapshot)
        while (undoStack.size > UNDO_LIMIT) undoStack.removeFirst()
    }

    companion object {
        /** Autosave debounce required by the product spec. */
        const val AUTOSAVE_DEBOUNCE_MS = 800L

        /** Ink debounce required by the phase-19 contract (>= 400 ms). */
        const val INK_SAVE_DEBOUNCE_MS = 500L

        private const val UNDO_LIMIT = 100
    }
}

/** Creates [EditorViewModel] with an injected repository and item id. */
class EditorViewModelFactory(
    private val repository: NoteRepository,
    private val itemId: String,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        require(modelClass.isAssignableFrom(EditorViewModel::class.java)) {
            "Unknown ViewModel class: ${modelClass.name}"
        }
        return EditorViewModel(repository, itemId) as T
    }
}
