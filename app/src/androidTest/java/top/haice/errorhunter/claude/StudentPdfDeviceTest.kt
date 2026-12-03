package top.haice.errorhunter.claude

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.data.*
import top.haice.errorhunter.claude.data.local.AppDatabase
import top.haice.errorhunter.claude.domain.StudentSheetItem
import top.haice.errorhunter.claude.domain.QuestionStatus
import top.haice.errorhunter.claude.domain.SystemFamilyClock
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class StudentPdfDeviceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun separateImageRequiresApprovalAndStudentPdfRendersWithoutParentData() = runBlocking {
        val dbName = "pdf-test-${UUID.randomUUID()}.db"
        val store = CleanImageStore(context)
        val source = File.createTempFile("synthetic-diagram", ".png", context.cacheDir)
        val diagram = Bitmap.createBitmap(400, 240, Bitmap.Config.ARGB_8888)
        val c = Canvas(diagram)
        c.drawColor(Color.WHITE)
        val p = Paint().apply { color = Color.BLUE; strokeWidth = 5f; style = Paint.Style.STROKE }
        c.drawRect(30f, 30f, 370f, 210f, p)
        c.drawLine(30f, 30f, 370f, 210f, p)
        source.outputStream().use { diagram.compress(Bitmap.CompressFormat.PNG, 100, it) }
        diagram.recycle()
        var path: String? = null
        var output: StudentPdf? = null
        var reopened: AppDatabase? = null
        val db = AppDatabase.open(context, dbName)
        try {
            val repo = ErrorRepository(db, SystemFamilyClock(), cleanImages = store)
            repo.seedKnowledge(KnowledgeAssets.loadMathGrade5(context))
            val child = repo.createChildIfAbsent("合成测试", 1)
            path = store.importFrom(Uri.fromFile(source))
            assertTrue(path.startsWith("clean-images/"))
            assertNull(store.verifiedFile(source.absolutePath))
            val input = DraftInput(stemText = "图中长方形，求面积。−3.6÷0.4", correctAnswer = "SECRET_ANSWER_913",
                childAnswer = "SECRET_ATTEMPT_872", note = "SECRET_NOTE_112", primaryNodeId = "M_DEC_DIV_02",
                needsFigure = true, cleanImagePath = path)
            val draft = repo.saveDraft(child.id, null, input) as DraftSaveResult.Saved
            assertEquals(QuestionStatus.DRAFT, draft.status)
            assertTrue(repo.confirm(draft.questionId) is ConfirmResult.Blocked)
            repo.saveDraft(child.id, draft.questionId, input.copy(cleanImageVerified = true))
            assertTrue(repo.confirm(draft.questionId) is ConfirmResult.Confirmed)
            db.close()
            val db2 = AppDatabase.open(context, dbName)
            reopened = db2
            val repo2 = ErrorRepository(db2, SystemFamilyClock(), cleanImages = store)
            val item = repo2.studentSheet(child.id, setOf(draft.questionId)).single()
            assertEquals(StudentSheetItem(1, input.stemText, path, 120), item)
            assertFalse(item.toString().contains("SECRET"))
            val writer = StudentPdfWriter(context, store)
            val generated = writer.generate(listOf(item))
            output = generated
            assertEquals(1, generated.pages)
            val rendered = writer.preview(generated, 0)
            try {
                assertEquals(1190, rendered.width)
                assertEquals(1684, rendered.height)
                var blue = 0
                var darkText = 0
                for (y in 0 until rendered.height step 3) for (x in 0 until rendered.width step 3) {
                    val px = rendered.getPixel(x, y)
                    if (Color.blue(px) > 120 && Color.red(px) < 80) blue++
                    if (y in 180..280 && Color.red(px) < 100 && Color.green(px) < 100 && Color.blue(px) < 100) darkText++
                }
                assertTrue("diagram must be present", blue > 20)
                assertTrue("stem must be visible", darkText > 20)
                File(context.filesDir, "synthetic-student-pdf.png").outputStream().use {
                    rendered.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            } finally { rendered.recycle() }
            store.verifiedFile(path)!!.delete()
            assertTrue(runCatching { repo2.studentSheet(child.id, setOf(draft.questionId)) }.isFailure)
        } finally {
            reopened?.close()
            db.close()
            context.deleteDatabase(dbName)
            source.delete()
            output?.file?.delete()
            path?.let { store.verifiedFile(it)?.delete() }
        }
    }

    @Test
    fun longChineseQuestionPaginatesAndAllPagesRender() = runBlocking {
        val writer = StudentPdfWriter(context, CleanImageStore(context))
        val longText = (1..180).joinToString("\n") { "第$it 行：小数、分数 3/5、−2.5 × 0.4，保留完整题干。" }
        val pdf = writer.generate(listOf(StudentSheetItem(7, longText, null, 120)))
        try {
            assertTrue(pdf.pages > 2)
            for (i in 0 until pdf.pages) {
                val b = writer.preview(pdf, i)
                assertEquals(1190, b.width)
                b.recycle()
            }
        } finally { pdf.file.delete() }
    }
    @Test
    fun shortCalculationsPackIntoFewerPagesWithoutLosingQuestionRows() = runBlocking {
        val writer=StudentPdfWriter(context,CleanImageStore(context))
        val items=(1..5).map{StudentSheetItem(it,"0.024 × $it = ?",null,60)}
        val pdf=writer.generate(items)
        try {
            assertEquals(1,pdf.pages)
            val rendered=writer.preview(pdf,0)
            try {
                // Each of the five slots must render ink in its header / writing area.
                val height=rendered.height
                val ink=(0 until 5).map{i->
                    val from=(192+i*220).coerceAtMost(height-1)
                    val to=(from+170).coerceAtMost(height)
                    var pixels=0
                    for(y in from until to step 3) for(x in 72 until 1100 step 3) {
                        val p=rendered.getPixel(x,y)
                        if(Color.red(p)<100&&Color.green(p)<100&&Color.blue(p)<100)pixels++
                    }
                    pixels
                }
                assertTrue("all five rows must be visible: $ink",ink.all{it>10})
            } finally {rendered.recycle()}
        } finally {pdf.file.delete()}
    }

}
