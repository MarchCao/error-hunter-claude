"""Adapt only bounded, finite numeric answer scalars from the real provider.

The public contract still requires strings. Never coerce other fields, booleans,
arrays or objects. Preserve invalid values for rejection by the strict validator.
"""
import math

def normalize_answers(result):
    if not isinstance(result, dict) or result.get("answer_type") != "NUMERIC":
        return result
    out = dict(result)
    for key in ("original_answer", "correct_answer"):
        value = out.get(key)
        if type(value) is int and abs(value) <= 10**15:
            out[key] = str(value)
        elif type(value) is float and math.isfinite(value) and abs(value) <= 10**15:
            out[key] = str(value)
    return out


# These are optional display-only fields, not the evidence or answer.
# If a provider ignores the 30-codepoint UI limit, omit the field and disclose
# why; never truncate a mathematical statement or silently accept invalid types.
import re
from .contract import HTML

FIGURE_REFERENCE = re.compile(r"如[下上左左右]?图|[上下左右]图|图[中示所]|看图|读图|见图|根据[下上左左右]?图|[下上左左右]表|如表|表中|根据表格|看表|统计[图表]")

def adapt_analysis(result, allowed_ids=None):
    result = normalize_answers(result)
    if not isinstance(result, dict):
        return result
    out = dict(result)
    warnings = out.get("warnings")
    if not isinstance(warnings, list) or any(not isinstance(w, str) for w in warnings):
        return out
    warnings = list(warnings)
    def optional_short(container, key, label):
        v = container.get(key)
        if isinstance(v, str) and 30 < len(v) <= 2000 and not HTML.search(v):
            container[key] = None
            warnings.append(label + "超过30字，未采用；请家长补充")
    optional_short(out, "tip", "AI提示语")
    summary = out.get("student_summary")
    if isinstance(summary, dict):
        summary = dict(summary)
        for key in ("where", "why", "next"):
            optional_short(summary, key, "AI错点卡/" + key)
        out["student_summary"] = summary
    stem = out.get("stem_text")
    if isinstance(stem, str) and out.get("needs_clean_image") is False and FIGURE_REFERENCE.search(re.sub(r"\s+", "", stem)):
        out["needs_clean_image"] = True
        warnings.append("题干引用图表，必须核对并提供干净题图")
    # Normalize only well-typed optional provider output. The public response
    # contract stays strict; Android receives the same schema as before.
    # Do not guess confidence units or truncate a mathematical derivation.
    if allowed_ids is not None:
        steps = out.get("solution_steps")
        if isinstance(steps, list) and len(steps) > 12 and all(
                isinstance(x, str) and len(x) <= 2000 and not HTML.search(x) for x in steps):
            out["solution_steps"] = []
            warnings.append("AI解题步骤过多，未采用步骤；请核对答案")
        candidates = out.get("knowledge_candidates")
        primary = out.get("primary_node_id")
        if (isinstance(candidates, list) and
                all(isinstance(x, str) and len(x) <= 2000 and not HTML.search(x) for x in candidates)
                and "primary_node_id" in out
                and (primary is None or (isinstance(primary, str) and primary in allowed_ids))):
            kept = list(dict.fromkeys(x for x in candidates if x in allowed_ids))
            if primary is not None and primary not in kept:
                kept.insert(0, primary)
            if len(kept) > 3:
                kept = ([primary] + [x for x in kept if x != primary][:2]
                        if primary is not None else kept[:3])
            if kept != candidates:
                out["knowledge_candidates"] = kept
                warnings.append("AI辅助知识点候选已按白名单整理，请家长核对")
        confidence = out.get("confidence")
        if (type(confidence) is int or (type(confidence) is float and math.isfinite(confidence))) and not 0 <= confidence <= 1:
            out["confidence"] = None
            warnings.append("AI置信度范围异常，未采用；请人工核对")
    out["warnings"] = warnings
    return out
