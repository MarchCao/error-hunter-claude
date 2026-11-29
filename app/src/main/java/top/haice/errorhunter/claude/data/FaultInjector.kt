package top.haice.errorhunter.claude.data

/** 事务内可注入故障的位置。仅供测试验证「中途失败 → 整个事务回滚」。 */
enum class FaultPoint {
    AFTER_QUESTION_UPDATED,
    AFTER_ERROR_CARD_WRITTEN,
    AFTER_REVIEW_STATE_WRITTEN,
}

/**
 * 测试钩子。生产代码（ErrorHunterApp）永远使用 [NONE]；只有测试会传入会抛异常的实现。
 * 抛出的任何异常都会让 Room 回滚整个 withTransaction 块。
 */
fun interface FaultInjector {
    fun check(point: FaultPoint)

    companion object {
        val NONE = FaultInjector { }
    }
}
