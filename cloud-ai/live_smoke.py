"""Live deployment checks: no private photos, no tokens or response bodies in logs."""
import base64,hashlib,io,json,os,secrets,time,urllib.request,urllib.error,uuid
from PIL import Image,ImageDraw
BASE=os.environ["EH_SMOKE_URL"].rstrip("/")
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        return None
OPENER=urllib.request.build_opener(NoRedirect())
OWNER=os.environ["EH_AI_OWNER_TOKEN"]
DEVICE=secrets.token_hex(32)
IDENTITY=hashlib.sha256(DEVICE.encode()).hexdigest()
def req(path,token=None,payload=None):
    headers={"Accept":"application/json","User-Agent":"ErrorHunter-Health/1.0"}
    if token: headers["Authorization"]="Bearer "+token
    data=None if payload is None else json.dumps(payload).encode()
    if data is not None: headers["Content-Type"]="application/json"
    q=urllib.request.Request(BASE+path,data=data,headers=headers)
    try:
        with OPENER.open(q,timeout=110) as r:return r.status,json.loads(r.read(512*1024))
    except urllib.error.HTTPError as e:
        try: body=json.loads(e.read(512*1024))
        except Exception: body={}
        return e.code,body
def report_failure(code,r):
    timing=r.get("timing_ms",{}) if isinstance(r,dict) else {}
    if isinstance(timing,dict):
        for k in ("provider","processing"):
            v=timing.get(k)
            if type(v) is int and 0<=v<=300000: print("TIMING_"+k.upper()+"_MS="+str(v),flush=True)
    if code!=200:
        err=r.get("error",{}) if isinstance(r,dict) else {}
        rule=err.get("validation_rule")
        if isinstance(rule,str) and __import__("re").fullmatch("[a-z_]{1,64}",rule): print("VALIDATION_RULE="+rule,flush=True)
        stage=err.get("stage")
        if stage in ("fetch_failed","provider_http","response_read_failed","response_json_failed","upstream_wait","usage_parse","completion_parse"):
            print("AI failure stage:",stage,flush=True)
        http=err.get("provider_http_status")
        if type(http) is int and 100<=http<=599: print("Upstream HTTP:",http,flush=True)
def need(ok,label):
    if not ok: raise SystemExit("FAIL: "+label)
    print("PASS: "+label)
for i in range(10):
    try:
        code,h=req("/health")
        if code==200 and h.get("status")=="ready":break
        print("Health check HTTP",code,"status",h.get("status") if h.get("status") in ("ready","not_configured") else "unavailable",
              "key",h.get("key_configured") is True,"owner",h.get("owner_configured") is True,
              "enabled",h.get("real_analysis_enabled") is True,"pricing",h.get("pricing_confirmed") is True,
              "worker_error",h.get("error",{}).get("code") if h.get("error",{}).get("code") in ("worker_runtime_error","durable_runtime_error","service_unavailable") else "unknown")
    except Exception as e: print("Health transport error",type(e).__name__)
    time.sleep(4)
else: raise SystemExit("FAIL: health never ready")
need(h.get("key_configured") is True and h.get("mock_mode") is False and h.get("real_analysis_enabled") is True and h.get("pricing_confirmed") is True,"real AI health")
need(req("/v1/analyze",None,{})[0]==401,"anonymous blocked")
code,result=req("/v1/device/request",DEVICE,{})
need(code==200 and result.get("status")=="pending" and result.get("device_id")==IDENTITY,f"pending device registered (HTTP {code})")
try:
    need(req("/v1/analyze",DEVICE,{})[0]==401,"pending device blocked")
    code,result=req("/v1/device/approve",OWNER,{"device_id":IDENTITY})
    need(code==200 and result.get("status")=="active","owner approved synthetic device")
    def image(lines):
        bmp=Image.new("RGB",(800,400),"white");d=ImageDraw.Draw(bmp)
        for i,line in enumerate(lines):
            d.text((30,40+i*70),line,fill="black",font_size=32)
        b=io.BytesIO();bmp.save(b,"JPEG",quality=90)
        return {"mime":"image/jpeg","base64":base64.b64encode(b.getvalue()).decode()}
    rid=str(uuid.uuid4())
    p={"request_id":rid,"schema_version":1,"subject":"math","grade":5,"knowledge_tree_version":"synthetic-v1",
        "candidate_nodes":[{"id":"n1","name":"计算"}],"parent_note":"","images":[{"role":"original",**image(["Calculate: 3 + 4 =","Student answer: 6","Marked wrong"])}]}
    code,r=req("/v1/analyze",DEVICE,p)
    report_failure(code,r)
    need(code==200 and r.get("source")=="real" and r.get("request_id")==rid and r.get("analysis",{}).get("correct_answer") is not None,f"real question analysis (HTTP {code})")
    need(req("/v1/analyze",DEVICE,p)[0]==409,"duplicate request blocked")
    # Synthetic reproduction of the reported decimal shift error, not the private photograph.
    rid=str(uuid.uuid4())
    p={"request_id":rid,"schema_version":1,"subject":"math","grade":5,"knowledge_tree_version":"synthetic-v1",
       "candidate_nodes":[{"id":"M_MUL_01","name":"小数乘整数"},{"id":"M_DEC_DIV_02","name":"小数除法"}],"parent_note":"",
       "images":[{"role":"original",**image(["Given 24 x 35 = 840","0.024 x 35 = 0.084","Student answer: 0.084 (wrong)"])}]}
    start=time.monotonic()
    code,r=req("/v1/analyze",DEVICE,p)
    print("DECIMAL_CASE_TOTAL_MS="+str(round((time.monotonic()-start)*1000)),flush=True)
    report_failure(code,r)
    a=r.get("analysis",{})
    need(code==200 and r.get("source")=="real" and r.get("request_id")==rid and a.get("correct_answer")=="0.84" and a.get("original_answer")=="0.084" and a.get("primary_node_id")=="M_MUL_01","decimal error exact answer, original answer and node")
    rid=str(uuid.uuid4())
    p={"request_id":rid,"schema_version":1,"knowledge_tree_version":"synthetic-v1",
       "textbook":{"subject_id":"math","grade":5,"semester":1,"publisher":"Synthetic","edition":"Test"},
       "pages":[{"pdf_page_index":0,"image":image(["Contents","1 Addition ........ 1","2 Subtraction ..... 5"])}],
       "knowledge_candidates":[{"id":"n1","name":"Addition","aliases":[]}]}
    code,r=req("/v1/analyze-textbook-catalog",DEVICE,p)
    report_failure(code,r)
    need(code==200 and r.get("source")=="real" and r.get("request_id")==rid and bool(r.get("catalog",{}).get("chapters")),f"real catalog analysis (HTTP {code})")
finally:
    code,r=req("/v1/device/revoke",OWNER,{"device_id":IDENTITY})
    need(code==200 and r.get("status")=="revoked","synthetic device revoked")
    need(req("/v1/analyze",DEVICE,{})[0]==401,"revoked device blocked")
