import tempfile
import unittest
from pathlib import Path
from parity_report import CHECKS, collect, report

class EvidenceGateTest(unittest.TestCase):
    def test_empty_evidence_is_blocked(self):
        r = report({}, "test")
        self.assertEqual(r["counts"]["PASS"], 0)
        self.assertEqual(r["full_release"], "BLOCKED")

    def test_host_pass_does_not_qualify_release(self):
        tests = {(c,m): ["PASS"] for _,_,_,c,m in CHECKS}
        r = report(tests, "test")
        self.assertEqual(r["counts"]["PASS"], len(CHECKS))
        self.assertEqual(r["full_release"], "BLOCKED")

    def test_missing_skipped_duplicate_and_failure_are_not_pass(self):
        keys = [(c,m) for _,_,_,c,m in CHECKS[:4]]
        tests = {keys[0]: ["PASS","FAIL"], keys[1]: ["BLOCKED"],
                 keys[2]: ["PASS","PASS"]}
        r = report(tests,"test")
        self.assertEqual([x["status"] for x in r["checks"][:4]],
                         ["FAIL","BLOCKED","BLOCKED","BLOCKED"])

    def test_xml_reader(self):
        with tempfile.TemporaryDirectory() as folder:
            p = Path(folder)/"TEST-sample.xml"
            p.write_text('<testsuite><testcase classname="C" name="good"/>'
                         '<testcase classname="C" name="skip"><skipped/></testcase>'
                         '<testcase classname="C" name="bad"><failure/></testcase></testsuite>')
            self.assertEqual(collect(Path(folder)), {
                ("C","good"): ["PASS"], ("C","skip"): ["BLOCKED"], ("C","bad"): ["FAIL"]})

if __name__ == "__main__":
    unittest.main()
