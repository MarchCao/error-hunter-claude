package top.haice.errorhunter.claude

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.espresso.Espresso.closeSoftKeyboard
import top.haice.errorhunter.claude.ClosedLoopUiFlow.waitEnabled
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.ClosedLoopUiFlow.waitForTag
import top.haice.errorhunter.claude.data.DraftInput
import top.haice.errorhunter.claude.data.DraftSaveResult
import top.haice.errorhunter.claude.data.ConfirmResult

@RunWith(AndroidJUnit4::class)
class StudentRoleDeviceTest {
    @get:Rule val compose=createEmptyComposeRule()
    private val app:ErrorHunterApp get()=ApplicationProvider.getApplicationContext()

    @Test fun protectedStudentNeverReopensParentBackStackAndAnswerAppearsOnlyAfterSubmit() {
        val c=app.container
        val pin="731952"
        assertFalse(c.parentPin.enabled())
        c.database.clearAllTables()
        runBlocking {
            c.repository.seedKnowledge(c.knowledgeTree)
            val child=c.repository.createChildIfAbsent("合成学生",1)
            val d=c.repository.saveDraft(child.id,null,DraftInput(stemText="3.6÷0.4",correctAnswer="ANSWER_SENTINEL",
                childAnswer="PRIVATE_ORIGINAL",note="PRIVATE_CARD",primaryNodeId="M_DEC_DIV_02")) as DraftSaveResult.Saved
            assertTrue(c.repository.confirm(d.questionId) is ConfirmResult.Confirmed)
            c.parentPin.change("",pin)
        }
        val scenario=ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitForTag("student_parent")
            compose.onAllNodesWithTag("nav_errorbook").assertCountEquals(0)
            compose.onAllNodesWithTag("home_greeting").assertCountEquals(0)
            compose.onAllNodesWithText("PRIVATE_ORIGINAL",substring=true).assertCountEquals(0)
            compose.onNodeWithText("自由练习").performScrollTo().performClick()
            compose.waitForTag("student_question")
            compose.onNodeWithTag("student_question").performScrollTo().performClick()
            compose.waitForTag("student_stem")
            compose.onAllNodesWithText("ANSWER_SENTINEL",substring=true).assertCountEquals(0)
            compose.onNodeWithTag("student_response").performScrollTo().performTextInput("my answer")
            // The small API34 emulator has an IME covering the lower action area.
            // Dismiss it as a user would, then require an enabled, visible real touch target.
            closeSoftKeyboard()
            compose.waitEnabled("student_submit")
            compose.onNodeWithTag("student_submit").performScrollTo().assertIsDisplayed().performClick()
            compose.waitForTag("student_answer")
            compose.onNodeWithTag("student_answer").assertTextContains("ANSWER_SENTINEL",substring=true)
            compose.onAllNodesWithText("PRIVATE_CARD",substring=true).assertCountEquals(0)
            compose.onNodeWithTag("student_result_WRONG").performScrollTo().performClick()
            compose.waitForTag("student_question")
            compose.onNodeWithTag("student_parent").performScrollTo().performClick()
            compose.waitForTag("parent_unlock_pin")
            compose.onNodeWithTag("parent_unlock_pin").performTextInput(pin)
            closeSoftKeyboard()
            compose.waitEnabled("parent_unlock_confirm")
            compose.onNodeWithTag("parent_unlock_confirm").assertIsDisplayed().performClick()
            compose.waitForTag("home_greeting",30_000)
            compose.onNodeWithTag("home_student").performScrollTo().performClick()
            compose.waitForTag("student_parent")
            // Send Back through the real Activity dispatcher.
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitForTag("student_parent")
            compose.onAllNodesWithTag("home_greeting").assertCountEquals(0)
            scenario.recreate()
            compose.waitForTag("student_parent")
            compose.onAllNodesWithTag("nav_errorbook").assertCountEquals(0)
        } finally {
            scenario.close()
            runBlocking {c.parentPin.disable(pin)}
            c.database.clearAllTables()
        }
    }
    @Test fun dailyReviewUsesAutomaticGradingAndContinuesWithoutChoosingAgain() {
        val c=app.container
        val pin="731953"
        assertFalse(c.parentPin.enabled())
        c.database.clearAllTables()
        val ids=runBlocking {
            c.repository.seedKnowledge(c.knowledgeTree)
            val child=c.repository.createChildIfAbsent("合成学生",1)
            val result=listOf("0.024×35","0.028×30").map { stem ->
                val d=c.repository.saveDraft(child.id,null,DraftInput(stemText=stem,correctAnswer="0.84",
                    primaryNodeId="M_MUL_01")) as DraftSaveResult.Saved
                assertTrue(c.repository.confirm(d.questionId) is ConfirmResult.Confirmed)
                val dao=c.database.errorDao()
                val state=checkNotNull(dao.reviewState(d.questionId))
                assertEquals(1,dao.updateReviewState(state.copy(nextReviewDate=c.clock.today().toString())))
                d.questionId
            }
            c.parentPin.change("",pin)
            result
        }
        val scenario=ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitEnabled("student_start_daily")
            compose.onNodeWithTag("student_start_daily").performScrollTo().performClick()
            compose.waitForTag("student_stem")
            compose.onNodeWithTag("student_response").performScrollTo().performTextInput("0.084")
            closeSoftKeyboard()
            compose.waitEnabled("student_submit")
            compose.onNodeWithTag("student_submit").performScrollTo().performClick()
            compose.waitEnabled("student_auto_result")
            compose.onAllNodesWithTag("student_result_INDEPENDENT_CORRECT").assertCountEquals(0)
            compose.onNodeWithTag("student_auto_result").performScrollTo().performClick()
            compose.waitEnabled("student_start_daily")
            compose.onNodeWithTag("student_start_daily").performScrollTo().performClick()
            compose.waitForTag("student_stem")
            compose.onNodeWithTag("student_response").performScrollTo().performTextInput("0.840")
            closeSoftKeyboard()
            compose.waitEnabled("student_submit")
            compose.onNodeWithTag("student_submit").performScrollTo().performClick()
            compose.waitEnabled("student_auto_result")
            compose.onNodeWithTag("student_auto_result").performScrollTo().performClick()
            compose.waitUntil(20_000){compose.onAllNodesWithText("本轮完成 2 道",substring=true).fetchSemanticsNodes().isNotEmpty()}
            runBlocking {
                val stages=ids.map{checkNotNull(c.database.errorDao().reviewState(it)).stage}.sorted()
                assertEquals(listOf(0,1),stages)
            }
        } finally {
            scenario.close()
            runBlocking {c.parentPin.disable(pin)}
            c.database.clearAllTables()
        }
    }

}
