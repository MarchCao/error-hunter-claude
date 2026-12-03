package top.haice.errorhunter.claude

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import top.haice.errorhunter.claude.domain.AnalysisContext
import top.haice.errorhunter.claude.domain.AnalysisValidation
import top.haice.errorhunter.claude.domain.AnalysisValidator
import java.io.File

/**
 * 契约测试：APP 与代理共用同一批 fixtures（fixtures/contract）。
 * 这些是「合成契约样例」，不是真实模型输出；用来证明验证规则的接受/拒绝行为。
 */
class ContractFixturesTest {
    private val dir: File = TestFiles.find("fixtures/contract/index.json").parentFile

    private fun fixtureNames(): List<String> =
        Json.parseToJsonElement(File(dir, "index.json").readText()).jsonObject["files"]!!.jsonArray.map { it.jsonPrimitive.content }

    private fun run(name: String): Triple<JsonObject, AnalysisValidation, String> {
        val fx = Json.parseToJsonElement(File(dir, name).readText(Charsets.UTF_8)).jsonObject
        assertTrue("$name 必须标注 synthetic", fx["synthetic"]!!.jsonPrimitive.boolean)
        val req = fx["request"]!!.jsonObject
        val ctx = AnalysisContext(
            requestId = req["request_id"]!!.jsonPrimitive.content,
            candidateNodeIds = req["candidate_nodes"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }.toSet(),
            allowMock = req["allow_mock"]?.jsonPrimitive?.boolean ?: false,
        )
        val text = fx["response_raw"]?.jsonPrimitive?.content ?: fx["response"]!!.toString()
        return Triple(fx, AnalysisValidator.validate(text, ctx), fx["rule"]!!.jsonPrimitive.content)
    }

    @Test
    fun everyFixtureBehavesAsDeclared() {
        val names = fixtureNames()
        assertEquals("42 个已登记的契约样例", 42, names.size)
        assertEquals("样例名称不能重复", names.size, names.distinct().size)
        var accepted = 0
        var rejected = 0
        for (n in names) {
            val (fx, result, rule) = run(n)
            when (fx["expect"]!!.jsonPrimitive.content) {
                "accept" -> {
                    assertTrue("$n 应被接受，但：$result", result is AnalysisValidation.Valid)
                    accepted++
                }
                "reject" -> {
                    assertTrue("$n 应被拒绝，但被接受了", result is AnalysisValidation.Invalid)
                    assertEquals("$n 的拒绝规则", rule, (result as AnalysisValidation.Invalid).rule)
                    rejected++
                }
                else -> fail("$n 的 expect 非法")
            }
        }
        assertEquals(13, accepted)
        assertEquals(29, rejected)
    }

    @Test
    fun acceptedSyntheticQuestionsCarryExpectedContent() {
        val (_, q1, _) = run("accept_q1_lawn_geometry.json")
        val a1 = (q1 as AnalysisValidation.Valid).envelope.analysis
        assertEquals("88平方米", a1.correctAnswer)
        assertEquals("M_AREA_04", a1.primaryNodeId)
        assertTrue(a1.needsCleanImage)
        assertEquals(3, a1.solutionSteps.size)

        val (_, q2, _) = run("accept_q2_decimal_division.json")
        assertEquals("9", (q2 as AnalysisValidation.Valid).envelope.analysis.correctAnswer)

        val (_, q3, _) = run("accept_q3_triangle_unit.json")
        assertEquals("0.12平方米", (q3 as AnalysisValidation.Valid).envelope.analysis.correctAnswer)
    }

    @Test
    fun nullableFixtureYieldsEmptyStemAndLowConfidence() {
        val (_, r, _) = run("accept_all_nullable_null.json")
        val env = (r as AnalysisValidation.Valid).envelope
        assertEquals("", env.analysis.stemText)
        assertTrue(env.analysis.lowConfidence) // confidence=null 必须按低置信度处理
        assertEquals(null, env.analysis.primaryNodeId)
    }

    @Test
    fun mockIsRejectedByDefaultButNotByDebugContext() {
        // 同一份 mock 响应：正式上下文拒绝，仅 allow_mock 的调试上下文接受
        val (fx, accepted, _) = run("accept_mock_only_when_debug_allows.json")
        assertTrue(accepted is AnalysisValidation.Valid)
        val respText = fx["response"]!!.toString()
        val prod = AnalysisContext(
            "11111111-1111-4111-8111-111111111111",
            setOf("M_DEC_DIV_02"), allowMock = false,
        )
        val r = AnalysisValidator.validate(respText, prod)
        assertTrue(r is AnalysisValidation.Invalid)
        assertEquals("mock_source", (r as AnalysisValidation.Invalid).rule)
    }

    @Test
    fun validatorNeverThrowsOnGarbage() {
        val ctx = AnalysisContext("x", setOf("A"))
        for (s in listOf("", "null", "[]", "123", "\"str\"", "{", "{\"a\":", "{}", "[1,2,3]", "true")) {
            val r = AnalysisValidator.validate(s, ctx)
            assertTrue("「$s」应被拒绝而不是崩溃", r is AnalysisValidation.Invalid)
        }
    }

    @Suppress("unused")
    private val keepImports: List<Any> = listOf(JsonArray::class, JsonPrimitive::class)
}
