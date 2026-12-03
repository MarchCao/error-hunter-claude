package top.haice.errorhunter.claude.domain

import java.math.BigDecimal

enum class AnswerCheck { CORRECT, WRONG, MANUAL }

/** Deliberately limited to single-operation, unit-free decimal calculation.
 * A scalar-looking answer to a word problem is not enough to infer its grading rules.
 * The reference answer is the parent-confirmed answer, not a new AI inference.
 */
object PracticeFeedback {
    private val number = "[+-]?(?:[0-9]{1,18}(?:\\.[0-9]{1,18})?|\\.[0-9]{1,18})"
    private val decimal = Regex(number)
    private val operation = Regex("$number[ \\t]*[+\\-×*÷/][ \\t]*$number(?:[ \\t]*=[ \\t]*[?？]?|[ \\t]*[?？])?")
    private fun plain(raw: String): String = buildString {
        raw.trim().forEach { c -> append(when {
            c in '\uFF01'..'\uFF5E' -> (c.code - 0xFEE0).toChar()
            c == '\u2212' -> '-'
            else -> c
        }) }
    }
    private fun parse(raw: String?): BigDecimal? {
        val text = raw?.let(::plain) ?: return null
        return if (decimal.matches(text)) text.toBigDecimalOrNull() else null
    }
    fun numericMode(stem: String, expected: String?, answerType: String, needsImage: Boolean): Boolean =
        !needsImage && answerType in setOf(AnswerType.NUMERIC.name, AnswerType.UNKNOWN.name) &&
            stem.length <= 100 && operation.matches(plain(stem).removePrefix("计算:").trim()) && parse(expected) != null

    fun grade(stem: String, expected: String?, answerType: String, needsImage: Boolean, submitted: String?): AnswerCheck {
        if (!numericMode(stem, expected, answerType, needsImage)) return AnswerCheck.MANUAL
        val actual = parse(submitted) ?: return AnswerCheck.WRONG
        return if (actual.compareTo(checkNotNull(parse(expected))) == 0) AnswerCheck.CORRECT else AnswerCheck.WRONG
    }

    fun validNumericInput(value: String): Boolean = parse(value) != null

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
