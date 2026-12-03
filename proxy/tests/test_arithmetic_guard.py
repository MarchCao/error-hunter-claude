import unittest
from fractions import Fraction
from ehproxy.arithmetic_guard import _exact, crosscheck_arithmetic

class ArithmeticGuardTests(unittest.TestCase):
    def test_exact(self):
        for text, expected in [("0.024×35=？","0.84"),("3.6÷0.4","9"),
            ("（2.5＋1.5）×3","12"),("1+2×3","7"),("8÷4÷2","1"),("0.1+0.2","0.3"),
            ("7-(-2)","9"),("１２．５×０．８＝","10")]:
            with self.subTest(text=text): self.assertEqual(_exact(text),Fraction(expected))
    def test_skip_ambiguous_or_invalid(self):
        for text in ["1/3","2/0","2 3+1","2**3","2+3=5","1+2;3+4","2米+3米","根据24×35=840","3²+1",
                     "请计算 2+3","1e3+2","1+2\n3+4","(1+2","1+" ,"1234567890123+1","("*12+"1+2"+")"*12]:
            with self.subTest(text=text): self.assertIsNone(_exact(text))
    def test_mismatch_does_not_replace_evidence_or_guess_ocr(self):
        a={"answer_type":"NUMERIC","needs_clean_image":False,"stem_text":"0.024×35=？","correct_answer":"0.084",
           "original_answer":"0.084","original_work":"原作答","primary_node_id":"n1","warnings":[],"confidence":.9,
           "solution_steps":["wrong"],"observed_error":"wrong","student_summary":{"where":"wrong"}}
        env={"analysis":a,"request_id":"synthetic"}
        r=crosscheck_arithmetic(env)["analysis"]
        self.assertIsNone(r["correct_answer"]);self.assertIsNone(r["confidence"])
        self.assertEqual(r["solution_steps"],[]);self.assertEqual(r["error_type"],"UNKNOWN")
        self.assertEqual(r["original_answer"],a["original_answer"]);self.assertEqual(r["original_work"],a["original_work"])
        self.assertEqual(r["primary_node_id"],"n1");self.assertEqual(len(r["warnings"]),1)
        self.assertEqual(a["correct_answer"],"0.084")
        for changed in [a|{"correct_answer":"0.840"},a|{"stem_text":"1/3"},a|{"needs_clean_image":True},a|{"answer_type":"MULTI_PART"}]:
            e={"analysis":changed};self.assertIs(crosscheck_arithmetic(e),e)
