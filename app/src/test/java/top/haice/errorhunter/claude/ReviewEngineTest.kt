package top.haice.errorhunter.claude

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.haice.errorhunter.claude.domain.DailyQueue
import top.haice.errorhunter.claude.domain.Disposition
import top.haice.errorhunter.claude.domain.PracticeKind
import top.haice.errorhunter.claude.domain.QueueCandidate
import top.haice.errorhunter.claude.domain.ReviewEngine
import top.haice.errorhunter.claude.domain.ReviewEvent
import top.haice.errorhunter.claude.domain.ReviewQueue
import top.haice.errorhunter.claude.domain.ReviewResult
import top.haice.errorhunter.claude.domain.ReviewSource
import top.haice.errorhunter.claude.domain.ReviewState
import top.haice.errorhunter.claude.domain.ReviewStatus
import java.time.LocalDate

/** 设计书 §7 + R08/R09/R10/R14。固定时钟，不依赖系统时间。 */
class ReviewEngineTest {
    private val d0 = LocalDate.of(2026, 12, 1)
    private fun d(n: Long) = d0.plusDays(n)
    private val q = "q1"

    /** 模拟事务存储：记录已见 event_id，保证幂等。 */
    private class Store(var state: ReviewState) {
        val seen = HashSet<String>()
        val history = ArrayList<top.haice.errorhunter.claude.domain.HistoryRecord>()
        fun submit(e: ReviewEvent, today: LocalDate): top.haice.errorhunter.claude.domain.ReviewOutcome {
            val out = ReviewEngine.apply(state, e, today, seen.contains(e.eventId))
            out.history?.let { seen.add(e.eventId); history.add(it) }
            state = out.newState
            return out
        }
    }

    private var seq = 0
    private fun ev(
        kind: PracticeKind = PracticeKind.SCHEDULED,
        result: ReviewResult = ReviewResult.INDEPENDENT_CORRECT,
        id: String = "e${seq++}",
        source: ReviewSource = ReviewSource.APP,
        hint: Boolean = false,
        revealed: Boolean = false,
        expectedRev: Int? = null,
    ) = ReviewEvent(id, q, source, kind, result, hint, revealed, false, 1_000L + seq, null, expectedRev)

    private fun fresh() = Store(ReviewEngine.initialState(q, d0))

    @Test
    fun confirmGivesStage0DueNextDay() {
        val s = ReviewEngine.initialState(q, d0)
        assertEquals(0, s.stage); assertEquals(d(1), s.nextReviewDate); assertEquals(ReviewStatus.PENDING, s.status)
        assertFalse(ReviewEngine.isDue(s, d0))
        assertTrue(ReviewEngine.isDue(s, d(1)))
    }

    /** R08：D1/D3/D7/D14 全部独立做对 -> 逐阶段晋级，终态已掌握。 */
    @Test
    fun fullIndependentPathD1D3D7D14() {
        val st = fresh()
        var out = st.submit(ev(), d(1))
        assertEquals(Disposition.APPLIED, out.disposition)
        assertEquals(1, st.state.stage); assertEquals(d(3), st.state.nextReviewDate); assertEquals(ReviewStatus.PENDING, st.state.status)

        out = st.submit(ev(), d(3))
        assertEquals(2, st.state.stage); assertEquals(d(7), st.state.nextReviewDate); assertEquals(ReviewStatus.TEMP_MASTERED, st.state.status)

        out = st.submit(ev(), d(7))
        assertEquals(3, st.state.stage); assertEquals(d(14), st.state.nextReviewDate); assertEquals(ReviewStatus.TEMP_MASTERED, st.state.status)

        out = st.submit(ev(), d(14))
        assertEquals(4, st.state.stage); assertNull(st.state.nextReviewDate); assertEquals(ReviewStatus.MASTERED, st.state.status)
        assertEquals(4, st.history.size)
        assertEquals(listOf(0, 1, 2, 3), st.history.map { it.stageBefore })
        assertEquals(listOf(1, 2, 3, 4), st.history.map { it.stageAfter })
        assertEquals(4, st.state.stateRevision)
    }

    /** 示例：D0 即时做对 4 次仍 stage0。 */
    @Test
    fun immediateCorrectionNeverPromotes() {
        val st = fresh()
        repeat(4) {
            val out = st.submit(ev(kind = PracticeKind.IMMEDIATE), d0)
            assertEquals(Disposition.HISTORY_ONLY_NOT_FORMAL, out.disposition)
        }
        assertEquals(0, st.state.stage); assertEquals(d(1), st.state.nextReviewDate)
        assertEquals(0, st.state.stateRevision)
        assertEquals(4, st.history.size) // 但历史要追加
    }

    /** 示例：D1 首次独立对 -> stage1、D3 到期；D1 重复提交/自由练习不晋级。 */
    @Test
    fun repeatedSubmitAndFreePracticeDoNotAdvance() {
        val st = fresh()
        val first = ev(id = "same")
        st.submit(first, d(1))
        assertEquals(1, st.state.stage)
        // 相同 event_id 再提交（重复点击/重启后重提）
        val dup = st.submit(first, d(1))
        assertEquals(Disposition.DUPLICATE_IGNORED, dup.disposition)
        assertNull(dup.history)
        // 同日不同 event_id 的正式提交：已不到期，只记历史
        val again = st.submit(ev(), d(1))
        assertEquals(Disposition.HISTORY_ONLY_NOT_DUE, again.disposition)
        // 自由练习
        st.submit(ev(kind = PracticeKind.FREE), d(1))
        st.submit(ev(kind = PracticeKind.FREE), d(2))
        assertEquals(1, st.state.stage); assertEquals(d(3), st.state.nextReviewDate)
        assertEquals(1, st.state.stateRevision)
    }

    /** 示例：D3 提示后对仍不晋级，次日再练。 */
    @Test
    fun hintCorrectDoesNotPromote() {
        val st = fresh()
        st.submit(ev(), d(1)) // stage1, next d3
        val out = st.submit(ev(result = ReviewResult.HINT_CORRECT, hint = true), d(3))
        assertEquals(Disposition.APPLIED, out.disposition)
        assertEquals(1, st.state.stage); assertEquals(d(4), st.state.nextReviewDate); assertEquals(ReviewStatus.PENDING, st.state.status)
    }

    @Test
    fun hintAtStage2OrHigherDropsToStage1() {
        val st = fresh()
        st.submit(ev(), d(1)); st.submit(ev(), d(3)) // stage2, next d7
        st.submit(ev(result = ReviewResult.HINT_CORRECT, hint = true), d(7))
        assertEquals(1, st.state.stage); assertEquals(d(8), st.state.nextReviewDate); assertEquals(ReviewStatus.PENDING, st.state.status)
    }

    /** 用过提示却被录成「独立做对」，必须降级为提示做对。 */
    @Test
    fun independentFlagWithHintUsedIsDowngraded() {
        val st = fresh()
        val out = st.submit(ev(result = ReviewResult.INDEPENDENT_CORRECT, hint = true), d(1))
        assertEquals(0, st.state.stage)
        assertEquals(ReviewResult.HINT_CORRECT, out.history!!.result)
        assertTrue(out.history!!.hintUsed)
    }

    /** 看答案后才做对 = 做错规则，不得记独立通过。 */
    @Test
    fun answerRevealedCountsAsWrong() {
        val st = fresh()
        st.submit(ev(), d(1)); st.submit(ev(), d(3)) // stage2
        val out = st.submit(ev(result = ReviewResult.INDEPENDENT_CORRECT, revealed = true), d(7))
        assertEquals(0, st.state.stage); assertEquals(d(8), st.state.nextReviewDate)
        assertEquals(ReviewResult.WRONG, out.history!!.result)
        assertTrue(out.history!!.answerRevealed)
    }

    @Test
    fun wrongAndDontKnowResetAndFlagExplanation() {
        val st = fresh()
        st.submit(ev(), d(1)) // stage1
        var out = st.submit(ev(result = ReviewResult.WRONG), d(3))
        assertEquals(0, st.state.stage); assertEquals(d(4), st.state.nextReviewDate)
        assertFalse(out.history!!.needsParentExplanation)
        out = st.submit(ev(result = ReviewResult.DONT_KNOW), d(4))
        assertEquals(0, st.state.stage); assertEquals(d(5), st.state.nextReviewDate)
        assertTrue(out.history!!.needsParentExplanation)
    }

    @Test
    fun notDoneDoesNothing() {
        val st = fresh()
        val out = st.submit(ev(result = ReviewResult.NOT_DONE), d(1))
        assertEquals(Disposition.NOT_DONE_IGNORED, out.disposition)
        assertNull(out.history)
        assertEquals(0, st.state.stateRevision); assertEquals(d(1), st.state.nextReviewDate)
        assertTrue(st.history.isEmpty())
    }

    /** R09：D7 逾期按实际完成日计算下一个间隔，不允许同一天补完多个阶段。 */
    @Test
    fun overdueUsesActualCompletionDate() {
        val st = fresh()
        st.submit(ev(), d(1)) // stage1, due d3
        // d3 到期，拖到 d6 才做对
        st.submit(ev(), d(6))
        assertEquals(2, st.state.stage); assertEquals(d(10), st.state.nextReviewDate) // d6 + 4
        // 同一天不能再补一个阶段
        val again = st.submit(ev(), d(6))
        assertEquals(Disposition.HISTORY_ONLY_NOT_DUE, again.disposition)
        assertEquals(2, st.state.stage)
        // 再逾期很久
        st.submit(ev(), d(30))
        assertEquals(3, st.state.stage); assertEquals(d(37), st.state.nextReviewDate) // d30 + 7
    }

    /** R14：纸面提前完成 / 陈旧批次 / 已掌握补登 都只记历史，不覆盖新状态。 */
    @Test
    fun paperEarlyStaleAndMasteredAreHistoryOnly() {
        val st = fresh()
        // 提前（d0 做，d1 才到期）
        var out = st.submit(ev(source = ReviewSource.PAPER), d0)
        assertEquals(Disposition.HISTORY_ONLY_NOT_DUE, out.disposition)
        assertEquals(0, st.state.stateRevision)
        // 陈旧：批次导出时 revision=0，但之后 APP 已推进到 revision 1
        st.submit(ev(), d(1)) // revision -> 1, stage1, next d3
        out = st.submit(ev(source = ReviewSource.PAPER, expectedRev = 0), d(3))
        assertEquals(Disposition.HISTORY_ONLY_STALE, out.disposition)
        assertEquals(1, st.state.stage); assertEquals(1, st.state.stateRevision)
        // 版本一致且到期 -> 作为正式复测
        out = st.submit(ev(source = ReviewSource.PAPER, expectedRev = 1), d(3))
        assertEquals(Disposition.APPLIED, out.disposition)
        assertEquals(2, st.state.stage)
        // 走到已掌握后补登错误结果：只记历史，并提示是否重启周期
        st.submit(ev(), d(7)); st.submit(ev(), d(14))
        assertEquals(ReviewStatus.MASTERED, st.state.status)
        out = st.submit(ev(source = ReviewSource.PAPER, result = ReviewResult.WRONG), d(20))
        assertEquals(Disposition.HISTORY_ONLY_MASTERED, out.disposition)
        assertTrue(out.suggestRestartCycle)
        assertEquals(ReviewStatus.MASTERED, st.state.status)
        // 家长显式重启
        val restarted = ReviewEngine.restartCycle(st.state, d(20))
        assertEquals(0, restarted.stage); assertEquals(d(21), restarted.nextReviewDate); assertEquals(ReviewStatus.PENDING, restarted.status)
        assertEquals(st.state.stateRevision + 1, restarted.stateRevision)
    }

    @Test
    fun informalWrongSuggestsRestartOnlyWhenCycleHasProgress() {
        val st = fresh()
        var out = st.submit(ev(kind = PracticeKind.FREE, result = ReviewResult.WRONG), d0)
        assertFalse("stage0 的待复习题不需要提示重启", out.suggestRestartCycle)
        st.submit(ev(), d(1)) // stage1
        out = st.submit(ev(kind = PracticeKind.FREE, result = ReviewResult.WRONG), d(1))
        assertTrue(out.suggestRestartCycle)
        assertEquals(1, st.state.stage) // 不静默改状态
    }

    @Test
    fun stableEventIds() {
        assertEquals(ReviewEngine.scheduledEventId("q", d0, 2), ReviewEngine.scheduledEventId("q", d0, 2))
        assertTrue(ReviewEngine.scheduledEventId("q", d0, 2) != ReviewEngine.scheduledEventId("q", d0, 3))
        assertEquals("paper:item1", ReviewEngine.paperEventId("item1"))
        assertTrue(ReviewEngine.isNewErrorToday(d0, d0))
        assertFalse(ReviewEngine.isNewErrorToday(d0, d(1)))
    }

    @Test
    fun dueThisWeekIncludesOverdueThroughSunday() {
        // 2026-12-02 是周三；本周日 = 12-06
        val wed = LocalDate.of(2026, 12, 2)
        fun st(next: LocalDate?, status: ReviewStatus = ReviewStatus.PENDING) =
            ReviewState("q", wed, 1, next, status, null, 0)
        assertTrue(ReviewEngine.isDueThisWeek(st(LocalDate.of(2026, 11, 20)), wed)) // 逾期
        assertTrue(ReviewEngine.isDueThisWeek(st(LocalDate.of(2026, 12, 6)), wed)) // 周日
        assertFalse(ReviewEngine.isDueThisWeek(st(LocalDate.of(2026, 12, 7)), wed)) // 下周一
        assertFalse(ReviewEngine.isDueThisWeek(st(null, ReviewStatus.MASTERED), wed))
        // 今天本身就是周日
        val sun = LocalDate.of(2026, 12, 6)
        assertTrue(ReviewEngine.isDueThisWeek(st(sun), sun))
        assertFalse(ReviewEngine.isDueThisWeek(st(sun.plusDays(1)), sun))
    }

    // ---- R10：队列 ----

    private fun cand(id: String, next: LocalDate, created: Long) = QueueCandidate(
        id, ReviewState(id, d0, 1, next, ReviewStatus.PENDING, null, 1), created,
    )

    @Test
    fun queueOrdersByOverdueThenCreatedThenIdAndCapsAtThree() {
        val today = d(10)
        val cands = listOf(
            cand("c", d(9), 3), cand("a", d(5), 2), cand("b", d(5), 1), // a,b 逾期 5 天，b 先创建
            cand("d", d(10), 4), cand("e", d(8), 5), cand("future", d(11), 0),
        )
        val q: DailyQueue = ReviewQueue.build(cands, today, appFormalDoneToday = 0)
        assertEquals(listOf("b", "a", "e"), q.items.map { it.questionId })
        assertEquals(5, q.totalDue) // 全量
        assertEquals(2, q.overQuota) // 超出配额的 c、d
        assertEquals(3, q.quotaRemaining)
    }

    @Test
    fun queueShowsOnlyRemainingQuotaOnReentry() {
        val today = d(10)
        val cands = listOf(cand("a", d(9), 1), cand("b", d(9), 2))
        assertEquals(1, ReviewQueue.build(cands, today, 2).items.size)
        val none = ReviewQueue.build(cands, today, 3)
        assertTrue(none.items.isEmpty()); assertEquals(2, none.totalDue); assertEquals(2, none.overQuota)
        assertEquals(0, none.quotaRemaining)
    }

    @Test
    fun emptyQueueReportsNextReviewDate() {
        val today = d(10)
        val cands = listOf(cand("a", d(13), 1), cand("b", d(12), 2))
        val q = ReviewQueue.build(cands, today, 0)
        assertTrue(q.items.isEmpty()); assertEquals(0, q.totalDue)
        assertEquals(d(12), q.nextReviewDate)
        assertNull(ReviewQueue.build(emptyList(), today, 0).nextReviewDate)
    }

    @Test
    fun masteredNeverEntersQueue() {
        val mastered = QueueCandidate("m", ReviewState("m", d0, 4, null, ReviewStatus.MASTERED, null, 5), 1)
        val q = ReviewQueue.build(listOf(mastered), d(100), 0)
        assertTrue(q.items.isEmpty()); assertNull(q.nextReviewDate)
        assertNotNull(q)
    }
    @Test fun diversityNeverMarksUnselectedQuestionsMasteredOrSkipsMuchOlderDueItems() {
        val today=java.time.LocalDate.of(2026,1,10)
        fun c(id:String,overdue:Long,group:String)=QueueCandidate(id,
            ReviewEngine.initialState(id,today.minusDays(overdue+1)),0L,group)
        val items=listOf(c("a",3,"mul"),c("b",3,"mul"),c("c",2,"div"),c("d",0,"area"))
        val q=ReviewQueue.build(items,today,0)
        assertEquals(listOf("a","c","b"),q.items.map{it.questionId})
        assertEquals(4,q.totalDue)
        assertEquals(1,q.overQuota)
        assertTrue(items.all{it.state.stage==0})
        val next=ReviewQueue.build(items.drop(1),today,1,groupsAlreadyPracticed=setOf("mul"))
        assertEquals(listOf("c","b"),next.items.map{it.questionId})
    }

}
