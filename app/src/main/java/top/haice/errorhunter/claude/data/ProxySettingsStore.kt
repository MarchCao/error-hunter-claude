package top.haice.errorhunter.claude.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import top.haice.errorhunter.claude.BuildConfig
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Credentials deliberately have no data-class toString and never enter Room or backup. */
class ProxySettings(val baseUrl: String, internal val token: String) {
    override fun toString() = "ProxySettings(redacted)"
}

object ProxyAddress {
    fun normalize(raw: String, debug: Boolean): String {
        val url = raw.trim().toHttpUrlOrNull() ?: error("代理地址无效")
        require(url.isHttps || (debug && url.scheme == "http" && url.host in setOf("127.0.0.1", "localhost"))) {
            "正式连接必须使用 HTTPS；仅调试版本允许本机 HTTP"
        }
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null &&
            url.fragment == null && url.encodedPath == "/") { "请输入代理根地址，不含路径、账号或查询参数" }
        return url.toString().trimEnd('/')
    }
}

class ProxySettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("proxy_encrypted_v1", Context.MODE_PRIVATE)
    private val alias = "eh.proxy.aes.v1"
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    suspend fun load(): ProxySettings? = withContext(Dispatchers.IO) {
        synchronized(this@ProxySettingsStore) {
            val stored = prefs.getString("blob", null) ?: return@synchronized null
            val parts = stored.split(':')
            require(parts.size == 2) { "代理配置损坏，请重新设置" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
            val json = JSONObject(String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8))
            ProxySettings(ProxyAddress.normalize(json.getString("url"), BuildConfig.DEBUG), json.getString("token"))
        }
    }

    suspend fun save(url: String, token: String, policyReviewed: Boolean) = withContext(Dispatchers.IO) {
        require(policyReviewed) { "请先核对供应商地域、数据处理与留存政策" }
        val normalized = ProxyAddress.normalize(url, BuildConfig.DEBUG)
        require(token.length in 16..512 && token.all { it.code in 33..126 }) { "请输入有效的代理访问令牌（不是百炼API Key）" }
        synchronized(this@ProxySettingsStore) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val json = JSONObject().put("url", normalized).put("token", token).toString()
            val encrypted = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
            check(prefs.edit().putString("blob", Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
                Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit()) { "配置保存失败" }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        synchronized(this@ProxySettingsStore) {
            check(prefs.edit().clear().commit())
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }
}
