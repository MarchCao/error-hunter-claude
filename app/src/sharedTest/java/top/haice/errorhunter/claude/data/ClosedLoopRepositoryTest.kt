package top.haice.errorhunter.claude.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.data.local.AppDatabase
import top.haice.errorhunter.claude.data.local.ChildEntity
import top.haice.errorhunter.claude.domain.ErrorType
import top.haice.errorhunter.claude.domain.FixedFamilyClock
import top.haice.errorhunter.claude.domain.KnowledgeTree
import top.haice.errorhunter.claude.domain.QuestionStatus
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/**
 * C1 闭环的仓库层测试。同一份源码被两个测试集编译：
 *  - src/test      → 在 JVM 上由 Robolectric 运行（不是真机/模拟器）；
 *  - src/androidTest → 在模拟器/真机上运行。
 * 两处结果分开记录（见 docs/evidence）。全部使用合成数据，不含任何真实孩子作业。
 */
@RunWith(AndroidJUnit4::class)
class ClosedLoopRepositoryTest {
    private lateinit var context: Context
    private lateinit var dbName: String
    private var db: AppDatabase? = null
    private lateinit var tree: KnowledgeTree

    private val clock = FixedFamilyClock(
        ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli(),
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbName = "closed-loop-${UUID.randomUUID()}.db"
        tree = KnowledgeAssets.loadMathGrade5(context)
        openDb()
    }

    @After
    fun tearDown() {
        db?.close()
        context.deleteDatabase(dbName)
    }

    private fun openDb(): AppDatabase = AppDatabase.open(context, dbName).also { db = it }

    private fun repo(faults: FaultInjector = FaultInjector.NONE) = ErrorRepository(db!!, clock, faults)

    private fun count(sql: String): Int =
        db!!.openHelper.readableDatabase.query(sql).use { c -> c.moveToFirst(); c.getInt(0) }

    private fun counts() = listOf(
        "question", "question_attempt", "error_summary", "review_state", "review_history",
    ).associateWith { count("SELECT COUNT(*) FROM $it") }

    private val verifiedLeaf = "M_DEC_DIV_02"

    private val validInput = DraftInput(
        stemText = "3.6÷0.4=？", correctAnswer = "9", childAnswer = "0.9",
        errorType = ErrorType.CALCULATION, note = "小数点位置错了", primaryNodeId = "M_DEC_DIV_02",
    )

    private suspend fun readyChild(r: ErrorRepository): ChildEntity {
        r.seedKnowledge(tree)
        return r.createChildIfAbsent("测试孩子", 1)
    }

    private suspend fun readyDraft(r: ErrorRepository, input: DraftInput = validInput): String {
        val child = readyChild(r)
        val saved = r.saveDraft(child.id, null, input)
        return (saved as DraftSaveResult.Saved).questionId
    }

    // ----------------------------------------------------------------- tests

    @Test
    fun knowledgeSeedIsIdempotentAndKeepsVerifiedFlags() = runBlocking {
        val r = repo()
        r.seedKnowledge(tree)
        r.seedKnowledge(tree)
        assertEquals(tree.nodes.size, count("SELECT COUNT(*) FROM knowledge_node"))
        assertEquals(tree.nodes.count { it.verified }, count("SELECT COUNT(*) FROM knowledge_node WHERE verified = 1"))
        assertTrue("资产里必须同时有已核对和未核对的叶子", tree.leaves().any { it.verified } && tree.leaves().any { !it.verified })
        assertEquals(true, tree.node(verifiedLeaf)?.verified)
    }

    @Test
    fun firstRunCreatesExactlyOneChild() = runBlocking {
        val r = repo()
        val a = r.createChildIfAbsent("测试孩子", 1)
        val b = r.createChildIfAbsent("别的名字", 2)
        assertEquals(a.id, b.id)
        assertEquals("测试孩子", b.nickname)
        assertEquals(1, count("SELECT COUNT(*) FROM child"))
        assertEquals(5, a.grade)
    }

    @Test
    fun draftIsWrittenThroughAndRecoverableAfterReopeningTheDatabase() = runBlocking {
        val r = repo()
        val child = readyChild(r)
        val partial = DraftInput(stemText = "3.6÷0.4=", childAnswer = "0.9")
        val saved = r.saveDraft(child.id, null, partial) as DraftSaveResult.Saved
        assertEquals(QuestionStatus.DRAFT, saved.status)

        db!!.close()
        openDb()
        val snap = repo().loadDraft(saved.questionId)
        assertNotNull(snap)
        assertEquals(partial, snap!!.input)
        assertEquals(QuestionStatus.DRAFT, snap.status)
        assertEquals(0, count("SELECT COUNT(*) FROM review_state"))
        assertEquals(0, count("SELECT COUNT(*) FROM question WHERE status = 'CONFIRMED'"))
    }

    @Test
    fun draftBecomesNeedConfirmWhenCompleteAndFallsBackWhenBroken() = runBlocking {
        val r = repo()
        val child = readyChild(r)
        val id = (r.saveDraft(child.id, null, validInput) as DraftSaveResult.Saved).also {
            assertEquals(QuestionStatus.NEED_CONFIRM, it.status)
        }.questionId
        val broken = r.saveDraft(child.id, id, validInput.copy(correctAnswer = "")) as DraftSaveResult.Saved
        assertEquals(id, broken.questionId)
        assertEquals(QuestionStatus.DRAFT, broken.status)
        assertEquals(1, count("SELECT COUNT(*) FROM question"))
    }

    @Test
    fun unverifiedOrNonLeafKnowledgePointCannotBeConfirmed() = runBlocking {
        val r = repo()
        val child = readyChild(r)
        val unverified = tree.leaves().first { !it.verified }
        val id1 = (r.saveDraft(child.id, null, validInput.copy(primaryNodeId = unverified.id)) as DraftSaveResult.Saved).questionId
        val res1 = r.confirm(id1)
        assertTrue(res1 is ConfirmResult.Blocked)
        assertTrue((res1 as ConfirmResult.Blocked).reasons.any { it.contains("核对") })

        val category = tree.roots().first()
        val id2 = (r.saveDraft(child.id, null, validInput.copy(stemText = "另一题 1+1", primaryNodeId = category.id)) as DraftSaveResult.Saved).questionId
        val res2 = r.confirm(id2)
        assertTrue(res2 is ConfirmResult.Blocked)
        assertTrue((res2 as ConfirmResult.Blocked).reasons.any { it.contains("具体") })

        assertEquals(0, count("SELECT COUNT(*) FROM review_state"))
        assertEquals(0, count("SELECT COUNT(*) FROM question WHERE status = 'CONFIRMED'"))
    }

    @Test
    fun confirmWritesQuestionErrorCardAndInitialReviewStateTogether() = runBlocking {
        val r = repo()
        val id = readyDraft(r)
        val res = r.confirm(id)
        assertTrue(res is ConfirmResult.Confirmed)
        res as ConfirmResult.Confirmed
        assertTrue(res.newlyConfirmed)
        assertEquals(1, res.displayNo)

        assertEquals(
            mapOf("question" to 1, "question_attempt" to 1, "error_summary" to 1, "review_state" to 1, "review_history" to 1),
            counts(),
        )
        val d = r.observeDetail(id).first()!!
        assertEquals("CONFIRMED", d.question.status)
        assertEquals(1, d.question.displayNo)
        assertEquals("MANUAL", d.question.source)
        assertEquals(verifiedLeaf, d.question.primaryNodeId)
        assertEquals("除数是小数的小数除法", d.nodePath.last())
        assertEquals(clock.nowMillis(), d.errorCard!!.confirmedAt)
        assertEquals("CALCULATION", d.errorCard!!.errorType)
        assertNull("手工录入不得带 AI 模型标记", d.errorCard!!.model)
        assertEquals("0.9", d.attempt!!.originalAnswer)
        assertEquals(0, d.review!!.stage)
        assertEquals("PENDING", d.review!!.status)
        assertEquals("2026-12-01", d.review!!.cycleStartDate)
        assertEquals("2026-12-02", d.review!!.nextReviewDate)
        assertEquals(1, d.history.size)
        assertEquals("NEW_ERROR", d.history[0].practiceKind)
        assertEquals("new-error:$id", d.history[0].eventId)
        assertEquals(1, db!!.errorDao().displayCounter(d.question.childId))
    }

    @Test
    fun confirmedQuestionIsListedInErrorBookAndOpensTheSameQuestion() = runBlocking {
        val r = repo()
        val id = readyDraft(r)
        r.confirm(id)
        val child = r.currentChild()!!
        val list = r.observeConfirmed(child.id).first()
        assertEquals(listOf(id), list.map { it.id })
        val opened = r.observeDetail(list.single().id).first()!!
        assertEquals(id, opened.question.id)
        assertEquals("3.6÷0.4=？", opened.question.stemText)
        assertEquals("9", opened.question.correctAnswer)
        assertTrue("已确认的题不应再出现在草稿列表", r.observeDrafts(child.id).first().isEmpty())
    }

    @Test
    fun repeatedConfirmNeverCreatesASecondRecord() = runBlocking {
        val r = repo()
        val id = readyDraft(r)
        val results = (1..3).map { r.confirm(id) as ConfirmResult.Confirmed }
        assertEquals(listOf(true, false, false), results.map { it.newlyConfirmed })
        assertEquals(setOf(1), results.map { it.displayNo }.toSet())
        assertEquals(
            mapOf("question" to 1, "question_attempt" to 1, "error_summary" to 1, "review_state" to 1, "review_history" to 1),
            counts(),
        )
        assertEquals(1, db!!.errorDao().displayCounter(r.currentChild()!!.id))
    }

    @Test
    fun concurrentConfirmCreatesExactlyOneRecord() = runBlocking {
        val r = repo()
        val id = readyDraft(r)
        val results = coroutineScope {
            (1..8).map { async(Dispatchers.Default) { r.confirm(id) } }.awaitAll()
        }
        assertTrue(results.all { it is ConfirmResult.Confirmed })
        assertEquals(1, results.count { (it as ConfirmResult.Confirmed).newlyConfirmed })
        assertEquals(
            mapOf("question" to 1, "question_attempt" to 1, "error_summary" to 1, "review_state" to 1, "review_history" to 1),
            counts(),
        )
        assertEquals(1, db!!.errorDao().displayCounter(r.currentChild()!!.id))
    }

    private fun rollbackAt(point: FaultPoint) = runBlocking {
        val setup = repo()
        val id = readyDraft(setup)
        val childId = setup.currentChild()!!.id
        val before = counts()

        val failing = repo(FaultInjector { if (it == point) throw IOException("injected fault at $it") })
        val res = failing.confirm(id)
        assertTrue("应返回失败而不是成功：$res", res is ConfirmResult.Failed)
        assertTrue((res as ConfirmResult.Failed).cause is IOException)

        // 整个事务回滚：没有任何一张表留下半成品
        assertEquals(before, counts())
        val q = db!!.errorDao().question(id)!!
        assertEquals("NEED_CONFIRM", q.status)
        assertNull("回滚后不得保留已分配的题号", q.displayNo)
        assertEquals(0, db!!.errorDao().displayCounter(childId))
        assertNull(db!!.errorDao().errorSummary(id)!!.confirmedAt)
        assertEquals(0, count("SELECT COUNT(*) FROM review_state"))
        assertEquals(0, count("SELECT COUNT(*) FROM review_history"))

        // 故障排除后重试成功，题号仍从 1 开始（没有被失败的事务烧掉）
        val retry = repo().confirm(id) as ConfirmResult.Confirmed
        assertTrue(retry.newlyConfirmed)
        assertEquals(1, retry.displayNo)
        assertEquals(1, count("SELECT COUNT(*) FROM review_state"))
    }

    @Test
    fun faultAfterQuestionUpdateRollsBackEverything() = rollbackAt(FaultPoint.AFTER_QUESTION_UPDATED)

    @Test
    fun faultAfterErrorCardRollsBackEverything() = rollbackAt(FaultPoint.AFTER_ERROR_CARD_WRITTEN)

    @Test
    fun faultAfterReviewStateRollsBackEverything() = rollbackAt(FaultPoint.AFTER_REVIEW_STATE_WRITTEN)

    @Test
    fun confirmedDataSurvivesClosingAndReopeningTheDatabaseFile() = runBlocking {
        val r = repo()
        val id = readyDraft(r)
        r.confirm(id)
        val childId = r.currentChild()!!.id
        val before = counts()

        db!!.close()
        openDb()
        val r2 = repo()
        assertEquals(before, counts())
        assertEquals(listOf(id), r2.observeConfirmed(childId).first().map { it.id })
        val d = r2.observeDetail(id).first()!!
        assertEquals(1, d.question.displayNo)
        assertEquals("2026-12-02", d.review!!.nextReviewDate)
        // 重启后再次确认依然是无操作
        assertEquals(false, (r2.confirm(id) as ConfirmResult.Confirmed).newlyConfirmed)
        assertEquals(before, counts())
    }

    @Test
    fun confirmedQuestionCannotBeChangedThroughTheDraftPath() = runBlocking {
        val r = repo()
        val id = readyDraft(r)
        r.confirm(id)
        val res = r.saveDraft(r.currentChild()!!.id, id, validInput.copy(stemText = "被改掉的题面"))
        assertTrue(res is DraftSaveResult.AlreadyConfirmed)
        assertEquals("3.6÷0.4=？", db!!.errorDao().question(id)!!.stemText)
        assertEquals(false, r.discardDraft(id))
        assertEquals(1, count("SELECT COUNT(*) FROM question"))
    }

    @Test
    fun displayNumbersAreSequentialAndNeverReusedAfterDiscard() = runBlocking {
        val r = repo()
        val child = readyChild(r)
        fun draft(stem: String) = validInput.copy(stemText = stem)
        val a = (r.saveDraft(child.id, null, draft("题一 1+1")) as DraftSaveResult.Saved).questionId
        val gone = (r.saveDraft(child.id, null, draft("题二 2+2")) as DraftSaveResult.Saved).questionId
        val b = (r.saveDraft(child.id, null, draft("题三 3+3")) as DraftSaveResult.Saved).questionId
        assertTrue(r.discardDraft(gone))
        assertEquals(1, (r.confirm(a) as ConfirmResult.Confirmed).displayNo)
        assertEquals(2, (r.confirm(b) as ConfirmResult.Confirmed).displayNo)
        assertEquals(2, count("SELECT COUNT(*) FROM question"))
    }

    @Test
    fun discardingADraftLeavesNoRowsBehind() = runBlocking {
        val r = repo()
        val id = readyDraft(r)
        assertTrue(r.discardDraft(id))
        assertEquals(
            mapOf("question" to 0, "question_attempt" to 0, "error_summary" to 0, "review_state" to 0, "review_history" to 0),
            counts(),
        )
    }

    @Test
    fun figureDependentQuestionCannotBeConfirmedInThisSlice() = runBlocking {
        val r = repo()
        val child = readyChild(r)
        val id = (r.saveDraft(child.id, null, validInput.copy(needsFigure = true)) as DraftSaveResult.Saved).questionId
        val res = r.confirm(id)
        assertTrue(res is ConfirmResult.Blocked)
        assertTrue((res as ConfirmResult.Blocked).reasons.any { it.contains("干净题图") })
        assertEquals(0, count("SELECT COUNT(*) FROM review_state"))
    }
}
