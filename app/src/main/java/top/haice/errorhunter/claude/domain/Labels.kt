package top.haice.errorhunter.claude.domain

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** 面向家长/孩子的中文文案。界面不得直接显示数据库 enum 名（设计书 §3 S05）。 */
object Labels {
    fun questionStatus(s: QuestionStatus): String = when (s) {
        QuestionStatus.DRAFT -> "草稿"
        QuestionStatus.ANALYZING -> "分析中"
        QuestionStatus.NEED_CONFIRM -> "待确认"
        QuestionStatus.CONFIRMED -> "已确认"
    }

    fun reviewStatus(s: ReviewStatus): String = when (s) {
        ReviewStatus.PENDING -> "待复习"
        ReviewStatus.TEMP_MASTERED -> "暂时掌握"
        ReviewStatus.MASTERED -> "已掌握"
    }

    fun stage(stage: Int): String = "第 ${stage.coerceIn(0, ReviewEngine.MAX_STAGE)} / ${ReviewEngine.MAX_STAGE} 阶段"

    fun nextReview(next: LocalDate?, today: LocalDate, status: ReviewStatus): String {
        if (status == ReviewStatus.MASTERED || next == null) return "已掌握，无需再复习"
        val d = ChronoUnit.DAYS.between(today, next)
        return when {
            d < 0 -> "已逾期 ${-d} 天（原定 $next）"
            d == 0L -> "今天"
            d == 1L -> "明天（$next）"
            else -> "$d 天后（$next）"
        }
    }

    fun source(s: QuestionSource): String = when (s) {
        QuestionSource.MANUAL -> "家长手工录入"
        QuestionSource.REAL -> "千问分析，家长已确认"
        QuestionSource.MOCK -> "测试数据"
        QuestionSource.UNVERIFIED -> "来源待复核"
    }

    /** 复习历史的中文行。NEW_ERROR 是首次录入/再次出错的登记，不是一次复测。 */
    fun history(kind: PracticeKind, result: String): String {
        if (kind == PracticeKind.NEW_ERROR) return "首次录入错题，复习计划从明天开始"
        val r = runCatching { ReviewResult.valueOf(result) }.getOrNull()
        val what = when (r) {
            ReviewResult.INDEPENDENT_CORRECT -> "独立做对"
            ReviewResult.HINT_CORRECT -> "提示后做对"
            ReviewResult.WRONG -> "做错了"
            ReviewResult.DONT_KNOW -> "不会做"
            ReviewResult.NOT_DONE -> "未做"
            null -> "已记录"
        }
        val how = when (kind) {
            PracticeKind.SCHEDULED -> "到期复测"
            PracticeKind.IMMEDIATE -> "当天订正"
            PracticeKind.FREE -> "自由练习"
            PracticeKind.NEW_ERROR -> ""
        }
        return "$how：$what"
    }
}
