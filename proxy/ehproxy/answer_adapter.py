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
