package top.haice.errorhunter.claude

import org.junit.Assert.*
import org.junit.Test
import top.haice.errorhunter.claude.domain.*

class PracticeFeedbackTest {
    @Test fun exactDecimalComparisonAndScope() {
        fun check(stem:String,expected:String,actual:String,type:String="UNKNOWN",image:Boolean=false)=
            PracticeFeedback.grade(stem,expected,type,image,actual)
        assertEquals(AnswerCheck.CORRECT,check("0.024×35=？","0.84","０．８４０"))
        assertEquals(AnswerCheck.WRONG,check("0.024×35","0.84","0.084"))
        assertEquals(AnswerCheck.WRONG,check("3.6÷0.4","9","9元"))
        assertEquals(AnswerCheck.CORRECT,check("计算：3.6 ÷ 0.4","9","9.00"))
        assertEquals(AnswerCheck.MANUAL,check("每个3元，买2个多少钱？","6","6","NUMERIC"))
        assertEquals(AnswerCheck.MANUAL,check("3×2","6","6","MULTI_PART"))
        assertEquals(AnswerCheck.MANUAL,check("3×2","6","6","NUMERIC",true))
        assertEquals(AnswerCheck.MANUAL,check("3×2","6元","6"))
        assertFalse(PracticeFeedback.validNumericInput("9 0"))
        assertFalse(PracticeFeedback.validNumericInput("1e3"))
    }
    @Test fun curatedHintDoesNotContainReferenceAnswer() {
        assertTrue(PracticeFeedback.hint("M_DEC_DIV_02").contains("同时"))
        assertFalse(PracticeFeedback.hint("M_DEC_DIV_02").contains("9"))
    }
    @Test fun exactReferenceRequiredAndVariantHasChangedAnswer() {
        assertFalse(PracticeFeedback.numericMode("1+1","3","NUMERIC",false))
        assertFalse(PracticeFeedback.numericMode("1÷3","0.33","NUMERIC",false))
        assertNull(PracticeFeedback.variant("0.024×35","0.084"))
        val v=checkNotNull(PracticeFeedback.variant("0.024×35","0.84"))
        assertEquals("0.084",v.answer)
        assertEquals(AnswerCheck.CORRECT,PracticeFeedback.grade(v.stem,v.answer,"NUMERIC",false,"0.084"))
        val division=checkNotNull(PracticeFeedback.variant("3.6÷0.4","9"))
        assertEquals("0.9",division.answer)
        assertNull(PracticeFeedback.variant("3元×2","6"))
        assertNull(PracticeFeedback.variant("0×35","0"))
    }

}
