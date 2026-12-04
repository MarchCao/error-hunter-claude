"""Dedicated Cloudflare Python Worker; no shared token, no request logging."""
import hmac,json,re
from urllib.parse import urlsplit
from workers import WorkerEntrypoint,DurableObject,Response,fetch
from ehproxy.config import Config
from ehproxy.cloud_core import valid_config,make_payload,process,error,UpstreamFailure
from ehproxy.cloud_budget import Budget
from ehproxy.device_access import DeviceRegistry, device_id, token_from_header
from ehproxy.contract import load_json,ContractError
PAGE_ROUTE="/v1/analyze-page"
ROUTES={"/v1/analyze","/v1/analyze-textbook-catalog",PAGE_ROUTE}
DEVICE_ROUTES={"/v1/device/request","/v1/device/status","/v1/device/approve","/v1/device/revoke"}
HEADERS={"Cache-Control":"no-store","X-Content-Type-Options":"nosniff"}
UPSTREAM="https://dashscope.aliyuncs.com/compatible-mode/v1"
def setting(env,name):
    try:
        v=getattr(env,name)
        return v if isinstance(v,str) else ""
    except (AttributeError,KeyError): return ""
def config(env):
    return Config.from_env({"DASHSCOPE_API_KEY":setting(env,"DASHSCOPE_API_KEY"),
        "APP_ACCESS_TOKEN":setting(env,"APP_ACCESS_TOKEN"),"QWEN_BASE_URL":UPSTREAM,"QWEN_MODEL":"qwen3-vl-plus","QWEN_JSON_MODE":"true",
        "MONTHLY_BUDGET_CNY":"10","DAILY_BUDGET_CNY":"2","INPUT_PRICE_CNY_PER_MTOK":"3","OUTPUT_PRICE_CNY_PER_MTOK":"30",
        "PRICING_CONFIRMED":setting(env,"PRICING_CONFIRMED"),"REAL_ANALYSIS_ENABLED":setting(env,"REAL_ANALYSIS_ENABLED"),
        "MAX_BODY_BYTES":str(8*1024*1024),"MAX_IMAGE_BYTES":str(3*1024*1024),"MAX_TOTAL_IMAGE_BYTES":str(5*1024*1024)})
def page_enabled(env): return setting(env,"PAGE_ANALYSIS_ENABLED").strip().lower()=="true"
def ready(c): return bool(re.fullmatch(r"[a-fA-F0-9]{64}",c.app_access_token)) and valid_config(c)
def auth(req,c):
    return bool(re.fullmatch(r"[a-fA-F0-9]{64}",c.app_access_token)) and hmac.compare_digest(header(req,"authorization").encode(),("Bearer "+c.app_access_token).encode())
def respond(status,data):
    return Response(json.dumps(data,ensure_ascii=False),status=status,headers={**HEADERS,"Content-Type":"application/json; charset=utf-8"})
def raw_http(obj):
    return getattr(obj,"js_object",obj)
def header(req,name,default=""):
    value=req.headers.get(name)
    return str(value) if value is not None else default
def err(status,code,msg): return respond(*error(None,status,code,msg))
def route(req):
    u=urlsplit(req.url)
    return "" if u.query or u.fragment else u.path
async def limited_body(stream,limit):
    if stream is None: return b""
    reader=stream.getReader()
    buf=bytearray()
    try:
        while True:
            item=await reader.read()
            if item.done: break
            if len(buf)+int(item.value.byteLength)>limit:
                await reader.cancel()
                raise ContractError("body_too_large",413)
            value=item.value
            buf.extend(value.to_bytes() if hasattr(value,"to_bytes") else bytes(value.to_py()))
        return bytes(buf)
    finally: reader.releaseLock()
async def upstream(cfg,req):
    # redirect="error" requires a compatibility flag on this compatibility date.
    # manual never follows redirects; reject every non-200 without forwarding credentials.
    try:
        r=await fetch(UPSTREAM+"/chat/completions",method="POST",redirect="manual",
            headers={"Authorization":"Bearer "+cfg.dashscope_api_key.strip(),"Content-Type":"application/json","Cache-Control":"no-store"},
            body=json.dumps(make_payload(cfg,req),ensure_ascii=False))
    except Exception:
        raise UpstreamFailure("fetch_failed") from None
    if r.status!=200:
        code=int(r.status)
        try:
            if raw_http(r).body is not None: await raw_http(r).body.cancel()
        except Exception: pass
        raise UpstreamFailure("provider_http",code)
    try:
        # The request stream is already proven on the deployed Worker. Read the
        # provider response through the same bounded reader, with explicit stage.
        raw=await limited_body(raw_http(r).body,512*1024)
    except Exception:
        raise UpstreamFailure("response_read_failed") from None
    try:
        return load_json(raw)
    except Exception:
        raise UpstreamFailure("response_json_failed") from None
class Default(WorkerEntrypoint):
    async def fetch(self,req):
        try:
            c=config(self.env); p=route(req)
            if p=="/health" and req.method=="GET":
                return respond(200,{"status":"ready" if ready(c) else "not_configured","model":c.qwen_model,"key_configured":c.key_configured,"mock_mode":False,"real_analysis_enabled":c.real_analysis_enabled,"pricing_confirmed":c.pricing_confirmed,"upstream_verified":False,"owner_configured":bool(re.fullmatch(r"[a-fA-F0-9]{64}",c.app_access_token)),"runtime_revision":"c3-page-ai-1","upstream_check":"not_run","page_analysis_enabled":page_enabled(self.env) and ready(c)})
            if p not in ROUTES|DEVICE_ROUTES or req.method!="POST": return err(404,"not_found","接口不存在")
            if p==PAGE_ROUTE and not page_enabled(self.env): return err(404,"not_found","接口不存在")
            if not ready(c): return err(503,"server_misconfigured","真实AI尚未启用")
            if not token_from_header(header(req,"authorization")): return err(401,"unauthorized","认证失败")
            return await self.env.BUDGET.get(self.env.BUDGET.idFromName("family-budget-v1")).fetch(raw_http(req))
        except Exception: return err(503,"worker_runtime_error","服务不可用")
class FamilyAI(DurableObject):
    async def fetch(self,req):
        try:
            c=config(self.env); p=route(req)
            if p not in ROUTES|DEVICE_ROUTES or req.method!="POST": return err(404,"not_found","接口不存在")
            if p==PAGE_ROUTE and not page_enabled(self.env): return err(404,"not_found","接口不存在")
            if not ready(c): return err(503,"server_misconfigured","真实AI尚未启用")
            token=token_from_header(header(req,"authorization"))
            if not token: return err(401,"unauthorized","认证失败")
            registry=DeviceRegistry(self.ctx.storage)
            owner=auth(req,c)
            if p in DEVICE_ROUTES:
                if p in ("/v1/device/approve","/v1/device/revoke"):
                    if not owner: return err(401,"unauthorized","认证失败")
                    try:
                        body=load_json(await limited_body(raw_http(req).body,1024))
                        identity=body.get("device_id")
                        preapprove=body.get("preapprove",False)
                        if not isinstance(identity,str) or not re.fullmatch(r"[a-f0-9]{64}",identity): raise ValueError()
                        if type(preapprove) is not bool or (preapprove and not p.endswith("approve")): raise ValueError()
                    except Exception: return err(400,"invalid_device","设备编号或审批参数无效")
                    state=await (registry.approve(identity,preapprove=preapprove) if p.endswith("approve") else registry.revoke(identity))
                    return respond(200,{"status":state,"device_id":identity})
                if owner: return err(400,"invalid_device","管理员凭据不能用于设备注册")
                identity=device_id(token)
                state=await registry.request(identity) if p.endswith("request") else registry.status(identity)
                return respond(200,{"status":state,"device_id":identity})
            if not owner and registry.status(device_id(token))!="active":
                return err(401,"unauthorized","设备尚未授权")
            if header(req,"content-type").split(";")[0].strip().lower()!="application/json": return err(400,"invalid_content_type","需要JSON")
            if header(req,"content-encoding","identity").lower() not in ("","identity"): return err(400,"unsupported_encoding","不支持压缩请求")
            length=header(req,"content-length",None)
            if length is not None and (not length.isdigit() or int(length)>c.max_body_bytes): return err(413,"body_too_large","请求过大")
            try: raw=await limited_body(raw_http(req).body,c.max_body_bytes)
            except ContractError: return err(413,"body_too_large","请求过大")
            return respond(*await process(raw,p.endswith("catalog"),c,Budget(c,self.ctx.storage),upstream,is_page=p==PAGE_ROUTE))
        except Exception: return err(503,"durable_runtime_error","服务不可用")
