"""Offline acceptance fixture. No network, real pupil data, credentials or AI billing.
Usage: python tools/page_acceptance.py generate /tmp/eh-page
       python tools/page_acceptance.py score /tmp/eh-page/expected.json response.json
       python tools/page_acceptance.py self-test
"""
import argparse
import json
import re
from fractions import Fraction
from pathlib import Path

ROWS = [
    ("L1", "2/7 × 5/9", "10/63", "10/63", None),
    ("L2", "7/12 × 6/7", "7/12", "1/2", None),
    ("L3", "3/7 × 5/6", "5/14", "5/14", None),
    ("L4", "3/5 × 3/13", "15/65", "9/65", "9/65"),
    ("R1", "14 × 3/6", "7", "7", None),
    ("R2", "20 × 7/10", "14", "14", None),
    ("R3", "5/2 × 1/5", "1/10", "1/2", None),
    ("R4", "0.024 × 35", "0.084", "0.84", None),
]

def expected():
    rows = []
    for i, (qid, stem, original, answer, correction) in enumerate(ROWS):
        x = 55 if i < 4 else 540
        y = 120 + (i % 4) * 200
        rows.append(dict(id=qid, stem=stem, original=original, answer=answer,
            correction=correction, wrong=Fraction(original)!=Fraction(answer),
            box=[x,y,x+405,y+130]))
    return rows

def generate(directory):
    from PIL import Image, ImageDraw, ImageFont
    directory.mkdir(parents=True, exist_ok=True)
    image=Image.new("RGB",(1800,1800),"white")
    d=ImageDraw.Draw(image)
    font=ImageFont.truetype("DejaVuSans.ttf",42)
    title=ImageFont.truetype("DejaVuSans.ttf",56)
    d.text((70,45),"Synthetic math worksheet",font=title,fill="black")
    d.line((900,180,900,1680),fill="#d1d5db",width=3)
    for row in expected():
        l,t,r,b=[round(v*1.8) for v in row["box"]]
        d.text((l+12,t+12),row["id"]+". "+row["stem"]+" = "+row["original"],font=font,fill="#111111")
        if row["wrong"]:
            d.line((r-65,t+105,r-20,t+150),fill="#bc2020",width=7)
            d.line((r-20,t+105,r-65,t+150),fill="#bc2020",width=7)
            if row["correction"]:
                d.text((l+105,t+85),"Correction: "+row["correction"],font=font,fill="#bc2020")
        else:
            d.line((r-65,t+122,r-48,t+147,r-18,t+100),fill="#bc2020",width=7)
        d.line((l,b,r,b),fill="#ededed",width=2)
    image.save(directory/"worksheet.jpg","JPEG",quality=95)
    (directory/"expected.json").write_text(json.dumps(expected(),ensure_ascii=False,indent=2),encoding="utf-8")

def intersection(a,b):
    return max(0,min(a[2],b[2])-max(a[0],b[0]))*max(0,min(a[3],b[3])-max(a[1],b[1]))

def area(b):
    return (b[2]-b[0])*(b[3]-b[1])

def same_number(a,b):
    try:
        return isinstance(a,str) and len(a)<100 and Fraction(a.strip())==Fraction(b)
    except (ValueError,ZeroDivisionError):
        return False

def normalize_stem(v):
    return re.sub(r"[\s=？?]+","",str(v)).replace("×","*").replace("÷","/")

def score(rows, response):
    page=response["page"]
    hits=set(); false_positive=[]; bad_answers=[]; bad_stems=[]; bad_boxes=[]
    for item in page["items"]:
        index=item["index"]; a=item["analysis"]; box=item["box"]
        if (len(box)!=4 or any(type(v) is not int or not 0<=v<=1000 for v in box)
                or area(box)<=0 or box[0]>=box[2] or box[1]>=box[3]):
            bad_boxes.append(index);continue
        covered=[r for r in rows if intersection(r["box"],box)/area(r["box"])>=0.40]
        if len(covered)!=1:
            bad_boxes.append(index);continue
        row=covered[0]
        # Penalize duplicated questions and crops extending across multiple problems.
        if not row["wrong"] or row["id"] in hits:
            false_positive.append(index);continue
        overlap=intersection(row["box"],box)
        if overlap/area(box)<0.50:
            bad_boxes.append(index);continue
        hits.add(row["id"])
        if not (same_number(a.get("original_answer"),row["original"]) and same_number(a.get("correct_answer"),row["answer"])):
            bad_answers.append(row["id"])
        if normalize_stem(a.get("stem_text"))!=normalize_stem(row["stem"]):
            bad_stems.append(row["id"])
    wrong={r["id"] for r in rows if r["wrong"]}
    missed=sorted(wrong-hits)
    n=len(page["items"])
    result=dict(expected_wrong=len(wrong),detected=len(hits),returned=n,
        precision=round(len(hits)/n,4) if n else 0.0,
        recall=round(len(hits)/len(wrong),4) if wrong else 1.0,
        missed=missed,false_positive=false_positive,bad_boxes=bad_boxes,bad_answers=bad_answers,bad_stems=bad_stems,
        rejected_count=len(page.get("rejected",[])),more_possible=page.get("more_possible"))
    result["passed"]=not any((missed,false_positive,bad_boxes,bad_answers,bad_stems,page.get("rejected",[]))) and page.get("requires_parent_review") is True
    return result

def self_test():
    rows=expected()
    items=[dict(index=i,box=r["box"],analysis=dict(stem_text=r["stem"],original_answer=r["original"],correct_answer=r["answer"]))
           for i,r in enumerate(rows) if r["wrong"]]
    envelope=dict(page=dict(items=items,rejected=[],more_possible=False,requires_parent_review=True))
    assert score(rows,envelope)["passed"]
    bad=dict(page=envelope["page"]|{"items":items[:-1]})
    assert score(rows,bad)["missed"]==["R4"]
    merged=dict(page=envelope["page"]|{"items":[items[0]|{"box":[0,0,1000,1000]}]+items[1:]})
    assert score(rows,merged)["bad_boxes"]==[items[0]["index"]]
    extra=items+[dict(index=9,box=rows[0]["box"],analysis={})]
    assert score(rows,dict(page=envelope["page"]|{"items":extra}))["false_positive"]==[9]
    wrong_answer=items[1]|{"analysis":items[1]["analysis"]|{"original_answer":"9/65"}}
    assert score(rows,dict(page=envelope["page"]|{"items":[items[0],wrong_answer]+items[2:]}))["bad_answers"]==["L4"]
    print("PASS: fixture scorer detects misses, merged boxes, correct-question false positives and correction confusion")

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    sub=parser.add_subparsers(dest="cmd",required=True)
    g=sub.add_parser("generate");g.add_argument("directory",type=Path)
    s=sub.add_parser("score");s.add_argument("expected",type=Path);s.add_argument("response",type=Path)
    sub.add_parser("self-test")
    args=parser.parse_args()
    if args.cmd=="generate": generate(args.directory)
    elif args.cmd=="self-test": self_test()
    else:
        result=score(json.loads(args.expected.read_text()),json.loads(args.response.read_text()))
        print(json.dumps(result,ensure_ascii=False,indent=2))
        raise SystemExit(0 if result["passed"] else 1)
if __name__=="__main__":
    main()
