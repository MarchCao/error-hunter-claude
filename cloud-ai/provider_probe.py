"""One bounded synthetic provider check; never print secrets or raw response."""
import base64,io,json,os,urllib.request,urllib.error
from PIL import Image,ImageDraw
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,req,fp,code,msg,headers,newurl): return None
img=Image.new("RGB",(256,128),"white")
ImageDraw.Draw(img).text((15,35),"3 + 4 = ?",fill="black",font_size=24)
buf=io.BytesIO()
img.save(buf,"JPEG",quality=85)
data=base64.b64encode(buf.getvalue()).decode()
payload={"model":"qwen3-vl-plus","stream":False,"max_tokens":64,"enable_thinking":False,
         "messages":[{"role":"user","content":[{"type":"text","text":"Read the arithmetic expression and return only its answer."},
          {"type":"image_url","image_url":{"url":"data:image/jpeg;base64,"+data}}]}]}
key=os.environ["DASHSCOPE_API_KEY"]
if not key.strip(): raise SystemExit("Provider key missing")
req=urllib.request.Request("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
    data=json.dumps(payload).encode(),headers={"Authorization":"Bearer "+key,"Content-Type":"application/json","User-Agent":"ErrorHunter-ProviderCheck/1.0"})
try:
    with urllib.request.build_opener(NoRedirect()).open(req,timeout=60) as r:
        obj=json.loads(r.read(262144))
        print("Direct provider HTTP",r.status)
        if not obj.get("choices"):raise SystemExit("Provider returned no choices")
        print("PASS: direct provider accepted synthetic image and returned completion")
except urllib.error.HTTPError as e:
    print("Direct provider HTTP",e.code)
    try:
        obj=json.loads(e.read(65536))
        code=obj.get("error",{}).get("code",obj.get("code"))
        if code in ("invalid_api_key","InvalidApiKey","AccessDenied","ModelNotFound","model_not_found","insufficient_quota","Arrearage","InvalidParameter","invalid_request_error","Throttling","rate_limit_exceeded","DataInspectionFailed","Unauthorized","invalid_parameter_error"): print("Provider code",code)
    except Exception: pass
    raise SystemExit("Direct provider rejected request; no repeat")
except Exception as e:
    print("Provider transport or parsing error",type(e).__name__)
    raise SystemExit("Direct provider check failed; no repeat")
