package top.haice.errorhunter.claude.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Original evidence is stored byte-for-byte, not exposed to the student renderer. */
class EvidenceStore(private val context: Context) {
    private val root = File(context.filesDir, "original-evidence")
    private val camera = File(context.cacheDir, "camera-capture")
    private val pattern = Regex("original-evidence/[a-f0-9]{64}\\.img")
    private val fingerprints = ConcurrentHashMap<String, String>()
    private companion object { val uploadMutex = Mutex() }

    fun newCameraFile(): String {
        check(camera.isDirectory || camera.mkdirs()) { "无法创建拍照目录" }
        return UUID.randomUUID().toString() + ".jpg"
    }

    private fun cameraFile(name: String): File {
        require(Regex("[0-9a-f-]{36}\\.jpg").matches(name))
        return File(camera, name)
    }

    fun cameraUri(name: String): Uri = FileProvider.getUriForFile(context, context.packageName + ".capture", cameraFile(name))
    suspend fun importCamera(name: String): String = withContext(Dispatchers.IO) {
        try { importFrom(Uri.fromFile(cameraFile(name))) } finally { cameraFile(name).delete() }
    }
    fun discardCamera(name: String) { cameraFile(name).delete() }

    suspend fun importFrom(uri: Uri): String = withContext(Dispatchers.IO) {
        check(root.isDirectory || root.mkdirs())
        val temp = File.createTempFile("incoming-", ".tmp", root)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temp).use { out ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= 20L * 1024 * 1024) { "原图不能超过20 MB" }
                        out.write(buffer, 0, n)
                    }
                    out.fd.sync()
                }
            } ?: error("无法读取所选原图")
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.path, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0 &&
                bounds.outWidth.toLong() * bounds.outHeight <= 100_000_000L) { "图片无效或尺寸过大" }
            // Verify actual decodability before making an immutable original record.
            ImageFiles.decodeUpright(temp, 1200).recycle()
            val hash = ImageFiles.sha256(temp)
            val path = "original-evidence/$hash.img"
            synchronized(this@EvidenceStore) {
                val dest = File(context.filesDir, path)
                if (dest.exists() && verifiedFile(path) == null) check(dest.delete())
                if (!dest.exists()) check(temp.renameTo(dest)) { "原图保存失败" }
                check(verifiedFile(path) != null)
            }
            path
        } finally { temp.delete() }
    }

    fun verifiedFile(path: String): File? {
        if (!pattern.matches(path)) return null
        val file = File(context.filesDir, path)
        return runCatching { file.takeIf { it.isFile && it.length() in 1L..20L * 1024 * 1024 &&
            ImageFiles.sha256(it) == it.nameWithoutExtension } }.getOrNull()
    }

    /** Same normalized image hash as CleanImageStore, even if original was JPEG with EXIF. */
    fun normalizedHash(path: String): String {
        val raw = verifiedFile(path) ?: error("原始作答图缺失或损坏")
        return fingerprints.getOrPut(path) {
            val temp = File.createTempFile("fingerprint-", ".png", context.cacheDir)
            val bitmap = ImageFiles.decodeUpright(raw, 3072)
            try {
                ImageFiles.png(bitmap, temp)
                ImageFiles.sha256(temp)
            } finally { bitmap.recycle(); temp.delete() }
        }
    }

    suspend fun preview(path: String): Bitmap? = withContext(Dispatchers.IO) {
        verifiedFile(path)?.let { ImageFiles.decodeUpright(it, 1200) }
    }

    /** Generate a new EXIF-free JPEG in memory; never edit the original or student clean image. */
    suspend fun uploadCopy(path: String, crop: UploadCrop): ByteArray = uploadMutex.withLock {
        withContext(Dispatchers.IO) {
            val original = verifiedFile(path) ?: error("原图不可用")
            var bitmap: Bitmap? = null
            fun replace(next: Bitmap) {
                val old = bitmap
                bitmap = next
                if (old !== next) old?.recycle()
            }
            try {
                replace(ImageFiles.decodeUpright(original, 3072))
                currentCoroutineContext().ensureActive()
                if (crop.rotation != 0) {
                    val b = checkNotNull(bitmap)
                    val matrix = Matrix().apply { setRotate(crop.rotation.toFloat()) }
                    replace(Bitmap.createBitmap(b, 0, 0, b.width, b.height, matrix, true))
                }
                currentCoroutineContext().ensureActive()
                val b = checkNotNull(bitmap)
                val left = (b.width * crop.left).toInt()
                val top = (b.height * crop.top).toInt()
                val right = (b.width * (1f - crop.right)).toInt().coerceAtLeast(left + 1)
                val bottom = (b.height * (1f - crop.bottom)).toInt().coerceAtLeast(top + 1)
                replace(Bitmap.createBitmap(b, left, top, right-left, bottom-top))
                currentCoroutineContext().ensureActive()
                val clipped = checkNotNull(bitmap)
                val scale = minOf(1f, 2048f / maxOf(clipped.width, clipped.height))
                if (scale != 1f) replace(Bitmap.createScaledBitmap(clipped,
                    (clipped.width * scale).toInt().coerceAtLeast(1),
                    (clipped.height * scale).toInt().coerceAtLeast(1), true))
                ByteArrayOutputStream().use { out ->
                    check(checkNotNull(bitmap).compress(Bitmap.CompressFormat.JPEG, 85, out))
                    val bytes = out.toByteArray()
                    require(bytes.size <= 3 * 1024 * 1024) { "上传副本超过3MB，请进一步裁剪" }
                    bytes
                }
            } finally { bitmap?.recycle() }
        }
    }

    /** Optional on-device red-ink hints; no OCR, network, or classification of wrong answers. */
    suspend fun suggestRedRegions(page:String,rotation:Int):List<UploadCrop> = uploadMutex.withLock {
        withContext(Dispatchers.IO) {
            val file=verifiedFile(page)?:error("原图不可用")
            var bitmap=ImageFiles.decodeUpright(file,1200)
            try {
                if(rotation!=0) {
                    require(rotation in setOf(90,180,270))
                    val old=bitmap
                    bitmap=Bitmap.createBitmap(old,0,0,old.width,old.height,
                        Matrix().apply{setRotate(rotation.toFloat())},true)
                    if(old!==bitmap)old.recycle()
                }
                val rows=IntArray(bitmap.height)
                val pixels=IntArray(bitmap.width)
                for(y in rows.indices) {
                    if(y%32==0)currentCoroutineContext().ensureActive()
                    bitmap.getPixels(pixels,0,bitmap.width,0,y,bitmap.width,1)
                    rows[y]=pixels.count(PageRegionSuggestions::isRed)
                }
                PageRegionSuggestions.fromRedRows(rows,bitmap.width,rotation)
            }finally{bitmap.recycle()}
        }
    }

    /** Explicitly selected derivative, never a replacement for the gallery original.
     * It remains parent-only evidence and is not a verified clean student image.
     */
    suspend fun importSelectedRegion(page:String,crop:UploadCrop):String {
        require(crop.left+crop.right+crop.top+crop.bottom>=0.03f){"请选择单题区域，而不是整页"}
        val bytes=uploadCopy(page,crop)
        return withContext(Dispatchers.IO) {
            val temp=File.createTempFile("selected-region-", ".jpg",context.cacheDir)
            try {
                FileOutputStream(temp).use{out->out.write(bytes);out.fd.sync()}
                importFrom(Uri.fromFile(temp))
            } finally {temp.delete()}
        }
    }

    /** Persist the exact candidate JPEG shown to the parent, not a second crop. */
    internal suspend fun importReviewedJpeg(bytes:ByteArray):String = withContext(Dispatchers.IO) {
        require(bytes.size in 1..3*1024*1024)
        val temp=File.createTempFile("page-reviewed-", ".jpg",context.cacheDir)
        try {
            FileOutputStream(temp).use{out->out.write(bytes);out.fd.sync()}
            importFrom(Uri.fromFile(temp))
        } finally {temp.delete()}
    }

    suspend fun prune(keep: Set<String>) = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        synchronized(this@EvidenceStore) {
            root.listFiles()?.forEach { f ->
                val relative = "original-evidence/" + f.name
                if (f.isFile && f.lastModified() < cutoff && relative !in keep &&
                    (pattern.matches(relative) || f.name.endsWith(".tmp"))) f.delete()
            }
            camera.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
        }
    }
}

data class UploadCrop(val left: Float = 0f, val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f,
    val rotation: Int = 0) {
    init {
        require(listOf(left, top, right, bottom).all { it.isFinite() && it in 0f..0.975f })
        require(left + right <= 0.975001f && top + bottom <= 0.975001f) { "裁剪区域过小" }
        require(rotation in setOf(0, 90, 180, 270))
    }

    companion object {
        /** Coordinates relative to the full EXIF-corrected and manually rotated image. */
        fun fromRectangle(x1:Float,y1:Float,x2:Float,y2:Float,rotation:Int):UploadCrop? {
            if(listOf(x1,y1,x2,y2).any{!it.isFinite()})return null
            val l=minOf(x1,x2).coerceIn(0f,1f)
            val t=minOf(y1,y2).coerceIn(0f,1f)
            val r=maxOf(x1,x2).coerceIn(0f,1f)
            val b=maxOf(y1,y2).coerceIn(0f,1f)
            if(r-l<0.025f||b-t<0.025f)return null
            return UploadCrop(l,t,1f-r,1f-b,rotation)
        }
    }
}
