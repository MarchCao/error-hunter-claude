package top.haice.errorhunter.claude.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import top.haice.errorhunter.claude.data.local.*
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class TextbookSeed(val book:TextbookEntity,val size:Long,val chapters:List<TextbookChapterEntity>,val links:List<TextbookMappingEntity>) {
    companion object {
        const val ASSET="textbook/ErrorHunter_Sujiao_G5_T1_202607_Seed.json"
        fun parse(raw:String):TextbookSeed {
            val s=JSONObject(raw)
            require(s.getInt("schema_version")==1 && s.getString("subject")=="math" && s.getInt("grade")==5)
            val id=s.getString("book_id");val hash=s.getString("pdf_sha256")
            require(hash.matches(Regex("[a-f0-9]{64}")))
            val pages=s.getInt("pdf_page_count")
            val first=s.getInt("first_body_page_index")
            require(pages in 1..2000 && first in 0 until pages)
            val book=TextbookEntity(id,id,s.getInt("term"),"苏教版五年级数学上册",s.getString("publisher"),s.getString("edition"),
                s.getString("isbn"),hash,pages,first,s.getInt("seed_revision"),false,0)
            val chapters=mutableListOf<TextbookChapterEntity>()
            val links=mutableListOf<TextbookMappingEntity>()
            fun bounds(start:Int,end:Int){require(start in 0 until pages && end in start until pages)}
            val a=s.getJSONArray("chapters")
            for(i in 0 until a.length()){
                val c=a.getJSONObject(i);val code=c.getString("id")
                val start=c.getInt("pdf_index_start");val end=c.getInt("pdf_index_end")
                bounds(start,end)
                val ps=c.getInt("printed_start");val pe=c.getInt("printed_end")
                require(start==ps+first-1 && end==pe+first-1)
                chapters.add(TextbookChapterEntity("$id:$code",id,code,c.getString("type"),c.getString("title"),i,ps,pe,start,end))
                val m=c.getJSONArray("links")
                for(j in 0 until m.length()){
                    val l=m.getJSONObject(j);val node=l.getString("node_id")
                    val x=l.getInt("pdf_index_start");val y=l.getInt("pdf_index_end")
                    val p=l.getInt("printed_start");val q=l.getInt("printed_end")
                    bounds(x,y);require(x in start..end && y in x..end && x==p+first-1 && y==q+first-1)
                    links.add(TextbookMappingEntity("$id:$node:$x:$y",id,node,code,x,y,p,q,"manual_seed",true))
                }
            }
            require(chapters.map{it.chapterCode}.distinct().size==chapters.size && links.map{it.id}.distinct().size==links.size)
            return TextbookSeed(book,s.getLong("pdf_size_bytes"),chapters,links)
        }
    }
}
data class TextbookPreview(val file:File,val hash:String,val pages:Int,val seedMatch:Boolean)
data class TextbookLink(val book:TextbookEntity,val mapping:TextbookMappingEntity,val chapter:String?)

class TextbookRepository(private val context:Context,private val db:AppDatabase,
    private val seed:TextbookSeed=TextbookSeed.parse(context.assets.open(TextbookSeed.ASSET).bufferedReader().use{it.readText()})) {
    private val dao=db.textbookDao()
    private val root=File(context.filesDir,"textbooks")
    fun observeBooks()=dao.observeBooks()
    suspend fun seedKnown()=db.withTransaction {
        if(dao.byHash(seed.book.fileHash)==null){
            // Never drop unverified/missing IDs silently. A seed inconsistency stops initialization.
            require(seed.links.all{db.errorDao().node(it.nodeId)!=null}){"教材种子存在未知知识点"}
            dao.insertBook(seed.book)
            dao.insertChapters(seed.chapters)
            dao.insertMappings(seed.links)
        }
    }
    private fun path(hash:String):File {
        require(hash.matches(Regex("[a-f0-9]{64}")))
        return File(root,"$hash.pdf")
    }
    fun present(book:TextbookEntity)=path(book.fileHash).isFile
    suspend fun prepare(uri:Uri):TextbookPreview=withContext(Dispatchers.IO){
        val temp=File.createTempFile("book-import-",".pdf",context.cacheDir)
        try{
            context.contentResolver.openInputStream(uri)?.use{input->
                FileOutputStream(temp).use{out->
                    val b=ByteArray(65536);var nTotal=0L
                    while(true){val n=input.read(b);if(n<0)break;nTotal+=n;require(nTotal<=100L*1024*1024){"教材超过100MB"};out.write(b,0,n)}
                    out.fd.sync()
                }
            }?:error("无法读取教材")
            val pages=PdfRenderer(ParcelFileDescriptor.open(temp,ParcelFileDescriptor.MODE_READ_ONLY)).use{it.pageCount}
            require(pages in 1..2000){"教材页数超出范围"}
            val hash=ImageFiles.sha256(temp)
            val match=hash==seed.book.fileHash
            if(match)require(pages==seed.book.pageCount && temp.length()==seed.size){"教材与种子不一致"}
            TextbookPreview(temp,hash,pages,match)
        }catch(t:Throwable){temp.delete();throw t}
    }
    suspend fun accept(p:TextbookPreview,child:String,term:Int,title:String,publisher:String,edition:String,makeCurrent:Boolean):TextbookEntity=withContext(Dispatchers.IO){
        require(p.file.isFile && ImageFiles.sha256(p.file)==p.hash){"导入文件已变化"}
        require(term in 1..2 && title.isNotBlank() && title.length<=100 && publisher.length<=100 && edition.length<=100)
        require(root.isDirectory||root.mkdirs())
        val dest=path(p.hash)
        if(dest.isFile)require(ImageFiles.sha256(dest)==p.hash){"同名教材文件损坏，请先删除本地文件"}
        else{
            val tmp=File.createTempFile("book-",".tmp",root)
            try{p.file.inputStream().use{input->FileOutputStream(tmp).use{out->input.copyTo(out);out.fd.sync()}};check(tmp.renameTo(dest))}
            finally{tmp.delete()}
        }
        val result=db.withTransaction{
            val existing=dao.byHash(p.hash)
            val book=existing?:if(p.seedMatch)error("已知教材索引未初始化") else TextbookEntity(
                UUID.randomUUID().toString(),"manual:"+p.hash,term,title.trim(),publisher.trim(),edition.trim(),"",p.hash,p.pages,null,0,false,0)
            if(existing==null)dao.insertBook(book)
            require(!book.archived){"请先取消教材归档"}
            if(makeCurrent||dao.current(child,book.term)==null)dao.setCurrent(CurrentTextbookEntity(child,book.term,book.id))
            book
        }
        p.file.delete()
        result
    }
    suspend fun current(child:String,term:Int):TextbookEntity?=db.withTransaction{
        val existing=dao.current(child,term)?.let{dao.book(it.textbookId)}?.takeUnless{it.archived}
        if(existing!=null)existing
        else if(term==seed.book.term)dao.book(seed.book.id)?.takeUnless{it.archived} else null
    }
    suspend fun select(child:String,id:String)=db.withTransaction{
        val book=dao.book(id)?:error("教材不存在");require(!book.archived)
        dao.setCurrent(CurrentTextbookEntity(child,book.term,id))
    }
    suspend fun book(id:String)=dao.book(id)
    suspend fun chapters(id:String)=dao.chapters(id)
    suspend fun mappings(id:String)=dao.mappings(id)
    suspend fun links(child:String,term:Int,node:String):List<TextbookLink> = db.withTransaction{
        val b=current(child,term)?:return@withTransaction emptyList()
        val chapters=dao.chapters(b.id).associateBy{it.chapterCode}
        dao.links(b.id,node).map{TextbookLink(b,it,chapters[it.chapterCode]?.title)}
    }
    suspend fun addMapping(id:String,node:String,start:Int,end:Int)=db.withTransaction{
        val b=dao.book(id)?:error("教材不存在")
        require(start in 0 until b.pageCount && end in start until b.pageCount){"页码超出范围"}
        val n=db.errorDao().node(node)?:error("知识点不存在")
        require(n.active&&n.isLeaf&&n.verified)
        val chapter=dao.chapters(id).firstOrNull{it.startIndex!=null&&it.endIndex!=null&&start>=it.startIndex&&end<=it.endIndex}
        // Manual ranges use actual PDF indexes; printed numbering is unknown for unverified editions.
        dao.insertMappings(listOf(TextbookMappingEntity(UUID.randomUUID().toString(),id,node,chapter?.chapterCode,start,end,
            if(chapter!=null&&b.firstBodyIndex!=null)start-b.firstBodyIndex+1 else null,
            if(chapter!=null&&b.firstBodyIndex!=null)end-b.firstBodyIndex+1 else null,"manual",true)))
    }
    /**
     * Batch import a verified printed-page alignment and the visible catalog.
     * Only chapter-wide links are inferred here, never precise subtopic page numbers.
     * Existing user data is not replaced. Unverified or out-of-term nodes are skipped.
     */
    suspend fun acceptCatalog(id:String,result:CatalogResult,firstBodyIndex:Int,lastBodyIndex:Int):Pair<Int,Int> = db.withTransaction{
        val book=dao.book(id)?:error("教材不存在")
        require(book.seedRevision==0 && present(book)){"已知教材或未导入教材不可批量修改"}
        require(dao.chapters(id).isEmpty() && dao.mappings(id).isEmpty()){"已有目录或映射，不能自动覆盖"}
        require(firstBodyIndex in 0 until book.pageCount && lastBodyIndex in firstBodyIndex until book.pageCount){"正文范围超出PDF"}
        require(result.unknown.isEmpty()){"目录存在未识别项目，请补充目录页后再识别"}
        val entries=result.chapters
        require(entries.isNotEmpty() && entries.size<=60)
        val starts=entries.map{firstBodyIndex+(it.printedPage?:error("目录存在未知页码"))-1}
        require(starts.all{it in firstBodyIndex..lastBodyIndex} && starts.zipWithNext().all{(a,b)->a<b}){"目录页码不连续递增或超出正文范围"}
        val chapters=mutableListOf<TextbookChapterEntity>()
        val mappings=mutableListOf<TextbookMappingEntity>()
        fun nodes(item:CatalogSuggestion):List<String> = item.nodes+item.sections.flatMap{nodes(it)}
        entries.forEachIndexed{i,item->
            val start=starts[i]
            val end=if(i+1<starts.size)starts[i+1]-1 else lastBodyIndex
            val code="AI-${i+1}"
            val type=if(item.name.contains("复习"))"review" else "unit"
            chapters.add(TextbookChapterEntity("$id:$code",id,code,type,item.name,i,start-firstBodyIndex+1,end-firstBodyIndex+1,start,end))
            for(nodeId in nodes(item).distinct()){
                val node=db.errorDao().node(nodeId)?:continue
                if(!node.active||!node.isLeaf||!node.verified||node.term !in setOf(0,book.term))continue
                mappings.add(TextbookMappingEntity("$id:$nodeId:$start:$end",id,nodeId,code,start,end,
                    start-firstBodyIndex+1,end-firstBodyIndex+1,"ai_catalog_chapter",true))
            }
        }
        dao.insertChapters(chapters)
        dao.insertMappings(mappings)
        check(dao.updateBook(book.copy(firstBodyIndex=firstBodyIndex))==1)
        chapters.size to mappings.size
    }
    /** Manual directory entries only become visible after explicit parent confirmation. */
    suspend fun saveChapter(id:String,existingId:String?,title:String,type:String,start:Int,end:Int)=db.withTransaction{
        val b=dao.book(id)?:error("教材不存在")
        require(title.trim().length in 1..100 && type in setOf("unit","activity","review"))
        require(start in 0 until b.pageCount && end in start until b.pageCount){"目录页码超出范围"}
        val chapters=dao.chapters(id)
        val old=existingId?.let{key->chapters.firstOrNull{it.id==key}?:error("目录不存在")}
        require(chapters.none{it.id!=existingId && it.startIndex!=null && it.endIndex!=null &&
            start<=it.endIndex && end>=it.startIndex}){"目录页范围重叠，请先核对"}
        val code=old?.chapterCode ?: "M-"+UUID.randomUUID().toString()
        val ps=b.firstBodyIndex?.let{if(start>=it)start-it+1 else null}
        val pe=b.firstBodyIndex?.let{if(end>=it)end-it+1 else null}
        val row=TextbookChapterEntity(old?.id?:"$id:$code",id,code,type,title.trim(),start,ps,pe,start,end)
        if(old==null)dao.insertChapters(listOf(row))else{
            if(old.startIndex!=start||old.endIndex!=end)dao.detachChapter(id,code)
            check(dao.updateChapter(row)==1)
        }
    }
    suspend fun removeChapter(id:String,chapterId:String)=db.withTransaction{
        val c=dao.chapters(id).firstOrNull{it.id==chapterId}?:error("目录不存在")
        dao.detachChapter(id,c.chapterCode)
        check(dao.deleteChapter(id,chapterId)==1)
    }
    suspend fun removeMapping(id:String,mapping:String){dao.removeMapping(id,mapping)}
    suspend fun deleteFile(id:String)=withContext(Dispatchers.IO){
        val b=dao.book(id)?:error("教材不存在");val f=path(b.fileHash)
        if(f.exists())check(f.delete()){"教材文件删除失败"}
    }
    suspend fun archive(id:String,archived:Boolean)=db.withTransaction{
        val b=dao.book(id)?:error("教材不存在");check(dao.updateBook(b.copy(archived=archived))==1)
    }
    suspend fun render(id:String,index:Int):Bitmap=withContext(Dispatchers.IO){
        val b=dao.book(id)?:error("教材不存在");require(index in 0 until b.pageCount)
        val f=path(b.fileHash);require(f.isFile){"教材PDF未导入，请重新导入相同文件"}
        PdfRenderer(ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY)).use{r->
            require(r.pageCount==b.pageCount){"教材页数不一致"}
            r.openPage(index).use{p->
                val scale=minOf(2.5f,1800f/maxOf(p.width,p.height))
                Bitmap.createBitmap((p.width*scale).toInt().coerceAtLeast(1),(p.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888).apply{
                    eraseColor(android.graphics.Color.WHITE);p.render(this,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }
    suspend fun rememberPage(id:String,index:Int)=db.withTransaction{
        val b=dao.book(id)?:return@withTransaction
        require(index in 0 until b.pageCount);dao.updateBook(b.copy(lastPage=index))
    }
}
