package top.haice.errorhunter.claude

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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

    fun ComposeTestRule.waitForTag(tag: String, timeoutMs: Long = 20_000) {
        waitUntil(timeoutMs) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }

    fun ComposeTestRule.waitGone(tag: String, timeoutMs: Long = 20_000) {
        waitUntil(timeoutMs) { onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }
    }

    fun ComposeTestRule.waitEnabled(tag: String, timeoutMs: Long = 20_000) {
        waitUntil(timeoutMs) { runCatching { onNodeWithTag(tag).assertIsEnabled() }.isSuccess }
    }

    fun ComposeTestRule.waitSaved(timeoutMs: Long = 20_000) {
        waitUntil(timeoutMs) {
            runCatching { onNodeWithTag("entry_save_status").assertTextContains("草稿已自动保存", substring = true) }.isSuccess
        }
    }

    fun ComposeTestRule.createChildThroughUi() {
        waitForTag("onboarding_title")
        onNodeWithTag("onboarding_nickname").performTextInput(NICKNAME)
        onNodeWithTag("onboarding_start").performClick()
        waitForTag("home_greeting")
    }

    fun ComposeTestRule.openEntryFromHome() {
        onNodeWithTag("home_add").performClick()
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
