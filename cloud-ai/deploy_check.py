"""First-deploy guard. Never print credentials or modify another Worker or existing hostname."""
import json,os,re,socket,sys,urllib.request,urllib.error
NAME="errorhunter-ai"
HOST="ai.haicechina.com"
ZONE="haicechina.com"
ACCOUNT=os.environ.get("CLOUDFLARE_ACCOUNT_ID","")
TOKEN=os.environ.get("CLOUDFLARE_API_TOKEN","")
def require(ok,message):
    if not ok: raise SystemExit(message)
def api(path,method="GET",payload=None):
    require(re.fullmatch(r"[a-fA-F0-9]{32}",ACCOUNT) and TOKEN,"Cloudflare credentials unavailable")
    req=urllib.request.Request("https://api.cloudflare.com/client/v4"+path,
        data=None if payload is None else json.dumps(payload).encode(),method=method,
        headers={"Authorization":"Bearer "+TOKEN,"Content-Type":"application/json"})
    try:
        with urllib.request.urlopen(req,timeout=25) as res: obj=json.loads(res.read(4*1024*1024))
    except urllib.error.HTTPError as e:
        raise SystemExit(f"Cloudflare request failed: HTTP {e.code}; no credentials printed")
    require(obj.get("success") is True,"Cloudflare returned unsuccessful result")
    return obj["result"]
def worker_url():
    sub=api("/accounts/"+ACCOUNT+"/workers/subdomain").get("subdomain","")
    require(re.fullmatch(r"[a-z0-9-]+",sub),"Invalid Workers subdomain")
    return f"https://{NAME}.{sub}.workers.dev"
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        return None

def health_probe(base):
    opener=urllib.request.build_opener(NoRedirect())
    request=urllib.request.Request(base+"/health",headers={"Accept":"application/json","User-Agent":"ErrorHunter-Health/1.0"})
    try:
        with opener.open(request,timeout=20) as res:
            code,headers,body=res.status,res.headers,res.read(8192)
    except urllib.error.HTTPError as e:
        code,headers,body=e.code,e.headers,e.read(8192)
    except Exception as e:
        print("Health transport error:",type(e).__name__)
        return False,False
    try: data=json.loads(body)
    except Exception: data={}
    if not isinstance(data,dict): data={}
    low=body.lower()
    location=headers.get("Location","").lower()
    access=any(x in location for x in ("cloudflareaccess.com","/cdn-cgi/access/")) or any(x in low for x in (b"cloudflare access",b"/cdn-cgi/access/",b"access denied by cloudflare access"))
    challenge=headers.get("cf-mitigated","").lower()=="challenge" or b"challenge-platform" in low
    print("Health HTTP",code,"JSON",bool(data),"Access marker",access,"challenge marker",challenge,"CF Ray present",bool(headers.get("cf-ray")))
    for k in ("status","key_configured","owner_configured","real_analysis_enabled","pricing_confirmed","runtime_revision"):
        v=data.get(k)
        if type(v) is bool or v in ("ready","not_configured","repair-1"): print(k,v)
    for marker in (b"1101",b"1102",b"1016",b"1020",b"1015"):
        if marker in body and not data: print("Possible Cloudflare error code",marker.decode())
    return (code==200 and data.get("status")=="ready" and data.get("runtime_revision")=="repair-1"),access or challenge

mode=sys.argv[1]
if mode=="preflight":
    require(bool(os.environ.get("DASHSCOPE_API_KEY")),"DashScope key missing")
    require(bool(re.fullmatch(r"[a-fA-F0-9]{64}",os.environ.get("EH_AI_OWNER_TOKEN",""))),"Owner token missing or invalid")
    scripts=api("/accounts/"+ACCOUNT+"/workers/scripts")
    require(isinstance(scripts,list),"Cannot inspect current Workers")
    require(not any(x.get("id")==NAME for x in scripts),"Dedicated Worker already exists; refuse overwrite")
    worker_url()
    print("PASS: credential presence, remote Worker list and account subdomain verified")
elif mode=="repair":
    scripts=api("/accounts/"+ACCOUNT+"/workers/scripts")
    require(isinstance(scripts,list) and sum(x.get("id")==NAME for x in scripts)==1,"Dedicated Worker not uniquely present; stop")
    settings=api("/accounts/"+ACCOUNT+"/workers/scripts/"+NAME+"/settings")
    bindings=settings.get("bindings",[])
    names={x.get("name") for x in bindings if isinstance(x,dict)}
    require({"DASHSCOPE_API_KEY","APP_ACCESS_TOKEN","BUDGET"}<=names,"Expected dedicated bindings missing; stop")
    require(bool(re.fullmatch(r"[a-fA-F0-9]{64}",os.environ.get("EH_AI_OWNER_TOKEN",""))),"Owner token missing or invalid")
    print("PASS: existing dedicated Worker and required binding names verified; no values read")
elif mode=="probe":
    try:
        with urllib.request.urlopen(worker_url()+"/health",timeout=25) as res:
            body=res.read(8192)
            try: data=json.loads(body)
            except Exception: data={}
            print("Health HTTP",res.status,"JSON",bool(data))
            for k in ("status","key_configured","owner_configured","real_analysis_enabled","pricing_confirmed","runtime_revision"):
                v=data.get(k)
                if type(v) is bool or v in ("ready","not_configured","repair-1"): print(k,v)
    except urllib.error.HTTPError as e:
        body=e.read(8192)
        print("Health HTTP",e.code)
        try:
            code=json.loads(body).get("error",{}).get("code")
            if code in ("service_unavailable","worker_runtime_error","durable_runtime_error","not_found"):print("Worker error",code)
        except Exception:
            for marker in (b"1101",b"1102",b"1016",b"1020"):
                if marker in body: print("Possible Cloudflare error code",marker.decode())
    except Exception as e:print("Health transport error",type(e).__name__)
elif mode=="worker-url":
    print(worker_url())
elif mode=="routing":
    scripts=api("/accounts/"+ACCOUNT+"/workers/scripts")
    require(isinstance(scripts,list) and sum(x.get("id")==NAME for x in scripts)==1,"Dedicated Worker not uniquely present; stop")
    sub=api("/accounts/"+ACCOUNT+"/workers/scripts/"+NAME+"/subdomain")
    require(isinstance(sub,dict),"Cannot verify Worker subdomain settings")
    print("workers.dev enabled:",sub.get("enabled") is True)
    print("workers.dev preview enabled:",sub.get("previews_enabled") is True)
    print("Probing original workers.dev route without credentials")
    _,protected=health_probe(worker_url())
    require(not protected,"Cloudflare Access or challenge detected; no routing change attempted")
elif mode=="attach":
    domains=api("/accounts/"+ACCOUNT+"/workers/domains?hostname="+HOST)
    require(isinstance(domains,list),"Cannot verify existing domain bindings")
    matching=[x for x in domains if x.get("hostname")==HOST]
    if matching:
        require(len(matching)==1 and matching[0].get("service")==NAME and matching[0].get("enabled",True) is True,"Hostname already bound to another service or disabled; refusing overwrite")
        print("PASS: existing dedicated hostname binding verified; no change")
        raise SystemExit(0)
    zones=api("/zones?name="+ZONE+"&status=active")
    require(len(zones)==1 and zones[0].get("name")==ZONE,"Zone not uniquely verified")
    zone=zones[0]["id"]
    records=api("/zones/"+zone+"/dns_records?name="+HOST)
    require(isinstance(records,list) and not records,"Existing DNS record found; refusing overwrite")
    try: socket.getaddrinfo(HOST,443)
    except socket.gaierror: pass
    else: raise SystemExit("Hostname already resolves; refusing overwrite")
    res=api("/accounts/"+ACCOUNT+"/workers/domains","PUT",{"hostname":HOST,"service":NAME,"zone_id":zone,"enabled":True,"previews_enabled":False})
    require(res.get("hostname")==HOST and res.get("service")==NAME,"Unexpected domain attachment result")
    print("PASS: dedicated hostname attached; HTTPS still requires live verification")
elif mode=="custom-health":
    import time
    for _ in range(12):
        ready,protected=health_probe("https://"+HOST)
        require(not protected,"Cloudflare Access or challenge detected on planned hostname; stop")
        if ready:
            print("PASS: actual dedicated hostname health")
            break
        time.sleep(10)
    else: raise SystemExit("FAIL: planned hostname not ready; no authenticated requests sent")
else: raise SystemExit("Unknown operation")
