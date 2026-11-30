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

def adapt_analysis(result):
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
    out["warnings"] = warnings
    return out
