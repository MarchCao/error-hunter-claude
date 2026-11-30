package top.haice.errorhunter.claude.data

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Household role barrier, not an adversarial device-owner security boundary. */
class ParentPinStore(context: Context) {
    private val prefs = context.getSharedPreferences("parent_role_v1",Context.MODE_PRIVATE)
    fun enabled(): Boolean = prefs.contains("hash")
    private fun derive(pin: String,salt: ByteArray): ByteArray {
        // PBKDF2WithHmacSHA1 is available on API24; 600k iterations, random 128-bit salt.
        val spec=PBEKeySpec(pin.toCharArray(),salt,600_000,256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    }
    private fun valid(pin:String)=pin.length in 4..8 && pin.all { it in '0'..'9' }
    private fun encoded(b:ByteArray)=Base64.encodeToString(b,Base64.NO_WRAP)
    private fun decoded(s:String)=Base64.decode(s,Base64.NO_WRAP)
    suspend fun verify(pin:String): Boolean = withContext(Dispatchers.IO) {
        synchronized(this@ParentPinStore) {
            if(!enabled()) return@synchronized true
            val now=System.currentTimeMillis()
            val until=prefs.getLong("lockedUntil",0)
            if(now<until) return@synchronized false
            val expected=decoded(checkNotNull(prefs.getString("hash",null)))
            val salt=decoded(checkNotNull(prefs.getString("salt",null)))
            val ok=valid(pin) && MessageDigest.isEqual(expected,derive(pin,salt))
            val n=if(until!=0L) 0 else prefs.getInt("attempts",0)
            check(prefs.edit().putInt("attempts",if(ok||n>=4) 0 else n+1)
                .putLong("lockedUntil",if(!ok&&n>=4) now+30_000 else 0).commit())
            ok
        }
    }
    suspend fun change(old:String,new:String) {
        require(valid(new)) { "PIN须为4～8位数字" }
        require(verify(old)) { "原PIN不正确或暂时锁定" }
        withContext(Dispatchers.IO) {
            synchronized(this@ParentPinStore) {
                val salt=ByteArray(16).also { SecureRandom().nextBytes(it) }
                check(prefs.edit().putString("salt",encoded(salt)).putString("hash",encoded(derive(new,salt)))
                    .putInt("attempts",0).putLong("lockedUntil",0).commit())
            }
        }
    }
    suspend fun disable(old:String) {
        require(verify(old)) { "原PIN不正确或暂时锁定" }
        withContext(Dispatchers.IO) { synchronized(this@ParentPinStore) { check(prefs.edit().clear().commit()) } }
    }
}
