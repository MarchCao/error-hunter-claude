package top.haice.errorhunter.claude

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.haice.errorhunter.claude.domain.DuplicateDetector
import top.haice.errorhunter.claude.domain.DuplicateReason
import top.haice.errorhunter.claude.domain.ExistingQuestionKeys
import top.haice.errorhunter.claude.domain.Hashing
import top.haice.errorhunter.claude.domain.QuestionGate
import top.haice.errorhunter.claude.domain.QuestionGates
import top.haice.errorhunter.claude.domain.QuestionSource
import top.haice.errorhunter.claude.domain.QuestionStatus
import top.haice.errorhunter.claude.domain.QuestionStatusMachine
import top.haice.errorhunter.claude.domain.StemNormalizer

class QuestionRulesTest {
    private fun ok() = QuestionGate(
        status = QuestionStatus.CONFIRMED, source = QuestionSource.MANUAL, archived = false,
        primaryNodeId = "M_AREA_02", correctAnswer = "12", stemText = "求面积",
        needsCleanImage = false, hasCleanImage = false, cleanImageVerified = false,
    )

    @Test
    fun confirmedCompleteQuestionCanEnterReviewAndPdf() {
        assertTrue(QuestionGates.canReview(ok()))
        assertTrue(QuestionGates.canEnterStudentPdf(ok()))
    }

    @Test
    fun eachMissingPieceBlocksReview() {
        assertFalse(QuestionGates.canReview(ok().copy(status = QuestionStatus.NEED_CONFIRM)))
        assertFalse(QuestionGates.canReview(ok().copy(status = QuestionStatus.DRAFT)))
        assertFalse(QuestionGates.canReview(ok().copy(archived = true)))
        assertFalse(QuestionGates.canReview(ok().copy(primaryNodeId = null)))
        assertFalse(QuestionGates.canReview(ok().copy(correctAnswer = null)))
        assertFalse(QuestionGates.canReview(ok().copy(correctAnswer = "   ")))
        assertFalse(QuestionGates.canReview(ok().copy(stemText = "")))
    }

    @Test
    fun mockAndUnverifiedNeverEnterFamilyReview() {
        assertFalse(QuestionGates.canReview(ok().copy(source = QuestionSource.MOCK)))
        assertFalse(QuestionGates.canReview(ok().copy(source = QuestionSource.UNVERIFIED)))
        assertTrue(QuestionGates.canReview(ok().copy(source = QuestionSource.REAL)))
    }

    @Test
    fun geometryQuestionNeedsVerifiedCleanImage() {
        val geo = ok().copy(needsCleanImage = true, stemText = "草坪小路")
        assertFalse("没有干净图", QuestionGates.canReview(geo))
        assertFalse("有图但未确认", QuestionGates.canReview(geo.copy(hasCleanImage = true, cleanImageVerified = false)))
        assertTrue("图已确认", QuestionGates.canReview(geo.copy(hasCleanImage = true, cleanImageVerified = true)))
        // 文字再完整，几何题没有干净图也不能给孩子
        assertTrue(QuestionGates.studentSurfaceBlockers(geo).isNotEmpty())
    }

    @Test
    fun explicitDiagramReferencesCannotBypassReviewEvenWithFalseAiFlag() {
        for (stem in listOf("根据图中的数据，求梯形面积", "如图所示", "看下表回答", "根据\n图中数据")) {
            val gate = ok().copy(stemText = stem, needsCleanImage = false)
            assertFalse(QuestionGates.canReview(gate))
            assertFalse(QuestionGates.canEnterStudentPdf(gate.copy(hasCleanImage = true)))
            assertTrue(QuestionGates.canReview(gate.copy(hasCleanImage = true, cleanImageVerified = true)))
        }
        assertTrue(QuestionGates.canReview(ok().copy(stemText = "梯形上底6厘米，下底12厘米，高4厘米，求面积。")))
    }

    @Test
    fun imageOnlyQuestionIsOkWhenCleanImageVerified() {
        val g = ok().copy(stemText = null, hasCleanImage = true, cleanImageVerified = true)
        assertTrue(QuestionGates.canReview(g))
        assertFalse(QuestionGates.canReview(g.copy(cleanImageVerified = false)))
    }

    @Test
    fun statusMachineAllowsOnlyDesignedTransitions() {
        val s = QuestionStatus.values()
        fun can(a: QuestionStatus, b: QuestionStatus) = QuestionStatusMachine.canTransition(a, b)
        assertTrue(can(QuestionStatus.DRAFT, QuestionStatus.ANALYZING))
        assertTrue(can(QuestionStatus.ANALYZING, QuestionStatus.NEED_CONFIRM))
        assertTrue(can(QuestionStatus.ANALYZING, QuestionStatus.DRAFT)) // 失败/取消
        assertTrue(can(QuestionStatus.NEED_CONFIRM, QuestionStatus.CONFIRMED))
        assertFalse("草稿不能不经确认直接入库", can(QuestionStatus.DRAFT, QuestionStatus.CONFIRMED))
        assertFalse("分析中不能直接入库", can(QuestionStatus.ANALYZING, QuestionStatus.CONFIRMED))
        for (t in s) assertFalse("已确认不再流转：$t", can(QuestionStatus.CONFIRMED, t))
    }

    @Test
    fun analyzingRecoversToDraftAfterRestart() {
        assertEquals(QuestionStatus.DRAFT, QuestionStatusMachine.recoverAfterRestart(QuestionStatus.ANALYZING))
        assertEquals(QuestionStatus.NEED_CONFIRM, QuestionStatusMachine.recoverAfterRestart(QuestionStatus.NEED_CONFIRM))
        assertEquals(QuestionStatus.CONFIRMED, QuestionStatusMachine.recoverAfterRestart(QuestionStatus.CONFIRMED))
    }

    // ---- 规范化与判重（R06） ----

    @Test
    fun normalizationUnifiesWritingButKeepsMathMeaning() {
        // 全角/半角、空白、大小写
        assertEquals(StemNormalizer.normalize("3.6 ÷ 0.4"), StemNormalizer.normalize("３．６÷０．４"))
        assertEquals(StemNormalizer.normalize("a + b"), StemNormalizer.normalize("A+B"))
        assertEquals(StemNormalizer.normalize("求\n面积"), StemNormalizer.normalize("求 面积"))
        // 各种减号统一
        assertEquals(StemNormalizer.normalize("5−3"), StemNormalizer.normalize("5-3"))
        // 不删除负号、小数点、单位、分数
        assertTrue(StemNormalizer.normalize("-3.5") != StemNormalizer.normalize("3.5"))
        assertTrue(StemNormalizer.normalize("3.5") != StemNormalizer.normalize("35"))
        assertTrue(StemNormalizer.normalize("1/2") != StemNormalizer.normalize("1/3"))
        assertTrue(StemNormalizer.normalize("12dm²") != StemNormalizer.normalize("12m²"))
        assertTrue(StemNormalizer.normalize("3.6÷0.4") != StemNormalizer.normalize("3.6÷0.04"))
    }

    @Test
    fun emptyStemHasNoHashSoItNeverCollides() {
        assertNull(StemNormalizer.textHash(null))
        assertNull(StemNormalizer.textHash(""))
        assertNull(StemNormalizer.textHash("  \n　 "))
        val dup = DuplicateDetector.find(
            listOf(ExistingQuestionKeys("a", emptySet(), null)), imageHash = null, textHash = StemNormalizer.textHash(""),
        )
        assertTrue(dup.isEmpty())
    }

    @Test
    fun sha256KnownVector() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Hashing.sha256Hex(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Hashing.sha256Hex("abc"))
    }

    @Test
    fun duplicateDetectionByImageAndStem() {
        val h = StemNormalizer.textHash("3.6 ÷ 0.4")
        val existing = listOf(
            ExistingQuestionKeys("same-stem", setOf("imgX"), StemNormalizer.textHash("３．６÷０．４")),
            ExistingQuestionKeys("same-image", setOf("imgNew"), "otherhash"),
            ExistingQuestionKeys("unrelated", setOf("img9"), "h9"),
        )
        val found = DuplicateDetector.find(existing, imageHash = "imgNew", textHash = h).associateBy { it.questionId }
        assertEquals(setOf(DuplicateReason.SAME_STEM), found.getValue("same-stem").reasons)
        assertEquals(setOf(DuplicateReason.SAME_IMAGE), found.getValue("same-image").reasons)
        assertFalse(found.containsKey("unrelated"))
    }

    @Test
    fun differentChildrenAreIsolatedByCallerScoping() {
        // 判重只比较调用方传入的「同一孩子」的题；孩子 B 的相同题不会命中孩子 A 的列表
        val childA = listOf(ExistingQuestionKeys("a1", setOf("imgSame"), "h"))
        val childB = emptyList<ExistingQuestionKeys>()
        assertEquals(1, DuplicateDetector.find(childA, "imgSame", "h").size)
        assertEquals(0, DuplicateDetector.find(childB, "imgSame", "h").size)
    }
    @Test
    fun aiStemEquivalenceOnlyNormalizesSafeFormatting() {
        assertTrue(StemNormalizer.equivalentForAnalysis("3.5 × 2", "３．５×２"))
        assertTrue(StemNormalizer.equivalentForAnalysis("计算：3.6 ÷ 0.4", "计算:3.6÷0.4"))
        assertFalse(StemNormalizer.equivalentForAnalysis("3 5+2", "35+2"))
        assertFalse(StemNormalizer.equivalentForAnalysis("3²+2", "32+2"))
        assertFalse(StemNormalizer.equivalentForAnalysis("3.5×2", "35×2"))
        assertFalse(StemNormalizer.equivalentForAnalysis("3m", "3M"))
        assertFalse(StemNormalizer.equivalentForAnalysis("3-2", "3+2"))
        assertFalse(StemNormalizer.equivalentForAnalysis("3+2\n4+5", "3+24+5"))
    }

}
