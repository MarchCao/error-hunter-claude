"""One-shot read-only public metadata connectivity test. No credentials, retries or textbook downloads."""
import json, re, urllib.request, urllib.parse, urllib.error
from pathlib import Path
from datetime import datetime, timezone

INDEX = "https://s-file-1.ykt.cbern.com.cn/zxx/ndrs/resources/tch_material/version/data_version.json"
report = {"started_at":datetime.now(timezone.utc).isoformat(),"requests":[],"matches":[],"status":"not_started"}
class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None
opener = urllib.request.build_opener(NoRedirect())
def get_json(url, cap):
    u=urllib.parse.urlsplit(url)
    if u.scheme!="https" or not u.hostname or not u.hostname.endswith(".ykt.cbern.com.cn") or u.username or u.password or u.port not in (None,443):
        raise ValueError("unexpected catalog origin")
    rec={"kind":"catalog-index" if url==INDEX else "catalog-part","host":u.hostname}
    report["requests"].append(rec)
    req=urllib.request.Request(url,headers={"User-Agent":"Practice-Catalog-Connectivity-Test/1.0","Accept":"application/json"})
    try:
        with opener.open(req,timeout=20) as r:
            rec["http_status"]=r.status
            data=r.read(cap+1)
            rec["bytes"]=len(data)
            if len(data)>cap: raise ValueError("response size cap")
            return json.loads(data)
    except urllib.error.HTTPError as e:
        rec["http_status"]=e.code
        raise
    except Exception as e:
        rec["error_type"]=type(e).__name__
        raise
def main():
    try:
        index=get_json(INDEX,512*1024)
        if not isinstance(index,dict): raise ValueError("index schema")
        urls=[u.strip() for u in str(index.get("urls","")).split(",") if u.strip()]
        report["module_version"]=str(index.get("module_version",""))[:120]
        report["part_count"]=len(urls)
        if not urls: raise ValueError("empty index")
        report["status"]="index_accessible"
        # Single read of at most three public metadata shards, stop once target found.
        for url in urls[:3]:
            data=get_json(url,12*1024*1024)
            if not isinstance(data,list): raise ValueError("catalog schema")
            report["requests"][-1]["entries"]=len(data)
            for item in data:
                if not isinstance(item,dict): continue
                tags=[t.get("tag_name","") for t in item.get("tag_list",[]) if isinstance(t,dict)]
                title=str(item.get("title",""))
                haystack=title+" "+" ".join(tags)
                if all(w in haystack for w in ("苏教版","五年级","数学","上册")):
                    preview=(item.get("custom_properties") or {}).get("preview") or {}
                    report["matches"].append({"title":title,"tags":tags,"has_preview":bool(preview),"id":item.get("id")})
            if report["matches"]:
                report["status"]="target_metadata_found"
                break
        else:
            report["status"]="not_found_in_limited_sample"
    except Exception as e:
        report["status"]="blocked_or_invalid"
        report["error_type"]=type(e).__name__
    finally:
        p=Path("evidence");p.mkdir(exist_ok=True)
        output=json.dumps(report,ensure_ascii=False,indent=2)
        (p/"smartedu-probe.json").write_text(output,encoding="utf-8")
        print(output)
if __name__=="__main__":
    main()
