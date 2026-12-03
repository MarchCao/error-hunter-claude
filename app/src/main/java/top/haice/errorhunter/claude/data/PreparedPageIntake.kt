package top.haice.errorhunter.claude.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import top.haice.errorhunter.claude.domain.PageAnalysisSnapshot
import top.haice.errorhunter.claude.domain.PageCandidate
import java.io.ByteArrayOutputStream

/** Prepared from the immutable reviewed page JPEG. No network or writes. */
internal class PreparedPageIntake private constructor(
    val snapshot:PageAnalysisSnapshot,private val copies:Map<Int,ByteArray>
) {
    val candidates:List<PageCandidate> get()=snapshot.items.toList()
    fun previewCopy(index:Int):ByteArray=copies.getValue(index).copyOf()

    companion object {
        suspend fun prepare(snapshot:PageAnalysisSnapshot):PreparedPageIntake=withContext(Dispatchers.IO) {
            val page=snapshot.reviewedPageCopy()
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(page,0,page.size,bounds)
            require(bounds.outMimeType=="image/jpeg"&&bounds.outWidth in 1..2048&&bounds.outHeight in 1..2048){"上传副本尺寸或格式无效"}
            val image=BitmapFactory.decodeByteArray(page,0,page.size)?:error("无法读取实际上传副本")
            try {
                val copies=linkedMapOf<Int,ByteArray>()
                for(item in snapshot.items) {
                    currentCoroutineContext().ensureActive()
                    val b=item.box
                    // Floor the top-left, ceil the bottom-right; coordinates refer
                    // only to these exact upright JPEG pixels.
                    val l=image.width*b.left/1000
                    val t=image.height*b.top/1000
                    val rr=(image.width*b.right+999)/1000
                    val bb=(image.height*b.bottom+999)/1000
                    val crop=Bitmap.createBitmap(image,l,t,rr-l,bb-t)
                    try {
                        copies[item.index]=ByteArrayOutputStream().use{out->
                            check(crop.compress(Bitmap.CompressFormat.JPEG,85,out))
                            out.toByteArray().also{require(it.size in 1..3*1024*1024)}
                        }
                    }finally{if(crop!==image)crop.recycle()}
                }
                PreparedPageIntake(snapshot,copies.toMap())
            }finally{image.recycle()}
        }
    }
}
