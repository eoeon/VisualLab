package com.example.visuallab.ui.library

import android.net.Uri
import androidx.lifecycle.*
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.visuallab.data.*
import com.example.visuallab.data.db.DraftSummary
import com.example.visuallab.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

data class DraftEditor(
    val draft: LocalDraft,
    val fromSelect: Boolean = false,
    val baseline: LocalDraft? = null,
    val previous: LocalDraft? = null,
    val beforeReport: SequenceReport? = null,
    val report: SequenceReport = SequenceReport(emptyList(), emptyList(), null),
    val missing: Set<String> = emptySet(),
    val images: Map<Uri, AnalyzedPhoto> = emptyMap(),
    val failed: Set<Uri> = emptySet()
) {
    val dirty get() = draft != baseline
    val canSave get() = dirty && draft.title.isNotBlank() && draft.slots.size in 2..12 &&
        draft.slots.all { photo(it) != null }
    fun photo(slot: DraftSlot) = images[slot.uri]?.takeUnless { slot.id in missing }
}

class LibraryViewModel(private val repository: DraftRepository, private val photos: PhotoRepository) : ViewModel() {
    val library = repository.library.map<List<DraftSummary>, List<DraftSummary>?> { it }
        .catch { emit(null) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val editing = MutableStateFlow<DraftEditor?>(null)
    val editor = editing.asStateFlow()
    private val feedback = MutableStateFlow("")
    val message = feedback.asStateFlow()
    private val working = MutableStateFlow(false)
    val busy = working.asStateFlow()
    private var analysis: Job? = null
    private var permissions: Job? = null

    init {
        viewModelScope.launch { try { repository.reconcile() } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { feedback.value = "보관함 권한을 확인할 수 없습니다." } }
    }

    private var engine = SequenceEngine()

    fun start(uris: List<Uri>, goal: String, navigate: () -> Unit,
              seed: Map<Uri, AnalyzedPhoto> = emptyMap()) {
        if (working.value) return
        feedback.value = ""
        initialize(DraftEditor(LocalDraft(goal = goal, slots = uris.map { DraftSlot(uri = it) }),
            fromSelect = true, images = seed))
        navigate()
    }

    fun open(id: String, navigate: () -> Unit) = perform {
        if (editing.value?.draft?.id != id) {
            val draft = repository.open(id) ?: throw DraftException(DraftIssue.CONFLICT)
            initialize(DraftEditor(draft, baseline = draft, missing = repository.missing(draft)))
        }
        navigate()
    }

    private fun initialize(editor: DraftEditor) {
        analysis?.cancel()
        permissions?.cancel()
        engine = SequenceEngine()
        editing.value = editor.withReport()
        recheck()
        scan()
    }

    fun title(text: String) = metadata { copy(title = text.take(80)) }
    fun goal(value: String) = metadata { copy(goal = value) }

    private fun metadata(action: LocalDraft.() -> LocalDraft) {
        if (!working.value) editing.update { it?.copy(draft = it.draft.action()) }
    }

    fun move(id: String, to: Int) = editSlots { slots ->
        val from = slots.indexOfFirst { it.id == id }
        if (from < 0 || to !in slots.indices || from == to) slots
        else slots.toMutableList().apply { add(to, removeAt(from)) }
    }

    fun add(uris: List<Uri>) = editSlots { slots ->
        slots + uris.filter { it.scheme == "content" }.take((12 - slots.size).coerceAtLeast(0))
            .map { DraftSlot(uri = it) }
    }

    fun remove(id: String) = editSlots { slots -> slots.filterNot { it.id == id } }

    fun replace(id: String, uri: Uri) {
        if (working.value || uri.scheme != "content") return
        val state = editing.value ?: return
        val slot = state.draft.slots.firstOrNull { it.id == id } ?: return
        if (slot.uri == uri) {
            viewModelScope.launch {
                try {
                    if (id in state.missing && slot in state.baseline?.slots.orEmpty())
                        repository.renewAccess(slot)
                    if (editing.value?.draft?.id == state.draft.id) retry(uri)
                } catch (_: DraftException) {
                    feedback.value = "선택한 원본에 접근할 수 없습니다."
                }
            }
        } else {
            editSlots { slots -> slots.map { if (it.id == id) it.copy(uri = uri) else it } }
        }
    }

    fun retry(uri: Uri) {
        editing.update { it?.copy(failed = it.failed - uri, images = it.images - uri)?.withReport() }
        recheck()
        scan()
    }

    private fun editSlots(action: (List<DraftSlot>) -> List<DraftSlot>) {
        if (working.value) return
        val current = editing.value ?: return
        val slots = action(current.draft.slots)
        if (slots == current.draft.slots) return
        val changed = slots.filter { it !in current.draft.slots }.map { it.id }.toSet()
        val relevant = (slots + current.draft.slots).mapTo(mutableSetOf()) { it.uri }
        editing.value = current.copy(draft = current.draft.copy(slots = slots), previous = current.draft,
            beforeReport = current.report, missing = slots.filter { it.id in current.missing && it.id !in changed }
                .mapTo(mutableSetOf()) { it.id },
            images = current.images.filterKeys { it in relevant },
            failed = current.failed.filterTo(mutableSetOf()) { it in relevant }).withReport()
        feedback.value = ""
        if (changed.isNotEmpty() || slots.size != current.draft.slots.size) {
            analysis?.cancel()
            recheck()
        }
        scan()
    }

    fun undo() {
        if (working.value) return
        val state = editing.value ?: return
        val prior = state.previous ?: return
        editing.value = state.copy(draft = state.draft.copy(slots = prior.slots), previous = null,
            beforeReport = null, missing = prior.slots.filter { it in state.draft.slots && it.id in state.missing }
                .mapTo(mutableSetOf()) { it.id }).withReport()
        feedback.value = "직전 구성을 복구했습니다."
        recheck()
        scan()
    }

    fun discardChanges() {
        if (working.value) return
        val current = editing.value ?: return
        if (current.baseline == null) {
            analysis?.cancel()
            permissions?.cancel()
            editing.value = null
        } else {
            val baseline = current.baseline
            initialize(DraftEditor(baseline, fromSelect = current.fromSelect, baseline = baseline,
                images = current.images.filterKeys { uri -> baseline.slots.any { it.uri == uri } }))
        }
        feedback.value = "저장하지 않은 변경을 버렸습니다."
    }

    fun save(keep: Set<Uri>) = perform {
        val current = editing.value ?: return@perform
        if (!current.canSave) return@perform
        val saved = repository.save(current.draft, keep)
        editing.update { live ->
            live?.copy(draft = saved, baseline = saved, previous = null, beforeReport = null,
                missing = emptySet())?.withReport()
        }
        feedback.value = "저장 완료 · 버전 ${saved.revision}"
    }

    fun delete(id: String, revision: Long, keep: Set<Uri>) = perform {
        val current = editing.value
        val editingAnother = current?.takeIf { it.draft.id != id }?.draft?.slots.orEmpty().map { it.uri }
        repository.delete(id, revision, keep + editingAnother)
        if (current?.draft?.id == id) {
            analysis?.cancel()
            permissions?.cancel()
            editing.value = null
        }
        feedback.value = "작업을 삭제했습니다."
    }

    fun recheck() {
        permissions?.cancel()
        permissions = viewModelScope.launch {
            val state = editing.value ?: return@launch
            val transient = state.draft.slots.filter { it !in state.baseline?.slots.orEmpty() }
                .mapTo(mutableSetOf()) { it.id }
            val missing = try {
                repository.missing(state.draft, transient)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                feedback.value = "원본 접근을 다시 확인하세요."
                state.draft.slots.mapTo(mutableSetOf()) { it.id }
            }
            editing.update { current ->
                if (current?.draft?.id != state.draft.id || current.draft.slots != state.draft.slots) current
                else current.copy(missing = missing,
                    images = current.images - current.draft.slots.filter { it.id in missing }.map { it.uri }.toSet(),
                    failed = current.failed -
                    current.draft.slots.filter { it.id in current.missing && it.id !in missing }.map { it.uri }.toSet()
                ).withReport()
            }
            scan()
        }
    }

    private fun scan() {
        if (analysis?.isActive == true) return
        analysis = viewModelScope.launch {
            while (true) {
                val state = editing.value ?: break
                val slot = state.draft.slots.firstOrNull {
                    it.id !in state.missing && it.uri !in state.images && it.uri !in state.failed
                } ?: break
                val result = try { photos.analyze(slot.uri) } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { null }
                ensureActive()
                editing.update { current ->
                    if (current?.draft?.id != state.draft.id ||
                        current.draft.slots.none { it.uri == slot.uri && it.id !in current.missing }) current
                    else if (result == null) current.copy(failed = current.failed + slot.uri).withReport()
                    else current.copy(images = current.images + (slot.uri to result)).withReport()
                }
            }
        }
    }

    private fun DraftEditor.withReport() = copy(report = engine.evaluate(draft.slots.map { slot ->
        SequenceSlot(slot.id, photo(slot)?.let {
            SequencePhoto(it.analysisVersion, it.fingerprint, it.pixels.luminance, it.pixels.saturation)
        })
    }))

    private fun perform(action: suspend () -> Unit) {
        if (working.value) return
        working.value = true
        feedback.value = ""
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: DraftException) {
                feedback.value = when (e.issue) {
                    DraftIssue.INPUT -> "작업명과 사진 두 장 이상이 필요합니다."
                    DraftIssue.ACCESS -> "사진에 계속 접근할 수 없습니다. 사진을 다시 연결하세요."
                    DraftIssue.CONFLICT -> "작업이 변경되었습니다. 보관함에서 다시 여세요."
                }
                recheck()
            } catch (_: Exception) {
                feedback.value = "작업을 처리할 수 없습니다. 다시 시도하세요."
            } finally {
                working.value = false
            }
        }
    }

    companion object {
        fun factory(repository: DraftRepository, photos: PhotoRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { LibraryViewModel(repository, photos) } }
    }
}
