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
mode=sys.argv[1]
if mode=="preflight":
    require(bool(os.environ.get("DASHSCOPE_API_KEY")),"DashScope key missing")
    require(bool(re.fullmatch(r"[a-fA-F0-9]{64}",os.environ.get("EH_AI_OWNER_TOKEN",""))),"Owner token missing or invalid")
    scripts=api("/accounts/"+ACCOUNT+"/workers/scripts")
    require(isinstance(scripts,list),"Cannot inspect current Workers")
    require(not any(x.get("id")==NAME for x in scripts),"Dedicated Worker already exists; refuse overwrite")
    worker_url()
    print("PASS: credential presence, remote Worker list and account subdomain verified")
elif mode=="worker-url":
    print(worker_url())
elif mode=="attach":
    domains=api("/accounts/"+ACCOUNT+"/workers/domains?hostname="+HOST)
    require(isinstance(domains,list),"Cannot verify existing domain bindings")
    require(not any(x.get("hostname")==HOST for x in domains),"Hostname already bound; refusing overwrite")
    zones=api("/zones?name="+ZONE+"&status=active")
    require(len(zones)==1 and zones[0].get("name")==ZONE,"Zone not uniquely verified")
    zone=zones[0]["id"]
    records=api("/zones/"+zone+"/dns_records?name="+HOST)
    require(isinstance(records,list) and not records,"Existing DNS record found; refusing overwrite")
    try: socket.getaddrinfo(HOST,443)
    except socket.gaierror: pass
    else: raise SystemExit("Hostname already resolves; refusing overwrite")
    res=api("/accounts/"+ACCOUNT+"/workers/domains","PUT",{"hostname":HOST,"service":NAME,"zone_id":zone,"environment":"production"})
    require(res.get("hostname")==HOST and res.get("service")==NAME,"Unexpected domain attachment result")
    print("PASS: dedicated hostname attached; HTTPS still requires live verification")
else: raise SystemExit("Unknown operation")
