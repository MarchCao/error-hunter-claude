package top.haice.errorhunter.claude.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.pdf.PrintedPdfDocument
import androidx.core.content.FileProvider
import java.io.FileOutputStream
import java.util.concurrent.Executors

class BatchFileProvider:FileProvider()

/** Android printing may ask for a subset of pages; render only those pages, fit printable area. */
class BatchPrintAdapter(private val context:Context,private val pdf:StudentPdf):PrintDocumentAdapter() {
    private val worker=Executors.newSingleThreadExecutor()
    private var attributes:PrintAttributes?=null
    override fun onLayout(oldAttributes:PrintAttributes?,newAttributes:PrintAttributes,
        cancellationSignal:CancellationSignal,callback:LayoutResultCallback,extras:Bundle?) {
        if(cancellationSignal.isCanceled){callback.onLayoutCancelled();return}
        attributes=newAttributes
        callback.onLayoutFinished(PrintDocumentInfo.Builder("数学错题练习.pdf")
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(pdf.pages).build(),oldAttributes!=newAttributes)
    }
    override fun onWrite(pages:Array<out PageRange>,destination:ParcelFileDescriptor,
        cancellationSignal:CancellationSignal,callback:WriteResultCallback) {
        val attrs=attributes ?: run{destination.close();callback.onWriteFailed("打印属性未就绪");return}
        worker.execute{
            try{
                val wanted=(0 until pdf.pages).filter{i->pages.any{i in it.start..it.end}}
                require(wanted.isNotEmpty())
                val doc=PrintedPdfDocument(context,attrs)
                try{
                    PdfRenderer(ParcelFileDescriptor.open(pdf.file,ParcelFileDescriptor.MODE_READ_ONLY)).use{renderer->
                        for(i in wanted){
                            if(cancellationSignal.isCanceled)break
                            renderer.openPage(i).use{src->
                                val bitmap=Bitmap.createBitmap(src.width*2,src.height*2,Bitmap.Config.ARGB_8888)
                                try{
                                    bitmap.eraseColor(android.graphics.Color.WHITE)
                                    src.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                    val page=doc.startPage(i)
                                    try{
                                        val rect=page.info.contentRect
                                        val scale=minOf(rect.width().toFloat()/bitmap.width,rect.height().toFloat()/bitmap.height)
                                        val w=bitmap.width*scale;val h=bitmap.height*scale
                                        // PrintedPdfDocument canvas uses page coordinates.
                                        val x=rect.left+(rect.width()-w)/2;val y=rect.top+(rect.height()-h)/2
                                        page.canvas.drawBitmap(bitmap,null,RectF(x,y,x+w,y+h),Paint(Paint.FILTER_BITMAP_FLAG))
                                    }finally{doc.finishPage(page)}
                                }finally{bitmap.recycle()}
                            }
                        }
                    }
                    if(!cancellationSignal.isCanceled)FileOutputStream(destination.fileDescriptor).use{doc.writeTo(it)}
                }finally{doc.close()}
                if(cancellationSignal.isCanceled)callback.onWriteCancelled()
                else callback.onWriteFinished(wanted.map{PageRange(it,it)}.toTypedArray())
            }catch(_:Exception){
                if(cancellationSignal.isCanceled)callback.onWriteCancelled() else callback.onWriteFailed("PDF打印处理失败，可先保存PDF")
            }finally{runCatching{destination.close()}}
        }
    }
    override fun onFinish(){worker.shutdown()}
}
