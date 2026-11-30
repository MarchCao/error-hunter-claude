package top.haice.errorhunter.claude.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/** Only explicitly imported, normalized images enter this namespace. Never read original-attempt paths here. */
class CleanImageStore(private val context: Context) {
    private val root = File(context.filesDir, "clean-images")
    private val pattern = Regex("clean-images/[a-f0-9]{64}\\.png")

    suspend fun importFrom(uri: Uri): String = withContext(Dispatchers.IO) {
        require(root.isDirectory || root.mkdirs()) { "无法创建题图目录" }
        val raw = File.createTempFile("import-", ".tmp", root)
        val normalized = File.createTempFile("image-", ".tmp", root)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(raw).use { out ->
                    val buf = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        require(total <= 20L * 1024 * 1024) { "图片不能超过20 MB" }
                        out.write(buf, 0, n)
                    }
                }
            } ?: error("无法读取所选图片")
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(raw.path, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "图片格式无效" }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 3072) sample *= 2
            val decoded = BitmapFactory.decodeFile(raw.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: error("图片解码失败")
            val orientation = runCatching { ExifInterface(raw).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
            val matrix = Matrix().apply {
                when (orientation) {
                    2 -> setScale(-1f, 1f)
                    3 -> setRotate(180f)
                    4 -> setScale(1f, -1f)
                    5 -> { setRotate(90f); postScale(-1f, 1f) }
                    6 -> setRotate(90f)
                    7 -> { setRotate(-90f); postScale(-1f, 1f) }
                    8 -> setRotate(-90f)
                }
            }
            val bitmap = if (matrix.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            try {
                FileOutputStream(normalized).use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "题图保存失败" }
                    out.fd.sync()
                }
            } finally {
                if (bitmap !== decoded) bitmap.recycle()
                decoded.recycle()
            }
            val hash = sha256(normalized)
            val relative = "clean-images/$hash.png"
            val dest = File(context.filesDir, relative)
            synchronized(this@CleanImageStore) {
                if (dest.exists() && verifiedFile(relative) == null) check(dest.delete()) { "损坏题图无法替换" }
                if (!dest.exists()) check(normalized.renameTo(dest)) { "题图保存失败" }
                check(verifiedFile(relative) != null) { "题图完整性检查失败" }
            }
            relative
        } finally {
            raw.delete()
            normalized.delete()
        }
    }

    /** A path from a legacy record, external URI or original evidence cannot become a student image. */
    fun verifiedFile(path: String?): File? {
        if (path == null || !pattern.matches(path)) return null
        val f = File(context.filesDir, path)
        if (!f.isFile || f.length() !in 1L..48L * 1024 * 1024) return null
        return runCatching {
            val hash = sha256(f)
            f.takeIf { hash == it.nameWithoutExtension }
        }.getOrNull()
    }

    private fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val b = ByteArray(8192)
            while (true) {
                val n = input.read(b)
                if (n < 0) break
                digest.update(b, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Called before presenting the editor at app startup. Grace period avoids deleting a just-imported file. */
    suspend fun pruneUnreferenced(keep: Set<String>) = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        synchronized(this@CleanImageStore) {
            root.listFiles()?.forEach { f ->
                val relative = "clean-images/" + f.name
                if (f.isFile && f.lastModified() < cutoff && relative !in keep &&
                    (pattern.matches(relative) || f.name.endsWith(".tmp"))) f.delete()
            }
        }
    }

    suspend fun preview(path: String?): Bitmap? = withContext(Dispatchers.IO) {
        val file = verifiedFile(path) ?: return@withContext null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, opts)
        var sample = 1
        while (maxOf(opts.outWidth, opts.outHeight) / sample > 1200) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
