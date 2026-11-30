package top.haice.errorhunter.claude.domain

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

data class AnalysisContext(
    val requestId: String,
    /** 本次请求发送给代理的候选节点 ID 白名单。 */
    val candidateNodeIds: Set<String>,
    /** 仅 debug/test 构建允许接受 mock；正式版恒为 false（设计书 §4.5）。 */
    val allowMock: Boolean = false,
)

data class Usage(val inputTokens: Int, val outputTokens: Int, val estimatedCostCny: Double)

data class StudentSummary(val where: String?, val why: String?, val next: String?)

data class AnalysisResult(
    val stemText: String,
    val answerType: AnswerType,
    val needsCleanImage: Boolean,
    val originalAnswer: String?,
    val originalWork: String?,
    val correctAnswer: String?,
    val solutionSteps: List<String>,
    val knowledgeCandidates: List<String>,
    val primaryNodeId: String?,
    val errorType: ErrorType,
    val evidenceStatus: EvidenceStatus,
    val errorLocation: String?,
    val observedError: String?,
    val possibleCause: String?,
    val correctAction: String?,
    val tip: String?,
    val studentSummary: StudentSummary,
    val confidence: Double?,
    val warnings: List<String>,
) {
    /** 低于 0.75 或未知需显著提示；任何置信度都需家长确认。 */
    val lowConfidence: Boolean get() = confidence == null || confidence < 0.75
}

data class AnalysisEnvelope(
    val requestId: String,
    val schemaVersion: Int,
    val model: String,
    val promptVersion: String,
    val source: String,
    val provider: String,
    val usage: Usage,
    val analysis: AnalysisResult,
)

sealed class AnalysisValidation {
    data class Valid(val envelope: AnalysisEnvelope) : AnalysisValidation()

    /** rule：稳定的机器可读规则 ID（与 fixtures/contract 的 rule 字段一致）。 */
    data class Invalid(val rule: String, val problems: List<String>) : AnalysisValidation()
}

/**
 * 严格校验代理返回的 /v1/analyze 响应（设计书 §4.3、§4.5）。
 * 真实客户端必须同时验证 source、provider、model、request_id 及候选白名单；拒绝 mock、未知来源、错 request_id、非法结构。
 * 未知多余字段：忽略（前向兼容），但所有契约字段必须存在且类型正确。
 */
object AnalysisValidator {
    const val SCHEMA_VERSION = 1
    const val MAX_SUMMARY_CHARS = 30
    const val MAX_TEXT_CHARS = 2000
    const val MAX_STEPS = 12
    const val MAX_CANDIDATES = 3

    private class Fail(val rule: String, val msg: String) : Exception(msg)

    private val htmlLike = Regex(
        "(?i)<\\s*/?\\s*(script|style|iframe|object|embed|img|svg|link|meta|a|form|input|button|html|body|div|span|p|br|b|i|u|table)\\b|javascript:",
    )

    fun validate(jsonText: String, ctx: AnalysisContext): AnalysisValidation = try {
        AnalysisValidation.Valid(parse(jsonText, ctx))
    } catch (f: Fail) {
        AnalysisValidation.Invalid(f.rule, listOf(f.msg))
    }

    private fun fail(rule: String, msg: String): Nothing = throw Fail(rule, msg)

    private fun parse(text: String, ctx: AnalysisContext): AnalysisEnvelope {
        val root = try {
            Json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            fail("not_json", "响应不是合法 JSON")
        } catch (e: IllegalArgumentException) {
            fail("not_json", "响应不是合法 JSON")
        }
        val o = root as? JsonObject ?: fail("bad_type", "响应根必须是对象")

        val schema = o.reqInt("schema_version")
        if (schema != SCHEMA_VERSION) fail("schema_version", "schema_version 必须是 $SCHEMA_VERSION")
        val requestId = o.reqString("request_id")
        if (requestId != ctx.requestId) fail("request_id_mismatch", "request_id 与本次请求不一致")

        val source = o.reqString("source")
        when (source) {
            "real" -> Unit
            "mock" -> if (!ctx.allowMock) fail("mock_source", "拒绝模拟来源的分析结果")
            else -> fail("unknown_source", "未知来源：$source")
        }
        val provider = o.optString("provider") ?: fail("provider_missing", "缺少 provider")
        if (source == "real" && provider != "dashscope") fail("provider_unknown", "未知 provider：$provider")
        if (source == "mock" && provider != "mock") fail("provider_unknown", "mock 来源的 provider 必须是 mock")
        val model = o.reqString("model")
        if (model.isBlank()) fail("missing_field", "model 不能为空")
        val promptVersion = o.reqString("prompt_version")
        if (promptVersion.isBlank()) fail("missing_field", "prompt_version 不能为空")

        val usageObj = o.reqObject("usage")
        val usage = Usage(
            usageObj.reqInt("input_tokens").also { if (it < 0) fail("bad_type", "input_tokens 不能为负") },
            usageObj.reqInt("output_tokens").also { if (it < 0) fail("bad_type", "output_tokens 不能为负") },
            usageObj.reqDouble("estimated_cost_cny").also { if (!it.isFinite() || it < 0) fail("bad_type", "estimated_cost_cny 必须是非负有限数") },
        )

        val a = o.reqObject("analysis")
        if (a.isEmpty()) fail("empty_analysis", "analysis 为空对象，不能冒充成功")
        val analysis = parseAnalysis(a, ctx)
        return AnalysisEnvelope(requestId, schema, model, promptVersion, source, provider, usage, analysis)
    }

    private fun parseAnalysis(a: JsonObject, ctx: AnalysisContext): AnalysisResult {
        val stem = a.reqString("stem_text").also { checkText("stem_text", it) }
        val answerType = a.reqEnum("answer_type", AnswerType.values())
        val needsClean = a.reqBool("needs_clean_image")
        val originalAnswer = a.nullableText("original_answer")
        val originalWork = a.nullableText("original_work")
        val correctAnswer = a.nullableText("correct_answer")

        val stepsArr = a.reqArray("solution_steps")
        if (stepsArr.size > MAX_STEPS) fail("too_many_steps", "solution_steps 最多 $MAX_STEPS 条")
        val steps = stepsArr.mapIndexed { i, e ->
            val s = (e as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fail("bad_type", "solution_steps[$i] 必须是字符串")
            checkText("solution_steps[$i]", s); s
        }

        val candArr = a.reqArray("knowledge_candidates")
        if (candArr.size > MAX_CANDIDATES) fail("too_many_candidates", "knowledge_candidates 最多 $MAX_CANDIDATES 个")
        val candidates = candArr.mapIndexed { i, e ->
            val s = (e as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fail("bad_type", "knowledge_candidates[$i] 必须是字符串")
            if (s !in ctx.candidateNodeIds) fail("node_not_whitelisted", "知识点 $s 不在请求白名单内")
            s
        }
        val primary = a.nullableString("primary_node_id")
        if (primary != null) {
            if (primary !in ctx.candidateNodeIds) fail("node_not_whitelisted", "主知识点 $primary 不在请求白名单内")
            if (primary !in candidates) fail("primary_not_in_candidates", "主知识点必须属于候选列表")
        }

        val errorType = a.reqEnum("error_type", ErrorType.values())
        val evidence = a.reqEnum("evidence_status", EvidenceStatus.values())
        val errorLocation = a.nullableText("error_location")
        val observed = a.nullableText("observed_error")
        val cause = a.nullableText("possible_cause")
        val action = a.nullableText("correct_action")
        val tip = a.nullableText("tip")
        if (tip != null && cp(tip) > MAX_SUMMARY_CHARS) fail("tip_too_long", "tip 超过 $MAX_SUMMARY_CHARS 个字符")

        val ss = a.reqObject("student_summary")
        fun sum(k: String): String? {
            val v = ss.nullableText(k)
            if (v != null && cp(v) > MAX_SUMMARY_CHARS) fail("student_summary_too_long", "student_summary.$k 超过 $MAX_SUMMARY_CHARS 个字符")
            return v
        }
        val summary = StudentSummary(sum("where"), sum("why"), sum("next"))

        val confEl = a["confidence"] ?: fail("missing_field", "缺少 confidence")
        val confidence: Double? = when {
            confEl is JsonNull -> null
            confEl is JsonPrimitive && !confEl.isString -> {
                val d = confEl.doubleOrNull ?: fail("confidence_type", "confidence 必须是数字或 null")
                if (confEl.content == "true" || confEl.content == "false") fail("confidence_type", "confidence 必须是数字或 null")
                if (!d.isFinite() || d < 0.0 || d > 1.0) fail("confidence_range", "confidence 必须在 0~1")
                d
            }
            else -> fail("confidence_type", "confidence 必须是数字或 null")
        }

        val warnArr = a.reqArray("warnings")
        val warnings = warnArr.mapIndexed { i, e ->
            val s = (e as? JsonPrimitive)?.takeIf { it.isString }?.content ?: fail("bad_type", "warnings[$i] 必须是字符串")
            checkText("warnings[$i]", s); s
        }

        return AnalysisResult(
            stem, answerType, needsClean, originalAnswer, originalWork, correctAnswer, steps, candidates, primary,
            errorType, evidence, errorLocation, observed, cause, action, tip, summary, confidence, warnings,
        )
    }

    private fun cp(s: String) = s.codePointCount(0, s.length)

    private fun checkText(field: String, s: String) {
        if (cp(s) > MAX_TEXT_CHARS) fail("text_too_long", "$field 超过 $MAX_TEXT_CHARS 个字符")
        if (htmlLike.containsMatchIn(s)) fail("html_content", "$field 含 HTML/脚本样内容，拒绝")
    }

    // ---- 字段读取（缺失/类型错误给出稳定 rule） ----

    private fun JsonObject.field(k: String): JsonElement = this[k] ?: fail("missing_field", "缺少字段 $k")

    private fun JsonObject.reqString(k: String): String {
        val p = field(k) as? JsonPrimitive
        if (p == null || p is JsonNull || !p.isString) fail("bad_type", "$k 必须是字符串")
        return p.content
    }

    private fun JsonObject.optString(k: String): String? {
        val e = this[k] ?: return null
        val p = e as? JsonPrimitive
        if (p == null || p is JsonNull || !p.isString) fail("bad_type", "$k 必须是字符串")
        return p.content
    }

    private fun JsonObject.reqInt(k: String): Int {
        val p = field(k) as? JsonPrimitive
        return if (p == null || p is JsonNull || p.isString) fail("bad_type", "$k 必须是整数")
        else p.intOrNull ?: fail("bad_type", "$k 必须是整数")
    }

    private fun JsonObject.reqDouble(k: String): Double {
        val p = field(k) as? JsonPrimitive
        return if (p == null || p is JsonNull || p.isString) fail("bad_type", "$k 必须是数字")
        else p.doubleOrNull ?: fail("bad_type", "$k 必须是数字")
    }

    private fun JsonObject.reqBool(k: String): Boolean {
        val p = field(k) as? JsonPrimitive
        if (p == null || p is JsonNull || p.isString) fail("bad_type", "$k 必须是布尔值")
        return when (p.content) { "true" -> true; "false" -> false; else -> fail("bad_type", "$k 必须是布尔值") }
    }

    private fun JsonObject.reqObject(k: String): JsonObject =
        field(k) as? JsonObject ?: fail("bad_type", "$k 必须是对象")

    private fun JsonObject.reqArray(k: String): JsonArray =
        field(k) as? JsonArray ?: fail("bad_type", "$k 必须是数组")

    private fun JsonObject.nullableString(k: String): String? {
        val e = field(k)
        if (e is JsonNull) return null
        val p = e as? JsonPrimitive
        if (p == null || !p.isString) fail("bad_type", "$k 必须是字符串或 null")
        return p.content
    }

    private fun JsonObject.nullableText(k: String): String? =
        nullableString(k)?.also { checkText(k, it) }

    private fun <T : Enum<T>> JsonObject.reqEnum(k: String, values: Array<T>): T {
        val s = reqString(k)
        return values.firstOrNull { it.name == s } ?: fail("bad_enum", "$k 的值 $s 非法")
    }
}
