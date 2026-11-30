package top.haice.errorhunter.claude.data

import java.io.*
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * EHBAK v1: standard PBKDF2 + AES-256-GCM per bounded record.
 * Header, sequential record index and plaintext length are AAD; a mandatory
 * authenticated empty final record and EOF reject truncation/reordering/append.
 * New random salt and nonce prefix per archive. No plaintext password stored.
 * SHA1 PBKDF2 is supported on API24; the KDF uses 1,300,000 iterations.
 */
internal object BackupCipher {
    private val MAGIC="EHBAK001".toByteArray(Charsets.US_ASCII)
    private const val ITERATIONS=1_300_000
    private const val CHUNK=256*1024
    const val MAX_BYTES=256L*1024*1024

    private fun key(password:CharArray,salt:ByteArray):SecretKeySpec {
        require(password.size in 8..128){"备份密码须为8～128字符"}
        val spec=PBEKeySpec(password,salt,ITERATIONS,256)
        return try{
            val bytes=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
            try{SecretKeySpec(bytes,"AES")}finally{bytes.fill(0)}
        }finally{spec.clearPassword()}
    }
    private fun crypt(mode:Int,key:SecretKeySpec,header:ByteArray,prefix:ByteArray,index:Int,length:Int,bytes:ByteArray):ByteArray{
        val iv=ByteBuffer.allocate(12).put(prefix).putInt(index).array()
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode,key,GCMParameterSpec(128,iv))
        cipher.updateAAD(header)
        cipher.updateAAD(ByteBuffer.allocate(8).putInt(index).putInt(length).array())
        return cipher.doFinal(bytes)
    }
    fun encrypt(input:InputStream,output:OutputStream,password:CharArray){
        val salt=ByteArray(16).also{SecureRandom().nextBytes(it)}
        val prefix=ByteArray(8).also{SecureRandom().nextBytes(it)}
        val header=ByteBuffer.allocate(36).put(MAGIC).putInt(ITERATIONS).put(salt).put(prefix).array()
        val k=key(password,salt)
        val out=DataOutputStream(output)
        out.write(header)
        val buf=ByteArray(CHUNK)
        var index=0;var total=0L
        try{
            while(true){
                var n=0
                while(n<buf.size){val read=input.read(buf,n,buf.size-n);if(read<0)break;if(read>0)n+=read}
                total+=n;require(total<=MAX_BYTES){"备份超过256MB"}
                out.writeInt(n)
                out.write(crypt(Cipher.ENCRYPT_MODE,k,header,prefix,index++,n,buf.copyOf(n)))
                if(n==0)break
            }
            out.flush()
        }finally{buf.fill(0)}
    }
    fun decrypt(input:InputStream,output:OutputStream,password:CharArray){
        val data=DataInputStream(input)
        val header=ByteArray(36);data.readFully(header)
        val b=ByteBuffer.wrap(header)
        val magic=ByteArray(8).also{b.get(it)}
        require(magic.contentEquals(MAGIC)&&b.int==ITERATIONS){"备份格式不支持"}
        val salt=ByteArray(16).also{b.get(it)}
        val prefix=ByteArray(8).also{b.get(it)}
        val k=key(password,salt)
        var total=0L;var index=0
        while(true){
            val n=data.readInt()
            require(n in 0..CHUNK){"备份记录长度无效"}
            total+=n;require(total<=MAX_BYTES){"备份超过256MB"}
            val encrypted=ByteArray(n+16);data.readFully(encrypted)
            val plain=crypt(Cipher.DECRYPT_MODE,k,header,prefix,index++,n,encrypted)
            try{
                require(plain.size==n)
                if(n==0){require(data.read()==-1){"备份末尾存在额外数据"};break}
                output.write(plain)
            }finally{plain.fill(0)}
        }
        output.flush()
    }
}
