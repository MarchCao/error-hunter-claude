"""Private runner only. Keep credentials in an isolated temporary directory.
One serialized workflow, no token artifacts/caches, no raw bypy stdout/stderr.
"""
import argparse, json, os, pathlib, re, subprocess, sys, tempfile, urllib.parse
import requests

def main():
    p=argparse.ArgumentParser()
    p.add_argument("mode", choices=["bootstrap","restore","refresh"])
    mode=p.parse_args().mode
    url=os.environ.pop("BYPY_VAULT_URL","").rstrip("/")
    bearer=os.environ.pop("BYPY_VAULT_BEARER","")
    code=os.environ.pop("BAIDU_AUTH_CODE","").strip()
    if os.environ.get("GITHUB_ACTIONS")=="true":
        # Defense in depth. A real credential workflow must be private.
        event=json.loads(pathlib.Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
        if event.get("repository",{}).get("private") is not True:
            raise RuntimeError("private repository required")
    u=urllib.parse.urlsplit(url)
    if u.scheme!="https" or not u.hostname or u.username or u.password or u.query or u.fragment or u.path or not re.fullmatch(r"[a-fA-F0-9]{64}",bearer):
        raise RuntimeError("invalid vault configuration")
    session=requests.Session()
    session.trust_env=False
    session.headers.update({"Authorization":"Bearer "+bearer,"Cache-Control":"no-store"})
    def vault(method,body=None):
        r=session.request(method,url+"/v1/state",json=body,timeout=20,allow_redirects=False)
        if r.status_code!=200: raise RuntimeError("vault request failed: "+str(r.status_code))
        return r.json()
    state=vault("GET")
    rev=state["revision"]; previous=state["token"]
    if mode=="bootstrap":
        if previous is not None: raise RuntimeError("already initialized")
        if not re.fullmatch(r"[A-Za-z0-9._~-]{16,512}",code): raise RuntimeError("missing fresh authorization code")
    elif previous is None: raise RuntimeError("vault not initialized")
    with tempfile.TemporaryDirectory(prefix="bypy-vault-") as temp:
        root=pathlib.Path(temp); cfg=root/"config"; cfg.mkdir(mode=0o700); path=cfg/"bypy.json"
        if previous is not None:
            path.write_text(json.dumps(previous)); path.chmod(0o600)
        env=dict(os.environ,HOME=temp,LANG="C.UTF-8",PYTHONUNBUFFERED="1")
        cli=["bypy","--config-dir",str(cfg),"--retry","1","--timeout","20"]
        def checkpoint():
            nonlocal rev,previous
            if not path.is_file(): raise RuntimeError("no token state")
            token=json.loads(path.read_text())
            if not token.get("access_token") or not token.get("refresh_token"): raise RuntimeError("incomplete token state")
            if token!=previous:
                # Persist immediately after each command, including failed API requests.
                # A failed vault write is fatal: never retry a refresh using old state.
                result=vault("PUT",{"revision":rev,"token":token})
                rev=result["revision"];previous=token
                print("CHECKPOINT_OK revision="+str(rev),flush=True)
        def call(label,args,stdin=""):
            try:
                result=subprocess.run(cli+args,input=stdin,text=True,capture_output=True,env=env,timeout=85)
            finally:
                if path.is_file(): checkpoint()
            if result.returncode!=0: raise RuntimeError(label+" failed exit="+str(result.returncode))
            print(label+"=PASS",flush=True)
        if mode=="bootstrap":
            call("INITIAL_AUTH",["info"],code+"\n")
            code=""
        elif mode=="refresh":
            call("REFRESH",["refreshtoken"])
            call("POST_REFRESH_INFO",["info"])
        else:
            call("RESTORED_INFO",["info"])
        if previous is None: raise RuntimeError("no saved credentials")
    print("RESULT=PASS mode="+mode+" revision="+str(rev),flush=True)

if __name__=="__main__":
    try: main()
    except Exception as e:
        # Suppress exception details that may contain token-bearing URLs or JSON.
        print("RESULT=FAIL; inspect configuration and authorization state; no credential output",flush=True)
        sys.exit(1)
