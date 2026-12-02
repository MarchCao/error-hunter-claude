"""Strict request and response validation. Never log supplied values."""
import base64
import binascii
import io
import json
import math
import re
import uuid
from PIL import Image

HTML = re.compile(r"(?i)<\s*/?\s*(script|style|iframe|object|embed|img|svg|link|meta|a|form|input|button|html|body|div|span|p|br|b|i|u|table)\b|javascript:")
ANSWER_TYPES = set("NUMERIC EXPRESSION TEXT MULTI_PART DRAWING UNKNOWN".split())
ERROR_TYPES = set("CONCEPT CALCULATION READING PROCEDURE UNIT RULE OTHER UNKNOWN".split())
EVIDENCE = {"OBSERVED", "INFERRED", "UNKNOWN"}
NULLABLE = ("original_answer", "original_work", "correct_answer", "error_location", "observed_error",
            "possible_cause", "correct_action", "tip", "primary_node_id")

class ContractError(ValueError):
    def __init__(self, rule, status=422):
        super().__init__(rule)
        self.rule, self.status = rule, status

def fail(rule, status=422):
    raise ContractError(rule, status)

def unique_object(pairs):
    result = {}
    for k, v in pairs:
        if k in result:
            fail("duplicate_json_key")
        result[k] = v
    return result

def load_json(raw):
    try:
        return json.loads(raw, object_pairs_hook=unique_object, parse_constant=lambda _: fail("not_json"))
    except (ValueError, UnicodeError, RecursionError) as e:
        if isinstance(e, ContractError):
            raise
        fail("not_json")

def field(o, k):
    if not isinstance(o, dict):
        fail("bad_type")
    if k not in o:
        fail("missing_field")
    return o[k]

def string(v, limit=2000, nullable=False):
    if v is None and nullable:
        return v
    if not isinstance(v, str):
        fail("bad_type")
    if len(v) > limit:
        fail("text_too_long")
    if HTML.search(v):
        fail("html_content")
    return v

def integer(v):
    if type(v) is not int:
        fail("bad_type")
    return v

def number(v):
    if type(v) not in (int, float) or not math.isfinite(v):
        fail("bad_type")
    return v

def array(v):
    if not isinstance(v, list):
        fail("bad_type")
    return v

def validate_request(o, cfg):
    try:
        rid = string(field(o, "request_id"), 36)
        if str(uuid.UUID(rid)) != rid:
            fail("invalid_request_id")
        if integer(field(o, "schema_version")) != 1 or field(o, "subject") != "math" or integer(field(o, "grade")) != 5:
            fail("bad_request_scope")
        version = string(field(o, "knowledge_tree_version"), 80)
        if not version.strip():
            fail("missing_field")
        note = string(field(o, "parent_note"), cfg.max_note_chars)
        candidates = array(field(o, "candidate_nodes"))
        if len(candidates) > cfg.max_candidates:
            fail("too_many_candidates")
        nodes, seen = [], set()
        for n in candidates:
            key = string(field(n, "id"), 100)
            name = string(field(n, "name"), 150)
            if not key or not name or key in seen:
                fail("invalid_candidate")
            seen.add(key)
            nodes.append({"id": key, "name": name})
        images = array(field(o, "images"))
        if not 1 <= len(images) <= 2:
            fail("invalid_image_count")
        total, clean_images = 0, []
        for i, image in enumerate(images):
            role = field(image, "role")
            if role != ("original" if i == 0 else "work") or field(image, "mime") != "image/jpeg":
                fail("invalid_image_role_or_mime")
            encoded = field(image, "base64")
            if not isinstance(encoded, str):
                fail("bad_type")
            if len(encoded) > 4 * ((cfg.max_image_bytes + 2) // 3):
                fail("image_too_large", 413)
            try:
                data = base64.b64decode(encoded, validate=True)
            except (binascii.Error, ValueError):
                fail("invalid_base64")
            if not data or len(data) > cfg.max_image_bytes:
                fail("image_too_large", 413)
            total += len(data)
            if total > cfg.max_total_image_bytes:
                fail("image_too_large", 413)
            try:
                with Image.open(io.BytesIO(data)) as im:
                    if im.format != "JPEG" or max(im.size) > 2048 or min(im.size) < 1:
                        fail("invalid_image_dimensions")
                    if im.getexif():
                        fail("image_metadata_present")
                    im.verify()
                with Image.open(io.BytesIO(data)) as im:
                    im.load()
            except ContractError:
                raise
            except Exception:
                fail("invalid_image")
            clean_images.append({"role": role, "mime": "image/jpeg", "base64": encoded})
        return {"request_id": rid, "schema_version": 1, "subject": "math", "grade": 5,
                "knowledge_tree_version": version, "candidate_nodes": nodes, "images": clean_images, "parent_note": note}
    except ContractError as e:
        raise ContractError(e.rule, 413 if e.status == 413 else 400) from None
    except (ValueError, TypeError, KeyError):
        fail("invalid_request", 400)

def validate_response(o, request_id, allowed_ids, allow_mock=False):
    if integer(field(o, "schema_version")) != 1:
        fail("schema_version")
    if string(field(o, "request_id")) != request_id:
        fail("request_id_mismatch")
    source = string(field(o, "source"))
    if source == "mock":
        if not allow_mock:
            fail("mock_source")
    elif source != "real":
        fail("unknown_source")
    if "provider" not in o:
        fail("provider_missing")
    provider = string(o["provider"])
    if provider != ("dashscope" if source == "real" else "mock"):
        fail("provider_unknown")
    for k in ("model", "prompt_version"):
        if not string(field(o, k)).strip():
            fail("missing_field")
    usage = field(o, "usage")
    if min(integer(field(usage, "input_tokens")), integer(field(usage, "output_tokens")),
           number(field(usage, "estimated_cost_cny"))) < 0:
        fail("bad_type")
    a = field(o, "analysis")
    if a == {}:
        fail("empty_analysis")
    result = {"stem_text": string(field(a, "stem_text"))}
    for k, values in (("answer_type", ANSWER_TYPES), ("error_type", ERROR_TYPES), ("evidence_status", EVIDENCE)):
        value = string(field(a, k))
        if value not in values:
            fail("bad_enum")
        result[k] = value
    needs = field(a, "needs_clean_image")
    if type(needs) is not bool:
        fail("bad_type")
    result["needs_clean_image"] = needs
    for k in NULLABLE:
        result[k] = string(field(a, k), nullable=True)
    if result["tip"] is not None and len(result["tip"]) > 30:
        fail("tip_too_long")
    steps = array(field(a, "solution_steps"))
    if len(steps) > 12:
        fail("too_many_steps")
    result["solution_steps"] = [string(x) for x in steps]
    cand = array(field(a, "knowledge_candidates"))
    if len(cand) > 3:
        fail("too_many_candidates")
    cand = [string(x) for x in cand]
    if any(x not in allowed_ids for x in cand):
        fail("node_not_whitelisted")
    primary = result["primary_node_id"]
    if primary is not None:
        if primary not in allowed_ids:
            fail("node_not_whitelisted")
        if primary not in cand:
            fail("primary_not_in_candidates")
    result["knowledge_candidates"] = cand
    ss = field(a, "student_summary")
    result["student_summary"] = {k: string(field(ss, k), nullable=True) for k in ("where", "why", "next")}
    if any(v is not None and len(v) > 30 for v in result["student_summary"].values()):
        fail("student_summary_too_long")
    confidence = field(a, "confidence")
    if confidence is not None:
        if type(confidence) not in (int, float) or not math.isfinite(confidence):
            fail("confidence_type")
        if not 0 <= confidence <= 1:
            fail("confidence_range")
    result["confidence"] = confidence
    result["warnings"] = [string(x) for x in array(field(a, "warnings"))]
    # Explicit whitelist prevents unknown vendor fields from leaving this boundary.
    return {k: o[k] for k in ("request_id", "schema_version", "model", "prompt_version", "source", "provider", "usage")} | {"analysis": result}
