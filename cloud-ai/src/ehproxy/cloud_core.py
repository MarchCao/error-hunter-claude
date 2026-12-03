"""Cloud transport adapter; reuses the existing verified v1 contracts."""
import asyncio,json,math,re,time
from pathlib import Path
from urllib.parse import urlparse
from . import catalog, page_contract
from dataclasses import replace
from .answer_adapter import adapt_analysis
from .arithmetic_guard import crosscheck_arithmetic
from .contract import ContractError,load_json,validate_request,validate_response
from .cloud_budget import LimitError
PROMPT_VERSION="analyze-v3.1"
PROMPT=Path(__file__).with_name("prompt-analyze-v3.txt").read_text(encoding="utf-8")
class UpstreamFailure(Exception):
    def __init__(self,stage,http_status=None):
        self.stage=stage if stage in ("fetch_failed","provider_http","response_read_failed","response_json_failed") else "unknown"
        self.http_status=http_status if type(http_status) is int and 100<=http_status<=599 else None
        super().__init__(self.stage)

def error(rid,status,code,message):
    return status,{"request_id":rid,"error":{"code":code,"message":message,"retryable":False}}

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
        if cfg.budget_tz != 'Asia/Shanghai': return False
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
    elif req.get("page_analysis"):
        data["operation"]="page_analysis"
    content = [{"type": "text", "text": json.dumps(data, ensure_ascii=False)}]
    content.extend({"type": "image_url", "image_url": {"url": "data:image/jpeg;base64," + im["base64"]}} for im in req["images"])
    payload = {"model": cfg.qwen_model, "stream": False, "max_tokens": cfg.max_output_tokens,
               "enable_thinking": False, "messages": [{"role": "system", "content": catalog.PROMPT if "catalog" in req else page_contract.PROMPT if req.get("page_analysis") else PROMPT}, {"role": "user", "content": content}]}
    if (cfg.qwen_json_mode or req.get("page_analysis")) and "catalog" not in req:
        payload["response_format"] = {"type": "json_object"}
    return payload

def read_usage(data):
    usage = data["usage"]
    values = usage["prompt_tokens"], usage["completion_tokens"]
    if any(type(v) is not int or v < 0 or v > 10_000_000 for v in values):
        raise ValueError("usage invalid")
    return values


async def process(raw,is_catalog,cfg,budget,upstream,*,is_page=False):
    rid=None
    try:
        if is_catalog and is_page: raise ContractError("bad_request_scope",400)
        req=(catalog.validate_catalog_request if is_catalog else page_contract.validate_page_request if is_page else validate_request)(load_json(raw),cfg)
        rid=req["request_id"]
    except ContractError as e:
        return error(rid,413 if e.status==413 else 400,e.rule,"请求不符合契约")
    except Exception:
        return error(rid,400,"invalid_request","请求无法读取")
    if is_page:
        cfg=replace(cfg,max_output_tokens=page_contract.MAX_OUTPUT_TOKENS)
    text_bytes=len((page_contract.PROMPT if is_page else PROMPT).encode())+len(json.dumps(req["candidate_nodes"],ensure_ascii=False).encode())+len(req["parent_note"].encode())+1024
    if is_catalog:
        text_bytes=len(catalog.PROMPT.encode())+len(json.dumps(req["catalog"],ensure_ascii=False).encode())+1024
    try:
        await budget.reserve(rid,text_bytes+max(16384,cfg.image_tokens_reserve)*len(req["images"]),cfg.max_output_tokens+16)
    except LimitError as e:
        return error(rid,e.status,e.code,"请求重复、限流或预算不足；不会自动重试")
    except Exception:
        return error(rid,503,"budget_unavailable","预算存储不可用，已阻止调用")
    tokens,model,status=None,None,"unknown"
    started=time.monotonic()
    upstream_ms=None
    stage="upstream_wait"
    try:
        data=await asyncio.wait_for(upstream(cfg,req),timeout=cfg.total_timeout_s)
        upstream_ms=round((time.monotonic()-started)*1000)
        stage="usage_parse"
        tokens=read_usage(data)
        stage="completion_parse"
        actual=data["model"]
        if not isinstance(actual,str) or not (actual==cfg.qwen_model or (actual.startswith(cfg.qwen_model+"-") and len(actual)<=100 and actual[len(cfg.qwen_model)+1:].replace("-","").isdigit())):
            raise ContractError("unexpected_model")
        model=actual
        choice=data["choices"][0]
        if choice["finish_reason"]!="stop": raise ContractError("incomplete_response")
        result=load_json(choice["message"]["content"])
        if not is_catalog and not is_page: result=adapt_analysis(result,{n['id'] for n in req['candidate_nodes']})
        envelope={"request_id":rid,"schema_version":1,"source":"real","provider":"dashscope","model":model,
            "prompt_version":PROMPT_VERSION,"usage":{"input_tokens":tokens[0],"output_tokens":tokens[1],"estimated_cost_cny":budget.cost(*tokens)/1000000},"analysis":result}
        allowed={n["id"] for n in req["candidate_nodes"]}
        if is_catalog:
            envelope["prompt_version"]=catalog.PROMPT_VERSION
            envelope.pop("analysis")
            envelope["catalog"]=catalog.validate_catalog_result(result,allowed)
            validated=envelope
        elif is_page:
            envelope["prompt_version"]=page_contract.PROMPT_VERSION
            envelope.pop("analysis")
            envelope["page"]=page_contract.validate_page_result(result,envelope,allowed)
            validated=envelope
        else:
            validated=crosscheck_arithmetic(validate_response(envelope,rid,allowed))
        status,reply="success",(200,validated)
    except TimeoutError:
        reply=error(rid,504,"upstream_timeout","分析超时，可能已产生费用；请手工录入")
    except UpstreamFailure as e:
        reply=error(rid,502,"upstream_error","供应商调用失败，可能已产生费用；不会自动重试")
        reply[1]["error"]["stage"]=e.stage
        if e.http_status is not None: reply[1]["error"]["provider_http_status"]=e.http_status
    except ContractError as e:
        status="invalid"
        reply=error(rid,422,"incomplete_response" if e.rule=="incomplete_response" else "invalid_analysis",
            "AI输出未完整结束，未采用结果" if e.rule=="incomplete_response" else "AI结果结构不符合要求，未采用结果")
        # Stable contract rule only; never include model output, image, or user text.
        if isinstance(e.rule,str) and re.fullmatch(r"[a-z_]{1,64}",e.rule):
            reply[1]["error"]["validation_rule"]=e.rule
    except Exception:
        reply=error(rid,502,"upstream_error","供应商调用失败，可能已产生费用；不会自动重试")
        reply[1]["error"]["stage"]=stage
    try:
        await budget.settle(rid,status,tokens,model)
    except Exception:
        return error(rid,503,"budget_unavailable","结算存储失败，保留预算预留")
    if reply[0]==422 and tokens is not None:
        reply[1]["usage"]={"input_tokens":tokens[0],"output_tokens":tokens[1],"estimated_cost_cny":budget.cost(*tokens)/1000000}
    # Timings are response metadata only; no logging of content or credentials.
    reply[1]["timing_ms"]={"provider":upstream_ms,"processing":round((time.monotonic()-started)*1000)}
    return reply
