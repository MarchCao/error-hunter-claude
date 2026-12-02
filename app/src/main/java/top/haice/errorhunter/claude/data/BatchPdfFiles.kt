package top.haice.errorhunter.claude.data

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.text.StaticLayout
import android.text.TextPaint
import android.text.Layout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/** Separate parent renderer: answers never enter StudentPdfWriter's input type. */
class BatchPdfFiles(private val context:Context,private val images:CleanImageStore) {
    private val student=StudentPdfWriter(context,images)
    private fun file(id:String,parent:Boolean):File {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        val dir=File(context.filesDir,"print-batches/$id")
        check(dir.isDirectory||dir.mkdirs())
        return File(dir,if(parent)"parent.pdf" else "student.pdf")
    }
    suspend fun load(id:String,parent:Boolean):StudentPdf? = withContext(Dispatchers.IO) {
        val f=file(id,parent)
        if(!f.isFile) null else PdfRenderer(ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY)).use{StudentPdf(f,it.pageCount)}
    }
    suspend fun student(id:String,no:String,items:List<top.haice.errorhunter.claude.domain.StudentSheetItem>):StudentPdf {
        val temp=student.generate(items,no)
        return withContext(Dispatchers.IO){
            val dest=file(id,false)
            try {
                val pending=File.createTempFile("student-",".tmp",dest.parentFile)
                try {
                    temp.file.inputStream().use{input->FileOutputStream(pending).use{out->input.copyTo(out);out.fd.sync()}}
                    check(pending.renameTo(dest))
                } finally {pending.delete()}
                StudentPdf(dest,temp.pages)
            } finally {temp.file.delete()}
        }
    }
    suspend fun parent(id:String,no:String,items:List<ParentSheetItem>):StudentPdf = withContext(Dispatchers.IO) {
        require(items.isNotEmpty())
        val dest=file(id,true)
        val pending=File.createTempFile("parent-",".tmp",dest.parentFile)
        val doc=PdfDocument()
        val text=TextPaint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=12f}
        val head=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Color.BLACK;textSize=16f}
        var pageNo=0
        try {
            for(item in items) {
                val body=buildString{
                    append(item.stem);append("\n\n正确答案：");append(item.answer)
                    append("\n\n解题步骤：\n");append(item.steps.ifBlank{"（未登记）"})
                    append("\n\n错点：");append(item.error.ifBlank{"待核对"})
                    append("\n可能原因：");append(item.cause.ifBlank{"待核对"})
                    append("\n改善动作：");append(item.action.ifBlank{"待核对"})
                    append("\n\n结果：□ 独立对  □ 提示后对  □ 错  □ 不会  □ 未做")
                }
                val layout=StaticLayout.Builder.obtain(body,0,body.length,text,523)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(3f,1f).build()
                val bitmap=item.cleanImagePath?.let{path->BitmapFactory.decodeFile(images.verifiedFile(path)?.path?:error("批次干净题图不可用"))?:error("题图损坏")}
                try {
                    var line=0
                    do {
                        val first=line==0
                        val ih=if(first&&bitmap!=null) minOf(220f,523f*bitmap.height/bitmap.width) else 0f
                        val y=96+ih+if(ih>0)12 else 0
                        val available=786-y
                        val top=layout.getLineTop(line)
                        var end=line
                        while(end<layout.lineCount&&layout.getLineBottom(end)-top<=available)end++
                        check(end>line)
                        val page=doc.startPage(PdfDocument.PageInfo.Builder(595,842,++pageNo).create())
                        try{
                            val c=page.canvas;c.drawColor(Color.WHITE)
                            c.drawText("家长批改卷 · $no",36f,44f,head)
                            c.drawText("第 ${item.number} 题"+if(first)"" else "（续）",36f,72f,text)
                            if(first&&bitmap!=null){
                                val w=ih*bitmap.width/bitmap.height
                                c.drawBitmap(bitmap,null,RectF(36f,96f,36+w,96+ih),Paint(Paint.FILTER_BITMAP_FLAG))
                            }
                            c.save();c.clipRect(36f,y,559f,y+layout.getLineBottom(end-1)-top)
                            c.translate(36f,y-top);layout.draw(c);c.restore()
                            c.drawText("第 $pageNo 页",36f,818f,text)
                        }finally{doc.finishPage(page)}
                        line=end
                    }while(line<layout.lineCount)
                }finally{bitmap?.recycle()}
            }
            FileOutputStream(pending).use{doc.writeTo(it);it.fd.sync()}
            check(pending.renameTo(dest))
            StudentPdf(dest,pageNo)
        }finally{doc.close();pending.delete()}
    }
}
