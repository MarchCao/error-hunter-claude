package top.haice.errorhunter.claude.domain

import org.junit.Assert.*
import org.junit.Test

class StudentSheetTest {
    private val gate = QuestionGate(QuestionStatus.CONFIRMED, QuestionSource.MANUAL, false, "leaf",
        "PRIVATE_ANSWER", "3.6÷0.4", false, false, false)

    @Test fun projectionContainsOnlyStudentFields() {
        val item = StudentSheet.project(gate, 3, null)
        assertEquals(StudentSheetItem(3, "3.6÷0.4", null, 60), item)
        assertFalse(item.toString().contains("PRIVATE_ANSWER"))
    }

    @Test fun unverifiedOptionalImageIsNeverIncluded() {
        val item = StudentSheet.project(gate.copy(hasCleanImage = true), 3, "evidence.png")
        assertNull(item.cleanImagePath)
    }

    @Test fun requiredImageNeedsApprovalAndPath() {
        assertTrue(runCatching { StudentSheet.project(gate.copy(needsCleanImage = true, hasCleanImage = true), 3, "x") }.isFailure)
        assertTrue(runCatching { StudentSheet.project(gate.copy(needsCleanImage = true, hasCleanImage = true, cleanImageVerified = true), 3, null) }.isFailure)
        assertEquals("clean.png", StudentSheet.project(gate.copy(needsCleanImage = true, hasCleanImage = true, cleanImageVerified = true), 3, "clean.png").cleanImagePath)
    }

    @Test fun draftsMockUnknownArchivedAndMissingAnswersAreRejected() {
        listOf(gate.copy(status = QuestionStatus.DRAFT), gate.copy(source = QuestionSource.MOCK),
            gate.copy(source = QuestionSource.UNVERIFIED), gate.copy(archived = true),
            gate.copy(correctAnswer = null), gate.copy(primaryNodeId = null)).forEach {
            assertTrue(runCatching { StudentSheet.project(it, 3, null) }.isFailure)
        }
    }
}
