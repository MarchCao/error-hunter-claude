package top.haice.errorhunter.claude.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Per-installation recent-dispatch ledger. Stores only ordered JPEG fingerprints
 * and timestamps, never images, answers, credentials or child identifiers.
 * Deliberately spans prompt versions/endpoints: a retry can still incur charges.
 * No cross-draft result reuse. No automatic retry.
 */
class RecentAnalysisGuard(
    private val prefs: SharedPreferences,
    private val now: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context) : this(context.getSharedPreferences("ai_recent_dispatch_v1", Context.MODE_PRIVATE))
    private companion object {
        val lock = Any()
        const val WINDOW_MS = 10 * 60 * 1000L
        const val MAX_RECORDS = 256
        val keyPattern = Regex("[0-9a-f]{64}")
        fun fingerprint(images: List<ByteArray>): String {
            require(images.size in 1..2)
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("eh-analysis-images-v1".toByteArray(Charsets.UTF_8))
            digest.update(images.size.toByte())
            images.forEach { bytes ->
                digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
                digest.update(bytes)
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
    private fun recent(timestamp: Long, current: Long): Boolean =
        timestamp > current || (timestamp >= 0 && current - timestamp < WINDOW_MS)

    suspend fun wasRecentlySent(images: List<ByteArray>): Boolean = withContext(Dispatchers.IO) {
        val key = fingerprint(images)
        synchronized(lock) {
            recent(prefs.getLong(key, -1L), now())
        }
    }

    /** Atomic check + durable reservation immediately before the potentially paid POST.
     * Keep reservation even on timeout, 422 or cancellation: billing may have occurred.
     */
    suspend fun claim(images: List<ByteArray>, repeatApproved: Boolean) = withContext(Dispatchers.IO) {
        val key = fingerprint(images)
        synchronized(lock) {
            val time = now()
            require(time >= 0) { "设备时间异常，未发送AI请求" }
            val records = prefs.all
            val editor = prefs.edit()
            var count = 0
            for ((k, v) in records) {
                if (keyPattern.matches(k) && v is Long && recent(v, time)) count++
                else editor.remove(k)
            }
            val exists = recent(prefs.getLong(key, -1L), time)
            check(!exists || repeatApproved) { "相同图片10分钟内已尝试发送，可能重复计费；请重新核对并确认再次发送。本次未发送分析请求" }
            check(exists || count < MAX_RECORDS) { "近期请求过多，请稍后再试；本次未发送" }
            check(editor.putLong(key, time).commit()) { "无法保存防重复记录，本次未发送" }
        }
    }
}
