"""No account, no credentials, no upload. Check actual CLI and public OAuth entry."""
import os, pathlib, re, subprocess, tempfile, urllib.parse, requests
with tempfile.TemporaryDirectory(prefix="bypy-smoke-") as tmp:
    env=dict(os.environ,HOME=tmp,LANG="C.UTF-8",PYTHONUNBUFFERED="1")
    help_result=subprocess.run(["bypy","--help"],env=env,capture_output=True,text=True,timeout=20)
    assert help_result.returncode==0, "help failed"
    print("HELP_EXIT=0")
    for command in ("info","upload","mkdir","list","refreshtoken"):
        found=bool(re.search(r"\b"+command+r"\b",help_result.stdout))
        print("HELP_"+command.upper()+"="+str(found))
        assert found, "missing documented command"
    p=subprocess.run(["bypy","--config-dir",str(pathlib.Path(tmp)/"config"),"info"],env=env,stdin=subprocess.DEVNULL,capture_output=True,text=True,timeout=40)
    output=p.stdout+"\n"+p.stderr
    urls=re.findall(r"https://[^\s<>]+",output)
    auth_url=next((u for u in urls if urllib.parse.urlsplit(u).hostname=="openapi.baidu.com" and urllib.parse.urlsplit(u).path.endswith("/authorize")),None)
    print("FRESH_INFO_EXIT="+str(p.returncode))
    print("OAUTH_PROMPT="+str(bool(auth_url and "Authorization Code" in output)))
    if not auth_url or "Authorization Code" not in output: raise SystemExit("FAIL: no expected OAuth prompt")
    # Public entry only; no login, cookies, authorization code or token submission.
    try:
        r=requests.get(auth_url,timeout=20,allow_redirects=False)
        print("OAUTH_ENTRY_HTTP="+str(r.status_code))
        print("OAUTH_ENTRY_RESULT="+("reachable" if r.status_code in (200,301,302,303,307,308) else "unavailable"))
    except requests.RequestException as e:
        print("OAUTH_ENTRY_RESULT=network_error:"+type(e).__name__)
    print("PASS: CLI installed, command discovery and first-run authorization prompt verified; login/upload not tested")
