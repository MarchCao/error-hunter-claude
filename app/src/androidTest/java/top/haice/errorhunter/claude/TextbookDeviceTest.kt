package top.haice.errorhunter.claude

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import top.haice.errorhunter.claude.data.*
import top.haice.errorhunter.claude.data.local.AppDatabase
import top.haice.errorhunter.claude.domain.SystemFamilyClock
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TextbookDeviceTest {
    private val context:Context get()=ApplicationProvider.getApplicationContext()
    @Test fun exactSeedAndUnknownEditionNeverShareMappings()=runBlocking{
        val name="book-${UUID.randomUUID()}.db"
        val db=AppDatabase.open(context,name)
        val file=File.createTempFile("synthetic-book-",".pdf",context.cacheDir)
        val pdf=PdfDocument()
        try{
            for(i in 1..3){val p=pdf.startPage(PdfDocument.PageInfo.Builder(400,500,i).create())
                p.canvas.drawColor(Color.WHITE);p.canvas.drawText("Synthetic $i",30f,70f,Paint().apply{textSize=24f});pdf.finishPage(p)}
            file.outputStream().use{pdf.writeTo(it)}
        }finally{pdf.close()}
        var imported:String?=null
        try{
            val repo=ErrorRepository(db,SystemFamilyClock())
            repo.seedKnowledge(KnowledgeAssets.loadMathGrade5(context))
            val child=repo.createChildIfAbsent("合成教材",1)
            val books=TextbookRepository(context,db)
            books.seedKnown();books.seedKnown()
            val known=books.current(child.id,1)!!
            assertEquals(140,known.pageCount);assertEquals(8,known.firstBodyIndex)
            assertEquals(13,books.chapters(known.id).size);assertEquals(23,books.mappings(known.id).size)
            assertEquals(40,books.chapters(known.id).first{it.chapterCode=="U03"}.startIndex!!+3)
            assertFalse(books.present(known))
            val p=books.prepare(Uri.fromFile(file))
            assertFalse(p.seedMatch)
            val b=books.accept(p,child.id,1,"同名测试","合成","测试",true)
            imported=b.id
            assertEquals(3,b.pageCount);assertTrue(books.present(b))
            assertTrue(books.mappings(b.id).isEmpty());assertTrue(books.chapters(b.id).isEmpty())
            val catalog=CatalogResult(listOf(
                CatalogSuggestion("合成目录一",1,0.9,listOf("M_DEC_DIV_02"),emptyList()),
                CatalogSuggestion("合成目录二",2,0.9,emptyList(),emptyList())
            ),emptyList())
            assertTrue(runCatching{books.acceptCatalog(b.id,catalog,2,2)}.isFailure)
            assertTrue(books.chapters(b.id).isEmpty())
            assertEquals(2 to 1,books.acceptCatalog(b.id,catalog,0,2))
            assertEquals(listOf(0,1),books.chapters(b.id).map{it.startIndex})
            assertEquals("ai_catalog_chapter",books.mappings(b.id).single().source)
            assertTrue(runCatching{books.acceptCatalog(b.id,catalog,0,2)}.isFailure)
            books.mappings(b.id).forEach{books.removeMapping(b.id,it.id)}
            books.chapters(b.id).forEach{books.removeChapter(b.id,it.id)}
            val again=books.prepare(Uri.fromFile(file))
            assertEquals(b.id,books.accept(again,child.id,1,"另一文件名","","",false).id)
            books.saveChapter(b.id,null,"合成单元","unit",0,2)
            val chapter=books.chapters(b.id).single()
            assertEquals("合成单元",chapter.title)
            assertTrue(runCatching{books.saveChapter(b.id,null,"重叠","unit",1,2)}.isFailure)
            books.addMapping(b.id,"M_DEC_DIV_02",1,2)
            assertEquals(chapter.chapterCode,books.mappings(b.id).single().chapterCode)
            books.saveChapter(b.id,chapter.id,"修正目录","unit",0,1)
            assertNull(books.mappings(b.id).single().chapterCode)
            books.removeChapter(b.id,chapter.id)
            assertTrue(books.chapters(b.id).isEmpty())
            assertEquals(1,books.mappings(b.id).size)
            assertEquals(1,books.links(child.id,1,"M_DEC_DIV_02").size)
            assertTrue(runCatching{books.addMapping(b.id,"M_DEC_DIV_02",1,3)}.isFailure)
            val rendered=books.render(b.id,1);assertTrue(rendered.width>0);rendered.recycle()
            books.rememberPage(b.id,1);assertEquals(1,books.book(b.id)!!.lastPage)
            books.deleteFile(b.id);assertFalse(books.present(b));assertEquals(1,books.mappings(b.id).size)
            val restored=books.accept(books.prepare(Uri.fromFile(file)),child.id,1,"合成","","",false)
            assertEquals(b.id,restored.id);assertTrue(books.present(restored));assertEquals(1,books.mappings(b.id).size)
            books.select(child.id,known.id);assertEquals(known.id,books.current(child.id,1)!!.id)
            assertTrue(books.links(child.id,1,"M_DEC_DIV_02").isEmpty())
        }finally{imported?.let{TextbookRepository(context,db).deleteFile(it)};db.close();context.deleteDatabase(name);file.delete()}
    }
}
