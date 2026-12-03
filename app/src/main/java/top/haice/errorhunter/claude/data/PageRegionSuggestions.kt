package top.haice.errorhunter.claude.data

/** Local red-ink locator only. Red checks, corrections, headers and scores all
 * look alike to this rule; it does not infer wrong answers or question bounds.
 * Returns broad, non-overlapping proposals requiring manual adjustment.
 */
internal object PageRegionSuggestions {
    fun fromRedRows(counts:IntArray,width:Int,rotation:Int):List<UploadCrop> {
        val h=counts.size
        if(h !in 120..1600 || width !in 80..1600 || rotation !in setOf(0,90,180,270))return emptyList()
        if(counts.any{it<0||it>width})return emptyList()
        val total=counts.sumOf{it.toLong()}
        if(total>width.toLong()*h/12)return emptyList() // not sparse pen strokes
        val threshold=maxOf(3,width/200)
        val hits=counts.indices.filter{counts[it]>=threshold}
        if(hits.isEmpty())return emptyList()
        val groups=mutableListOf<IntRange>()
        val bridge=maxOf(3,h/50)
        var start=hits.first()
        var last=start
        for(y in hits.drop(1)) {
            if(y-last>bridge){groups.add(start..last);start=y}
            last=y
        }
        groups.add(start..last)
        val pad=maxOf(8,h/18)
        val candidates=groups.filter{g->
            g.count()<=h/5 && g.sumOf{counts[it].toLong()}>=threshold*3L
        }.map{g-> maxOf(0,g.first-pad)..minOf(h-1,g.last+pad)}
        val merged=mutableListOf<IntRange>()
        for(g in candidates) {
            val prev=merged.lastOrNull()
            if(prev!=null && g.first<=prev.last) {
                merged[merged.lastIndex]=prev.first..maxOf(prev.last,g.last)
            }else merged.add(g)
        }
        // Dense or ambiguous layouts fall back to manual selection rather than
        // silently dropping marks or returning nearly full-page crops.
        if(merged.size>12 || merged.any{it.count()>h/3})return emptyList()
        return merged.mapNotNull{g->
            UploadCrop.fromRectangle(0f,g.first.toFloat()/h,1f,(g.last+1).toFloat()/h,rotation)
        }
    }
    fun isRed(pixel:Int):Boolean {
        val r=(pixel ushr 16) and 255
        val g=(pixel ushr 8) and 255
        val b=pixel and 255
        return r>=110 && r-g>=45 && r-b>=35 && r*10>=g*14 && r*10>=b*13
    }
}
