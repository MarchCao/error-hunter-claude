import base64
import concurrent.futures
import io
import json
import sqlite3
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path
from uuid import uuid4
from fastapi.testclient import TestClient
from PIL import Image
from ehproxy.app import create_app, make_payload
from ehproxy.budget import Budget, LimitError
from ehproxy.config import Config
from ehproxy.contract import ContractError, load_json, validate_response

FIXTURES = Path(__file__).resolve().parents[2] / "fixtures" / "contract"
TOKEN = "synthetic-test-token-123456"
AUTH = {"Authorization": "Bearer " + TOKEN}

class ProxyTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.cfg = Config(dashscope_api_key="synthetic-not-a-key", qwen_base_url="https://dashscope.aliyuncs.com/compatible-mode/v1",
                          app_access_token=TOKEN, pricing_confirmed=True, real_analysis_enabled=True,
                          usage_db_path=str(Path(self.tmp.name) / "meta.sqlite3"))
        self.fixture = json.loads((FIXTURES / "accept_q2_decimal_division.json").read_text())
        out = io.BytesIO()
        Image.new("RGB", (100, 80), "white").save(out, format="JPEG")
        self.req = {"request_id": str(uuid4()), "schema_version": 1, "subject": "math", "grade": 5,
                    "knowledge_tree_version": "test-v1", "parent_note": "", "candidate_nodes": self.fixture["request"]["candidate_nodes"],
                    "images": [{"role": "original", "mime": "image/jpeg", "base64": base64.b64encode(out.getvalue()).decode()}]}
        self.calls = 0

    def tearDown(self):
        self.tmp.cleanup()

    async def upstream(self, cfg, req):
        self.calls += 1
        return {"model": cfg.qwen_model, "usage": {"prompt_tokens": 1200, "completion_tokens": 200},
                "choices": [{"finish_reason": "stop", "message": {"content": json.dumps(self.fixture["response"]["analysis"])}}]}

    def client(self, cfg=None, upstream=None):
        return TestClient(create_app(cfg or self.cfg, upstream or self.upstream))

    def test_shared_contract_fixtures(self):
        for name in json.loads((FIXTURES / "index.json").read_text())["files"]:
            fixture = json.loads((FIXTURES / name).read_text())
            req = fixture["request"]
            with self.subTest(name=name):
                response = fixture.get("response")
                if fixture["expect"] == "accept":
                    self.assertIsInstance(validate_response(response, req["request_id"], {n["id"] for n in req["candidate_nodes"]}, req.get("allow_mock", False)), dict)
                else:
                    with self.assertRaises(ContractError) as ctx:
                        if not isinstance(response, dict):
                            response = load_json(response if isinstance(response, str) else fixture.get("response_raw", "not-json"))
                        validate_response(response, req["request_id"], {n["id"] for n in req["candidate_nodes"]}, req.get("allow_mock", False))
                    self.assertEqual(ctx.exception.rule, fixture["rule"])

    def test_real_path_success_and_idempotent_after_restart(self):
        with self.client() as c:
            self.assertEqual(c.get("/health").json()["upstream_verified"], False)
            self.assertEqual(c.post("/v1/analyze", json=self.req).status_code, 401)
            result = c.post("/v1/analyze", headers=AUTH, json=self.req)
            self.assertEqual(result.status_code, 200, result.text)
            self.assertEqual(result.json()["source"], "real")
            self.assertEqual(result.json()["provider"], "dashscope")
        with self.client() as c:
            self.assertEqual(c.post("/v1/analyze", headers=AUTH, json=self.req).status_code, 409)
        self.assertEqual(self.calls, 1)
        with sqlite3.connect(self.cfg.usage_db_path) as db:
            row = db.execute("SELECT status,cost_micros,input_tokens,output_tokens FROM usage_requests").fetchone()
        self.assertEqual(row, ("success", 18000, 1200, 200))
        self.assertNotIn(self.req["images"][0]["base64"].encode(), Path(self.cfg.usage_db_path).read_bytes())

    def test_disabled_and_mock_and_missing_credentials_never_call(self):
        for cfg in [replace(self.cfg, real_analysis_enabled=False), replace(self.cfg, mock_mode=True),
                    replace(self.cfg, dashscope_api_key=""), replace(self.cfg, pricing_confirmed=False),
                    replace(self.cfg, input_price_cny_per_mtok=0)]:
            with self.client(cfg) as c:
                self.assertEqual(c.post("/v1/analyze", headers=AUTH, json=self.req).status_code, 503)
        self.assertEqual(self.calls, 0)

    def test_invalid_image_and_low_budget_fail_before_call(self):
        with self.client() as c:
            bad = self.req | {"images": [{"role":"original","mime":"image/jpeg","base64":"not a jpeg"}]}
            self.assertEqual(c.post("/v1/analyze", headers=AUTH, json=bad).status_code, 400)
        with self.client(replace(self.cfg, monthly_budget_cny=.0001)) as c:
            self.assertEqual(c.post("/v1/analyze", headers=AUTH, json=self.req).status_code, 429)
        self.assertEqual(self.calls, 0)

    def test_concurrent_duplicate_reserves_once(self):
        b = Budget(self.cfg)
        def reserve(_):
            try:
                b.reserve(self.req["request_id"], 100, 100)
                return 200
            except LimitError as e:
                return e.status
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            self.assertEqual(sorted(pool.map(reserve, range(4))), [200, 409, 409, 409])

    def test_invalid_model_output_settles_and_never_retries(self):
        async def invalid(cfg, req):
            data = await self.upstream(cfg, req)
            data["choices"][0]["message"]["content"] = "{}"
            return data
        with self.client(upstream=invalid) as c:
            self.assertEqual(c.post("/v1/analyze", headers=AUTH, json=self.req).status_code, 422)
            self.assertEqual(c.post("/v1/analyze", headers=AUTH, json=self.req).status_code, 409)
        self.assertEqual(self.calls, 1)

    def test_unknown_failure_retains_reservation(self):
        async def broken(cfg, req):
            self.calls += 1
            raise TimeoutError()
        with self.client(upstream=broken) as c:
            self.assertEqual(c.post("/v1/analyze", headers=AUTH, json=self.req).status_code, 504)
            self.assertEqual(c.post("/v1/analyze", headers=AUTH, json=self.req).status_code, 409)
        with sqlite3.connect(self.cfg.usage_db_path) as db:
            status, cost = db.execute("SELECT status,cost_micros FROM usage_requests").fetchone()
        self.assertEqual(status, "unknown")
        self.assertGreater(cost, 0)

    def test_payload_does_not_send_request_or_child_identity(self):
        payload = make_payload(self.cfg, self.req | {"child_id": "PRIVATE_CHILD"})
        self.assertEqual(payload["max_tokens"], self.cfg.max_output_tokens)
        self.assertIn("data:image/jpeg;base64,", str(payload))
        self.assertNotIn("PRIVATE_CHILD", str(payload))
        self.assertNotIn(self.req["request_id"], str(payload))

    def test_catalog_shares_budget_and_idempotency_and_only_selected_pages(self):
        rid = self.req["request_id"]
        catalog_req = {"request_id": rid, "schema_version": 1, "knowledge_tree_version": "test-v1",
            "textbook": {"subject_id": "math", "grade": 5, "semester": 1, "publisher": "synthetic", "edition": None},
            "pages": [{"pdf_page_index": 2, "image": {"mime":"image/jpeg","base64":self.req["images"][0]["base64"]}}],
            "knowledge_candidates": [n | {"aliases": []} for n in self.req["candidate_nodes"]]}
        async def catalog_upstream(cfg, req):
            self.calls += 1
            payload = make_payload(cfg, req)
            assert len(req["images"]) == 1
            assert req["catalog"]["pdf_page_indices"] == [2]
            assert rid not in str(payload)
            result = {"chapters":[{"name":"合成目录","printed_page":None,"confidence":0.8,
                "knowledge_node_ids":[req["candidate_nodes"][0]["id"]],"sections":[]}],"unrecognized_items":[]}
            return {"model":cfg.qwen_model,"usage":{"prompt_tokens":100,"completion_tokens":100},
                "choices":[{"finish_reason":"stop","message":{"content":json.dumps(result)}}]}
        with self.client(upstream=catalog_upstream) as c:
            self.assertEqual(c.post("/v1/analyze-textbook-catalog",json=catalog_req).status_code,401)
            response = c.post("/v1/analyze-textbook-catalog",headers=AUTH,json=catalog_req)
            self.assertEqual(response.status_code,200,response.text)
            self.assertEqual(response.json()["catalog"]["chapters"][0]["printed_page"],None)
            self.assertEqual(response.json()["source"],"real")
            self.assertEqual(c.post("/v1/analyze",headers=AUTH,json=self.req).status_code,409)
            self.assertEqual(self.calls,1)
            bad = catalog_req | {"request_id":str(uuid4()),"pages":catalog_req["pages"]*2}
            self.assertEqual(c.post("/v1/analyze-textbook-catalog",headers=AUTH,json=bad).status_code,400)
            self.assertEqual(self.calls,1)

    def test_catalog_rejects_unknown_nodes_and_nested_overflow(self):
        from ehproxy.catalog import validate_catalog_result
        entry = {"name":"chapter","printed_page":1,"confidence":0.5,"knowledge_node_ids":[],"sections":[]}
        for bad in [entry | {"knowledge_node_ids":["unknown"]}, entry | {"printed_page":0},
                    entry | {"confidence":1.1}, entry | {"sections":[entry | {"sections":[entry | {"sections":[entry]}]}]}]:
            with self.assertRaises(ContractError):
                validate_catalog_result({"chapters":[bad],"unrecognized_items":[]},set())

    def test_provider_numeric_answer_adapter_preserves_strict_public_contract(self):
        from ehproxy.answer_adapter import normalize_answers
        original = self.fixture["response"]["analysis"] | {
            "answer_type":"NUMERIC", "original_answer":0.9, "correct_answer":9}
        self.assertEqual(normalize_answers(original)["original_answer"],"0.9")
        self.assertEqual(normalize_answers(original)["correct_answer"],"9")
        self.assertEqual(original["correct_answer"],9)
        self.assertIs(normalize_answers(original | {"correct_answer":True})["correct_answer"],True)
        self.assertEqual(normalize_answers(original | {"correct_answer":[9]})["correct_answer"],[9])
        self.assertEqual(normalize_answers(original | {"correct_answer":10**16})["correct_answer"],10**16)
        self.assertEqual(normalize_answers(original | {"answer_type":"TEXT"})["correct_answer"],9)
        async def actual_shape(cfg,req):
            data = await self.upstream(cfg,req)
            data["choices"][0]["message"]["content"] = json.dumps(original)
            return data
        with self.client(upstream=actual_shape) as c:
            r=c.post("/v1/analyze",headers=AUTH,json=self.req)
            self.assertEqual(r.status_code,200,r.text)
            self.assertEqual(r.json()["analysis"]["correct_answer"],"9")
            self.assertEqual(r.json()["analysis"]["original_answer"],"0.9")
            self.assertEqual(r.json()["prompt_version"],"analyze-v3")
        bad = self.fixture["response"] | {"analysis":original}
        with self.assertRaises(ContractError):
            validate_response(bad,bad["request_id"],{n["id"] for n in self.req["candidate_nodes"]})

    def test_provider_short_advice_and_explicit_diagram_guard(self):
        from ehproxy.answer_adapter import adapt_analysis
        a = self.fixture["response"]["analysis"] | {
            "stem_text":"根据图中的数据，求梯形面积。", "needs_clean_image":False,
            "tip":"一个确实很长的提示"*6,
            "student_summary":{"where":"错点","why":"可能原因"*12,"next":"下次注意"}}
        changed = adapt_analysis(a)
        self.assertTrue(changed["needs_clean_image"])
        self.assertIsNone(changed["tip"])
        self.assertIsNone(changed["student_summary"]["why"])
        self.assertEqual(changed["student_summary"]["where"],"错点")
        self.assertEqual(changed["correct_answer"],a["correct_answer"])
        self.assertEqual(len(changed["warnings"]),len(a["warnings"])+3)
        self.assertFalse(a["needs_clean_image"])
        self.assertEqual(adapt_analysis(a | {"tip":"<script>"+"x"*100})["tip"],"<script>"+"x"*100)
        self.assertEqual(adapt_analysis(a | {"tip":True})["tip"],True)
        self.assertFalse(adapt_analysis(a | {"stem_text":"梯形上底6，下底12，高4，求面积"})["needs_clean_image"])
        async def actual_shape(cfg,req):
            data = await self.upstream(cfg,req)
            data["choices"][0]["message"]["content"] = json.dumps(a)
            return data
        with self.client(upstream=actual_shape) as c:
            r=c.post("/v1/analyze",headers=AUTH,json=self.req)
            self.assertEqual(r.status_code,200,r.text)
            self.assertTrue(r.json()["analysis"]["needs_clean_image"])
            self.assertIsNone(r.json()["analysis"]["tip"])


class ProviderAuxiliaryAdapterTests(unittest.TestCase):
    def test_noisy_auxiliary_output_and_core_rejection(self):
        from ehproxy.answer_adapter import adapt_analysis
        from ehproxy.contract import validate_response,ContractError
        fixture=json.loads((FIXTURES/"accept_q2_decimal_division.json").read_text(encoding="utf-8"))
        response=fixture["response"]
        allowed={n["id"] for n in fixture["request"]["candidate_nodes"]}
        a=response["analysis"]
        noisy=a|{"solution_steps":["step"]*13,"knowledge_candidates":["unknown"],"confidence":85}
        normalized=adapt_analysis(noisy,allowed)
        validated=validate_response(response|{"analysis":normalized},response["request_id"],allowed)
        self.assertEqual(validated["analysis"]["correct_answer"],a["correct_answer"])
        self.assertEqual(validated["analysis"]["knowledge_candidates"],[a["primary_node_id"]])
        self.assertIsNone(validated["analysis"]["confidence"])
        self.assertEqual(validated["analysis"]["solution_steps"],[])
        for bad in [noisy|{"correct_answer":True},noisy|{"primary_node_id":"unknown"},noisy|{"stem_text":None}]:
            with self.assertRaises(ContractError):
                validate_response(response|{"analysis":adapt_analysis(bad,allowed)},response["request_id"],allowed)
