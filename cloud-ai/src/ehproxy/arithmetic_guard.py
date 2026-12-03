"""Conservative exact arithmetic cross-check; does not verify OCR or infer intent."""
import re
from fractions import Fraction

_TRANSLATE = str.maketrans("０１２３４５６７８９．＋－×÷（）＝？−", "0123456789.+-*/()=?-")
_NUMBER = r"(?:[0-9]{1,12}(?:\.[0-9]{1,12})?|\.[0-9]{1,12})"
_TOKEN = re.compile(_NUMBER + r"|[+*/()\-]")
_ANSWER = re.compile(r"[+-]?" + _NUMBER)

def _exact(stem):
    if not isinstance(stem, str) or len(stem) > 128:
        return None
    s = stem.translate(_TRANSLATE).strip()
    s = re.sub(r"\s*(?:=\s*\?|=|\?)$", "", s).strip()
    # No merging of digit groups, units, words, equations, or multiple questions.
    tokens = []
    i = 0
    while i < len(s):
        if s[i] in " \t":
            i += 1
            continue
        match = _TOKEN.match(s, i)
        if not match:
            return None
        tokens.append(match.group())
        i = match.end()
    if not tokens or len(tokens) > 40:
        return None
    pos, ops = 0, 0

    def bounded(x):
        if x.numerator.bit_length() > 256 or x.denominator.bit_length() > 256:
            raise ValueError("arithmetic bound")
        return x

    def atom(depth):
        nonlocal pos
        if depth > 10 or pos >= len(tokens):
            raise ValueError("bad expression")
        t = tokens[pos]
        pos += 1
        if t in ("+", "-"):
            v = atom(depth + 1)
            return v if t == "+" else -v
        if t == "(":
            v = expr(depth + 1)
            if pos >= len(tokens) or tokens[pos] != ")":
                raise ValueError("unclosed")
            pos += 1
            return v
        if not re.fullmatch(_NUMBER, t):
            raise ValueError("bad atom")
        return Fraction(t)

    def term(depth):
        nonlocal pos, ops
        v = atom(depth)
        while pos < len(tokens) and tokens[pos] in ("*", "/"):
            op = tokens[pos]
            pos += 1
            w = atom(depth)
            ops += 1
            v = bounded(v * w if op == "*" else v / w)
        return v

    def expr(depth):
        nonlocal pos, ops
        v = term(depth)
        while pos < len(tokens) and tokens[pos] in ("+", "-"):
            op = tokens[pos]
            pos += 1
            w = term(depth)
            ops += 1
            v = bounded(v + w if op == "+" else v - w)
        return v

    try:
        v = expr(0)
        if pos != len(tokens) or not ops:
            return None
        # Skip recurring decimals (possible rounding or fraction-answer intent).
        d = v.denominator
        while d % 2 == 0: d //= 2
        while d % 5 == 0: d //= 5
        return v if d == 1 else None
    except (ValueError, ZeroDivisionError, OverflowError):
        return None

def crosscheck_arithmetic(envelope):
    # Call only AFTER strict response validation. Never normalize illegal core data.
    a = envelope["analysis"]
    answer = a["correct_answer"]
    if a["answer_type"] != "NUMERIC" or a["needs_clean_image"] or not isinstance(answer, str):
        return envelope
    normalized = answer.translate(_TRANSLATE).strip()
    if len(normalized) > 26 or not _ANSWER.fullmatch(normalized):
        return envelope
    expected = _exact(a["stem_text"])
    if expected is None or Fraction(normalized) == expected:
        return envelope
    # OCR could itself be wrong. Do not substitute a calculated answer or retain
    # dependent advice as facts; leave the original evidence and node suggestion.
    checked = dict(a)
    for field in ("correct_answer", "error_location", "observed_error", "possible_cause", "correct_action", "tip"):
        checked[field] = None
    checked.update(solution_steps=[], student_summary={"where":None,"why":None,"next":None},
                   confidence=None, error_type="UNKNOWN", evidence_status="UNKNOWN")
    checked["warnings"] = list(a["warnings"]) + ["程序验算与AI答案不一致；未采用答案及相关错因建议，请核对原题后手工填写"]
    return dict(envelope, analysis=checked)
