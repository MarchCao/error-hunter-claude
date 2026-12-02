package top.haice.errorhunter.claude.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.data.DraftInput
import top.haice.errorhunter.claude.data.ErrorRepository
import top.haice.errorhunter.claude.data.FaultInjector
import top.haice.errorhunter.claude.data.FaultPoint
import top.haice.errorhunter.claude.data.KnowledgeAssets
import top.haice.errorhunter.claude.data.local.AppDatabase
import top.haice.errorhunter.claude.domain.ErrorType
import top.haice.errorhunter.claude.domain.FixedFamilyClock
import top.haice.errorhunter.claude.domain.QuestionStatus
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 回归：草稿保存失败时，EntryViewModel 不能确认旧草稿，也不能静默退出（会丢掉刚才的修改）。
 * 与 ClosedLoopRepositoryTest 一样：同一份源码在 JVM 上由 Robolectric 跑、在模拟器上再跑一次，结果分开记录。
 */
@RunWith(AndroidJUnit4::class)
class EntryViewModelSaveFailureTest {
    private lateinit var context: Context
    private lateinit var dbName: String
    private lateinit var db: AppDatabase
    private val failDraftSaves = AtomicBoolean(false)
    private val clock = FixedFamilyClock(1_796_000_000_000L)

    private val input = DraftInput(
        stemText = "3.6÷0.4=？", correctAnswer = "9", childAnswer = "0.9",
        errorType = ErrorType.CALCULATION, primaryNodeId = "M_DEC_DIV_02",
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        context = ApplicationProvider.getApplicationContext()
        dbName = "vm-failure-${UUID.randomUUID()}.db"
        db = AppDatabase.open(context, dbName)
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(dbName)
        Dispatchers.resetMain()
    }

    private fun repo() = ErrorRepository(
        db, clock,
        FaultInjector { if (it == FaultPoint.DURING_DRAFT_SAVE && failDraftSaves.get()) throw IOException("injected draft-save failure") },
    )

    private fun count(sql: String): Int =
        db.openHelper.readableDatabase.query(sql).use { c -> c.moveToFirst(); c.getInt(0) }

    private fun text(sql: String): String =
        db.openHelper.readableDatabase.query(sql).use { c -> c.moveToFirst(); c.getString(0) }

    private suspend fun <T> within(block: suspend () -> T): T = withTimeout(30_000) { block() }

    private suspend fun savedViewModel(): Pair<EntryViewModel, String> {
        val r = repo()
        r.seedKnowledge(KnowledgeAssets.loadMathGrade5(context))
        val child = r.createChildIfAbsent("测试孩子", 1)
        val vm = EntryViewModel(r, child.id, null)
        within { vm.ui.first { !it.loading } }
        vm.onFormChanged(input)
        val saved = within { vm.ui.first { it.saveState == SaveState.Saved && it.status == QuestionStatus.NEED_CONFIRM } }
        return vm to saved.draftId!!
    }

    @Test
    fun failedSaveBlocksConfirmAndBlocksLeavingThenRecovers() = runBlocking {
        val (vm, id) = savedViewModel()

        // 之后的每次草稿保存都失败；家长改了答案并点击确认
        failDraftSaves.set(true)
        vm.onFormChanged(input.copy(correctAnswer = "99"))
        vm.confirm()
        val failed = within { vm.ui.first { !it.confirming && it.saveState == SaveState.Failed } }
        assertNull("保存失败时不得确认", failed.confirmedId)
        assertTrue(failed.message.orEmpty().contains("保存失败"))
        // 数据库里仍是旧草稿，没有被确认，也没有复习状态
        assertEquals("NEED_CONFIRM", text("SELECT status FROM question WHERE id = '$id'"))
        assertEquals("9", text("SELECT correctAnswer FROM question WHERE id = '$id'"))
        assertEquals(0, count("SELECT COUNT(*) FROM review_state"))
        assertEquals(0, count("SELECT COUNT(*) FROM question WHERE status = 'CONFIRMED'"))

        // 保存失败时不能直接退出
        val left = AtomicBoolean(false)
        vm.flushThen { left.set(true) }
        within { vm.ui.first { it.leaveBlocked } }
        assertFalse("保存失败时不得执行离开", left.get())

        // 故障排除后再次确认：先把最新修改写进去，再入库
        failDraftSaves.set(false)
        vm.confirm()
        val done = within { vm.ui.first { it.confirmedId != null } }
        assertEquals(id, done.confirmedId)
        assertEquals("99", text("SELECT correctAnswer FROM question WHERE id = '$id'"))
        assertEquals("CONFIRMED", text("SELECT status FROM question WHERE id = '$id'"))
        assertEquals(1, count("SELECT COUNT(*) FROM review_state"))
        assertEquals(1, count("SELECT COUNT(*) FROM review_history"))
    }

    @Test
    fun successfulSaveLetsTheUserLeaveWithTheEditPersisted() = runBlocking {
        val (vm, id) = savedViewModel()
        vm.onFormChanged(input.copy(note = "小数点位置错了"))
        val left = AtomicBoolean(false)
        vm.flushThen { left.set(true) }
        within { vm.ui.first { it.saveState == SaveState.Saved && !it.leaveBlocked } }
        // flushThen 在保存成功后才回调
        var tries = 0
        while (!left.get() && tries++ < 300) kotlinx.coroutines.delay(100)
        assertTrue(left.get())
        assertEquals("小数点位置错了", text("SELECT observedError FROM error_summary WHERE questionId = '$id'"))
    }
}
