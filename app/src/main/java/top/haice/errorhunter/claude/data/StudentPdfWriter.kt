package top.haice.errorhunter.claude.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.haice.errorhunter.claude.domain.StudentSheetItem
import java.io.File
import java.io.FileOutputStream

data class StudentPdf(val file: File, val pages: Int)

/** Only accepts the student whitelist; never receives a QuestionEntity, answer or attempt. */
class StudentPdfWriter(private val context: Context, private val images: CleanImageStore) {
    suspend fun generate(items: List<StudentSheetItem>, batchNo: String? = null): StudentPdf = withContext(Dispatchers.IO) {
        require(items.isNotEmpty() && items.size <= 50)
        val dir = File(context.cacheDir, "student-pdf")
        check(dir.isDirectory || dir.mkdirs())
        dir.listFiles()?.filter { it.isFile && it.name.startsWith("practice-") && it.lastModified() < System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000 }?.forEach { it.delete() }
        val file = File.createTempFile("practice-", ".pdf", dir)
        val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 12f }
        val header = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 16f }
        val footer = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textSize = 10f }
        var number = 0
        try {
            val doc = PdfDocument()
            try {
                // Pack consecutive short text-only calculation questions without
                // changing their numbers or reducing their normal writing space.
                // Keep the proven single-question renderer for everything else.
                fun compact(item:StudentSheetItem):Boolean =
                    item.cleanImagePath==null && item.workSpacePt<=60 &&
                        item.stem.length<=40 &&
                        item.stem.matches(Regex("[0-9０-９.．+＋\\-－−×*÷/()（）=＝?？ \\t]+")) &&
                        item.stem.any { it.isDigit() }
                var index=0
                while(index<items.size) {
                    val item=items[index]
                    val group=items.drop(index).takeWhile(::compact).take(5)
                    if(group.size>=2) {
                        val layouts=group.map { q ->
                            val title="第 ${q.number} 题    ${q.stem}"
                            StaticLayout.Builder.obtain(title,0,title.length,text,CONTENT_WIDTH)
                                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(true).setLineSpacing(3f,1f).build()
                        }
                        val heights=layouts.map { it.height+100 }
                        if(heights.sum()<=BODY_END-BODY_TOP) {
                            val page=doc.startPage(PdfDocument.PageInfo.Builder(WIDTH,HEIGHT,++number).create())
                            try {
                                val canvas=page.canvas
                                canvas.drawColor(Color.WHITE)
                                canvas.drawText("数学错题练习"+(batchNo?.let{" · $it"}?:""),MARGIN.toFloat(),44f,header)
                                var y=BODY_TOP.toFloat()
                                layouts.forEachIndexed { i,layout ->
                                    canvas.save()
                                    canvas.translate(MARGIN.toFloat(),y)
                                    layout.draw(canvas)
                                    canvas.restore()
                                    val workTop=y+layout.height+12
                                    canvas.drawText("作答：",MARGIN.toFloat(),workTop+12,text)
                                    for(line in 1..2) {
                                        val baseline=workTop+line*27
                                        canvas.drawLine(MARGIN.toFloat(),baseline,(WIDTH-MARGIN).toFloat(),baseline,footer)
                                    }
                                    y+=heights[i]
                                }
                                canvas.drawText("第 $number 页",MARGIN.toFloat(),(HEIGHT-24).toFloat(),footer)
                            } finally { doc.finishPage(page) }
                            index+=group.size
                            continue
                        }
                    }
                    index++
                    val layout = StaticLayout.Builder.obtain(item.stem, 0, item.stem.length, text, CONTENT_WIDTH)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(true).setLineSpacing(3f, 1f).build()
                    val image = item.cleanImagePath?.let { path ->
                        val source = images.verifiedFile(path) ?: error("第 ${item.number} 题的干净图已缺失或损坏")
                        BitmapFactory.decodeFile(source.path) ?: error("第 ${item.number} 题的干净图无法解码")
                    }
                    try {
                        var line = 0
                        var continuation = false
                        val maxHeight = BODY_END - BODY_TOP
                        val reserve = item.workSpacePt.coerceIn(60, 180)
                        val imageHeight = image?.let {
                            val scaled = it.height.toFloat() * CONTENT_WIDTH / it.width
                            minOf(scaled, 360f)
                        } ?: 0f
                        require(image == null || layout.height <= maxHeight - reserve - imageHeight.toInt() - 12) {
                            "第 ${item.number} 题的图文无法完整放在一页，请精简题干或裁剪题图后重试"
                        }
                        do {
                            val startY = if (line < layout.lineCount) layout.getLineTop(line) else 0
                            var end = line
                            // Reserve diagram and work area on the final page; long text gets continuation pages.
                            val finalRoom = maxHeight - reserve - if (image != null) imageHeight.toInt() + 12 else 0
                            val remaining = layout.height - startY
                            val finalPage = remaining <= finalRoom
                            val limit = if (finalPage) finalRoom else maxHeight
                            val lastAllowed = if (!finalPage) maxOf(line + 1, layout.lineCount - 1) else layout.lineCount
                            while (end < lastAllowed && layout.getLineBottom(end) - startY <= limit) end++
                            if (end == line && line < layout.lineCount) end++
                            val isLast = end >= layout.lineCount
                            // If text plus the diagram cannot fit, don't create a misleading or clipped problem.
                            require(!isLast || image == null || layout.getLineBottom(end - 1) - startY <= finalRoom) {
                                "第 ${item.number} 题图文过长，请缩短题干或重新裁剪干净题图"
                            }
                            number++
                            val page = doc.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, number).create())
                            try {
                            val canvas = page.canvas
                            canvas.drawColor(Color.WHITE)
                            canvas.drawText("数学错题练习" + (batchNo?.let { " · $it" } ?: ""), MARGIN.toFloat(), 44f, header)
                            canvas.drawText("第 ${item.number} 题" + if (continuation) "（续）" else "", MARGIN.toFloat(), 72f, text)
                            val bottom = if (end > line) layout.getLineBottom(end - 1) else startY
                            canvas.save()
                            canvas.clipRect(MARGIN.toFloat(), BODY_TOP.toFloat(), (WIDTH - MARGIN).toFloat(), (BODY_TOP + bottom - startY).toFloat())
                            canvas.translate(MARGIN.toFloat(), (BODY_TOP - startY).toFloat())
                            layout.draw(canvas)
                            canvas.restore()
                            var y = (BODY_TOP + bottom - startY + 12).toFloat()
                            if (isLast && image != null) {
                                val scale = minOf(CONTENT_WIDTH.toFloat() / image.width, imageHeight / image.height)
                                val w = image.width * scale
                                val h = image.height * scale
                                canvas.drawBitmap(image, null, RectF(MARGIN.toFloat(), y, MARGIN + w, y + h), Paint(Paint.FILTER_BITMAP_FLAG))
                                y += h + 12f
                            }
                            if (isLast) {
                                canvas.drawText("作答：", MARGIN.toFloat(), y + 12f, text)
                                val lines = maxOf(1, reserve / 30)
                                for (i in 1..lines) {
                                    val baseline = y + i * 27f
                                    if (baseline < BODY_END) canvas.drawLine(MARGIN.toFloat(), baseline, (WIDTH - MARGIN).toFloat(), baseline, footer)
                                }
                            }
                            canvas.drawText("第 $number 页", MARGIN.toFloat(), (HEIGHT - 24).toFloat(), footer)
                            } finally {
                                doc.finishPage(page)
                            }
                            line = end
                            continuation = true
                        } while (line < layout.lineCount)
                    } finally {
                        image?.recycle()
                    }
                }
                FileOutputStream(file).use { doc.writeTo(it) }
            } finally {
                doc.close()
            }
            check(number > 0 && file.length() > 0)
            StudentPdf(file, number)
        } catch (t: Throwable) {
            file.delete()
            throw t
        }
    }

    suspend fun preview(pdf: StudentPdf, index: Int): Bitmap = withContext(Dispatchers.IO) {
        ParcelFileDescriptor.open(pdf.file, ParcelFileDescriptor.MODE_READ_ONLY).let { fd ->
            PdfRenderer(fd).use { renderer ->
                require(index in 0 until renderer.pageCount)
                renderer.openPage(index).use { page ->
                    Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.WHITE)
                        page.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }
    }

    suspend fun save(pdf: StudentPdf, target: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(target, "wt")?.use { out ->
            pdf.file.inputStream().use { it.copyTo(out) }
        } ?: error("无法保存PDF，请重新选择文件位置")
    }

    companion object {
        const val WIDTH = 595
        const val HEIGHT = 842
        private const val MARGIN = 36
        private const val CONTENT_WIDTH = WIDTH - 2 * MARGIN
        private const val BODY_TOP = 96
        private const val BODY_END = 786
    }
}
