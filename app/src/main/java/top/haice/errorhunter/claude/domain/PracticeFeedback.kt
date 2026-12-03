package top.haice.errorhunter.claude.domain

import java.math.BigDecimal

enum class AnswerCheck { CORRECT, WRONG, MANUAL }
data class CalculationVariant(val stem:String, val answer:String)

enum class ErrorPattern(val label:String) {
    DECIMAL_TOO_SMALL("结果缩小了10的整数次幂倍"), DECIMAL_TOO_LARGE("结果扩大了10的整数次幂倍"),
    OPPOSITE_SIGN("结果绝对值相同，符号相反");
}

/** Deliberately limited to single-operation, unit-free decimal calculation.
 * A scalar-looking answer to a word problem is not enough to infer its grading rules.
 * The reference answer is the parent-confirmed answer, not a new AI inference.
 */
object PracticeFeedback {
    private val number = "[+-]?(?:[0-9]{1,18}(?:\\.[0-9]{1,18})?|\\.[0-9]{1,18})"
    private val decimal = Regex(number)
    private val operation = Regex("($number)[ \\t]*([+\\-×*÷/])[ \\t]*($number)(?:[ \\t]*=[ \\t]*[?？]?|[ \\t]*[?？])?")
    private fun plain(raw: String): String = buildString {
        raw.trim().forEach { c -> append(when {
            c in '\uFF01'..'\uFF5E' -> (c.code - 0xFEE0).toChar()
            c == '\u2212' -> '-'
            else -> c
        }) }
    }
    private fun parse(raw: String?): BigDecimal? {
        if(raw==null || raw.length>80) return null
        val text = plain(raw)
        return if (decimal.matches(text)) text.toBigDecimalOrNull() else null
    }

    private data class Calculation(val left:BigDecimal,val op:String,val right:BigDecimal) {
        fun exact():BigDecimal? = try {
            when(op) {
                "+" -> left.add(right)
                "-" -> left.subtract(right)
                "×","*" -> left.multiply(right)
                "÷","/" -> left.divide(right)
                else -> null
            }
        } catch (_:ArithmeticException) { null }
        fun stem():String = "${left.stripTrailingZeros().toPlainString()} ${when(op){"*"->"×";"/"->"÷";else->op}} ${right.stripTrailingZeros().toPlainString()} = ?"
    }
    private fun calculation(stem:String):Calculation? {
        if(stem.length>100) return null
        val m=operation.matchEntire(plain(stem).removePrefix("计算:").trim())?:return null
        return Calculation(parse(m.groupValues[1])?:return null,m.groupValues[2],parse(m.groupValues[3])?:return null)
    }
    fun numericMode(stem: String, expected: String?, answerType: String, needsImage: Boolean): Boolean {
        if(needsImage || answerType !in setOf(AnswerType.NUMERIC.name,AnswerType.UNKNOWN.name)) return false
        val reference=parse(expected)?:return false
        val exact=calculation(stem)?.exact()?:return false
        return exact.compareTo(reference)==0
    }

    /** A low-cost local follow-up, never a replacement for the original review event.
     * Only positive decimal multiplication/division with a verified exact reference.
     * Use a changed factor, not the same original answer or a copied provider answer.
     */
    fun variant(stem:String,expected:String?,avoidAnswer:String?=null):CalculationVariant? {
        if(!numericMode(stem,expected,AnswerType.NUMERIC.name,false)) return null
        val c=calculation(stem)?:return null
        if(c.op !in setOf("×","*","÷","/") || c.left.signum()<=0 || c.right.signum()<=0) return null
        if(c.left.precision()>6 || c.right.precision()>6 || c.left.scale()>4 || c.right.scale()>4) return null
        // Change the digits as well as the decimal scale. A previous erroneous
        // answer must never become the new correct answer just by moving a point.
        val original=checkNotNull(parse(expected))
        val avoid=parse(avoidAnswer)
        for(factor in listOf(3L,7L,2L)) {
            val next=c.copy(left=c.left.multiply(BigDecimal.valueOf(factor)).movePointLeft(1))
            val answer=next.exact()?.stripTrailingZeros()?.toPlainString()?:continue
            val value=parse(answer)?:continue
            if(value.compareTo(original)==0 || (avoid!=null&&value.compareTo(avoid)==0))continue
            return CalculationVariant(next.stem(),answer)
        }
        return null
    }

    fun grade(stem: String, expected: String?, answerType: String, needsImage: Boolean, submitted: String?): AnswerCheck {
        if (!numericMode(stem, expected, answerType, needsImage)) return AnswerCheck.MANUAL
        val actual = parse(submitted) ?: return AnswerCheck.WRONG
        return if (actual.compareTo(checkNotNull(parse(expected))) == 0) AnswerCheck.CORRECT else AnswerCheck.WRONG
    }

    fun validNumericInput(value: String): Boolean = parse(value) != null

    /** Observed numerical relationship, not an inference about the child's reasoning. */
    fun observedPattern(stem:String,expected:String?,actual:String?,answerType:String,needsImage:Boolean):ErrorPattern? {
        if(!numericMode(stem,expected,answerType,needsImage)) return null
        val e=parse(expected)?:return null
        val a=parse(actual)?:return null
        if(e.signum()==0 || a.signum()==0 || e.compareTo(a)==0) return null
        if(e.negate().compareTo(a)==0) return ErrorPattern.OPPOSITE_SIGN
        if(e.signum()!=a.signum()) return null
        for(n in 1..6) {
            if(e.movePointLeft(n).compareTo(a)==0) return ErrorPattern.DECIMAL_TOO_SMALL
            if(e.movePointRight(n).compareTo(a)==0) return ErrorPattern.DECIMAL_TOO_LARGE
        }
        return null
    }

    /** Curated general-method cues only; no raw AI advice, child evidence or answer is exposed. */
    fun hint(node: String?): String = when (node) {
        "M_MUL_01" -> "先想整数乘法，再检查因数与积的小数位数。"
        "M_DEC_DIV_01" -> "商的小数点与被除数的小数点对齐，检查余数是否需要补零。"
        "M_DEC_DIV_02" -> "怎样把除数变成整数？被除数也要同时扩大相同倍数。"
        "M_FACTOR_COMMON_DIVISOR" -> "分别列出两个数的因数，再找共同的因数。"
        "M_FACTOR_COMMON_MULTIPLE" -> "分别列出两个数的倍数，找共同出现的数。"
        "M_EQ_EQUALITY_PROPERTIES" -> "等式两边同时做相同的合法运算，等式仍成立。"
        "M_MOVE_AXIS_SYMMETRY" -> "对应点到对称轴的距离相同，检查对应位置。"
        "M_AREA_02" -> "找到对应的底和高，想想三角形与同底等高平行四边形的关系。"
        "M_AREA_LARGE_UNITS" -> "先统一面积单位，再比较或计算。"
        "M_AREA_04" -> "试着把图形分成几个已知面积公式的图形，注意不要重复计算。"
        "M_AREA_ESTIMATE" -> "先选择合适的参照图形，估计范围，再检查结果是否合理。"
        "M_STAT_COMPOUND_TABLE", "M_STAT_COMPOUND_BAR" -> "先核对行列或图例、单位，再寻找题目要求的数据。"
        "M_PROB_01" -> "列出可能发生的结果，看看哪些结果满足题意。"
        else -> "先读清题意，找已知量与要求，检查单位，再列式。"
    }
}
