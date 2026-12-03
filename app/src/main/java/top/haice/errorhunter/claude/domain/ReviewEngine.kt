package top.haice.errorhunter.claude.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

enum class ReviewStatus { PENDING, TEMP_MASTERED, MASTERED }

/** SCHEDULED=今日到期的正式复测；IMMEDIATE=当天新错题订正；FREE=自由练习；NEW_ERROR=新错题/再次出错记录。 */
enum class PracticeKind { SCHEDULED, IMMEDIATE, FREE, NEW_ERROR }

enum class ReviewSource { APP, PAPER }

enum class ReviewResult { INDEPENDENT_CORRECT, HINT_CORRECT, WRONG, DONT_KNOW, NOT_DONE }

data class ReviewState(
    val questionId: String,
    val cycleStartDate: LocalDate,
    /** 0..4；4 = 四次独立做对（D1/D3/D7/D14）。 */
    val stage: Int,
    val nextReviewDate: LocalDate?,
    val status: ReviewStatus,
    val lastReviewAt: Long?,
    val stateRevision: Int,
)

data class ReviewEvent(
    /** 全局唯一；重复提交（点击两次、重启后重提）同一 id 只会生效一次。 */
    val eventId: String,
    val questionId: String,
    val source: ReviewSource,
    val practiceKind: PracticeKind,
    val result: ReviewResult,
    val hintUsed: Boolean = false,
    val answerRevealed: Boolean = false,
    /** 看了教材答案线索视为辅助，不能算独立做对（设计书 §9）。 */
    val textbookAssisted: Boolean = false,
    val reviewedAtMillis: Long,
    val batchItemId: String? = null,
    /** 纸质批次导出时记录的状态版本；不一致时不覆盖新状态。 */
    val expectedStateRevision: Int? = null,
    val responseText: String? = null,
)

enum class Disposition {
    /** 状态已按规则更新。 */
    APPLIED,
    /** 即时订正/自由练习/新错题：只追加历史。 */
    HISTORY_ONLY_NOT_FORMAL,
    /** 还没到期（含纸面提前完成、同日重复正式提交）：只追加历史。 */
    HISTORY_ONLY_NOT_DUE,
    /** 状态版本已变化（陈旧纸质批次等）：只追加历史，不覆盖。 */
    HISTORY_ONLY_STALE,
    /** 已掌握后的补登：只追加历史。 */
    HISTORY_ONLY_MASTERED,
    /** 相同 event_id 已记录：忽略。 */
    DUPLICATE_IGNORED,
    /** 「未做」：不产生事件，不改状态。 */
    NOT_DONE_IGNORED,
}

data class HistoryRecord(
    val eventId: String,
    val questionId: String,
    val source: ReviewSource,
    val practiceKind: PracticeKind,
    val batchItemId: String?,
    val reviewedAtMillis: Long,
    /** 归一化后的结果：不会把「看过答案/提示」记成独立做对。 */
    val result: ReviewResult,
    val hintUsed: Boolean,
    val answerRevealed: Boolean,
    val textbookAssisted: Boolean,
    val stageBefore: Int,
    val stageAfter: Int,
    val resultingNextDate: LocalDate?,
    val needsParentExplanation: Boolean,
    val responseText: String?,
)

data class ReviewOutcome(
    val newState: ReviewState,
    val history: HistoryRecord?,
    val disposition: Disposition,
    /** 非正式/陈旧场景出现新错误时，提示家长是否显式重启周期；绝不静默改状态。 */
    val suggestRestartCycle: Boolean,
) {
    val stateChanged: Boolean get() = disposition == Disposition.APPLIED
}

object ReviewEngine {
    const val MAX_STAGE = 4

    /** 阶段 1/2/3 晋级后分别在实际完成日后 2/4/7 天到期（设计书 §7）。 */
    private val intervalAfterStage = mapOf(1 to 2L, 2 to 4L, 3 to 7L)

    /** 首次确认或新错题再次发生：stage=0，次日到期。 */
    fun initialState(questionId: String, confirmedOn: LocalDate): ReviewState = ReviewState(
        questionId = questionId,
        cycleStartDate = confirmedOn,
        stage = 0,
        nextReviewDate = confirmedOn.plusDays(1),
        status = ReviewStatus.PENDING,
        lastReviewAt = null,
        stateRevision = 0,
    )

    /** 家长显式重启复习周期。 */
    fun restartCycle(state: ReviewState, today: LocalDate): ReviewState = state.copy(
        cycleStartDate = today,
        stage = 0,
        nextReviewDate = today.plusDays(1),
        status = ReviewStatus.PENDING,
        stateRevision = state.stateRevision + 1,
    )

    fun isDue(state: ReviewState, today: LocalDate): Boolean {
        val next = state.nextReviewDate ?: return false
        return state.status != ReviewStatus.MASTERED && !next.isAfter(today)
    }

    /** 逾期天数（未到期为 0）。 */
    fun overdueDays(state: ReviewState, today: LocalDate): Long {
        val next = state.nextReviewDate ?: return 0
        return if (next.isAfter(today)) 0 else today.toEpochDay() - next.toEpochDay()
    }

    /** 「今天新错题」要看首次确认日期，不能用 stage==0 代替。 */
    fun isNewErrorToday(confirmedOn: LocalDate, today: LocalDate): Boolean = confirmedOn == today

    /** 本周到期 = 今天至本周日，含逾期（设计书 §8）。 */
    fun isDueThisWeek(state: ReviewState, today: LocalDate): Boolean {
        val next = state.nextReviewDate ?: return false
        if (state.status == ReviewStatus.MASTERED) return false
        return !next.isAfter(today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)))
    }

    /** 稳定事件 ID：同一题、同一天、同一状态版本的正式复测只会产生同一个 id。 */
    fun scheduledEventId(questionId: String, date: LocalDate, stateRevision: Int) =
        "app-sched:$questionId:$date:r$stateRevision"

    /** 纸质批次每题只有一次有效提交。 */
    fun paperEventId(batchItemId: String) = "paper:$batchItemId"

    private data class Normalized(val result: ReviewResult, val assisted: Boolean)

    /** 看了答案后即使做对也按「做错」；用过提示/看过教材线索不能算独立做对。 */
    private fun normalize(e: ReviewEvent): Normalized {
        var r = e.result
        val assisted = e.hintUsed || e.textbookAssisted
        if (e.answerRevealed && (r == ReviewResult.INDEPENDENT_CORRECT || r == ReviewResult.HINT_CORRECT)) {
            r = ReviewResult.WRONG
        } else if (assisted && r == ReviewResult.INDEPENDENT_CORRECT) {
            r = ReviewResult.HINT_CORRECT
        }
        return Normalized(r, assisted)
    }

    /**
     * 纯函数：给定当前状态与事件，返回新状态与要追加的历史。
     * 调用方必须在同一数据库事务内：读状态 -> apply -> 写历史(UNIQUE event_id) -> 写状态(校验 revision)。
     *
     * @param alreadyRecorded 该 event_id 是否已有历史记录（事务内查询）
     */
    fun apply(state: ReviewState, e: ReviewEvent, today: LocalDate, alreadyRecorded: Boolean): ReviewOutcome {
        require(e.questionId == state.questionId) { "事件与状态不属于同一道题" }
        if (alreadyRecorded) return ReviewOutcome(state, null, Disposition.DUPLICATE_IGNORED, false)
        if (e.result == ReviewResult.NOT_DONE) return ReviewOutcome(state, null, Disposition.NOT_DONE_IGNORED, false)

        val n = normalize(e)
        val disposition = when {
            e.practiceKind != PracticeKind.SCHEDULED -> Disposition.HISTORY_ONLY_NOT_FORMAL
            state.status == ReviewStatus.MASTERED || state.nextReviewDate == null -> Disposition.HISTORY_ONLY_MASTERED
            state.nextReviewDate.isAfter(today) -> Disposition.HISTORY_ONLY_NOT_DUE
            e.expectedStateRevision != null && e.expectedStateRevision != state.stateRevision -> Disposition.HISTORY_ONLY_STALE
            else -> Disposition.APPLIED
        }

        val failed = n.result == ReviewResult.WRONG || n.result == ReviewResult.DONT_KNOW
        val needsExplain = n.result == ReviewResult.DONT_KNOW

        if (disposition != Disposition.APPLIED) {
            val rec = record(e, n, state.stage, state.stage, state.nextReviewDate, needsExplain)
            val suggest = failed && (state.stage > 0 || state.status != ReviewStatus.PENDING)
            return ReviewOutcome(state, rec, disposition, suggest)
        }

        val newState = when (n.result) {
            ReviewResult.INDEPENDENT_CORRECT -> {
                val s = minOf(state.stage + 1, MAX_STAGE)
                if (s >= MAX_STAGE) {
                    state.copy(stage = s, nextReviewDate = null, status = ReviewStatus.MASTERED)
                } else {
                    state.copy(
                        stage = s,
                        nextReviewDate = today.plusDays(intervalAfterStage.getValue(s)),
                        status = if (s >= 2) ReviewStatus.TEMP_MASTERED else ReviewStatus.PENDING,
                    )
                }
            }
            ReviewResult.HINT_CORRECT -> state.copy(
                stage = if (state.stage >= 2) 1 else state.stage,
                nextReviewDate = today.plusDays(1),
                status = ReviewStatus.PENDING,
            )
            else -> state.copy(stage = 0, nextReviewDate = today.plusDays(1), status = ReviewStatus.PENDING)
        }.copy(lastReviewAt = e.reviewedAtMillis, stateRevision = state.stateRevision + 1)

        val rec = record(e, n, state.stage, newState.stage, newState.nextReviewDate, needsExplain)
        return ReviewOutcome(newState, rec, Disposition.APPLIED, false)
    }

    private fun record(
        e: ReviewEvent, n: Normalized, before: Int, after: Int, next: LocalDate?, explain: Boolean,
    ) = HistoryRecord(
        eventId = e.eventId, questionId = e.questionId, source = e.source, practiceKind = e.practiceKind,
        batchItemId = e.batchItemId, reviewedAtMillis = e.reviewedAtMillis, result = n.result,
        hintUsed = e.hintUsed, answerRevealed = e.answerRevealed, textbookAssisted = e.textbookAssisted,
        stageBefore = before, stageAfter = after, resultingNextDate = next,
        needsParentExplanation = explain, responseText = e.responseText,
    )
}

/** 队列候选：已确认、未归档、题面可用（由查询层保证）。 */
data class QueueCandidate(
    val questionId: String,
    val state: ReviewState,
    val createdAtMillis: Long,
    val practiceGroup: String? = null,
)

data class DailyQueue(
    /** 今天还可以在 APP 做的正式复测题（按优先级）。 */
    val items: List<QueueCandidate>,
    /** 全部到期数（不受配额限制）。 */
    val totalDue: Int,
    /** 到期但超出今日配额的题数。 */
    val overQuota: Int,
    /** 今日配额余量。 */
    val quotaRemaining: Int,
    /** 无到期题时的下次复习日期（用于空状态提示）。 */
    val nextReviewDate: LocalDate?,
)

object ReviewQueue {
    const val DAILY_LIMIT = 3

    /**
     * 每日队列：next_review_date <= 今日，逾期天数降序，再按创建时间、ID 稳定排序，最多 3 道。
     * 配额按「今日已完成的 APP 正式复测数」递减，所以重复进入页面只显示剩余。
     * 纸质批改不占 APP 配额。
     */
    fun build(
        candidates: List<QueueCandidate>,
        today: LocalDate,
        appFormalDoneToday: Int,
        limit: Int = DAILY_LIMIT,
        groupsAlreadyPracticed: Set<String> = emptySet(),
    ): DailyQueue {
        val due = candidates
            .filter { ReviewEngine.isDue(it.state, today) }
            .sortedWith(
                compareByDescending<QueueCandidate> { ReviewEngine.overdueDays(it.state, today) }
                    .thenBy { it.createdAtMillis }
                    .thenBy { it.questionId },
            )
        val remaining = (limit - appFormalDoneToday).coerceAtLeast(0)
        // Spread the daily sample across known knowledge/error categories when
        // dates are close. Preserve oldest-first service: never skip the oldest
        // candidate, and never skip a question by more than one overdue day.
        // This is selection diversity, NOT evidence of a shared diagnosed cause.
        val pool = due.toMutableList()
        val seen = groupsAlreadyPracticed.toMutableSet()
        val items = buildList {
            while (size < remaining && pool.isNotEmpty()) {
                val oldest = pool.first()
                val index = if (isEmpty() && groupsAlreadyPracticed.isEmpty()) 0 else
                    pool.indexOfFirst { c ->
                        ReviewEngine.overdueDays(oldest.state,today)-ReviewEngine.overdueDays(c.state,today)<=1 &&
                            c.practiceGroup!=null && c.practiceGroup !in seen
                    }.let { if(it<0)0 else it }
                val chosen=pool.removeAt(index)
                add(chosen)
                chosen.practiceGroup?.let{seen.add(it)}
            }
        }
        val next = if (due.isEmpty()) {
            candidates.mapNotNull { c -> c.state.nextReviewDate?.takeIf { c.state.status != ReviewStatus.MASTERED } }.minOrNull()
        } else null
        return DailyQueue(items, due.size, (due.size - items.size).coerceAtLeast(0), remaining, next)
    }
}
