"""Authenticated real-only DashScope proxy. No automatic retries or mock fallback."""
import asyncio
import hmac
import json
import math
import os
from pathlib import Path
import re
from urllib.parse import urlparse
from zoneinfo import ZoneInfo
import httpx
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse
from .budget import Budget, LimitError
from . import catalog
from .answer_adapter import adapt_analysis
from .arithmetic_guard import crosscheck_arithmetic
from .config import Config
from .contract import ContractError, load_json, validate_request, validate_response

PROMPT_VERSION = "analyze-v3"
PROMPT = Path(__file__).with_name("prompt-analyze-v3.txt").read_text(encoding="utf-8")

def error(rid, status, code, message, retryable=False):
    return JSONResponse({"request_id": rid, "error": {"code": code, "message": message, "retryable": retryable}}, status_code=status)

def valid_config(cfg):
    if cfg.problems() or cfg.mock_mode or not cfg.pricing_confirmed or not cfg.real_analysis_enabled:
        return False
    try:
        u = urlparse(cfg.qwen_base_url)
        host = u.hostname or ""
        if u.scheme != "https" or u.username or u.password or u.query or u.fragment:
            return False
        if not (host.endswith(".maas.aliyuncs.com") or re.fullmatch(r"dashscope(?:-[a-z0-9-]+)?[.]aliyuncs[.]com", host)):
            return False
        if u.path.rstrip("/") != "/compatible-mode/v1":
            return False
        ZoneInfo(cfg.budget_tz)
        values = [cfg.monthly_budget_cny, cfg.input_price_cny_per_mtok, cfg.output_price_cny_per_mtok,
                  cfg.connect_timeout_s, cfg.total_timeout_s, cfg.max_output_tokens, cfg.image_tokens_reserve]
        if cfg.daily_budget_cny is not None:
            values.append(cfg.daily_budget_cny)
        return all(math.isfinite(v) and v > 0 for v in values) and cfg.max_output_tokens <= 8192 and cfg.total_timeout_s <= 180 and 0 < cfg.max_image_bytes <= 5 * 1024 * 1024 and 0 < cfg.max_body_bytes <= 16 * 1024 * 1024
    except (ValueError, TypeError, KeyError):
        return False

def make_payload(cfg, req):
    data = {"knowledge_tree_version": req["knowledge_tree_version"], "candidate_nodes": req["candidate_nodes"],
            "parent_note": req["parent_note"], "roles": [im["role"] for im in req["images"]]}
    if "catalog" in req:
        data = req["catalog"]
    content = [{"type": "text", "text": json.dumps(data, ensure_ascii=False)}]
    content.extend({"type": "image_url", "image_url": {"url": "data:image/jpeg;base64," + im["base64"]}} for im in req["images"])
    payload = {"model": cfg.qwen_model, "stream": False, "max_tokens": cfg.max_output_tokens,
               "enable_thinking": False, "messages": [{"role": "system", "content": catalog.PROMPT if "catalog" in req else PROMPT}, {"role": "user", "content": content}]}
    if cfg.qwen_json_mode:
        payload["response_format"] = {"type": "json_object"}
    return payload

async def dashscope(cfg, req):
    url = cfg.qwen_base_url.rstrip("/") + "/chat/completions"
    async with httpx.AsyncClient(timeout=httpx.Timeout(cfg.total_timeout_s, connect=cfg.connect_timeout_s),
                                 follow_redirects=False, trust_env=False) as client:
        async with client.stream("POST", url, headers={"Authorization": "Bearer " + cfg.dashscope_api_key},
                                 json=make_payload(cfg, req)) as response:
            response.raise_for_status()
            body = bytearray()
            async for chunk in response.aiter_bytes():
                body.extend(chunk)
                if len(body) > 512 * 1024:
                    raise ValueError("upstream response too large")
    return load_json(bytes(body))

def read_usage(data):
    usage = data["usage"]
    values = usage["prompt_tokens"], usage["completion_tokens"]
    if any(type(v) is not int or v < 0 or v > 10_000_000 for v in values):
        raise ValueError("usage invalid")
    return values

def create_app(cfg=None, upstream=None):
    cfg = cfg or Config.from_env(os.environ)
    upstream = upstream or dashscope
    budget = Budget(cfg)
    app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)

    @app.get("/health")
    async def health():
        return {"status": "ready" if valid_config(cfg) else "not_configured", "key_configured": cfg.key_configured,
                "model": cfg.qwen_model, "mock_mode": cfg.mock_mode, "real_analysis_enabled": cfg.real_analysis_enabled,
                "pricing_confirmed": cfg.pricing_confirmed, "upstream_verified": False}

    @app.post("/v1/analyze")
    @app.post("/v1/analyze-textbook-catalog")
    async def analyze(request: Request):
        is_catalog = request.url.path == "/v1/analyze-textbook-catalog"
        rid = None
        auth = request.headers.get("authorization", "")
        if not cfg.token_configured or not hmac.compare_digest(auth.encode(), ("Bearer " + cfg.app_access_token).encode()):
            return error(rid, 401, "unauthorized", "认证失败")
        if not valid_config(cfg):
            return error(rid, 503, "server_misconfigured", "真实AI尚未配置或启用")
        if request.headers.get("content-type", "").split(";")[0].strip().lower() != "application/json":
            return error(rid, 400, "invalid_content_type", "需要JSON")
        try:
            buf = bytearray()
            async for chunk in request.stream():
                buf.extend(chunk)
                if len(buf) > cfg.max_body_bytes:
                    return error(rid, 413, "body_too_large", "请求过大")
            req = await asyncio.to_thread(lambda: (catalog.validate_catalog_request if is_catalog else validate_request)(load_json(bytes(buf)), cfg))
            rid = req["request_id"]
        except ContractError as e:
            return error(rid, 413 if e.status == 413 else 400, e.rule, "请求不符合契约")
        except Exception:
            return error(rid, 400, "invalid_request", "请求无法读取")
        # Conservative text-byte upper estimate + configured visual reserve per image; not a provider hard cap.
        text_bytes = len(PROMPT.encode()) + len(json.dumps(req["candidate_nodes"], ensure_ascii=False).encode()) + len(req["parent_note"].encode()) + 1024
        if is_catalog:
            text_bytes = len(catalog.PROMPT.encode()) + len(json.dumps(req["catalog"], ensure_ascii=False).encode()) + 1024
        reserve_input = text_bytes + max(16384, cfg.image_tokens_reserve) * len(req["images"])
        try:
            await asyncio.to_thread(budget.reserve, rid, reserve_input, cfg.max_output_tokens + 16)
        except LimitError as e:
            return error(rid, e.status, e.code, "请求重复、限流或预算不足；不会自动重试")
        except Exception:
            return error(rid, 503, "budget_unavailable", "预算存储不可用，已阻止调用")
        tokens = None
        model = None
        status = "unknown"
        try:
            data = await asyncio.wait_for(upstream(cfg, req), timeout=cfg.total_timeout_s)
            tokens = read_usage(data)
            actual_model = data["model"]
            if not isinstance(actual_model, str) or not (actual_model == cfg.qwen_model or
                    (actual_model.startswith(cfg.qwen_model + "-") and len(actual_model) <= 100 and actual_model[len(cfg.qwen_model)+1:].replace("-", "").isdigit())):
                raise ContractError("unexpected_model")
            model = actual_model
            choice = data["choices"][0]
            if choice["finish_reason"] != "stop":
                raise ContractError("incomplete_response")
            result = load_json(choice["message"]["content"])
            if not is_catalog:
                result = adapt_analysis(result, {n['id'] for n in req['candidate_nodes']})
            envelope = {"request_id": rid, "schema_version": 1, "source": "real", "provider": "dashscope",
                        "model": model, "prompt_version": PROMPT_VERSION, "usage": {
                            "input_tokens": tokens[0], "output_tokens": tokens[1],
                            "estimated_cost_cny": budget.cost(*tokens)/1_000_000}, "analysis": result}
            allowed = {n["id"] for n in req["candidate_nodes"]}
            if is_catalog:
                envelope["prompt_version"] = catalog.PROMPT_VERSION
                envelope.pop("analysis")
                envelope["catalog"] = catalog.validate_catalog_result(result, allowed)
                validated = envelope
            else:
                validated = crosscheck_arithmetic(validate_response(envelope, rid, allowed))
            status = "success"
            reply = JSONResponse(validated)
        except (TimeoutError, httpx.TimeoutException):
            reply = error(rid, 504, "upstream_timeout", "分析超时，可能已产生费用；请手工录入")
        except ContractError:
            status = "invalid"
            reply = error(rid, 422, "invalid_analysis", "AI结果结构不符合要求，未采用结果")
        except Exception:
            reply = error(rid, 502, "upstream_error", "供应商调用失败，可能已产生费用；不会自动重试")
        try:
            await asyncio.to_thread(budget.settle, rid, status, tokens, model)
        except Exception:
            return error(rid, 503, "budget_unavailable", "结算存储失败，保留预算预留")
        return reply

    return app

app = create_app()
