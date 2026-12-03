package top.haice.errorhunter.claude.domain

import java.security.MessageDigest
import java.text.Normalizer

enum class QuestionStatus { DRAFT, ANALYZING, NEED_CONFIRM, CONFIRMED }

/** MANUAL=手工录入；REAL=真实千问分析；MOCK=测试替身（不得进入家庭数据）；UNVERIFIED=来源不明待复核。 */
enum class QuestionSource { MANUAL, REAL, MOCK, UNVERIFIED }

enum class AnswerType { NUMERIC, EXPRESSION, TEXT, MULTI_PART, DRAWING, UNKNOWN }

enum class ErrorType(val label: String) {
    CONCEPT("概念"), CALCULATION("计算"), READING("审题"), PROCEDURE("步骤"),
    UNIT("单位"), RULE("公式/法则"), OTHER("其他"), UNKNOWN("待确认"),
}

enum class EvidenceStatus(val label: String) {
    OBSERVED("图中有明确证据"), INFERRED("推测"), UNKNOWN("无法判断"),
}

/** 草稿状态机：DRAFT → ANALYZING → NEED_CONFIRM → CONFIRMED；失败/取消回 DRAFT；重启时 ANALYZING 回 DRAFT。 */
object QuestionStatusMachine {
    private val allowed: Map<QuestionStatus, Set<QuestionStatus>> = mapOf(
        QuestionStatus.DRAFT to setOf(QuestionStatus.ANALYZING, QuestionStatus.NEED_CONFIRM),
        QuestionStatus.ANALYZING to setOf(QuestionStatus.NEED_CONFIRM, QuestionStatus.DRAFT),
        QuestionStatus.NEED_CONFIRM to setOf(QuestionStatus.CONFIRMED, QuestionStatus.DRAFT, QuestionStatus.ANALYZING),
        QuestionStatus.CONFIRMED to emptySet(),
    )

    fun canTransition(from: QuestionStatus, to: QuestionStatus): Boolean = to in allowed.getValue(from)

    /** 进程重启后，未完成的 ANALYZING 必须回到 DRAFT（保留图片）。 */
    fun recoverAfterRestart(status: QuestionStatus): QuestionStatus =
        if (status == QuestionStatus.ANALYZING) QuestionStatus.DRAFT else status
}

data class QuestionGate(
    val status: QuestionStatus,
    val source: QuestionSource,
    val archived: Boolean,
    val primaryNodeId: String?,
    val correctAnswer: String?,
    val stemText: String?,
    val needsCleanImage: Boolean,
    val hasCleanImage: Boolean,
    val cleanImageVerified: Boolean,
)

/** 进入复习/学生版 PDF 的准入规则（设计书 §4.1、§4.5）。业务规则放在这里，不放在 UI。 */
object QuestionGates {
    // Conservative explicit diagram/table references, independent of the model's boolean.
    private val figureReference = Regex("如[下上左右]?图|[上下左右]图|图[中示所]|看图|读图|见图|根据[下上左左右]?图|[下上左左右]表|如表|表中|根据表格|看表|统计[图表]")
    fun requiresCleanImage(stem: String?): Boolean =
        figureReference.containsMatchIn(stem.orEmpty().filterNot { it.isWhitespace() })

    /** 学生可见的题面是否可用；返回阻止原因，空 = 可用。 */
    fun studentSurfaceBlockers(g: QuestionGate): List<String> {
        val out = ArrayList<String>()
        if (g.needsCleanImage || requiresCleanImage(g.stemText)) {
            if (!g.hasCleanImage) out.add("这道题依赖图形/表格，需要先准备干净题图")
            else if (!g.cleanImageVerified) out.add("干净题图还没有家长确认（须不含答案和批注）")
        } else if (g.stemText.isNullOrBlank() && !(g.hasCleanImage && g.cleanImageVerified)) {
            out.add("没有可给孩子看的题面（请补充题干或确认干净题图）")
        }
        return out
    }

    fun reviewBlockers(g: QuestionGate): List<String> {
        val out = ArrayList<String>()
        if (g.status != QuestionStatus.CONFIRMED) out.add("还没有确认入库")
        if (g.archived) out.add("已归档")
        if (g.source == QuestionSource.MOCK) out.add("测试数据，不进入家庭复习")
        if (g.source == QuestionSource.UNVERIFIED) out.add("来源不明，待家长复核")
        if (g.primaryNodeId.isNullOrBlank()) out.add("还没有确认主知识点")
        if (g.correctAnswer.isNullOrBlank()) out.add("还没有确认正确答案")
        out.addAll(studentSurfaceBlockers(g))
        return out
    }

    fun canReview(g: QuestionGate): Boolean = reviewBlockers(g).isEmpty()
    fun canEnterStudentPdf(g: QuestionGate): Boolean = canReview(g)
}

object Hashing {
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))
}

/**
 * 题干规范化（判重用）。只统一「写法」，不删除任何数学信息：
 * 负号、小数点、单位、分数符号、运算符都保留。
 */
object StemNormalizer {
    private val minusLike = setOf('−', '–', '—', '﹣', '－') // − – — ﹣ －

    fun normalize(raw: String): String {
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val sb = StringBuilder(nfkc.length)
        for (ch in nfkc) {
            when {
                ch.isWhitespace() || ch == ' ' || ch == '　' -> Unit // 去掉所有空白
                ch in minusLike -> sb.append('-')
                else -> sb.append(ch.lowercaseChar())
            }
        }
        return sb.toString()
    }

    /**
     * Narrower than deduplication normalization: preserve case, line breaks,
     * superscripts and whitespace between digits. Only normalize full-width
     * ASCII and horizontal spacing immediately adjacent to math operators.
     */
    fun equivalentForAnalysis(left: String, right: String): Boolean {
        fun canonical(raw: String): String {
            val ascii = buildString {
                raw.forEach { c ->
                    append(when {
                        c in '\uFF01'..'\uFF5E' -> (c.code - 0xFEE0).toChar()
                        c == '\u2212' -> '-'
                        else -> c
                    })
                }
            }
            return ascii.trim().replace(
                Regex("[ \\t\\u00A0\\u3000]*([+×÷*/=()-])[ \\t\\u00A0\\u3000]*"), "$1")
        }
        return canonical(left) == canonical(right)
    }

    /** 规范化为空（没有题干）时返回 null：不能用空串去判重。 */
    fun textHash(raw: String?): String? {
        val n = normalize(raw ?: return null)
        return if (n.isEmpty()) null else Hashing.sha256Hex(n)
    }
}

data class ExistingQuestionKeys(val questionId: String, val imageHashes: Set<String>, val textHash: String?)

enum class DuplicateReason { SAME_IMAGE, SAME_STEM }

data class DuplicateMatch(val questionId: String, val reasons: Set<DuplicateReason>)

object DuplicateDetector {
    /** 调用方必须只传入同一 child_id 的已有题（不同孩子互不影响，R06）。 */
    fun find(existing: List<ExistingQuestionKeys>, imageHash: String?, textHash: String?): List<DuplicateMatch> =
        existing.mapNotNull { e ->
            val reasons = LinkedHashSet<DuplicateReason>()
            if (imageHash != null && imageHash in e.imageHashes) reasons.add(DuplicateReason.SAME_IMAGE)
            if (textHash != null && textHash == e.textHash) reasons.add(DuplicateReason.SAME_STEM)
            if (reasons.isEmpty()) null else DuplicateMatch(e.questionId, reasons)
        }
}
