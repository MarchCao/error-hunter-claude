package top.haice.errorhunter.claude.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.haice.errorhunter.claude.data.ConfirmResult
import top.haice.errorhunter.claude.data.DraftInput
import top.haice.errorhunter.claude.data.DraftSaveResult
import top.haice.errorhunter.claude.data.ErrorRepository
import top.haice.errorhunter.claude.domain.QuestionStatus

enum class SaveState { Idle, Saving, Saved, Failed }

data class EntryUiState(
    val loading: Boolean = true,
    /** 仅在草稿载入完成时用来初始化输入框；之后输入框自己持有文字，避免异步回写打乱输入法。 */
    val loadedForm: DraftInput = DraftInput(),
    val draftId: String? = null,
    val status: QuestionStatus? = null,
    val blockers: List<String> = emptyList(),
    val saveState: SaveState = SaveState.Idle,
    val confirming: Boolean = false,
    val message: String? = null,
    val confirmedId: String? = null,
    val confirmedNo: Int? = null,
    val discarded: Boolean = false,
)

/**
 * 录入页状态。草稿「写穿」：每次编辑 300ms 内落库（repo.saveDraft 单事务）；
 * 「已自动保存」只在数据库写入成功之后才显示。离开页面前一定先落库。
 */
class EntryViewModel(
    private val repo: ErrorRepository,
    private val childId: String,
    initialDraftId: String?,
) : ViewModel() {
    private val _ui = MutableStateFlow(EntryUiState(draftId = initialDraftId))
    val ui: StateFlow<EntryUiState> = _ui

    private val mutex = Mutex()
    private var pending: Job? = null
    private var latest: DraftInput = DraftInput()

    init {
        viewModelScope.launch {
            if (initialDraftId == null) {
                _ui.update { it.copy(loading = false) }
                return@launch
            }
            val snap = repo.loadDraft(initialDraftId)
            when {
                snap == null -> _ui.update { it.copy(loading = false, draftId = null, message = "找不到这份草稿，可能已被放弃。") }
                snap.status == QuestionStatus.CONFIRMED -> _ui.update { it.copy(loading = false, confirmedId = snap.questionId) }
                else -> {
                    latest = snap.input
                    val blockers = repo.confirmBlockers(snap.questionId)
                    _ui.update {
                        it.copy(
                            loading = false, loadedForm = snap.input, draftId = snap.questionId,
                            status = snap.status, blockers = blockers, saveState = SaveState.Saved,
                        )
                    }
                }
            }
        }
    }

    fun onFormChanged(form: DraftInput) {
        latest = form
        _ui.update { it.copy(saveState = SaveState.Saving, message = null) }
        pending?.cancel()
        pending = viewModelScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            flush()
        }
    }

    /** 离开页面（返回/切后台）前调用：先落库再执行 [onDone]。 */
    fun flushThen(onDone: () -> Unit) {
        viewModelScope.launch {
            pending?.cancel()
            if (!_ui.value.loading) flush()
            onDone()
        }
    }

    private suspend fun flush() = mutex.withLock {
        val s = _ui.value
        if (s.confirmedId != null || s.discarded) return@withLock
        val form = latest
        try {
            when (val r = repo.saveDraft(childId, s.draftId, form)) {
                is DraftSaveResult.Saved -> {
                    val blockers = repo.confirmBlockers(r.questionId)
                    _ui.update {
                        it.copy(
                            draftId = r.questionId, status = r.status, blockers = blockers,
                            saveState = if (latest == form) SaveState.Saved else SaveState.Saving,
                        )
                    }
                }
                is DraftSaveResult.AlreadyConfirmed -> _ui.update { it.copy(confirmedId = r.questionId) }
                DraftSaveResult.NothingToSave -> _ui.update { it.copy(saveState = SaveState.Idle) }
                DraftSaveResult.NoChild -> _ui.update { it.copy(saveState = SaveState.Failed, message = "还没有建档，草稿没有保存。") }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _ui.update { it.copy(saveState = SaveState.Failed, message = "草稿保存失败：${e.message}") }
        }
    }

    fun confirm() {
        if (_ui.value.confirming) return
        _ui.update { it.copy(confirming = true, message = null) }
        viewModelScope.launch {
            pending?.cancel()
            flush()
            val id = _ui.value.draftId
            if (id == null) {
                _ui.update { it.copy(confirming = false, message = "还没有可确认的草稿。") }
                return@launch
            }
            when (val r = repo.confirm(id)) {
                is ConfirmResult.Confirmed ->
                    _ui.update { it.copy(confirming = false, confirmedId = r.questionId, confirmedNo = r.displayNo) }
                is ConfirmResult.Blocked ->
                    _ui.update { it.copy(confirming = false, message = "还不能入库：" + r.reasons.joinToString("；")) }
                ConfirmResult.NotFound ->
                    _ui.update { it.copy(confirming = false, message = "找不到这道题。") }
                is ConfirmResult.Failed ->
                    _ui.update { it.copy(confirming = false, message = r.userMessage) }
            }
        }
    }

    fun discard() {
        val id = _ui.value.draftId ?: run {
            _ui.update { it.copy(discarded = true) }
            return
        }
        viewModelScope.launch {
            pending?.cancel()
            mutex.withLock {
                val ok = repo.discardDraft(id)
                _ui.update {
                    if (ok) it.copy(discarded = true) else it.copy(message = "这道题已经入库，不能放弃。")
                }
            }
        }
    }

    class Factory(
        private val repo: ErrorRepository,
        private val childId: String,
        private val draftId: String?,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = EntryViewModel(repo, childId, draftId) as T
    }

    private companion object {
        const val SAVE_DEBOUNCE_MS = 300L
    }
}
