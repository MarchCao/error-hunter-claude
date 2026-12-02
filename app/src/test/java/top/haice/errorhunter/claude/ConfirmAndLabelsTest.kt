package top.haice.errorhunter.claude

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.haice.errorhunter.claude.domain.ConfirmCandidate
import top.haice.errorhunter.claude.domain.ConfirmValidator
import top.haice.errorhunter.claude.domain.FixedFamilyClock
import top.haice.errorhunter.claude.domain.Labels
import top.haice.errorhunter.claude.domain.NodeFacts
import top.haice.errorhunter.claude.domain.PracticeKind
import top.haice.errorhunter.claude.domain.QuestionSource
import top.haice.errorhunter.claude.domain.QuestionStatus
import top.haice.errorhunter.claude.domain.ReviewStatus
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class ConfirmAndLabelsTest {
    private fun ok() = ConfirmCandidate(
        status = QuestionStatus.DRAFT, source = QuestionSource.MANUAL, archived = false,
        stemText = "3.6÷0.4=？", correctAnswer = "9", needsCleanImage = false,
        hasCleanImage = false, cleanImageVerified = false,
        primaryNodeId = "M_DEC_DIV_02", node = NodeFacts(isLeaf = true, verified = true, active = true),
    )

    @Test
    fun completeManualDraftCanBeConfirmed() {
        assertTrue(ConfirmValidator.blockers(ok()).isEmpty())
        assertTrue(ConfirmValidator.blockers(ok().copy(status = QuestionStatus.NEED_CONFIRM)).isEmpty())
    }

    @Test
    fun missingStemAnswerOrNodeBlocks() {
        assertTrue(ConfirmValidator.blockers(ok().copy(stemText = "  ")).any { it.contains("题面") })
        assertTrue(ConfirmValidator.blockers(ok().copy(correctAnswer = null)).any { it.contains("正确答案") })
        assertTrue(ConfirmValidator.blockers(ok().copy(correctAnswer = "")).any { it.contains("正确答案") })
        val noNode = ConfirmValidator.blockers(ok().copy(primaryNodeId = null, node = null))
        assertTrue(noNode.any { it.contains("知识点") })
    }

    @Test
    fun onlyVerifiedActiveLeafNodesAreAccepted() {
        fun b(n: NodeFacts?) = ConfirmValidator.blockers(ok().copy(node = n))
        assertTrue(b(NodeFacts(isLeaf = true, verified = false, active = true)).any { it.contains("核对") })
        assertTrue(b(NodeFacts(isLeaf = false, verified = true, active = true)).any { it.contains("具体") })
        assertTrue(b(NodeFacts(isLeaf = true, verified = true, active = false)).any { it.contains("停用") })
        assertTrue(b(null).any { it.contains("不存在") })
    }

    @Test
    fun geometryQuestionWithoutCleanImageIsBlockedInThisSlice() {
        val b = ConfirmValidator.blockers(ok().copy(needsCleanImage = true))
        assertTrue(b.any { it.contains("干净题图") })
    }

    @Test
    fun archivedMockAndAnalyzingAreBlocked() {
        assertTrue(ConfirmValidator.blockers(ok().copy(archived = true)).any { it.contains("归档") })
        assertTrue(ConfirmValidator.blockers(ok().copy(source = QuestionSource.MOCK)).any { it.contains("测试数据") })
        assertTrue(ConfirmValidator.blockers(ok().copy(status = QuestionStatus.ANALYZING)).any { it.contains("分析") })
    }

    @Test
    fun labelsAreChineseAndNeverEnumNames() {
        for (s in QuestionStatus.values()) assertFalse(Labels.questionStatus(s) in QuestionStatus.values().map { it.name })
        assertEquals("待复习", Labels.reviewStatus(ReviewStatus.PENDING))
        assertEquals("第 0 / 4 阶段", Labels.stage(0))
        assertEquals("第 4 / 4 阶段", Labels.stage(9))
        assertEquals("家长手工录入", Labels.source(QuestionSource.MANUAL))
        assertTrue(Labels.history(PracticeKind.NEW_ERROR, "RECORDED").contains("首次录入"))
        assertEquals("到期复测：独立做对", Labels.history(PracticeKind.SCHEDULED, "INDEPENDENT_CORRECT"))
    }

    @Test
    fun nextReviewWording() {
        val today = LocalDate.of(2026, 12, 1)
        assertEquals("明天（2026-12-02）", Labels.nextReview(today.plusDays(1), today, ReviewStatus.PENDING))
        assertEquals("今天", Labels.nextReview(today, today, ReviewStatus.PENDING))
        assertEquals("3 天后（2026-12-04）", Labels.nextReview(today.plusDays(3), today, ReviewStatus.TEMP_MASTERED))
        assertEquals("已逾期 2 天（原定 2026-11-29）", Labels.nextReview(today.minusDays(2), today, ReviewStatus.PENDING))
        assertEquals("已掌握，无需再复习", Labels.nextReview(null, today, ReviewStatus.MASTERED))
    }

    @Test
    fun familyClockUsesShanghaiDayBoundary() {
        // 2026-12-01 16:30 UTC = 2026-12-02 00:30 上海：家庭「今天」已经是 12-02
        val utc = ZonedDateTime.of(2026, 12, 1, 16, 30, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals(LocalDate.of(2026, 12, 2), FixedFamilyClock(utc).today())
        // 同一时刻若家庭时区设为 UTC，则仍是 12-01
        assertEquals(LocalDate.of(2026, 12, 1), FixedFamilyClock(utc, ZoneId.of("UTC")).today())
    }
}
