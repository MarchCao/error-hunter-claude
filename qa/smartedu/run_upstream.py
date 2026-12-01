"""Run pinned upstream CLI in a one-book, personal-use test. Never publish textbook bytes."""
import json, os, re, runpy, subprocess, sys
from pathlib import Path
import requests

root = Path(sys.argv[1]).resolve()
mode = sys.argv[2]
out = Path(os.environ["RUNNER_TEMP"]) / "smartedu-one-book"
real_request = requests.Session.request
counts = {}
def guarded_request(self, method, url, **kw):
    response = real_request(self, method, url, **kw)
    status = response.status_code
    counts[str(status)] = counts.get(str(status), 0) + 1
    # Do not use mirror rotation or retries to get around authentication or throttling.
    if status in (401,429):
        response.close()
        raise SystemExit(f"STOP: HTTP {status}, no retry")
    if status == 403:
        # Upstream documents 403 for probes past the last page. The reference edition
        # has 140 pages; only bounded Range probes past that boundary may be absent.
        page=re.search(r"/image/(\d+)\.jpg(?:\?|$)",str(url))
        headers=kw.get("headers") or {}
        absent_probe=page and int(page.group(1))>140 and "Range" in headers
        if not absent_probe:
            response.close()
            raise SystemExit("STOP: HTTP 403 on catalog or real content; no retry or alternate access")
    return response
requests.Session.request = guarded_request
sys.argv=[str(root/"scripts/download.py"),"--search","苏教版 五年级 数学 上册","--yes","--jobs","1","--slow","--out",str(out)]
if mode=="list":
    sys.argv.extend(["--list","--refresh"])
elif mode!="download":
    raise SystemExit("unsupported mode")
code=1
try:
    runpy.run_path(str(root/"scripts/download.py"),run_name="__main__")
except SystemExit as e:
    code=e.code if isinstance(e.code,int) else 1
    if isinstance(e.code,str): print(e.code)
finally:
    print("ACTUAL_HTTP_COUNTS="+json.dumps(counts))
    print("UPSTREAM_EXIT_CODE="+str(code))
if code!=0:
    sys.exit(code)
if mode=="download":
    pdfs=list(out.rglob("*.pdf"))
    infos=list(out.rglob("info.json"))
    if len(pdfs)!=1 or len(infos)!=1:
        raise SystemExit("BLOCKED: expected exactly one local PDF and metadata")
    info=json.loads(infos[0].read_text(encoding="utf-8"))
    from pypdf import PdfReader
    import hashlib
    pdf=pdfs[0]
    count=len(PdfReader(pdf).pages)
    summary={"title":info.get("title"),"version":info.get("version"),"publisher":info.get("publisher"),"resource_timestamp":info.get("timestamp"),
             "page_count":count,"reported_pages":info.get("pages"),"missing_pages":info.get("failed_pages"),"size_bytes":pdf.stat().st_size,
             "sha256":hashlib.sha256(pdf.read_bytes()).hexdigest(),"reference_page_count":140,
             "edition_verified":False}
    print("DOWNLOAD_SUMMARY="+json.dumps(summary,ensure_ascii=False))
    if count!=140 or info.get("pages")!=140 or info.get("failed_pages")!=[]:
        raise SystemExit("BLOCKED: incomplete or different edition; do not accept")
    print("PASS: single complete 140-page PDF generated in ephemeral runner; copyright page not yet checked")
