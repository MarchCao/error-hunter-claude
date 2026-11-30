package top.haice.errorhunter.claude

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.Bitmap
import android.util.Log
import java.io.File
import top.haice.errorhunter.claude.domain.KnowledgeTree

/** C1 闭环在界面上的每一步。端到端测试与「杀进程重启」测试共用，保证走的是同一条真实路径。 */
object ClosedLoopUiFlow {
    const val NICKNAME = "测试孩子"
    const val STEM = "3.6÷0.4=？"
    const val ANSWER = "9"
    const val CHILD_ANSWER = "0.9"
    const val NOTE = "小数点位置错了"
    const val LEAF_ID = "M_DEC_DIV_02"
    const val LEAF_NAME = "除数是小数的小数除法"

    /** 等待条件；超时则把语义树和截图写到应用 files 目录（ci-emulator.sh 会取走），再抛出原异常。 */
    private fun ComposeTestRule.waitOrDump(key: String, timeoutMs: Long, condition: () -> Boolean) {
        try {
            waitUntil(timeoutMs, condition)
        } catch (t: Throwable) {
            dumpUi(key)
            throw t
        }
    }

    fun ComposeTestRule.dumpUi(key: String) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val safe = key.replace(Regex("[^A-Za-z0-9_]"), "_").take(60)
        runCatching {
            val sb = StringBuilder()
            onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().forEach { dumpNode(it, 0, sb) }
            File(ctx.filesDir, "ui-timeout-$safe.txt").writeText(sb.toString())
            Log.e("EH_UI_TIMEOUT", "$key\n$sb")
        }
        runCatching {
            val bmp = onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
            File(ctx.filesDir, "ui-timeout-$safe.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun dumpNode(n: SemanticsNode, depth: Int, sb: StringBuilder) {
        sb.append("  ".repeat(depth)).append("Node#").append(n.id).append(' ')
            .append(n.config.joinToString { "${it.key.name}=${it.value}" }).append('\n')
        n.children.forEach { dumpNode(it, depth + 1, sb) }
    }

    fun ComposeTestRule.waitForTag(tag: String, timeoutMs: Long = 20_000) {
        waitOrDump("waitForTag_$tag", timeoutMs) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    fun ComposeTestRule.waitGone(tag: String, timeoutMs: Long = 20_000) {
        waitOrDump("waitGone_$tag", timeoutMs) { onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }
    }

    fun ComposeTestRule.waitEnabled(tag: String, timeoutMs: Long = 20_000) {
        waitOrDump("waitEnabled_$tag", timeoutMs) { runCatching { onNodeWithTag(tag).assertIsEnabled() }.isSuccess }
    }

    fun ComposeTestRule.waitSaved(timeoutMs: Long = 20_000) {
        waitOrDump("waitSaved", timeoutMs) {
            runCatching { onNodeWithTag("entry_save_status").assertTextContains("草稿已自动保存", substring = true) }.isSuccess
        }
    }

    fun ComposeTestRule.createChildThroughUi(semanticActivation: Boolean = false) {
        waitForTag("onboarding_title")
        onNodeWithTag("onboarding_nickname").performTextInput(NICKNAME)
        waitEnabled("onboarding_start")
        val start = onNodeWithTag("onboarding_start").performScrollTo().assertIsDisplayed()
        if (semanticActivation) {
            // Restart setup exercises the real UI callback without relying on IME/touch
            // positioning. The independent fullClosedLoopThroughTheUi keeps touch testing.
            start.performSemanticsAction(SemanticsActions.OnClick) { action ->
                check(action()) { "建档按钮的语义动作未被处理" }
            }
        } else {
            start.performClick()
        }
        waitForTag("home_greeting")
    }

    fun ComposeTestRule.openEntryFromHome() {
        onNodeWithTag("home_add").performScrollTo().performClick()
        waitForTag("entry_stem")
    }

    fun ComposeTestRule.typeStemAndAnswers() {
        onNodeWithTag("entry_stem").performTextInput(STEM)
        onNodeWithTag("entry_answer").performTextInput(ANSWER)
        onNodeWithTag("entry_child_answer").performTextInput(CHILD_ANSWER)
        onNodeWithTag("entry_errortype_CALCULATION").performScrollTo().performClick()
        onNodeWithTag("entry_note").performScrollTo().performTextInput(NOTE)
        waitSaved()
    }

    /** 展开所选叶子的所有祖先，再点叶子本身。 */
    fun ComposeTestRule.expandTo(tree: KnowledgeTree, leafId: String) {
        tree.path(leafId).dropLast(1).forEach {
            onNodeWithTag("node_${it.id}").performScrollTo().performClick()
        }
        waitForTag("node_$leafId")
    }

    fun ComposeTestRule.pickKnowledgePoint(tree: KnowledgeTree, leafId: String) {
        onNodeWithTag("entry_pick_node").performScrollTo().performClick()
        waitForTag("picker_list")
        expandTo(tree, leafId)
        onNodeWithTag("node_$leafId").performScrollTo().performClick()
        waitGone("picker_list")
    }
}
