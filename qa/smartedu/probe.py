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
                    report["matches"].append({"title":title,"tags":tags,"has_preview":bool(preview),"id":item.get("id"),
                        "preview_count":len(preview) if isinstance(preview,dict) else 0,
                        "metadata_dates":{k:v for k,v in item.items() if any(word in k.lower() for word in ("time","date","version")) and isinstance(v,(str,int,float))},
                        "publisher":[p.get("name") for p in item.get("provider_list",[]) if isinstance(p,dict)],
                        "preview_sample":[v for k,v in sorted(preview.items(),key=lambda kv:int(re.sub(r"\D","",kv[0]) or 0))[:2] if isinstance(v,str) and v.startswith("https://")],
                        "direct_pdf_listed":any(isinstance(v,str) and v.startswith("https://") and ".pdf" in v.lower() for v in item.values())})
                    if item.get("id")=="92406f69-3b1b-404a-82c8-95adecae875f":
                        report["target"]=report["matches"][-1]
            if report["matches"]:
                report["status"]="target_metadata_found"
                break
        else:
            report["status"]="not_found_in_limited_sample"
        target=report.get("target")
        if target and target["preview_sample"]:
            url=target["preview_sample"][0]
            u=urllib.parse.urlsplit(url)
            pattern=re.fullmatch(r"/edu_product/esp/assets/([0-9a-fA-F-]{36})\.t/zh-CN/(\d+)/transcode/image/\d+\.jpg",u.path)
            if u.scheme=="https" and u.hostname in ("r1-ndr.ykt.cbern.com.cn","r2-ndr.ykt.cbern.com.cn","r3-ndr.ykt.cbern.com.cn") and pattern:
                target["resource_timestamp"]=pattern.group(2)
                target["resource_timestamp_utc"]=datetime.fromtimestamp(int(pattern.group(2))/1000,timezone.utc).isoformat()
                # Test documented original PDF address without authentication. Do not reconstruct a denied PDF from previews.
                pdf_url=f"https://{u.hostname}/edu_product/esp/assets/{pattern.group(1)}.pkg/pdf.pdf"
                req=urllib.request.Request(pdf_url,headers={"User-Agent":"Practice-Catalog-Connectivity-Test/1.0","Accept":"application/pdf","Range":"bytes=0-1023"})
                pdf={"kind":"original_pdf","host":u.hostname}
                report["requests"].append(pdf)
                try:
                    with opener.open(req,timeout=20) as r:
                        pdf["http_status"]=r.status
                        pdf["content_type"]=r.headers.get("Content-Type")
                        pdf["content_range"]=r.headers.get("Content-Range")
                        pdf["pdf_magic"]=r.read(1024).startswith(b"%PDF-")
                except urllib.error.HTTPError as e:
                    pdf["http_status"]=e.code
                except Exception as e:
                    pdf["error_type"]=type(e).__name__
                report["status"]="original_pdf_access_probe_completed"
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
