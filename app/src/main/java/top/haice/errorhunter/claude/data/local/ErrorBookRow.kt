package top.haice.errorhunter.claude.data.local

/** 错题本一行（查询结果投影，不是表）。 */
data class ErrorBookRow(
    val questionId: String,
    val displayNo: Int?,
    val stemText: String,
    val nodeName: String?,
    val nextReviewDate: String?,
    val reviewStatus: String?,
    val nodeId: String? = null,
    val errorType: String? = null,
)
