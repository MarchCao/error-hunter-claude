"""One-shot, real-provider smoke through production proxy routes. Synthetic inputs only."""
import base64
import io
import json
import os
import re
import secrets
import sqlite3
import tempfile
import time
import uuid
from pathlib import Path
from decimal import Decimal
from PIL import Image, ImageDraw, ImageFont
from fastapi.testclient import TestClient
import httpx
from ehproxy.app import create_app, dashscope, read_usage, PROMPT_VERSION
from ehproxy.contract import ContractError, load_json, validate_response
from ehproxy.answer_adapter import adapt_analysis
from ehproxy import catalog
from ehproxy.config import Config

OUT = Path("evidence/qwen-live")
OUT.mkdir(parents=True, exist_ok=True)
FONT = "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"
KEY = os.environ.get("DASHSCOPE_API_KEY", "").strip()
if not KEY:
    raise SystemExit("BLOCKED: repository secret DASHSCOPE_API_KEY unavailable")
TOKEN = secrets.token_urlsafe(32)
NODES = [
  {
    "id": "M_MUL_01",
    "name": "小数乘整数"
  },
  {
    "id": "M_DEC_DIV_01",
    "name": "小数除以整数"
  },
  {
    "id": "M_DEC_DIV_02",
    "name": "除数是小数的小数除法"
  },
  {
    "id": "M_FACTOR_01",
    "name": "因数和倍数"
  },
  {
    "id": "M_FACTOR_02",
    "name": "2、5、3的倍数的特征"
  },
  {
    "id": "M_FACTOR_04",
    "name": "奇数和偶数"
  },
  {
    "id": "M_FACTOR_03",
    "name": "质数和合数"
  },
  {
    "id": "M_FACTOR_COMMON_DIVISOR",
    "name": "公因数与最大公因数"
  },
  {
    "id": "M_FACTOR_COMMON_MULTIPLE",
    "name": "公倍数与最小公倍数"
  },
  {
    "id": "M_FRAC_MEANING",
    "name": "分数的意义"
  },
  {
    "id": "M_FRAC_PROPERTY",
    "name": "分数的基本性质与约分通分"
  },
  {
    "id": "M_FRAC_ADD_SUB",
    "name": "分数加法和减法"
  },
  {
    "id": "M_EQ_01",
    "name": "用字母表示数"
  },
  {
    "id": "M_EQ_EQUALITY_PROPERTIES",
    "name": "等式的性质"
  },
  {
    "id": "M_EQ_SIMPLE_EQUATION",
    "name": "简易方程"
  },
  {
    "id": "M_MOVE_02",
    "name": "图形的平移"
  },
  {
    "id": "M_MOVE_01",
    "name": "图形的旋转"
  },
  {
    "id": "M_MOVE_AXIS_SYMMETRY",
    "name": "轴对称图形"
  },
  {
    "id": "M_AREA_01",
    "name": "平行四边形的面积"
  },
  {
    "id": "M_AREA_02",
    "name": "三角形的面积"
  },
  {
    "id": "M_AREA_03",
    "name": "梯形的面积"
  },
  {
    "id": "M_AREA_LARGE_UNITS",
    "name": "公顷和平方千米"
  },
  {
    "id": "M_AREA_04",
    "name": "组合图形的面积"
  },
  {
    "id": "M_AREA_ESTIMATE",
    "name": "面积的估计"
  },
  {
    "id": "M_OBS_02",
    "name": "观察物体（三）"
  },
  {
    "id": "M_CIRCLE_BASIC",
    "name": "圆的认识"
  },
  {
    "id": "M_CIRCLE_MEASURE",
    "name": "圆的周长和面积"
  },
  {
    "id": "M_BOX_SOLID",
    "name": "长方体和正方体"
  },
  {
    "id": "M_STAT_COMPOUND_TABLE",
    "name": "复式统计表"
  },
  {
    "id": "M_STAT_COMPOUND_BAR",
    "name": "复式条形统计图"
  },
  {
    "id": "M_PROB_01",
    "name": "可能性"
  },
  {
    "id": "M_STAT_LINE_CHART",
    "name": "折线统计图"
  }
]
def render(lines, work=None, diagram=False):
    im = Image.new("RGB", (1100, 720), "white")
    draw = ImageDraw.Draw(im)
    font = ImageFont.truetype(FONT, 40)
    for i, line in enumerate(lines):
        draw.text((45, 40+i*68), line, font=font, fill="black")
    if diagram:
        draw.polygon([(340,270),(710,270),(900,470),(150,470)], outline="black", width=5)
        draw.line([(340,270),(340,470)], fill="black", width=3)
        draw.text((450,208),"6 cm",font=font,fill="black")
        draw.text((445,480),"12 cm",font=font,fill="black")
        draw.text((350,340),"4 cm",font=font,fill="black")
    if work:
        draw.text((45,580 if diagram else 320), work, font=font, fill="#174b9e")
    buf = io.BytesIO()
    im.save(buf, "JPEG", quality=92)
    return base64.b64encode(buf.getvalue()).decode("ascii")

cases = [
    ("decimal_division", ["计算：3.6 ÷ 0.4"], "我的答案：0.9", False, "9", "M_DEC_DIV_02"),
    ("decimal_multiplication", ["每支铅笔1.25元，买8支一共多少元？"], "我的算式：1.25 × 8 = 1.0（元）", False, "10", "M_MUL_01"),
    ("trapezoid", ["根据图中的数据，求梯形的面积。"], "我的算式：(6 + 12) × 4 = 72（平方厘米）", True, "36", "M_AREA_03"),
]
report = {"region":"cn-beijing","model":"qwen3-vl-plus","synthetic_only":True,
          "max_requests":4,"budget_cny":1.5,"cases":[],"diagnostics":[]}
attempts = 0
status_codes = []
async def real_upstream(cfg, req):
    global attempts
    if attempts >= 4:
        raise RuntimeError("one-shot request limit")
    attempts += 1
    try:
        result = await dashscope(cfg, req)
        status_codes.append(200)
        choice=result["choices"][0]
        content=choice["message"].get("content")
        diag={"request_id":req["request_id"],"actual_model":result.get("model"),"finish_reason":choice.get("finish_reason"),"synthetic_model_content":content}
        try:
            actual=result["model"]
            if not isinstance(actual,str) or not (actual == cfg.qwen_model or (actual.startswith(cfg.qwen_model+"-") and len(actual)<=100 and actual[len(cfg.qwen_model)+1:].replace("-","").isdigit())):
                raise ContractError("unexpected_model")
            if choice["finish_reason"]!="stop":
                raise ContractError("incomplete_response")
            n,o=read_usage(result)
            raw=load_json(content)
            allowed={n["id"] for n in req["candidate_nodes"]}
            if "catalog" in req:
                catalog.validate_catalog_result(raw,allowed)
            else:
                envelope={"request_id":req["request_id"],"schema_version":1,"source":"real","provider":"dashscope","model":actual,
                    "prompt_version":PROMPT_VERSION,"usage":{"input_tokens":n,"output_tokens":o,"estimated_cost_cny":0},"analysis":adapt_analysis(raw)}
                validate_response(envelope,req["request_id"],allowed)
            diag["rule"]="accepted"
        except ContractError as e:
            diag["rule"]=e.rule
        except Exception as e:
            diag["rule"]=type(e).__name__
        report["diagnostics"].append(diag)
        safe_print(diag)
        return result
    except httpx.HTTPStatusError as exc:
        status_codes.append(exc.response.status_code)
        raise
    except Exception:
        status_codes.append(None)
        raise

def safe_print(value):
    # Only synthetic content and numeric metadata. Never print credentials or raw upstream error bodies.
    msg = json.dumps(value, ensure_ascii=False, indent=2)
    print(msg.replace(KEY, "[REDACTED]").replace(TOKEN, "[REDACTED]"), flush=True)

def answer_matches(answer, expected):
    if not isinstance(answer,str): return False
    m = re.fullmatch(r"\s*([0-9]+(?:[.][0-9]+)?)\s*(?:元|平方厘米|cm²|cm2|cm\^2)?\s*",answer)
    return bool(m and Decimal(m.group(1))==Decimal(expected))

def run_case(client, path, name, req, expected=None, expected_node=None):
    started=time.monotonic()
    r=client.post(path,headers={"Authorization":"Bearer "+TOKEN},json=req)
    item={"case":name,"http_status":r.status_code,
          "upstream_http_status":status_codes[-1] if status_codes else None,
          "seconds":round(time.monotonic()-started,2)}
    data=r.json()
    if r.status_code==200:
        item["response"]=data
        if expected is not None:
            a=data["analysis"]
            item["expected_answer"]=expected
            item["answer_match"]=answer_matches(a["correct_answer"],expected)
            item["expected_node"]=expected_node
            item["primary_node_match"]=a["primary_node_id"]==expected_node
            item["needs_clean_image_match"]=a["needs_clean_image"]==(name=="trapezoid")
            item["steps_present"]=len(a["solution_steps"])>0
        else:
            item["expected_catalog"]=[["一、小数乘法",3],["二、多边形的面积",18],["三、小数除法",40]]
            item["observed_catalog"]=[[x["name"],x["printed_page"]] for x in data["catalog"]["chapters"]]
            item["catalog_match"]=item["observed_catalog"]==item["expected_catalog"]
        # Same request must be blocked locally, without a second upstream request.
        before=attempts
        dup=client.post(path,headers={"Authorization":"Bearer "+TOKEN},json=req)
        item["duplicate_blocked"]=dup.status_code==409 and attempts==before
    else:
        item["error_code"]=data.get("error",{}).get("code","unknown")
    report["cases"].append(item)
    safe_print(item)
    return r.status_code==200 and item.get("duplicate_blocked") is True

def main():
    with tempfile.TemporaryDirectory() as d:
        db=Path(d)/"usage.sqlite3"
        # Use the highest published Beijing tier as a conservative reservation rate.
        cfg=Config(dashscope_api_key=KEY, qwen_base_url="https://dashscope.aliyuncs.com/compatible-mode/v1",
            qwen_model="qwen3-vl-plus", app_access_token=TOKEN, monthly_budget_cny=1.5,
            daily_budget_cny=1.5, input_price_cny_per_mtok=3.0, output_price_cny_per_mtok=30.0,
            pricing_confirmed=True, real_analysis_enabled=True, usage_db_path=str(db),
            max_output_tokens=1536, total_timeout_s=90)
        passed=True
        try:
            with TestClient(create_app(cfg,upstream=real_upstream)) as c:
                assert c.get("/health").json()["status"]=="ready"
                for name,lines,work,diagram,answer,node in cases:
                    rid=str(uuid.uuid4())
                    req={"request_id":rid,"schema_version":1,"subject":"math","grade":5,
                        "knowledge_tree_version":"math-g5-v1","parent_note":"",
                        "candidate_nodes":NODES,"images":[{"role":"original","mime":"image/jpeg",
                            "base64":render(lines,work,diagram)}]}
                    ok=run_case(c,"/v1/analyze",name,req,answer,node)
                    passed=passed and ok
                    # These are different, preplanned synthetic cases, not retries.
                    # Continue past a contract rejection to diagnose all cases; halt on transport/budget errors.
                    if report["cases"][-1]["http_status"] not in (200,422):
                        break
                if len(report["cases"])==3 and all(x["http_status"] in (200,422) for x in report["cases"]):
                    req={"request_id":str(uuid.uuid4()),"schema_version":1,
                        "knowledge_tree_version":"math-g5-v1",
                        "textbook":{"subject_id":"math","grade":5,"semester":1,"publisher":"合成测试","edition":None},
                        "pages":[{"pdf_page_index":2,"image":{"mime":"image/jpeg",
                            "base64":render(["目录","一、小数乘法…………3","二、多边形的面积…………18","三、小数除法…………40"])}}],
                        "knowledge_candidates":[n|{"aliases":[]} for n in NODES]}
                    ok=run_case(c,"/v1/analyze-textbook-catalog","catalog",req)
                    passed=passed and ok
        finally:
            report["upstream_attempts"]=attempts
            if db.exists():
                with sqlite3.connect(db) as conn:
                    report["usage"]=[dict(zip(("status","reserved_or_settled_micros","input_tokens","output_tokens"),r))
                        for r in conn.execute("SELECT status,cost_micros,input_tokens,output_tokens FROM usage_requests ORDER BY created")]
                report["conservative_accounted_cny"]=sum(r["reserved_or_settled_micros"] for r in report["usage"])/1_000_000
                # Official Beijing tier, before discounts/free quota. Unknown usage stays separately reserved.
                nominal=0
                for row in report["usage"]:
                    n,o=row["input_tokens"],row["output_tokens"]
                    if n is None or o is None: continue
                    a,b=(1,10) if n<=32000 else (1.5,15) if n<=128000 else (3,30)
                    nominal+=(n*a+o*b)/1_000_000
                report["known_usage_nominal_cny"]=round(nominal,8)
            report["transport_passed"]=passed and attempts==4 and len(report["cases"])==4
            report["quality_auto_passed"]=report["transport_passed"] and all(
                item.get("answer_match",True) and item.get("primary_node_match",True) and item.get("catalog_match",True) and item.get("needs_clean_image_match",True) and item.get("steps_present",True)
                for item in report["cases"])
            raw=json.dumps(report,ensure_ascii=False,indent=2).replace(KEY,"[REDACTED]").replace(TOKEN,"[REDACTED]")
            (OUT/"report.json").write_text(raw,encoding="utf-8")
            safe_print({"summary":{k:v for k,v in report.items() if k!="cases"}})
        return 0 if report["quality_auto_passed"] else 1

if __name__=="__main__":
    raise SystemExit(main())
