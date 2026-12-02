package top.haice.errorhunter.claude.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class FamilyActivationResult(val status:String,val deviceId:String)
class FamilyActivationClient {
    companion object {
        const val DEFAULT_ROOT="https://ai.haicechina.com"
        fun fingerprint(token:String):String=MessageDigest.getInstance("SHA-256")
            .digest(token.toByteArray(Charsets.US_ASCII)).joinToString(""){"%02x".format(it)}
    }
    private val http=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS)
        .callTimeout(20,TimeUnit.SECONDS).retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false).build()
    suspend fun requestAccess(settings:ProxySettings):FamilyActivationResult=withContext(Dispatchers.IO){
        val base=ProxyAddress.normalize(settings.baseUrl,top.haice.errorhunter.claude.BuildConfig.DEBUG)
        require(settings.token.matches(Regex("[a-f0-9]{64}")))
        val request=Request.Builder().url("$base/v1/device/request")
            .header("Authorization","Bearer "+settings.token)
            .post("{}".toRequestBody("application/json".toMediaType())).build()
        http.newCall(request).execute().use{response->
            require(response.isSuccessful){"家庭AI服务暂不可用或尚未启用（HTTP ${response.code}）"}
            val source=response.body?.source()?:error("授权服务返回空响应")
            val buffer=okio.Buffer()
            while(true){
                val n=source.read(buffer,1024)
                if(n<0)break
                require(buffer.size<=4096){"授权响应过大"}
            }
            val json=JSONObject(buffer.readUtf8())
            val id=json.getString("device_id")
            require(id==fingerprint(settings.token)){"设备授权响应不匹配"}
            val status=json.getString("status")
            require(status in setOf("pending","active","capacity","revoked")){"授权状态无效"}
            FamilyActivationResult(status,id)
        }
    }
}
