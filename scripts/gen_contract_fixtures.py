#!/usr/bin/env python3
"""生成 fixtures/contract/*.json：APP 客户端（Kotlin）与代理（Python）共用的 AI 契约样例。

这些全部是「合成的契约样例」，不是真实千问输出；每个文件带 "synthetic": true。
APP 运行时绝不读取它们，它们只用于契约测试（接受/拒绝规则）。
单点故障原则：每个 reject 样例只破坏一条规则，rule 字段是稳定的规则 ID。
"""
import copy
import json
import os

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "fixtures", "contract")
RID = "11111111-1111-4111-8111-111111111111"

CANDIDATES = [
    ("M_AREA_01", "平行四边形的面积"), ("M_AREA_02", "三角形的面积"), ("M_AREA_03", "梯形的面积"),
    ("M_AREA_04", "组合图形的面积"), ("M_DEC_DIV_01", "小数除以整数"), ("M_DEC_DIV_02", "除数是小数的小数除法"),
    ("M_MUL_01", "小数乘整数"), ("M_FACTOR_01", "因数和倍数"), ("M_PROB_01", "可能性"),
]


def request(allow_mock=False):
    return {
        "request_id": RID,
        "candidate_nodes": [{"id": i, "name": n} for i, n in CANDIDATES],
        "allow_mock": allow_mock,
    }


def envelope(analysis):
    return {
        "request_id": RID, "schema_version": 1, "model": "qwen3-vl-plus", "prompt_version": "analyze-v1",
        "source": "real", "provider": "dashscope",
        "usage": {"input_tokens": 1234, "output_tokens": 456, "estimated_cost_cny": 0.0123},
        "analysis": analysis,
    }


def analysis(**kw):
    base = {
        "stem_text": "", "answer_type": "NUMERIC", "needs_clean_image": False,
        "original_answer": None, "original_work": None, "correct_answer": None, "solution_steps": [],
        "knowledge_candidates": [], "primary_node_id": None, "error_type": "UNKNOWN",
        "evidence_status": "UNKNOWN", "error_location": None, "observed_error": None, "possible_cause": None,
        "correct_action": None, "tip": None,
        "student_summary": {"where": None, "why": None, "next": None},
        "confidence": None, "warnings": [],
    }
    base.update(kw)
    return base


# 三道原创合成题（设计书 §12 Q01）。数学已人工核算：
# Q1: 96-8=88；Q2: 3.6÷0.4=9；Q3: 6×4÷2=12 dm² = 0.12 m²
Q1 = analysis(
    stem_text="长12m、宽8m的长方形草坪中间有一条1m宽的小路，小路与宽平行并贯穿草坪。草坪（不含小路）的面积是多少平方米？",
    answer_type="NUMERIC", needs_clean_image=True,
    original_answer="96平方米", original_work="12×8=96（平方米）", correct_answer="88平方米",
    solution_steps=["草坪和小路合起来是长方形：12×8=96（平方米）", "小路与宽平行，长8米、宽1米：1×8=8（平方米）", "草坪面积：96−8=88（平方米）"],
    knowledge_candidates=["M_AREA_04"], primary_node_id="M_AREA_04", error_type="PROCEDURE",
    evidence_status="OBSERVED", error_location="第一步直接用12×8", observed_error="没有减去小路的面积",
    possible_cause="可能没注意到题目中有一条小路", correct_action="先算小路的面积，再从总面积里减去",
    tip="先看图里有没有要扣掉的部分",
    student_summary={"where": "只算了整块长方形的面积", "why": "可能没看到中间的小路", "next": "先算小路，再用总面积减去"},
    confidence=0.86, warnings=["几何题：请核对干净题图"],
)
Q2 = analysis(
    stem_text="计算：3.6 ÷ 0.4", answer_type="NUMERIC", needs_clean_image=False,
    original_answer="0.9", original_work="3.6 ÷ 4 = 0.9", correct_answer="9",
    solution_steps=["被除数和除数同时乘10", "36 ÷ 4 = 9"],
    knowledge_candidates=["M_DEC_DIV_02"], primary_node_id="M_DEC_DIV_02", error_type="RULE",
    evidence_status="OBSERVED", error_location="除数变为4的步骤", observed_error="被除数仍为3.6，未同步扩大10倍",
    possible_cause="可能未正确运用商不变规律", correct_action="两个数同时扩大10倍，再计算",
    tip="除数变整数，被除数同步走",
    student_summary={"where": "只移动了除数的小数点", "why": "可能忘了商不变规律", "next": "两个数同时扩大10倍"},
    confidence=0.87, warnings=[],
)
Q3 = analysis(
    stem_text="一个三角形的底是6dm，高是4dm。它的面积是多少平方米？", answer_type="NUMERIC", needs_clean_image=False,
    original_answer="12dm²=1.2m²", original_work="6×4÷2=12（dm²），12dm²=1.2m²", correct_answer="0.12平方米",
    solution_steps=["6×4÷2=12（dm²）", "1m²=100dm²，所以12dm²=12÷100=0.12（m²）"],
    knowledge_candidates=["M_AREA_02"], primary_node_id="M_AREA_02", error_type="UNIT",
    evidence_status="OBSERVED", error_location="平方分米换成平方米的一步", observed_error="把12dm²换成了1.2m²",
    possible_cause="可能把1平方米当成10平方分米", correct_action="记住平方米和平方分米之间的进率是100",
    tip="面积单位的进率是100",
    student_summary={"where": "面积算对了，单位换算错了", "why": "可能把进率当成了10", "next": "平方米换平方分米用100"},
    confidence=0.9, warnings=[],
)

files = []


def emit(name, desc, req, resp, expect, rule, raw=None):
    doc = {"synthetic": True, "description": desc, "request": req, "expect": expect, "rule": rule}
    if raw is not None:
        doc["response_raw"] = raw
    else:
        doc["response"] = resp
    with open(os.path.join(OUT, name + ".json"), "w", encoding="utf-8") as f:
        json.dump(doc, f, ensure_ascii=False, indent=1)
        f.write("\n")
    files.append(name + ".json")


def mutated(base_analysis, fn_env=None, fn_an=None):
    e = envelope(copy.deepcopy(base_analysis))
    if fn_an:
        fn_an(e["analysis"])
    if fn_env:
        fn_env(e)
    return e


os.makedirs(OUT, exist_ok=True)
for f in os.listdir(OUT):
    if f.endswith(".json"):
        os.remove(os.path.join(OUT, f))

# ---------- accept ----------
emit("accept_q1_lawn_geometry", "合成 Q1：草坪小路（M_AREA_04），几何题需干净图", request(), envelope(Q1), "accept", "ok")
emit("accept_q2_decimal_division", "合成 Q2：3.6÷0.4（M_DEC_DIV_02）", request(), envelope(Q2), "accept", "ok")
emit("accept_q3_triangle_unit", "合成 Q3：三角形面积单位换算（M_AREA_02）", request(), envelope(Q3), "accept", "ok")
emit("accept_all_nullable_null", "所有可空字段为 null，stem_text 为空串（需重拍）", request(),
     envelope(analysis()), "accept", "nullable_all_null")
emit("accept_confidence_zero", "confidence 恰为 0", request(), mutated(Q2, fn_an=lambda a: a.update(confidence=0)), "accept", "confidence_boundary")
emit("accept_confidence_one", "confidence 恰为 1", request(), mutated(Q2, fn_an=lambda a: a.update(confidence=1)), "accept", "confidence_boundary")
s30 = "一二三四五六七八九十一二三四五六七八九十一二三四五六七八九十"
assert len(s30) == 30
emit("accept_summary_exactly_30", "student_summary 与 tip 恰为 30 个字符", request(),
     mutated(Q2, fn_an=lambda a: a.update(tip=s30, student_summary={"where": s30, "why": s30, "next": s30})), "accept", "length_boundary")
astral = "𠀀" * 30  # 30 个码点（每个占 2 个 UTF-16 单元）
emit("accept_summary_30_astral_codepoints", "30 个增补平面汉字：按 Unicode 码点计数应通过", request(),
     mutated(Q2, fn_an=lambda a: a.update(tip=astral)), "accept", "codepoint_count")
emit("accept_math_less_than_not_html", "题干含 x<y 数学符号不应被当作 HTML", request(),
     mutated(Q2, fn_an=lambda a: a.update(stem_text="当 x<y 且 y>3 时，比较 x 与 3")), "accept", "math_lt_ok")
emit("accept_unknown_extra_field_ignored", "analysis 中多出未知字段：忽略（前向兼容）", request(),
     mutated(Q2, fn_an=lambda a: a.update(extra_note="ignored")), "accept", "extra_field_ignored")
emit("accept_no_candidates_no_primary", "没有合适节点：candidates 空、primary 为 null，由家长手选", request(),
     mutated(Q2, fn_an=lambda a: a.update(knowledge_candidates=[], primary_node_id=None)), "accept", "no_node")
emit("accept_mock_only_when_debug_allows", "仅当 debug/test 配置 allow_mock 时接受 mock 来源", request(allow_mock=True),
     mutated(Q2, fn_env=lambda e: e.update(source="mock", provider="mock")), "accept", "mock_allowed_in_debug")

emit("accept_auxiliary_degraded", "合成 Q2：供应商辅助字段降级后，公共响应仍满足严格契约", request(),
     mutated(Q2, fn_an=lambda a: a.update(solution_steps=[], confidence=None, warnings=a["warnings"]+["AI解题步骤过多，未采用步骤；请核对答案","AI置信度范围异常，未采用；请人工核对"])), "accept", "auxiliary_degraded")

# ---------- reject（每个只破坏一条规则） ----------
R = []


def rej(name, desc, rule, fn_env=None, fn_an=None, base=Q2, req=None):
    emit("reject_" + name, desc, req or request(), mutated(base, fn_env, fn_an), "reject", rule)


rej("missing_stem_text", "缺少 stem_text", "missing_field", fn_an=lambda a: a.pop("stem_text"))
rej("missing_usage", "缺少 usage", "missing_field", fn_env=lambda e: e.pop("usage"))
rej("missing_confidence", "缺少 confidence（必须显式为 null）", "missing_field", fn_an=lambda a: a.pop("confidence"))
rej("bad_answer_type", "answer_type 非法", "bad_enum", fn_an=lambda a: a.update(answer_type="NUMBER"))
rej("bad_error_type", "error_type 非法", "bad_enum", fn_an=lambda a: a.update(error_type="MISTAKE"))
rej("bad_evidence_status", "evidence_status 非法", "bad_enum", fn_an=lambda a: a.update(evidence_status="SURE"))
rej("node_not_whitelisted", "候选节点不在请求白名单", "node_not_whitelisted",
    fn_an=lambda a: a.update(knowledge_candidates=["M_UNKNOWN_99"], primary_node_id=None))
rej("primary_not_whitelisted", "主节点不在请求白名单", "node_not_whitelisted",
    fn_an=lambda a: a.update(knowledge_candidates=["M_AREA_04"], primary_node_id="M_FRAC_MEANING"))
rej("primary_not_in_candidates", "主节点不属于候选列表", "primary_not_in_candidates",
    fn_an=lambda a: a.update(knowledge_candidates=["M_AREA_04"], primary_node_id="M_AREA_02"))
rej("too_many_candidates", "候选超过 3 个", "too_many_candidates",
    fn_an=lambda a: a.update(knowledge_candidates=["M_AREA_01", "M_AREA_02", "M_AREA_03", "M_AREA_04"], primary_node_id="M_AREA_01"))
rej("confidence_above_one", "confidence=1.5", "confidence_range", fn_an=lambda a: a.update(confidence=1.5))
rej("confidence_negative", "confidence=-0.1", "confidence_range", fn_an=lambda a: a.update(confidence=-0.1))
rej("confidence_string", "confidence 是字符串", "confidence_type", fn_an=lambda a: a.update(confidence="0.9"))
rej("student_summary_31", "student_summary.where 31 个字符", "student_summary_too_long",
    fn_an=lambda a: a["student_summary"].update(where=s30 + "一"))
rej("tip_31", "tip 31 个字符", "tip_too_long", fn_an=lambda a: a.update(tip=s30 + "一"))
rej("too_many_steps", "solution_steps 13 条", "too_many_steps", fn_an=lambda a: a.update(solution_steps=["步骤"] * 13))
rej("mock_source", "mock 来源在正式配置下必须拒绝", "mock_source", fn_env=lambda e: e.update(source="mock", provider="mock"))
rej("unknown_source", "未知来源 cloud", "unknown_source", fn_env=lambda e: e.update(source="cloud"))
rej("provider_missing", "缺少 provider", "provider_missing", fn_env=lambda e: e.pop("provider"))
rej("provider_unknown", "provider 不是 dashscope", "provider_unknown", fn_env=lambda e: e.update(provider="openai"))
rej("request_id_mismatch", "request_id 与本次请求不一致（串题防护）", "request_id_mismatch",
    fn_env=lambda e: e.update(request_id="22222222-2222-4222-8222-222222222222"))
rej("schema_version_2", "schema_version=2", "schema_version", fn_env=lambda e: e.update(schema_version=2))
rej("empty_analysis", "analysis 为空对象不得冒充成功", "empty_analysis", fn_env=lambda e: e.update(analysis={}))
rej("html_script", "possible_cause 含 <script>", "html_content",
    fn_an=lambda a: a.update(possible_cause="<script>alert(1)</script>"))
rej("stem_text_number", "stem_text 不是字符串", "bad_type", fn_an=lambda a: a.update(stem_text=123))
rej("needs_clean_image_string", "needs_clean_image 是字符串", "bad_type", fn_an=lambda a: a.update(needs_clean_image="false"))
rej("warnings_not_strings", "warnings 含非字符串", "bad_type", fn_an=lambda a: a.update(warnings=[1]))
rej("stem_text_too_long", "stem_text 2001 个字符", "text_too_long", fn_an=lambda a: a.update(stem_text="题" * 2001))
emit("reject_not_json", "响应不是 JSON 对象", request(), None, "reject", "not_json", raw="<html>502 Bad Gateway</html>")

with open(os.path.join(OUT, "index.json"), "w", encoding="utf-8") as f:
    json.dump({"synthetic": True, "note": "合成契约样例，非真实模型输出；仅用于契约测试。", "files": sorted(files)},
              f, ensure_ascii=False, indent=1)
    f.write("\n")
acc = sum(1 for n in files if n.startswith("accept_"))
print(f"生成 {len(files)} 个 fixtures：accept={acc} reject={len(files) - acc}")
