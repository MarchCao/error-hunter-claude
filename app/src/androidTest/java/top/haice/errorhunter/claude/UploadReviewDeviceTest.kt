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
import top.haice.errorhunter.claude.ui.PageCandidateReview
import top.haice.errorhunter.claude.data.PreparedPageIntake
import top.haice.errorhunter.claude.domain.*
import java.io.File

@RunWith(AndroidJUnit4::class)
class UploadReviewDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val store by lazy { EvidenceStore(context) }
    private val originals = mutableListOf<String>()

    private fun photo(color: Int, width: Int = 320, height: Int = 180): String = runBlocking {
        val f = File.createTempFile("synthetic-upload-review", ".jpg", context.cacheDir)
        val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            b.eraseColor(color)
            f.outputStream().use { check(b.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            store.importFrom(Uri.fromFile(f)).also { originals.add(it) }
        } finally { b.recycle(); f.delete() }
    }

    @After fun cleanup() { originals.forEach { store.verifiedFile(it)?.delete() } }

    private fun waitEnabled(tag: String) {
        try {
            compose.waitUntil(20_000) { runCatching { compose.onNodeWithTag(tag,useUnmergedTree=true).assertIsEnabled() }.isSuccess }
        } catch(e:Exception) {
            // Synthetic test data only. Keep the specific missing/disabled node and
            // the complete semantics tree in instrumentation output for diagnosis.
            val tree=runCatching { compose.onAllNodes(isRoot(),useUnmergedTree=true).printToString() }.getOrElse { it.javaClass.simpleName }
            throw AssertionError("Waiting for enabled tag: $tag\n$tree",e)
        }
    }

    @Test fun defaultPreviewIsAutomaticAndConsentIsRequiredForExactOrderedCopies() {
        val paths = listOf(photo(Color.RED,1600,300), photo(Color.BLUE,2000,3000))
        val expected = runBlocking { paths.map { store.uploadCopy(it, UploadCrop()) } }
        var calls = 0
        var sent: List<ByteArray>? = null
        compose.setContent {
            UploadReviewDialog(store, paths, onDismiss = {}, onSend = { ids, bytes, repeated ->
                assertFalse(repeated)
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
        waitEnabled("upload_send")
        compose.onNodeWithTag("upload_send").performClick()
        compose.runOnIdle {
            assertEquals(1, calls)
            expected.zip(checkNotNull(sent)).forEach { (a, b) -> assertArrayEquals(a, b) }
        }
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
    }

    @Test fun authorizedFamilySingleImageSendsOnlyAfterExplicitActionWithoutRepeatedConsent() {
        val path=photo(Color.GREEN)
        val expected=runBlocking{store.uploadCopy(path,UploadCrop())}
        var calls=0
        compose.setContent{
            UploadReviewDialog(store,listOf(path),onDismiss={},familyAuthorized=true,
                onSend={ids,bytes,repeated->
                    assertEquals(listOf(path),ids)
                    assertFalse(repeated)
                    assertArrayEquals(expected,bytes.single())
                    calls++
                })
        }
        waitEnabled("upload_send")
        compose.onNodeWithTag("upload_consent").assertDoesNotExist()
        compose.runOnIdle{assertEquals(0,calls)}
        compose.onNodeWithTag("upload_send").performClick()
        compose.runOnIdle{assertEquals(1,calls)}
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
    }

    @Test fun authorizedFamilyRepeatStillRequiresExplicitApproval() {
        val path=photo(Color.BLUE)
        var calls=0
        compose.setContent {
            UploadReviewDialog(store,listOf(path),onDismiss={},familyAuthorized=true,
                recentCheck={true},onSend={_,_,repeat->assertTrue(repeat);calls++})
        }
        waitEnabled("upload_repeat_consent")
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
        compose.runOnIdle{assertEquals(0,calls)}
        compose.onNodeWithTag("upload_repeat_consent").performClick()
        waitEnabled("upload_send")
        compose.onNodeWithTag("upload_send").performClick()
        compose.runOnIdle{assertEquals(1,calls)}
    }

    @Test fun rotationInvalidatesConsentAndNewPreviewMustBeApproved() {
        val path = photo(Color.GREEN)
        val expected = runBlocking { store.uploadCopy(path, UploadCrop(rotation = 90)) }
        var sent: ByteArray? = null
        compose.setContent {
            UploadReviewDialog(store, listOf(path), onDismiss = {}, onSend = { _, bytes, _ -> sent = bytes.single() })
        }
        waitEnabled("upload_review_0")
        compose.onNodeWithTag("upload_zoom_0").performClick()
        compose.onNodeWithTag("upload_review_0").performClick()
        waitEnabled("upload_consent")
        compose.onNodeWithTag("upload_consent").performClick()
        waitEnabled("upload_send")
        compose.onNodeWithTag("upload_edit_0").performClick()
        compose.onNodeWithTag("upload_rotate_0").performScrollTo().performClick()
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
        waitEnabled("upload_review_0")
        compose.onNodeWithTag("upload_review_0").performClick()
        waitEnabled("upload_consent")
        compose.onNodeWithTag("upload_consent").assertIsOff().performClick()
        waitEnabled("upload_send")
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
                onDismiss = { open.value = false }, onSend = { _, _, _ -> sends++ })
        }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("upload_retry").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("upload_consent").assertIsNotEnabled()
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
        compose.onNodeWithTag("upload_cancel").performClick()
        compose.runOnIdle { assertFalse(open.value); assertEquals(0, sends) }
    }
    @Test fun galleryCallbackEnablesAnalyzeInCurrentEntryAndCancelDoesNotCallProxy() {
        val server = okhttp3.mockwebserver.MockWebServer()
        server.start()
        val app: ErrorHunterApp = ApplicationProvider.getApplicationContext()
        val container = app.container
        val oldSettings = runBlocking { runCatching { container.proxySettings.load() }.getOrNull() }
        val input = File.createTempFile("synthetic-gallery", ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(1600, 300, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.YELLOW)
            input.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
        } finally { bitmap.recycle() }
        val registry = object : androidx.activity.result.ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int,
                contract: androidx.activity.result.contract.ActivityResultContract<I, O>, inputValue: I,
                options: androidx.core.app.ActivityOptionsCompat?) {
                check(contract is androidx.activity.result.contract.ActivityResultContracts.GetContent)
                dispatchResult(requestCode, android.app.Activity.RESULT_OK,
                    android.content.Intent().setData(Uri.fromFile(input)))
            }
        }
        val owner = object : androidx.activity.result.ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val visible = mutableStateOf(true)
        try {
            val child = runBlocking {
                container.repository.seedKnowledge(container.knowledgeTree)
                container.proxySettings.save(server.url("/").toString().replace("localhost","127.0.0.1"),
                    "synthetic-gallery-token",true)
                container.repository.createChildIfAbsent("合成",1)
            }
            compose.setContent {
                if (visible.value) androidx.compose.runtime.CompositionLocalProvider(
                    androidx.activity.compose.LocalActivityResultRegistryOwner provides owner
                ) {
                    top.haice.errorhunter.claude.ui.EntryScreen(container,child,null,{}, { _, _ -> })
                }
            }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("entry_analyze").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("entry_analyze").assertIsNotEnabled()
            compose.onNodeWithTag("evidence_gallery").performScrollTo().performClick()
            waitEnabled("entry_analyze")
            compose.onNodeWithTag("entry_analyze").performScrollTo().performClick()
            waitEnabled("upload_send")
            compose.onNodeWithTag("upload_consent").assertDoesNotExist()
            assertEquals(0,server.requestCount)
            compose.onNodeWithTag("upload_cancel").performClick()
            assertEquals(0,server.requestCount)
        } finally {
            compose.runOnIdle { visible.value = false }
            runBlocking {
                if (oldSettings != null) container.proxySettings.save(oldSettings.baseUrl,oldSettings.token,true)
                else container.proxySettings.clear()
            }
            input.delete()
            server.shutdown()
        }
    }

    @Test fun repeatedExactImageNeedsSecondConsentAndSendsOnlyOnce() {
        val path = photo(Color.MAGENTA)
        var calls = 0
        compose.setContent {
            UploadReviewDialog(store, listOf(path), onDismiss = {}, recentCheck = { true },
                onSend = { _, _, repeat -> assertTrue(repeat); calls++ })
        }
        waitEnabled("upload_review_0")
        compose.onNodeWithTag("upload_review_0").performClick()
        compose.onNodeWithTag("upload_consent").performClick()
        waitEnabled("upload_repeat_consent")
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
        compose.onNodeWithTag("upload_repeat_consent").performClick()
        waitEnabled("upload_send")
        compose.onNodeWithTag("upload_send").performClick()
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1,calls) }
    }

    @Test fun slowSmallDragStaysSelectedAndFullPageCanBeAppliedExplicitly() {
        val path=photo(Color.WHITE,1000,1600)
        var applied:UploadCrop?=null
        val open=mutableStateOf(true)
        compose.setContent {
            if(open.value) top.haice.errorhunter.claude.ui.RectangleCropDialog(store,path,UploadCrop(),onDismiss={},onApply={applied=it;open.value=false})
        }
        waitEnabled("rectangle_crop_apply")
        val canvas=compose.onNodeWithTag("rectangle_crop_canvas",useUnmergedTree=true)
        canvas.performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width*.25f,height*.30f))
            advanceEventTime(300)
            moveTo(androidx.compose.ui.geometry.Offset(width*.26f,height*.31f))
            advanceEventTime(300)
            moveTo(androidx.compose.ui.geometry.Offset(width*.67f,height*.45f))
            advanceEventTime(300)
            up()
        }
        waitEnabled("rectangle_crop_apply")
        compose.onNodeWithTag("rectangle_crop_apply",useUnmergedTree=true).performClick()
        compose.runOnIdle {
            val crop=checkNotNull(applied)
            assertTrue("small drag must not reset to whole page",crop.top>.1f&&crop.bottom>.3f)
            applied=null;open.value=true
        }
        waitEnabled("rectangle_crop_apply")
        compose.onNodeWithText("选整页").performClick()
        compose.onNodeWithTag("rectangle_crop_apply",useUnmergedTree=true).performClick()
        compose.runOnIdle{assertEquals(UploadCrop(),applied)}
    }

    @Test fun rectangleCanSelectPageEdgeAndRequiresFreshConsent() {
        val path=photo(Color.CYAN,1000,1600)
        val edge=checkNotNull(UploadCrop.fromRectangle(.02f,.75f,.45f,.95f,0))
        assertTrue(edge.top>.45f)
        val clipped=runBlocking{store.uploadCopy(path,edge)}
        val b=BitmapFactory.decodeByteArray(clipped,0,clipped.size)
        try {
            assertTrue("crop must be much smaller than original",b.width in 425..435 && b.height in 315..325)
        }finally{b.recycle()}
        assertNull(UploadCrop.fromRectangle(.1f,.1f,.12f,.8f,0))
        assertNull(UploadCrop.fromRectangle(Float.NaN,0f,1f,1f,0))
        assertEquals(edge,UploadCrop.fromRectangle(.45f,.95f,.02f,.75f,0))
        var calls=0
        var sent:ByteArray?=null
        compose.setContent {
            UploadReviewDialog(store,listOf(path),onDismiss={},onSend={_,bytes,_->calls++;sent=bytes.single()})
        }
        waitEnabled("upload_review_0")
        compose.onNodeWithTag("upload_review_0").performClick()
        waitEnabled("upload_consent")
        compose.onNodeWithTag("upload_consent").performClick()
        waitEnabled("upload_send")
        compose.onNodeWithTag("upload_edit_0").performClick()
        compose.onNodeWithTag("upload_rectangle_0").performScrollTo().performClick()
        // Check the editor itself, then require an actual successfully decoded canvas.
        compose.waitUntil(20_000){compose.onAllNodesWithTag("rectangle_crop_dialog",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
        waitEnabled("rectangle_crop_apply")
        compose.onNodeWithTag("rectangle_crop_canvas",useUnmergedTree=true).assertIsDisplayed()
        // Explicitly applying even an unchanged rectangle invalidates approval.
        compose.onNodeWithTag("rectangle_crop_apply",useUnmergedTree=true).performClick()
        waitEnabled("upload_review_0")
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
        compose.onNodeWithTag("upload_review_0").performClick()
        waitEnabled("upload_consent")
        compose.onNodeWithTag("upload_consent").assertIsOff()
        compose.runOnIdle{assertEquals(0,calls)}
        // Reopen and really drag a new rectangle, then verify exact sent bytes.
        compose.onNodeWithTag("upload_rectangle_0").performScrollTo().performClick()
        waitEnabled("rectangle_crop_apply")
        compose.onNodeWithTag("rectangle_crop_canvas",useUnmergedTree=true).performTouchInput {
            swipe(androidx.compose.ui.geometry.Offset(width*.25f,height*.25f),
                  androidx.compose.ui.geometry.Offset(width*.70f,height*.75f),durationMillis=500)
        }
        waitEnabled("rectangle_crop_apply")
        compose.onNodeWithTag("rectangle_crop_apply",useUnmergedTree=true).performClick()
        waitEnabled("upload_review_0")
        compose.onNodeWithTag("upload_send").assertIsNotEnabled()
        compose.onNodeWithTag("upload_review_0").performClick()
        waitEnabled("upload_consent")
        compose.onNodeWithTag("upload_consent").assertIsOff()
        compose.onNodeWithTag("upload_consent").performClick()
        waitEnabled("upload_send")
        compose.onNodeWithTag("upload_send").performClick()
        compose.runOnIdle {
            assertEquals(1,calls)
            val actual=checkNotNull(sent)
            val full=runBlocking { store.uploadCopy(path,UploadCrop()) }
            assertFalse("drag must change the actual uploaded JPEG",full.contentEquals(actual))
            val dimensions=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(actual,0,actual.size,dimensions)
            assertTrue(dimensions.outWidth in 1..1000 && dimensions.outHeight in 1..1599)
        }
    }

    @Test fun pageCandidateSelectionRequiresIndividualImageReviewAndExplicitSave() {
        val bitmap=Bitmap.createBitmap(400,600,Bitmap.Config.ARGB_8888)
        val bytes=try {
            bitmap.eraseColor(Color.WHITE)
            java.io.ByteArrayOutputStream().use{out->check(bitmap.compress(Bitmap.CompressFormat.JPEG,90,out));out.toByteArray()}
        }finally{bitmap.recycle()}
        val analysis=AnalysisResult("3.6÷0.4",AnswerType.NUMERIC,false,"0.9",null,"9",
            emptyList(),listOf("M_DEC_DIV_02"),"M_DEC_DIV_02",ErrorType.RULE,EvidenceStatus.INFERRED,
            null,null,null,null,null,StudentSummary(null,null,null),.5,listOf("需要核对"))
        // UI-only synthetic snapshot. Repository/receipt validation is covered
        // separately by AiDeviceTest; this callback never writes or calls AI.
        val snapshot=PageAnalysisSnapshot("synthetic-page",Usage(100,50,.01),
            listOf(PageCandidate(0,PageBox(0,0,1000,400),analysis),
                PageCandidate(1,PageBox(0,600,1000,1000),analysis.copy(stemText="2+3",correctAnswer="5"))),
            listOf(PageRejection(2,"invalid_item")),true,bytes,emptyMap())
        val prepared=runBlocking{PreparedPageIntake.prepare(snapshot)}
        var saved:Set<Int>?=null
        compose.setContent { PageCandidateReview(prepared,false,"",onCancel={},onSave={saved=it}) }
        compose.onNodeWithTag("page_candidate_save").assertIsNotEnabled()
        compose.onNodeWithTag("page_candidate_select_0").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("page_candidate_inspect_0").performScrollTo().performClick()
        waitEnabled("page_candidate_reviewed")
        compose.onNodeWithTag("page_candidate_reviewed").performClick()
        waitEnabled("page_candidate_select_0")
        compose.onNodeWithTag("page_candidate_select_0").performClick()
        compose.onNodeWithTag("page_candidate_select_0").assertIsOn()
        compose.runOnIdle{assertNull(saved)}
        // Shortcut requires opening and decoding the second candidate's own image.
        compose.onNodeWithTag("page_candidate_select_1").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("page_candidate_inspect_1").performScrollTo().performClick()
        waitEnabled("page_candidate_review_select")
        compose.onNodeWithTag("page_candidate_review_select").performClick()
        compose.onNodeWithTag("page_candidate_select_1").performScrollTo().assertIsOn()
        compose.runOnIdle{assertNull(saved)}
        compose.onNodeWithTag("page_candidate_save").assertIsEnabled().performClick()
        compose.runOnIdle{assertEquals(setOf(0,1),saved)}
    }

}
