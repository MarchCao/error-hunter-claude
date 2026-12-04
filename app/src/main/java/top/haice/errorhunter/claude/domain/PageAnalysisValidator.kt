package top.haice.errorhunter.claude.domain

import kotlinx.serialization.json.*
import java.security.MessageDigest

/** Coordinates refer ONLY to the exact privacy-reviewed JPEG sent to the page endpoint. */
data class PageBox(val left:Int,val top:Int,val right:Int,val bottom:Int) {
    init {
        require(left in 0..1000 && top in 0..1000 && right in 0..1000 && bottom in 0..1000)
        require(right-left>=25 && bottom-top>=25 && (right-left)*(bottom-top)<=850000)
    }
    fun overlaps(other:PageBox):Boolean {
        val area=(minOf(right,other.right)-maxOf(left,other.left)).coerceAtLeast(0)*
            (minOf(bottom,other.bottom)-maxOf(top,other.top)).coerceAtLeast(0)
        return area*2>=minOf((right-left)*(bottom-top),(other.right-other.left)*(other.bottom-other.top))
    }
}
data class PageCandidate(val index:Int,val box:PageBox,val analysis:AnalysisResult)
data class PageRejection(val index:Int,val rule:String)

/** Single usage receipt for the entire page. No per-item billing or auto-confirmation. */
class PageAnalysisSnapshot internal constructor(
    val requestId:String,val usage:Usage,val items:List<PageCandidate>,val rejected:List<PageRejection>,
    val morePossible:Boolean, reviewedJpeg:ByteArray,
    private val itemEnvelopes:Map<Int,JsonObject>,
) {
    private val exactPage=reviewedJpeg.copyOf()
    val sha256:String=MessageDigest.getInstance("SHA-256").digest(exactPage).joinToString(""){"%02x".format(it)}
    fun reviewedPageCopy():ByteArray=exactPage.copyOf()
    fun matches(bytes:ByteArray):Boolean=exactPage.contentEquals(bytes)
    /** Local record identity, NOT a new provider request. Preserve the original
     * page receipt separately; incremental per-draft provider usage is zero.
     */
    internal fun draftResponse(index:Int,localId:String):String {
        val candidate=items.single{it.index==index}
        val original=itemEnvelopes.getValue(index)
        val receipt=buildJsonObject {
            put("request_id",requestId);put("image_sha256",sha256);put("index",index)
            put("box",JsonArray(listOf(candidate.box.left,candidate.box.top,candidate.box.right,candidate.box.bottom).map{JsonPrimitive(it)}))
            put("usage",original.getValue("usage"))
        }
        return JsonObject(original+mapOf("request_id" to JsonPrimitive(localId),
            "usage" to buildJsonObject{put("input_tokens",0);put("output_tokens",0);put("estimated_cost_cny",0.0)},
            "page_receipt" to receipt)).toString()
    }
}

object PageAnalysisValidator {
    private fun primitive(e:JsonElement?):JsonPrimitive=(e as? JsonPrimitive)?.takeUnless{it is JsonNull}
        ?:error("page_type")
    private fun string(e:JsonElement?):String=primitive(e).also{require(it.isString){"page_type"}}.content
    private fun integer(e:JsonElement?):Int=primitive(e).also{require(!it.isString){"page_type"}}.intOrNull?:error("page_type")
    private fun bool(e:JsonElement?):Boolean=primitive(e).also{require(!it.isString){"page_type"}}.booleanOrNull?:error("page_type")
    private fun obj(e:JsonElement?):JsonObject=e as? JsonObject?:error("page_type")
    private fun arr(e:JsonElement?):JsonArray=e as? JsonArray?:error("page_type")

    fun parse(text:String,context:AnalysisContext,expectedModel:String,reviewedJpeg:ByteArray):PageAnalysisSnapshot {
        require(reviewedJpeg.size in 1..3*1024*1024 && text.length<=512*1024){"page_size"}
        val o=obj(Json.parseToJsonElement(text))
        require(integer(o["schema_version"])==1&&string(o["request_id"])==context.requestId){"page_identity"}
        require(string(o["source"])=="real"&&string(o["provider"])=="dashscope"&&string(o["prompt_version"])=="page-v1"){"page_source"}
        val model=string(o["model"])
        require(model.length<=100&&(model==expectedModel||
            (model.startsWith("$expectedModel-")&&model.removePrefix("$expectedModel-").matches(Regex("[0-9-]+"))))){"page_model"}
        val u=obj(o["usage"])
        val cost=primitive(u["estimated_cost_cny"]).also{require(!it.isString)}.doubleOrNull?:error("page_usage")
        val usage=Usage(integer(u["input_tokens"]),integer(u["output_tokens"]),cost)
        require(usage.inputTokens in 0..10_000_000&&usage.outputTokens in 0..10_000_000&&cost.isFinite()&&cost>=0){"page_usage"}
        val p=obj(o["page"])
        require(bool(p["requires_parent_review"])){"page_review_required"}
        val more=bool(p["more_possible"])
        val incoming=arr(p["items"]);val rejected=arr(p["rejected"])
        val count=incoming.size+rejected.size
        require(count<=6){"page_count"}
        val allIndices=(incoming+rejected).map{integer(obj(it)["index"])}
        require(allIndices.toSet()==(0 until count).toSet()&&allIndices.distinct().size==count){"page_index"}
        val bad=rejected.map {
            val r=obj(it);val code=string(r["rule"])
            require(code.matches(Regex("[a-z_]{1,64}"))){"page_rule"}
            PageRejection(integer(r["index"]),code)
        }.toMutableList()
        val accepted=mutableListOf<PageCandidate>()
        val envelopes=mutableMapOf<Int,JsonObject>()
        for(element in incoming.sortedBy{integer(obj(it)["index"])}) {
            val i=obj(element);val index=integer(i["index"])
            try {
                val c=arr(i["box"]).map(::integer)
                require(c.size==4){"page_box"}
                val box=PageBox(c[0],c[1],c[2],c[3])
                if(accepted.any{it.box.overlaps(box)}){bad.add(PageRejection(index,"page_overlap"));continue}
                val single=JsonObject(o.filterKeys{it!="page"}+("analysis" to obj(i["analysis"])))
                val v=AnalysisValidator.validate(single.toString(),context.copy(allowMock=false))
                if(v is AnalysisValidation.Invalid) {
                    bad.add(PageRejection(index,v.rule.takeIf{it.matches(Regex("[a-z_]{1,64}"))}?:"invalid_item"));continue
                }
                val analysis=(v as AnalysisValidation.Valid).envelope.analysis
                if(analysis.stemText.isBlank()||analysis.warnings.size>32){bad.add(PageRejection(index,"invalid_item"));continue}
                val original=analysis.originalAnswer?.trim()
                val observation=analysis.observedError.orEmpty().trim()
                if(!original.isNullOrBlank()&&original==analysis.correctAnswer?.trim()&&
                    (observation.isBlank()||listOf("无错误","没有错误","答案正确").any{observation.startsWith(it)})){
                    bad.add(PageRejection(index,"page_no_wrong_evidence"));continue
                }
                accepted.add(PageCandidate(index,box,analysis))
                envelopes[index]=JsonObject(single.filterKeys{it in setOf("schema_version","request_id","source","provider","model","prompt_version","usage","analysis")})
            }catch(_:IllegalArgumentException){bad.add(PageRejection(index,"invalid_item"))}
            catch(_:IllegalStateException){bad.add(PageRejection(index,"invalid_item"))}
        }
        return PageAnalysisSnapshot(context.requestId,usage,accepted.toList(),bad.sortedBy{it.index},more||bad.isNotEmpty()||count==6,reviewedJpeg,envelopes.toMap())
    }
}
