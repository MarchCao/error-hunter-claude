package top.haice.errorhunter.claude

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.data.*
import java.util.UUID

/** Only invoked explicitly by the dedicated live connectivity workflow. */
@RunWith(AndroidJUnit4::class)
class LiveProxyConnectivityTest {
    @Test fun productionHealthAndDeviceStatusFromAndroid() = runBlocking {
        val token=java.security.SecureRandom().let{rng->ByteArray(32).also{rng.nextBytes(it)}}.joinToString(""){"%02x".format(it)}
        val settings=ProxySettings("https://ai.haicechina.com",token)
        val message=AnalysisClient().checkConnection(settings)
        android.util.Log.i("EH_LIVE_PROBE",message)
        assertTrue(message,message.contains("代理可连接")&&message.contains("设备未登记"))
    }

    @Test fun actualAnalysisTransportRejectsDeliberatelyInvalidCredential() = runBlocking {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val tree=KnowledgeAssets.loadMathGrade5(context)
        val settings=ProxySettings("https://ai.haicechina.com","invalid-connectivity-probe")
        // Server rejects this deliberately malformed credential before parsing or billing.
        // Bytes are synthetic, not a student's image.
        val result=runCatching{AnalysisClient().analyze(settings,UUID.randomUUID().toString(),tree,listOf(byteArrayOf(1,2,3,4)))}
        val message=result.exceptionOrNull()?.message?:"Unexpected success"
        android.util.Log.i("EH_LIVE_PROBE",message)
        assertTrue(message,result.isFailure&&message.contains("代理认证失败"))
    }
}
