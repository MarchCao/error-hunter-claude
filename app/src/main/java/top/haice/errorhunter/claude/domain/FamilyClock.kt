package top.haice.errorhunter.claude.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 家庭时钟：所有「今天」都由它决定，测试用固定时钟，不依赖系统时间。 */
interface FamilyClock {
    val zone: ZoneId
    fun nowMillis(): Long
    fun today(): LocalDate = Instant.ofEpochMilli(nowMillis()).atZone(zone).toLocalDate()
}

class SystemFamilyClock(override val zone: ZoneId = ZoneId.of(DEFAULT_ZONE)) : FamilyClock {
    override fun nowMillis(): Long = System.currentTimeMillis()

    companion object {
        /** 设计书 §6：家庭时区默认 Asia/Shanghai，可配置。 */
        const val DEFAULT_ZONE = "Asia/Shanghai"
    }
}

class FixedFamilyClock(
    var millis: Long,
    override val zone: ZoneId = ZoneId.of(SystemFamilyClock.DEFAULT_ZONE),
) : FamilyClock {
    override fun nowMillis(): Long = millis
}
