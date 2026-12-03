package top.haice.errorhunter.claude

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import top.haice.errorhunter.claude.domain.*

class PageAnalysisValidatorTest {
    private val fx=Json.parseToJsonElement(TestFiles.find("fixtures/contract/accept_q2_decimal_division.json").readText()).jsonObject
    private val original=fx["response"]!!.jsonObject
    private val ctx=AnalysisContext(original["request_id"]!!.jsonPrimitive.content,setOf("M_DEC_DIV_02"))
    private val model="qwen3-vl-plus"
    private fun item(i:Int,box:List<Int>,analysis:JsonElement=original["analysis"]!!)=buildJsonObject{
        put("index",i);put("box",JsonArray(box.map{JsonPrimitive(it)}));put("analysis",analysis)
    }
    private fun response(items:List<JsonObject>,rejected:List<JsonObject> = emptyList(),review:Boolean=true):JsonObject =
        JsonObject(original.filterKeys{it!="analysis"}+mapOf("prompt_version" to JsonPrimitive("page-v1"),
            "page" to buildJsonObject{put("items",JsonArray(items));put("rejected",JsonArray(rejected));put("more_possible",false);put("requires_parent_review",review)}))
    @Test fun independentlyValidatesItemsAndBindsExactBytes(){
        val a=original["analysis"]!!.jsonObject
        val payload=response(listOf(item(0,listOf(0,100,900,250)),item(1,listOf(0,300,900,450),JsonObject(a+("primary_node_id" to JsonPrimitive("unknown")))),
            item(2,listOf(0,100,900,250))))
        val bytes=byteArrayOf(1,2,3)
        val page=PageAnalysisValidator.parse(payload.toString(),ctx,model,bytes)
        assertEquals(listOf(0),page.items.map{it.index})
        assertEquals(listOf("node_not_whitelisted","page_overlap"),page.rejected.map{it.rule})
        assertTrue(page.morePossible);assertEquals(0.0123,page.usage.estimatedCostCny,0.00000001)
        bytes[0]=9;assertFalse(page.matches(bytes));assertTrue(page.matches(byteArrayOf(1,2,3)))
        val copy=page.reviewedPageCopy();copy[1]=8;assertTrue(page.matches(byteArrayOf(1,2,3)))
    }
    @Test fun emptyEnvelopeStillRequiresValidIdentityAndReview(){
        val r=response(emptyList())
        val bytes=byteArrayOf(1)
        assertTrue(PageAnalysisValidator.parse(r.toString(),ctx,model,bytes).items.isEmpty())
        assertTrue(runCatching{PageAnalysisValidator.parse(r.toString(),ctx.copy(requestId="wrong"),model,bytes)}.isFailure)
        assertTrue(runCatching{PageAnalysisValidator.parse(response(emptyList(),review=false).toString(),ctx,model,bytes)}.isFailure)
        assertTrue(runCatching{PageAnalysisValidator.parse(r.toString(),ctx,"wrong-model",bytes)}.isFailure)
        assertTrue(runCatching{PageAnalysisValidator.parse(response(listOf(item(2,listOf(0,0,900,100)))).toString(),ctx,model,bytes)}.isFailure)
    }
}
