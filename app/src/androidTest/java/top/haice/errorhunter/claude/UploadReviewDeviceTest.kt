package top.haice.errorhunter.claude

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.data.EvidenceStore
import top.haice.errorhunter.claude.data.UploadCrop
import top.haice.errorhunter.claude.ui.UploadReviewDialog
import java.io.File

@RunWith(AndroidJUnit4::class)
class UploadReviewDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val store by lazy { EvidenceStore(context) }
    private val originals = mutableListOf<String>()

    private fun photo(color: Int): String = runBlocking {
        val f = File.createTempFile("synthetic-upload-review", ".jpg", context.cacheDir)
        val b = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        try {
            b.eraseColor(color)
            f.outputStream().use { check(b.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            store.importFrom(Uri.fromFile(f)).also { originals.add(it) }
        } finally { b.recycle(); f.delete() }
    }

    @After fun cleanup() { originals.forEach { store.verifiedFile(it)?.delete() } }

    private fun waitEnabled(tag: String) {
        compose.waitUntil(20_000) { runCatching { compose.onNodeWithTag(tag).assertIsEnabled() }.isSuccess }
    }

    @Test fun defaultPreviewIsAutomaticAndConsentIsRequiredForExactOrderedCopies() {
        val paths = listOf(photo(Color.RED), photo(Color.BLUE))
        val expected = runBlocking { paths.map { store.uploadCopy(it, UploadCrop()) } }
        var calls = 0
        var sent: List<ByteArray>? = null
        compose.setContent {
            UploadReviewDialog(store, paths, onDismiss = {}, onSend = { ids, bytes ->
                assertEquals(paths, ids); calls++; sent = bytes
            })
        }
        waitEnabled("upload_review_0")
        compose.onNodeWithTag("upload_consent").assertIsNotEnabled()
        compose.onNodeWithTag("upload_review_0").performClick()
        waitEnabled("upload_review_1")
        compose.onNodeWithTag("upload_consent").assertIsNotEnabled()
        compose.onNodeWithTag("upload_review_1").performClick()
        waitEnabled("upload_consent")
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, calls) }
        compose.onNodeWithTag("upload_consent").performClick()
        compose.onNodeWithTag("upload_send").assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(1, calls)
            expected.zip(checkNotNull(sent)).forEach { (a, b) -> assertArrayEquals(a, b) }
        }
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
    }

    @Test fun rotationInvalidatesConsentAndNewPreviewMustBeApproved() {
        val path = photo(Color.GREEN)
        val expected = runBlocking { store.uploadCopy(path, UploadCrop(rotation = 90)) }
        var sent: ByteArray? = null
        compose.setContent {
            UploadReviewDialog(store, listOf(path), onDismiss = {}, onSend = { _, bytes -> sent = bytes.single() })
        }
        waitEnabled("upload_review_0")
        compose.onNodeWithTag("upload_zoom_0").performClick()
        compose.onNodeWithTag("upload_review_0").performClick()
        waitEnabled("upload_consent")
        compose.onNodeWithTag("upload_consent").performClick()
        compose.onNodeWithTag("upload_send").assertIsEnabled()
        compose.onNodeWithTag("upload_edit_0").performClick()
        compose.onNodeWithTag("upload_rotate_0").performScrollTo().performClick()
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
        waitEnabled("upload_review_0")
        compose.onNodeWithTag("upload_review_0").performClick()
        waitEnabled("upload_consent")
        compose.onNodeWithTag("upload_consent").assertIsOff().performClick()
        compose.onNodeWithTag("upload_send").performClick()
        compose.runOnIdle {
            val bytes = checkNotNull(sent)
            assertArrayEquals(expected, bytes)
            val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            try { assertEquals(180, b.width); assertEquals(320, b.height) } finally { b.recycle() }
        }
    }

    @Test fun missingOriginalCannotBeSentAndCancelDoesNotUpload() {
        val missing = "original-evidence/" + "0".repeat(64) + ".img"
        val open = mutableStateOf(true)
        var sends = 0
        compose.setContent {
            if (open.value) UploadReviewDialog(store, listOf(missing),
                onDismiss = { open.value = false }, onSend = { _, _ -> sends++ })
        }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("upload_retry").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("upload_consent").assertIsNotEnabled()
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
        compose.onNodeWithTag("upload_cancel").performClick()
        compose.runOnIdle { assertFalse(open.value); assertEquals(0, sends) }
    }
}
