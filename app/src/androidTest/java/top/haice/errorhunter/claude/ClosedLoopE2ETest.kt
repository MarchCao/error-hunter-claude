package top.haice.errorhunter.claude

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.ClosedLoopUiFlow.LEAF_ID
import top.haice.errorhunter.claude.ClosedLoopUiFlow.LEAF_NAME
import top.haice.errorhunter.claude.ClosedLoopUiFlow.STEM
import top.haice.errorhunter.claude.ClosedLoopUiFlow.createChildThroughUi
import top.haice.errorhunter.claude.ClosedLoopUiFlow.expandTo
import top.haice.errorhunter.claude.ClosedLoopUiFlow.openEntryFromHome
import top.haice.errorhunter.claude.ClosedLoopUiFlow.pickKnowledgePoint
import top.haice.errorhunter.claude.ClosedLoopUiFlow.typeStemAndAnswers
import top.haice.errorhunter.claude.ClosedLoopUiFlow.waitEnabled
import top.haice.errorhunter.claude.ClosedLoopUiFlow.waitForTag
import top.haice.errorhunter.claude.ClosedLoopUiFlow.waitSaved
import top.haice.errorhunter.claude.data.KnowledgeAssets

/**
 * 模拟器/真机上的端到端测试：真实 MainActivity + 真实文件数据库（每个测试开始前清空表，仅限测试包）。
 * 路径：首次建档 → 无图手工录题 → 草稿找回 → 选已核对知识点 → 确认 → 从错题本打开同一题。
 */
@RunWith(AndroidJUnit4::class)
class ClosedLoopE2ETest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app: ErrorHunterApp get() = ApplicationProvider.getApplicationContext()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun clean() {
        app.container.database.clearAllTables()
    }

    @After
    fun close() {
        scenario?.close()
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun count(sql: String): Int =
        app.container.database.openHelper.readableDatabase.query(sql).use { c -> c.moveToFirst(); c.getInt(0) }

    @Test
    fun installedBuildIsTheTestPackageAndMatchesTheCommitUnderTest() {
        assertTrue("必须是 .debug 测试包", BuildConfig.APPLICATION_ID.endsWith(".debug"))
        val expected = InstrumentationRegistry.getArguments().getString("expectedCommit")
        if (expected != null) assertEquals("APK 内嵌提交 SHA 与 CI 被测提交不一致", expected, BuildConfig.GIT_SHA)
    }

    @Test
    fun blankBackDiscardAndMissingPdfDirectory() {
        launch()
        compose.createChildThroughUi()
        compose.onNodeWithTag("home_subject").assertTextContains("数学",substring=true)
        compose.openEntryFromHome()
        compose.onNodeWithTag("entry_back").performScrollTo().performClick()
        compose.waitForTag("home_greeting")
        assertEquals(0,count("SELECT COUNT(*) FROM question"))
        compose.openEntryFromHome()
        compose.onNodeWithTag("entry_stem").performTextInput("合成草稿")
        closeSoftKeyboard()
        compose.onNodeWithTag("entry_back").performScrollTo().performClick()
        compose.waitForTag("entry_leave_discard")
        compose.onNodeWithTag("entry_leave_discard").performClick()
        compose.waitForTag("entry_discard_confirm")
        compose.onNodeWithTag("entry_discard_confirm").performClick()
        compose.waitForTag("home_greeting")
        assertEquals(0,count("SELECT COUNT(*) FROM question"))
        compose.onNodeWithTag("home_textbooks").performScrollTo().performClick()
        compose.waitForTag("textbook_open_directory")
        compose.onNodeWithTag("textbook_open_directory").performScrollTo().performClick()
        compose.waitForTag("textbook_no_pdf")
        compose.onNodeWithTag("textbook_reader_import").assertExists()
    }

    @Test
    fun fullClosedLoopThroughTheUi() {
        val tree = KnowledgeAssets.loadMathGrade5(app)
        launch()

        // 1 首次建档
        compose.createChildThroughUi()
        compose.onNodeWithTag("home_greeting").assertTextContains("测试孩子", substring = true)
        assertEquals(1, count("SELECT COUNT(*) FROM child"))

        // 2 无图手工录题（还没选知识点，不能确认）
        compose.openEntryFromHome()
        compose.typeStemAndAnswers()
        compose.onNodeWithTag("entry_confirm").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("entry_blockers").assertTextContains("知识点", substring = true)
        assertEquals(1, count("SELECT COUNT(*) FROM question WHERE status = 'DRAFT'"))

        // 3 草稿可找回：返回首页 → 草稿列表里有它 → 点进去文字还在
        closeSoftKeyboard()
        compose.onNodeWithTag("entry_back").performScrollTo().performClick()
        compose.waitForTag("entry_leave_save")
        compose.onNodeWithTag("entry_leave_save").performClick()
        compose.waitForTag("home_draft_row")
        compose.onAllNodesWithTag("home_draft_row").assertCountEquals(1)
        compose.onNodeWithTag("home_draft_row").assertTextContains(STEM, substring = true)
        compose.onNodeWithTag("home_draft_row").performScrollTo().performClick()
        compose.waitForTag("entry_stem")
        compose.onNodeWithTag("entry_stem").assertTextContains(STEM, substring = true)
        compose.onNodeWithTag("entry_answer").assertTextContains("9", substring = true)
        compose.onNodeWithTag("entry_child_answer").assertTextContains("0.9", substring = true)

        // 4 未核对的知识点不能选（照实显示并禁用）
        val unverified = tree.leaves().first { !it.verified }
        compose.onNodeWithTag("entry_pick_node").performScrollTo().performClick()
        compose.waitForTag("picker_list")
        compose.expandTo(tree, unverified.id)
        compose.onNodeWithTag("node_${unverified.id}").performScrollTo().assertTextContains("未核对教材", substring = true)
        compose.onNodeWithTag("node_${unverified.id}").performClick()
        compose.waitForTag("picker_list") // 对话框仍然开着
        compose.onNodeWithTag("picker_close").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("picker_list").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("entry_node_text").performScrollTo().assertTextEquals("还没有选择")

        // 5 选已核对的苏教版知识点 → 待确认
        compose.pickKnowledgePoint(tree, LEAF_ID)
        compose.waitSaved()
        compose.onNodeWithTag("entry_node_text").performScrollTo().assertTextContains(LEAF_NAME, substring = true)
        compose.waitEnabled("entry_confirm")

        // 6 确认入库 → 自动进入错题本
        compose.onNodeWithTag("entry_confirm").performScrollTo().performClick()
        compose.waitForTag("errorbook_row")
        compose.onAllNodesWithTag("errorbook_row").assertCountEquals(1)

        // 7 从错题本打开同一题
        compose.onNodeWithTag("errorbook_row").assertTextContains(STEM, substring = true)
        compose.onNodeWithTag("errorbook_row").performScrollTo().performClick()
        compose.waitForTag("detail_stem")
        compose.onNodeWithTag("detail_no").assertTextEquals("第 1 题")
        compose.onNodeWithTag("detail_stem").assertTextEquals(STEM)
        compose.onNodeWithTag("detail_answer").assertTextEquals("9")
        compose.onNodeWithTag("detail_child_answer").assertTextEquals("0.9")
        compose.onNodeWithTag("detail_node").assertTextContains(LEAF_NAME, substring = true)
        compose.onNodeWithTag("detail_status").assertTextContains("已确认", substring = true)
        compose.onNodeWithTag("detail_status").assertTextContains("家长手工录入", substring = true)
        compose.onNodeWithTag("detail_error_type").assertTextEquals("计算")
        compose.onNodeWithTag("detail_stage").assertTextContains("第 0 / 4 阶段", substring = true)
        compose.onNodeWithTag("detail_next_review").assertTextContains("下次复习：", substring = true)
        compose.onNodeWithTag("detail_history_0").assertTextContains("首次录入错题", substring = true)

        // 数据库里恰好各一条，且没有第二条
        assertEquals(1, count("SELECT COUNT(*) FROM question WHERE status = 'CONFIRMED'"))
        assertEquals(1, count("SELECT COUNT(*) FROM question"))
        assertEquals(1, count("SELECT COUNT(*) FROM error_summary WHERE confirmedAt IS NOT NULL"))
        assertEquals(1, count("SELECT COUNT(*) FROM review_state WHERE stage = 0 AND status = 'PENDING'"))
        assertEquals(1, count("SELECT COUNT(*) FROM review_history WHERE practiceKind = 'NEW_ERROR'"))
        assertEquals(
            1,
            count(
                "SELECT COUNT(*) FROM review_state WHERE nextReviewDate = date(cycleStartDate, '+1 day')",
            ),
        )
    }
    @Test
    fun importedOriginalEnablesAiEntryWithoutSeparatePreparationAndCancelSendsNothing() {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        val settings = app.container.proxySettings
        val oldSettings = runCatching { settings.load() }.getOrNull()
        val file = java.io.File.createTempFile("synthetic-entry", ".jpg", app.cacheDir)
        var evidence: String? = null
        var draft: String? = null
        try {
            kotlinx.coroutines.runBlocking {
                settings.save(server.url("/").toString().replace("localhost", "127.0.0.1"),
                    "synthetic-upload-review-token", true)
            }
            launch()
            compose.createChildThroughUi(semanticActivation = true)
            val bitmap = android.graphics.Bitmap.createBitmap(320, 180, android.graphics.Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(android.graphics.Color.CYAN)
                file.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally { bitmap.recycle() }
            kotlinx.coroutines.runBlocking {
                val child = checkNotNull(app.container.database.errorDao().firstChild())
                val p = app.container.originals.importFrom(android.net.Uri.fromFile(file))
                evidence = p
                val saved = app.container.repository.saveDraft(child.id, null,
                    top.haice.errorhunter.claude.data.DraftInput(stemText = "合成上传验证", originalImagePaths = listOf(p)))
                    as top.haice.errorhunter.claude.data.DraftSaveResult.Saved
                draft = saved.questionId
            }
            compose.waitForTag("home_draft_row")
            compose.onNodeWithTag("home_draft_row").performScrollTo().performClick()
            compose.waitForTag("entry_stem")
            compose.waitEnabled("entry_analyze")
            compose.onNodeWithTag("entry_analyze").performScrollTo().performClick()
            compose.waitEnabled("upload_review_0")
            compose.onNodeWithTag("upload_consent").assertIsNotEnabled()
            compose.onNodeWithTag("upload_send").assertIsNotEnabled()
            assertEquals(0, server.requestCount)
            compose.onNodeWithTag("upload_cancel").performClick()
            compose.waitEnabled("entry_analyze")
            assertEquals(0, server.requestCount)
        } finally {
            scenario?.close()
            scenario = null
            kotlinx.coroutines.runBlocking {
                draft?.let { app.container.repository.discardDraft(it) }
                if (oldSettings != null) settings.save(oldSettings.baseUrl, oldSettings.token, true)
                else settings.clear()
            }
            evidence?.let { app.container.originals.verifiedFile(it)?.delete() }
            file.delete()
            server.shutdown()
        }
    }

}
