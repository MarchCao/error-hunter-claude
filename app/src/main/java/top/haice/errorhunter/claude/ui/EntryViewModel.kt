package top.haice.errorhunter.claude.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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
    /** 离开前保存失败：不能直接退出（会丢修改），界面提示并给出明确的“不保存离开”选项。 */
    val leaveBlocked: Boolean = false,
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
        if (_ui.value.confirming || _ui.value.discarded || _ui.value.confirmedId != null) return
        latest = form
        _ui.update { it.copy(saveState = SaveState.Saving, message = null, leaveBlocked = false) }
        pending?.cancel()
        pending = viewModelScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            withContext(NonCancellable) { flush() }
        }
    }

    /** 离开页面（返回/切后台）前调用：先落库，**成功**才执行 [onDone]；失败则留在页面并提示。 */
    fun flushThen(onDone: () -> Unit) {
        viewModelScope.launch {
            pending?.cancel()
            val ok = _ui.value.loading || flush()
            if (ok) onDone() else _ui.update { it.copy(leaveBlocked = true) }
        }
    }

    /** 把最新表单写入数据库；返回 true = 数据库里的草稿已经是最新内容（或本来就没有可保存的内容）。 */
    private suspend fun flush(): Boolean = mutex.withLock {
        var done: Boolean? = null
        while (done == null) done = saveOnce()
        done == true
    }

    /** true=已保存；false=失败；null=保存期间表单又变了，需要再存一次。 */
    private suspend fun saveOnce(): Boolean? {
        val s = _ui.value
        if (s.confirmedId != null || s.discarded) return true
        val form = latest
        return try {
            when (val r = repo.saveDraft(childId, s.draftId, form)) {
                is DraftSaveResult.Saved -> {
                    _ui.update { it.copy(draftId = r.questionId) }
                    val blockers = repo.confirmBlockers(r.questionId)
                    val current = latest == form
                    _ui.update {
                        it.copy(
                            draftId = r.questionId, status = r.status, blockers = blockers,
                            saveState = if (current) SaveState.Saved else SaveState.Saving,
                        )
                    }
                    if (current) true else null
                }
                is DraftSaveResult.AlreadyConfirmed -> {
                    _ui.update { it.copy(confirmedId = r.questionId) }
                    true
                }
                DraftSaveResult.NothingToSave -> {
                    _ui.update { it.copy(saveState = SaveState.Idle) }
                    true
                }
                DraftSaveResult.NoChild -> {
                    _ui.update { it.copy(saveState = SaveState.Failed, message = "还没有建档，草稿没有保存。") }
                    false
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _ui.update { it.copy(saveState = SaveState.Failed, message = "草稿保存失败：${e.message}") }
            false
        }
    }

    fun confirm() {
        if (_ui.value.confirming) return
        _ui.update { it.copy(confirming = true, message = null) }
        viewModelScope.launch {
            pending?.cancel()
            // 保存失败时绝不确认：数据库里的是旧草稿，确认它会让家长以为改动已入库。
            if (!flush()) {
                _ui.update { it.copy(confirming = false) }
                return@launch
            }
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
