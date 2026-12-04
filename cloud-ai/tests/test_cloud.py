import base64,io,json,sqlite3,unittest,uuid
from PIL import Image
from ehproxy.config import Config
from ehproxy.cloud_core import process,make_payload,valid_config
from ehproxy.cloud_budget import Budget,LimitError
class Cursor:
    def __init__(self,c): self.c=c
    def one(self): return dict(self.c.fetchone())
class Storage:
    def __init__(self):
        self.db=sqlite3.connect(":memory:");self.db.row_factory=sqlite3.Row;self.sql=self;self.syncs=0
    def exec(self,q,*args): return Cursor(self.db.execute(q,args))
    async def sync(self): self.db.commit();self.syncs+=1
def request():
    b=io.BytesIO();Image.new("RGB",(32,32),"white").save(b,"JPEG")
    return {"request_id":str(uuid.uuid4()),"schema_version":1,"subject":"math","grade":5,"knowledge_tree_version":"synthetic-v1",
        "candidate_nodes":[{"id":"n1","name":"计算"}],"parent_note":"","images":[{"role":"original","mime":"image/jpeg","base64":base64.b64encode(b.getvalue()).decode()}]}
def fixture():
    a={"stem_text":"1+2","answer_type":"NUMERIC","error_type":"CALCULATION","evidence_status":"OBSERVED","needs_clean_image":False,
      "original_answer":"2","original_work":None,"correct_answer":"3","error_location":None,"observed_error":None,"possible_cause":None,
      "correct_action":None,"tip":None,"primary_node_id":"n1","solution_steps":["1+2=3"],"knowledge_candidates":["n1"],
      "student_summary":{"where":None,"why":None,"next":None},"confidence":0.8,"warnings":[]}
    return {"model":"qwen3-vl-plus","usage":{"prompt_tokens":1000,"completion_tokens":200},"choices":[{"finish_reason":"stop","message":{"content":json.dumps(a)}}]}
class CloudTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.c=Config(dashscope_api_key="synthetic-only",app_access_token="a"*64,qwen_base_url="https://dashscope.aliyuncs.com/compatible-mode/v1",
            pricing_confirmed=True,real_analysis_enabled=True,daily_budget_cny=2,input_price_cny_per_mtok=3,output_price_cny_per_mtok=30)
        self.s=Storage();self.b=Budget(self.c,self.s,clock=lambda:1796083200);self.calls=0
    async def provider(self,cfg,req):
        self.calls+=1;assert self.s.syncs>=1;assert make_payload(cfg,req)["model"]=="qwen3-vl-plus"
        return fixture()
    async def test_valid_duplicate_restart(self):
        self.assertTrue(valid_config(self.c))
        raw=json.dumps(request()).encode()
        code,data=await process(raw,False,self.c,self.b,self.provider)
        self.assertEqual(code,200);self.assertEqual(data["analysis"]["correct_answer"],"3")
        self.assertEqual(self.b.count("SELECT cost_micros AS n FROM usage_requests"),9000)
        code,_=await process(raw,False,self.c,Budget(self.c,self.s,clock=lambda:1796083200),self.provider)
        self.assertEqual(code,409);self.assertEqual(self.calls,1)
    async def test_bad_image_and_json(self):
        for raw in [b'{"a":1,"a":2}',json.dumps(request()|{"images":[{"role":"original","mime":"image/jpeg","base64":"AAAA"}]}).encode()]:
            code,_=await process(raw,False,self.c,self.b,self.provider);self.assertEqual(code,400)
        self.assertEqual(self.calls,0)
    async def test_unknown_and_budget(self):
        await self.b.reserve("test",600000,1000)
        before=self.b.count("SELECT cost_micros AS n FROM usage_requests")
        await self.b.settle("test","unknown")
        self.assertEqual(self.b.count("SELECT cost_micros AS n FROM usage_requests"),before)
        with self.assertRaises(LimitError): await self.b.reserve("another",600000,1000)
    async def test_wrong_model(self):
        async def bad(cfg,req):
            data=fixture();data["model"]="unapproved";return data
        code,_=await process(json.dumps(request()).encode(),False,self.c,self.b,bad)
        self.assertEqual(code,422);self.assertEqual(self.b.count("SELECT cost_micros AS n FROM usage_requests"),9000)

    async def test_invalid_response_has_rule_without_leaking_text(self):
        async def bad(cfg,req):
            data=fixture()
            a=json.loads(data["choices"][0]["message"]["content"])
            a["primary_node_id"]="unlisted-private-marker"
            data["choices"][0]["message"]["content"]=json.dumps(a)
            return data
        code,data=await process(json.dumps(request()).encode(),False,self.c,self.b,bad)
        self.assertEqual(code,422)
        self.assertEqual(data["error"]["validation_rule"],"node_not_whitelisted")
        self.assertNotIn("unlisted-private-marker",json.dumps(data))
        self.assertIsInstance(data["timing_ms"]["provider"],int)
        self.assertGreaterEqual(data["timing_ms"]["processing"],0)

    async def test_json_mode_uses_structured_output_for_question_only(self):
        from dataclasses import replace
        cfg=replace(self.c,qwen_json_mode=True)
        question=request()
        payload=make_payload(cfg,question)
        self.assertEqual(payload["response_format"],{"type":"json_object"})
        self.assertFalse(payload["enable_thinking"])
        self.assertNotIn("response_format",make_payload(cfg,question|{"catalog":{"subject_id":"math"}}))

    async def test_provider_auxiliary_degradation_still_passes_strict_wire_contract(self):
        async def noisy(cfg,req):
            data=fixture()
            a=json.loads(data["choices"][0]["message"]["content"])
            a.update(solution_steps=["step"]*13,knowledge_candidates=["unlisted","other"],confidence=85)
            data["choices"][0]["message"]["content"]=json.dumps(a)
            return data
        code,data=await process(json.dumps(request()).encode(),False,self.c,self.b,noisy)
        self.assertEqual(code,200)
        a=data["analysis"]
        self.assertEqual(a["correct_answer"],"3")
        self.assertEqual(a["original_answer"],"2")
        self.assertEqual(a["primary_node_id"],"n1")
        self.assertEqual(a["knowledge_candidates"],["n1"])
        self.assertEqual(a["solution_steps"],[])
        self.assertIsNone(a["confidence"])
        self.assertEqual(len(a["warnings"]),3)
        self.assertNotIn("unlisted",json.dumps(data))

    async def test_bad_core_or_truncated_output_remains_rejected_and_cost_is_reported(self):
        for key,value,rule in [("correct_answer",True,"bad_type"),("primary_node_id","unlisted","node_not_whitelisted"),("stem_text",None,"bad_type")]:
            async def bad(cfg,req):
                data=fixture()
                a=json.loads(data["choices"][0]["message"]["content"])
                a[key]=value
                data["choices"][0]["message"]["content"]=json.dumps(a)
                return data
            code,data=await process(json.dumps(request()).encode(),False,self.c,self.b,bad)
            self.assertEqual(code,422)
            self.assertEqual(data["error"]["validation_rule"],rule)
            self.assertEqual(data["usage"]["estimated_cost_cny"],0.009)
        async def truncated(cfg,req):
            data=fixture();data["choices"][0]["finish_reason"]="length";return data
        code,data=await process(json.dumps(request()).encode(),False,self.c,self.b,truncated)
        self.assertEqual(code,422)
        self.assertEqual(data["error"]["code"],"incomplete_response")
        self.assertEqual(data["usage"]["estimated_cost_cny"],0.009)

    async def test_arithmetic_mismatch_never_autofills_incorrect_answer(self):
        async def inconsistent(cfg,req):
            data=fixture()
            a=json.loads(data["choices"][0]["message"]["content"])
            a.update(stem_text="0.024×35=？",original_answer="0.084",correct_answer="0.084",
                     solution_steps=["wrong"],observed_error="wrong",confidence=0.9)
            data["choices"][0]["message"]["content"]=json.dumps(a,ensure_ascii=False)
            return data
        code,data=await process(json.dumps(request()).encode(),False,self.c,self.b,inconsistent)
        self.assertEqual(code,200)
        a=data["analysis"]
        self.assertEqual(a["original_answer"],"0.084")
        self.assertIsNone(a["correct_answer"])
        self.assertIsNone(a["confidence"])
        self.assertEqual(a["solution_steps"],[])
        self.assertIsNone(a["observed_error"])
        self.assertIn("程序验算",a["warnings"][-1])
        self.assertEqual(data["usage"]["estimated_cost_cny"],0.009)
        from ehproxy.contract import validate_response
        self.assertEqual(validate_response(data,data["request_id"],{"n1"})["analysis"],a)

    async def test_page_partial_validation_and_one_billable_request(self):
        self.calls=0
        req=request()|{"operation":"page_analysis"}
        async def provider(cfg,req):
            self.calls+=1
            payload=make_payload(cfg,req)
            self.assertEqual(payload["max_tokens"],4096)
            self.assertEqual(payload["response_format"],{"type":"json_object"})
            data=fixture()
            a=json.loads(data["choices"][0]["message"]["content"])
            items=[{"box":[50,100,950,250],"analysis":a},
                   {"box":[50,300,950,450],"analysis":a|{"primary_node_id":"private-invalid"}},
                   {"box":[50,500,950,650],"analysis":a|{"stem_text":"2+2","correct_answer":"5"}},
                   {"box":[50,100,950,250],"analysis":a}]
            data["choices"][0]["message"]["content"]=json.dumps({"items":items,"more_possible":False})
            return data
        code,data=await process(json.dumps(req).encode(),False,self.c,self.b,provider,is_page=True)
        self.assertEqual(code,200)
        self.assertEqual(data["prompt_version"],"page-v1")
        self.assertEqual(self.calls,1)
        self.assertEqual([i["index"] for i in data["page"]["items"]],[0,2])
        self.assertIsNone(data["page"]["items"][1]["analysis"]["correct_answer"])
        self.assertEqual([i["rule"] for i in data["page"]["rejected"]],["node_not_whitelisted","page_overlap"])
        self.assertTrue(data["page"]["requires_parent_review"])
        self.assertTrue(data["page"]["more_possible"])
        self.assertNotIn("private-invalid",json.dumps(data))
        self.assertEqual(self.b.count("SELECT cost_micros AS n FROM usage_requests"),9000)
        code,_=await process(json.dumps(req).encode(),False,self.c,self.b,provider,is_page=True)
        self.assertEqual(code,409)
        self.assertEqual(self.calls,1)

    async def test_narrow_jpeg_and_page_correct_candidate_filter(self):
        req=request()|{"operation":"page_analysis"}
        b=io.BytesIO();Image.new("RGB",(128,1400),"white").save(b,"JPEG")
        req["images"][0]["base64"]=base64.b64encode(b.getvalue()).decode()
        async def synthetic(cfg,req):
            self.calls+=1
            d=fixture();a=json.loads(d["choices"][0]["message"]["content"])
            d["choices"][0]["message"]["content"]=json.dumps({"items":[
                {"box":[50,100,950,130],"analysis":a},
                {"box":[50,300,950,330],"analysis":a|{"original_answer":"3","observed_error":"无错误"}},
                {"box":[50,500,950,530],"analysis":a|{"original_answer":"3","observed_error":"原计算过程有错误后订正"}}
            ],"more_possible":False},ensure_ascii=False)
            return d
        code,data=await process(json.dumps(req).encode(),False,self.c,self.b,synthetic,is_page=True)
        self.assertEqual(code,200)
        self.assertEqual(self.calls,1)
        self.assertEqual([x["index"] for x in data["page"]["items"]],[0,2])
        self.assertEqual(data["page"]["rejected"],[{"index":1,"rule":"page_no_wrong_evidence"}])
        self.assertTrue(data["page"]["more_possible"])

    async def test_page_bad_request_never_calls_provider(self):
        for req in [request(),request()|{"operation":"page_analysis","images":request()["images"]*2}]:
            code,_=await process(json.dumps(req).encode(),False,self.c,self.b,self.provider,is_page=True)
            self.assertEqual(code,400)
        self.assertEqual(self.calls,0)

    async def test_page_empty_result_and_truncated_output(self):
        async def empty(cfg,req):
            d=fixture()
            d["choices"][0]["message"]["content"]='{"items":[],"more_possible":true}'
            return d
        code,data=await process(json.dumps(request()|{"operation":"page_analysis"}).encode(),False,self.c,self.b,empty,is_page=True)
        self.assertEqual(code,200)
        self.assertEqual(data["page"]["items"],[])
        async def truncated(cfg,req):
            d=fixture();d["choices"][0]["finish_reason"]="length";return d
        code,data=await process(json.dumps(request()|{"operation":"page_analysis"}).encode(),False,self.c,self.b,truncated,is_page=True)
        self.assertEqual(code,422)
        self.assertEqual(data["error"]["code"],"incomplete_response")
