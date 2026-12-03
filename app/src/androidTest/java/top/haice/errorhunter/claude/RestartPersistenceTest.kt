package top.haice.errorhunter.claude

import android.os.Process
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.ClosedLoopUiFlow.LEAF_ID
import top.haice.errorhunter.claude.ClosedLoopUiFlow.LEAF_NAME
import top.haice.errorhunter.claude.ClosedLoopUiFlow.STEM
import top.haice.errorhunter.claude.ClosedLoopUiFlow.createChildThroughUi
import top.haice.errorhunter.claude.ClosedLoopUiFlow.openEntryFromHome
import top.haice.errorhunter.claude.ClosedLoopUiFlow.pickKnowledgePoint
import top.haice.errorhunter.claude.ClosedLoopUiFlow.typeStemAndAnswers
import top.haice.errorhunter.claude.ClosedLoopUiFlow.waitEnabled
import top.haice.errorhunter.claude.ClosedLoopUiFlow.waitForTag
import top.haice.errorhunter.claude.ClosedLoopUiFlow.waitSaved
import top.haice.errorhunter.claude.data.KnowledgeAssets
import java.io.File

/**
 * 「关闭后重新启动、不清数据」测试，分两个阶段，由 scripts/ci-emulator.sh 在两次独立的
 * `am instrument` 之间执行 `am force-stop`（真实杀进程，不执行 pm clear）：
 *   phaseA：清空 → 走完 C1 闭环 → 写下进程标记；
 *   phaseB：新进程里 **不清数据、不重新建档**，核对数据库与界面。
 * 单独运行 phaseB（没有 phaseA 留下的标记）会直接失败，而不是悄悄通过。
 */
@RunWith(AndroidJUnit4::class)
class RestartPersistenceTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app: ErrorHunterApp get() = ApplicationProvider.getApplicationContext()
    private val marker: File get() = File(app.filesDir, "restart-marker.txt")
    private var scenario: ActivityScenario<MainActivity>? = null

    @After
    fun close() {
        scenario?.close()
    }

    private fun count(sql: String): Int =
        app.container.database.openHelper.readableDatabase.query(sql).use { c -> c.moveToFirst(); c.getInt(0) }

    private fun text(sql: String): String =
        app.container.database.openHelper.readableDatabase.query(sql).use { c -> c.moveToFirst(); c.getString(0) }

    @Test
    fun phaseA_createAndConfirm() {
        app.container.database.clearAllTables()
        marker.delete()
        val tree = KnowledgeAssets.loadMathGrade5(app)
        scenario = ActivityScenario.launch(MainActivity::class.java)

        compose.createChildThroughUi(semanticActivation = true)
        compose.openEntryFromHome()
        compose.typeStemAndAnswers()
        compose.pickKnowledgePoint(tree, LEAF_ID)
        compose.waitSaved()
        compose.waitEnabled("entry_confirm")
        compose.onNodeWithTag("entry_confirm").performClick()
        compose.waitForTag("errorbook_row")

        assertEquals(1, count("SELECT COUNT(*) FROM question WHERE status = 'CONFIRMED'"))
        marker.writeText(
            listOf(
                "pid=${Process.myPid()}",
                "startElapsed=${Process.getStartElapsedRealtime()}",
                "questionId=${text("SELECT id FROM question LIMIT 1")}",
                "childId=${text("SELECT id FROM child LIMIT 1")}",
                "nextReviewDate=${text("SELECT nextReviewDate FROM review_state LIMIT 1")}",
            ).joinToString("\n"),
        )
    }

    @Test
    fun phaseB_afterProcessKill_dataAndUiSurvive() {
        assertTrue("缺少 phaseA 的标记文件：phaseB 不能单独运行", marker.exists())
        val m = marker.readLines().associate { it.substringBefore('=') to it.substringAfter('=') }

        // 1 这是一个全新的进程（不是 phaseA 的那个）
        assertNotEquals("phaseB 必须在新进程中运行", m.getValue("pid"), Process.myPid().toString())
        assertNotEquals(m.getValue("startElapsed"), Process.getStartElapsedRealtime().toString())

        // 2 数据没有被清掉：每张表恰好一条，内容与 phaseA 记录一致
        assertEquals(1, count("SELECT COUNT(*) FROM child"))
        assertEquals(m.getValue("childId"), text("SELECT id FROM child"))
        assertEquals(1, count("SELECT COUNT(*) FROM question"))
        assertEquals(m.getValue("questionId"), text("SELECT id FROM question"))
        assertEquals("CONFIRMED", text("SELECT status FROM question"))
        assertEquals(STEM, text("SELECT stemText FROM question"))
        assertEquals(LEAF_ID, text("SELECT primaryNodeId FROM question"))
        assertEquals(1, count("SELECT COUNT(*) FROM question_attempt"))
        assertEquals(1, count("SELECT COUNT(*) FROM error_summary WHERE confirmedAt IS NOT NULL"))
        assertEquals(1, count("SELECT COUNT(*) FROM review_state"))
        assertEquals(m.getValue("nextReviewDate"), text("SELECT nextReviewDate FROM review_state"))
        assertEquals(1, count("SELECT COUNT(*) FROM review_history"))

        // 3 界面：直接进入首页（没有再次出现建档页），错题本里仍是同一道题
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitForTag("home_greeting")
        compose.onAllNodesWithTag("onboarding_title").assertCountEquals(0)
        compose.onNodeWithTag("home_greeting").assertTextContains("测试孩子", substring = true)
        // Room flow initially emits the placeholder count; await the actual persisted value.
        compose.waitUntil(20_000) {
            runCatching { compose.onNodeWithTag("home_confirmed_count").assertTextEquals("已入库 1 道") }.isSuccess
        }
        compose.onNodeWithTag("home_confirmed_count").assertTextEquals("已入库 1 道")
        compose.onNodeWithTag("nav_errorbook").performClick()
        compose.waitForTag("errorbook_row")
        compose.onAllNodesWithTag("errorbook_row").assertCountEquals(1)
        compose.onNodeWithTag("errorbook_row").performScrollTo().performClick()
        compose.waitForTag("detail_stem")
        compose.onNodeWithTag("detail_stem").assertTextEquals(STEM)
        compose.onNodeWithTag("detail_no").assertTextEquals("第 1 题")
        compose.onNodeWithTag("detail_node").assertTextContains(LEAF_NAME, substring = true)
        compose.onNodeWithTag("detail_next_review").assertTextContains("下次复习：", substring = true)

        // 4 再次读取后仍然只有一条（界面访问没有悄悄新增记录）
        assertEquals(1, count("SELECT COUNT(*) FROM question"))
        assertEquals(1, count("SELECT COUNT(*) FROM review_state"))
        assertEquals(1, count("SELECT COUNT(*) FROM review_history"))
    }
}
