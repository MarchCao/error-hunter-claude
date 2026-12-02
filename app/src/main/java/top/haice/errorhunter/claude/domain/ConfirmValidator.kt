package top.haice.errorhunter.claude.domain

/** 确认入库前需要检查的事实（由仓库从数据库读出，或由界面用表单值实时预检）。 */
data class ConfirmCandidate(
    val status: QuestionStatus,
    val source: QuestionSource,
    val archived: Boolean,
    val stemText: String,
    val correctAnswer: String?,
    val needsCleanImage: Boolean,
    val hasCleanImage: Boolean,
    val cleanImageVerified: Boolean,
    val primaryNodeId: String?,
    /** 主知识点在库里的状态；null 表示库里没有这个节点。 */
    val node: NodeFacts?,
)

data class NodeFacts(val isLeaf: Boolean, val verified: Boolean, val active: Boolean)

/**
 * 「确认入库」的业务规则（设计书 §4.1、§4.5）。放在领域层，由仓库在事务内强制执行，界面只做预检展示。
 * 返回家长能看懂的缺项；空列表 = 可以确认。
 */
object ConfirmValidator {
    fun blockers(c: ConfirmCandidate): List<String> {
        val out = ArrayList<String>()
        if (c.status == QuestionStatus.ANALYZING) out.add("分析还没有结束")
        if (c.archived) out.add("这道题已归档")

        // 用「假设已确认」的准入规则检查：复习/学生版 PDF 需要的条件必须在入库前就满足
        val gate = QuestionGate(
            status = QuestionStatus.CONFIRMED,
            source = c.source,
            archived = false,
            primaryNodeId = c.primaryNodeId,
            correctAnswer = c.correctAnswer,
            stemText = c.stemText,
            needsCleanImage = c.needsCleanImage,
            hasCleanImage = c.hasCleanImage,
            cleanImageVerified = c.cleanImageVerified,
        )
        out.addAll(QuestionGates.reviewBlockers(gate))

        if (!c.primaryNodeId.isNullOrBlank()) {
            val n = c.node
            when {
                n == null -> out.add("所选知识点不存在，请重新选择")
                !n.active -> out.add("所选知识点已停用，请重新选择")
                !n.isLeaf -> out.add("请选择具体的知识点，而不是大类")
                !n.verified -> out.add("所选知识点还没有对照教材核对，请换一个已核对的")
            }
        }
        return out.distinct()
    }
}
