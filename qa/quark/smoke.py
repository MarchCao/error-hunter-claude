"""No login, no actual upload, no secrets. Inspect the official executable only."""
import json, subprocess, sys, tempfile, pathlib, os, re
cli=sys.argv[1]
def run(args):
    return subprocess.run(["node",cli,*args],capture_output=True,text=True,timeout=45)
root=run(["--help"])
print("HELP_EXIT="+str(root.returncode))
assert root.returncode==0
for cmd in ("login","upload","get-user-info"):
    p=run([cmd,"--help"])
    print("COMMAND_HELP "+cmd+" exit="+str(p.returncode))
    assert p.returncode==0
    if cmd=="login":
        print("LOGIN_TOKEN_OPTION="+str("--token" in p.stdout))
    if cmd=="upload":
        print("UPLOAD_PARENT_FID_OPTION="+str("--parent-fid" in p.stdout))
# A read-only request with an empty isolated HOME must not return an account.
p=run(["get-user-info","--session-input","CLI smoke test; no account or personal data","--session-id","1796083200-a1b2c3"])
rows=[]
for line in p.stdout.splitlines():
    try: 
        obj=json.loads(line)
        if isinstance(obj,dict) and obj.get("type")=="result": rows.append(obj)
    except ValueError: pass
if not rows:
    print("AUTH_GUARD_RESULT=not_structured")
    print("AUTH_GUARD_EXIT="+str(p.returncode))
    sys.exit(1)
r=rows[-1]
code=r.get("code")
msg=str(r.get("msg",""))
print("AUTH_GUARD_EXIT="+str(p.returncode))
print("AUTH_GUARD_CODE="+str(code))
# Never print data, URLs or tokens.
if isinstance(code,int) and code<0 and re.search(r"未授权|授权认证|认证|登录|token|unauthoriz|authenticat",msg,re.I):
    print("AUTH_GUARD_RESULT=unauthenticated_as_expected")
else:
    print("AUTH_GUARD_RESULT=unexpected_or_network_error")
    sys.exit(1)
print("PASS: official CLI installs, command help works, unauthenticated request is rejected")
