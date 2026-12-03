package top.haice.errorhunter.claude

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.data.*
import top.haice.errorhunter.claude.data.local.AppDatabase
import top.haice.errorhunter.claude.domain.SystemFamilyClock
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class EvidenceDeviceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun originalBytesSurviveCropAndDraftReopenAndCannotBecomeCleanImage() = runBlocking {
        val name = "evidence-${UUID.randomUUID()}.db"
        val raw = File.createTempFile("synthetic-evidence", ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(210, 220, 180))
        raw.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
        val store = EvidenceStore(context)
        val clean = CleanImageStore(context)
        val db = AppDatabase.open(context, name)
        var evidence: String? = null
        var cleanPath: String? = null
        var reopened: AppDatabase? = null
        try {
            val uri = Uri.fromFile(raw)
            val p = store.importFrom(uri)
            evidence = p
            assertArrayEquals(raw.readBytes(), store.verifiedFile(p)!!.readBytes())
            assertEquals(p, store.importFrom(uri))
            assertNull(clean.verifiedFile(p))
            val upload = store.uploadCopy(p, UploadCrop(left = .25f, rotation = 90))
            val decoded = BitmapFactory.decodeByteArray(upload, 0, upload.size)
            assertEquals(150, decoded.width)
            assertEquals(320, decoded.height)
            decoded.recycle()
            assertArrayEquals(raw.readBytes(), store.verifiedFile(p)!!.readBytes())
            val c = clean.importFrom(uri)
            cleanPath = c
            assertEquals(c.substringAfterLast('/').substringBefore('.'), store.normalizedHash(p))
            val repo = ErrorRepository(db, SystemFamilyClock(), cleanImages = clean, originals = store)
            repo.seedKnowledge(KnowledgeAssets.loadMathGrade5(context))
            val child = repo.createChildIfAbsent("合成", 1)
            val input = DraftInput(stemText = "3.6÷0.4", correctAnswer = "9", primaryNodeId = "M_DEC_DIV_02",
                originalImagePaths = listOf(p))
            val saved = repo.saveDraft(child.id, null, input) as DraftSaveResult.Saved
            assertTrue(runCatching { repo.saveDraft(child.id, saved.questionId,
                input.copy(cleanImagePath = c, cleanImageVerified = true)) }.isFailure)
            db.close()
            val db2 = AppDatabase.open(context, name)
            reopened = db2
            val repo2 = ErrorRepository(db2, SystemFamilyClock(), cleanImages = clean, originals = store)
            assertEquals(listOf(p), repo2.loadDraft(saved.questionId)!!.input.originalImagePaths)
            assertTrue(repo2.confirm(saved.questionId) is ConfirmResult.Confirmed)
            assertNull(repo2.studentSheet(child.id, setOf(saved.questionId)).single().cleanImagePath)
        } finally {
            reopened?.close()
            db.close()
            context.deleteDatabase(name)
            evidence?.let { store.verifiedFile(it)?.delete() }
            cleanPath?.let { clean.verifiedFile(it)?.delete() }
            raw.delete()
        }
    }

    @Test
    fun cameraProviderIsRestrictedAndCancelledFileCanBeRemoved() {
        val store = EvidenceStore(context)
        val name = store.newCameraFile()
        val uri = store.cameraUri(name)
        assertEquals("content", uri.scheme)
        assertEquals(context.packageName + ".capture", uri.authority)
        store.discardCamera(name)
        assertTrue(runCatching { store.cameraUri("../outside.jpg") }.isFailure)
    }
    @Test
    fun largeImageCropCancellationAndConcurrentRequestsPreserveFinalBytes() = runBlocking {
        val raw = File.createTempFile("synthetic-large-evidence", ".jpg", context.cacheDir)
        val store = EvidenceStore(context)
        var original: String? = null
        try {
            // Patterned image rather than a solid color: an incorrect crop must change the bytes.
            val bitmap = Bitmap.createBitmap(4000, 3000, Bitmap.Config.ARGB_8888)
            try {
                val canvas = android.graphics.Canvas(bitmap)
                val paint = android.graphics.Paint()
                canvas.drawColor(Color.WHITE)
                for (i in 0 until 20) {
                    paint.color = Color.rgb(i * 11, 255 - i * 10, i * 7)
                    canvas.drawRect(i * 200f, i * 100f, (i + 1) * 200f, 3000f, paint)
                }
                raw.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally { bitmap.recycle() }
            val p = store.importFrom(Uri.fromFile(raw))
            original = p
            val before = store.verifiedFile(p)!!.readBytes()
            val finalCrop = UploadCrop(left = .21f, top = .15f, right = .1f, rotation = 90)
            val expected = store.uploadCopy(p, finalCrop)
            // Simulate discarded preparation jobs when a crop changes repeatedly.
            kotlinx.coroutines.coroutineScope {
                repeat(20) { i ->
                    val previous = async(kotlinx.coroutines.Dispatchers.Default) {
                        store.uploadCopy(p, UploadCrop(left = i * .02f, rotation = 90))
                    }
                    kotlinx.coroutines.yield()
                    previous.cancel()
                    previous.join()
                }
                val first = async(kotlinx.coroutines.Dispatchers.Default) {
                    store.uploadCopy(p, UploadCrop(right = .3f))
                }
                val last = async(kotlinx.coroutines.Dispatchers.Default) {
                    store.uploadCopy(p, finalCrop)
                }
                assertFalse(first.await().contentEquals(expected))
                assertArrayEquals(expected, last.await())
            }
            assertTrue(expected.size <= 3 * 1024 * 1024)
            assertArrayEquals(before, store.verifiedFile(p)!!.readBytes())
        } finally {
            original?.let { store.verifiedFile(it)?.delete() }
            raw.delete()
        }
    }

}
