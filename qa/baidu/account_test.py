"""Opt-in account test using a single-use code. Never print credentials, raw CLI output or user data."""
import hashlib
import json
import os
import pathlib
import re
import subprocess
import tempfile
import sys

code = os.environ.pop("BAIDU_AUTH_CODE", "").strip()
if not re.fullmatch(r"[A-Za-z0-9._~-]{16,512}", code):
    print("BLOCKED: missing or invalid-format one-time authorization code")
    sys.exit(1)
# This test uses bypy's default OAuth exchange service, disclosed to the user.
# No persistent token or private file is published, cached or uploaded as an artifact.
with tempfile.TemporaryDirectory(prefix="baidu-account-") as tmp:
    root = pathlib.Path(tmp)
    cfg = root / "config"
    env = dict(os.environ, HOME=tmp, LANG="C.UTF-8", PYTHONUNBUFFERED="1")
    cli = ["bypy", "--config-dir", str(cfg), "--retry", "1", "--timeout", "20"]
    def call(label, args, auth_input=None):
        try:
            p = subprocess.run(cli + args, env=env, input=auth_input if auth_input is not None else "", text=True,
                               capture_output=True, timeout=55)
        except subprocess.TimeoutExpired:
            print(label + "=timeout")
            sys.exit(1)
        except Exception:
            print(label + "=execution_error")
            sys.exit(1)
        # CLI errors may include sensitive authorization URL parameters. Do not echo output.
        print(label + "_EXIT=" + str(p.returncode))
        if p.returncode != 0:
            print(label + "=failed")
            sys.exit(1)
    call("OAUTH_QUOTA", ["info"], code + "\n")
    code = ""
    token_path = cfg / "bypy.json"
    if not token_path.is_file():
        print("BLOCKED: no local token file")
        sys.exit(1)
    try:
        token = json.loads(token_path.read_text(encoding="utf-8"))
        if not isinstance(token, dict) or not token.get("access_token"):
            raise ValueError()
    except Exception:
        print("BLOCKED: invalid token state")
        sys.exit(1)
    del token
    print("AUTHORIZATION=success")
    run_id = os.environ.get("GITHUB_RUN_ID","")
    if not re.fullmatch(r"[0-9]+",run_id):
        print("BLOCKED: missing run ID")
        sys.exit(1)
    remote_dir = "/ErrorHunter-AuthTest-" + run_id
    remote_file = remote_dir + "/practice-test.txt"
    data = ("ErrorHunter synthetic upload smoke " + run_id + "\n").encode()
    local = root / "practice-test.txt"
    local.write_bytes(data)
    call("MKDIR", ["mkdir", remote_dir])
    call("UPLOAD", ["upload", str(local), remote_file, "newcopy"])
    restored = root / "downloaded.txt"
    call("DOWNLOAD", ["downfile", remote_file, str(restored)])
    if not restored.is_file() or restored.read_bytes() != data:
        print("ROUNDTRIP=failed")
        sys.exit(1)
    print("ROUNDTRIP_SHA256="+hashlib.sha256(data).hexdigest())
    print("REMOTE_TEST_PATH=/apps/bypy"+remote_file)
    print("PASS: authorized, created unique directory, uploaded and read back exact synthetic bytes. Token remains ephemeral.")
