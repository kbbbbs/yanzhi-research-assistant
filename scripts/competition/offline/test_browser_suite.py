"""Offline checks for the acceptance harness. No product or browser process is launched."""
import copy
import json
import re
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import browser_suite as bs

class BrowserSuiteTests(unittest.TestCase):
    def test_cli_pattern_matches_whole_filename_instead_of_live_suffix(self):
        pattern, = bs.spec_filters({"workspace.spec.js"})
        self.assertRegex("/tmp/run/e2e/workspace.spec.js", pattern)
        for leaf in ("live-workspace.spec.js", "workspaceXspec.js", "workspace.spec.js.bak"):
            self.assertIsNone(re.search(pattern, "/tmp/run/e2e/"+leaf))

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.front = self.base / "research-frontend"
        for name in ["package.json","package-lock.json","index.html","vite.config.js","playwright.config.js",
                     "src/main.js","src/components/S.vue","src/s.css","test/one.test.js","e2e/mock.spec.js",
                     "e2e/live-d06.spec.js","e2e/live-workspace.spec.js","e2e/live-verification.spec.js",
                     ".env.local","node_modules/pkg/index.js","src/.env","test-results/injected.js","src/secret.pem"]:
            p = self.front / name
            p.parent.mkdir(exist_ok=True, parents=True)
            p.write_text("source", encoding="utf-8")

    def test_snapshot_contains_only_source_tests_lock_and_reviewed_configs(self):
        target = self.base / "inputs/ui"
        bs.freeze(self.front, target)
        bs.match(self.front, target)
        self.assertEqual(13,len([p for p in target.rglob("*") if p.is_file()]))
        for name in [".env.local","node_modules","test-results","src/.env","src/secret.pem"]:
            self.assertFalse((target/name).exists())
        (target/"extra.txt").touch()
        with self.assertRaises(ValueError): bs.match(self.front, target)
        (target/"extra.txt").unlink()
        (self.front/"src/components/S.vue").write_text("changed", encoding="utf-8")
        with self.assertRaises(ValueError): bs.match(self.front, target)

    def test_missing_live_regression_prevents_freeze(self):
        (self.front/"e2e/live-d06.spec.js").unlink()
        with self.assertRaises(ValueError): bs.freeze(self.front, self.base/"ui")

    def test_tap_requires_complete_no_skip_run(self):
        tap = "1..32\n# tests 32\n# suites 0\n# pass 32\n# fail 0\n# cancelled 0\n# skipped 0\n# todo 0\n"
        self.assertEqual(32, bs.check_tap(tap))
        for bad in ["", tap.replace("32","31"),tap.replace("skipped 0","skipped 1"),
                    tap.replace("pass 32","pass 31"),tap.replace("todo 0","todo 2"),tap+tap]:
            with self.assertRaises(ValueError): bs.check_tap(bad)

    def test_check_individual_browser_results_not_just_top_level_counts(self):
        specs = sorted(bs.LIVE)
        def suite(name):
            return dict(file="e2e/"+name, suites=[dict(specs=[dict(title="case",ok=True,
                   tests=[dict(status="expected", expectedStatus="passed",results=[dict(status="passed",retry=0)])])])])
        report = dict(errors=[],suites=[suite(n) for n in specs],
                      stats=dict(expected=3,unexpected=0,flaky=0,skipped=0))
        self.assertEqual(3,bs.check_playwright(report,specs,3))
        for case in ("retry","skipped","zero","absent","error","wrong","failed","duplicate"):
            bad = copy.deepcopy(report)
            test = bad["suites"][0]["suites"][0]["specs"][0]["tests"][0]
            if case == "retry": test["results"][0]["retry"] = 1
            if case == "skipped": test["results"][0]["status"] = "skipped"
            if case == "zero": test["results"].clear()
            if case == "absent": bad["suites"].pop()
            if case == "error": bad["errors"].append("crashed")
            if case == "wrong": bad["suites"][0]["file"]="e2e/other.spec.js"
            if case == "failed": test["expectedStatus"]="failed"
            if case == "duplicate": bad["suites"][0]=bad["suites"][1]
            with self.subTest(case=case), self.assertRaises(ValueError):
                bs.check_playwright(bad,specs,3)

    def test_receipt_requires_two_distinct_downloads_without_cross_contamination(self):
        files = {"核验稿.md":"2.80 测试组乙 2022 D2.txt","工作稿.md":"9.99 待核"}
        for name,text in files.items():
            (self.base/name).write_text(text,encoding="utf-8")
        self.assertEqual(set(files),set(bs.downloads(self.base)))
        for bad in ["9.99","3.00","D1.txt"]:
            (self.base/"核验稿.md").write_text(files["核验稿.md"]+bad,encoding="utf-8")
            with self.assertRaises(ValueError):bs.downloads(self.base)
        (self.base/"核验稿.md").write_text(files["核验稿.md"],encoding="utf-8")
        (self.base/"工作稿.md").unlink()
        with self.assertRaises(ValueError):bs.downloads(self.base)

    def test_wrong_image_dependencies_rejected_before_issuing_browser_commands(self):
        with patch.object(bs,"DEPS",self.base/"no-deps"), patch.object(bs.subprocess,"run") as proc:
            with self.assertRaises(ValueError): bs.dependencies(self.front)
            proc.assert_not_called()

    def test_external_environment_is_not_propagated_to_browser(self):
        env=bs.browser_env({"HOME":"/tmp/run","PATH":"/bin","AI_GENERATION_API_KEY":"dummy","HTTPS_PROXY":"dummy"})
        self.assertEqual("true",env["npm_config_offline"])
        self.assertEqual("1",env["CI"])
        self.assertNotIn("AI_GENERATION_API_KEY",env)
        self.assertNotIn("HTTPS_PROXY",env)
        self.assertNotIn("RESEARCH_LIVE_TEST",env)

    def test_writable_cache_directory_does_not_modify_source_or_import_host_modules(self):
        deps = self.base/"image"
        for name in [".bin", "vite", ".vite", ".vite-temp", "@playwright"]:
            (deps/"node_modules"/name).mkdir(parents=True)
        before = (self.front/"vite.config.js").read_bytes()
        with patch.object(bs,"DEPS",deps), patch.object(Path,"symlink_to") as bind:
            bs.link_modules(self.base / "fresh")
        self.assertEqual({".bin","vite","@playwright"},{c.args[0].name for c in bind.call_args_list})
        self.assertEqual(before,(self.front/"vite.config.js").read_bytes())

    def make_writing_evidence(self):
        return dict(mixed=[422,"NOT_ADOPTABLE"],unchanged=True,lostResponse=True,
                    replay=[200,200],sameReceipt=True,sameKey=True,keyConflict=[409,"KEY_CONFLICT"],
                    inserted=2,afterReplay=2,oldTicket=[409,"REV_CONFLICT"],emptyVerified=False,
                    noTicket=True)

    def test_writing_has_no_success_without_independent_negative_cases(self):
        path = self.base/"writing-safety.json"
        evidence = self.make_writing_evidence()
        path.write_text(json.dumps(evidence))
        self.assertEqual(bs.digest(path),bs.writing_receipt(self.base))
        for key in evidence:
            path.write_text(json.dumps({k:v for k,v in evidence.items() if k!=key}))
            with self.assertRaises(ValueError): bs.writing_receipt(self.base)
        for key,bad in (("oldTicket",[200,"OK"]),("emptyVerified",True),("sameKey",1),
                        ("afterReplay",4),("extra","unreviewed")):
            path.write_text(json.dumps({**evidence,key:bad}))
            with self.assertRaises(ValueError): bs.writing_receipt(self.base)

    def test_summary_requires_live_artifacts_and_test_counts(self):
        for name, txt in (("核验稿.md","2.80 测试组乙 2022 D2.txt"),("工作稿.md","待核 9.99")):
            (self.base/name).write_text(txt,encoding="utf-8")
        (self.base/"live-research-chart.png").write_bytes(b"\x89PNG\r\n\x1a\nother")
        report=dict(ui_unit=32,ui_mock=72,ui_build=True,ui_live=5,downloads=bs.downloads(self.base),
                    chart=bs.digest(self.base/"live-research-chart.png"))
        for name, last, sha in bs.D02:
            (self.base/(name+".json")).write_text(json.dumps(dict(sourceSha256=sha,rows=4,adoptable=False,
                verificationStatus="REVIEW_REQUIRED",statistics={"NLL_bits_per_dim":{"lastMinusFirst":last-4.06}})))
            (self.base/(name+".md")).write_text("图注待核",encoding="utf-8")
        report["d02"] = bs.chart_receipts(self.base)
        (self.base/"writing-safety.json").write_text(json.dumps(self.make_writing_evidence()))
        report["writing"] = bs.writing_receipt(self.base)
        bs.verify_receipt(report,self.base)
        for k,v in (("ui_live",4),("ui_mock",71),("ui_build",False),("ui_unit",0),("downloads",{}),("chart","")):
            with self.assertRaises(ValueError):
                bs.verify_receipt(dict(report,**{k:v}),self.base)
        with self.assertRaises(ValueError):
            bs.verify_receipt(dict(report,writing="changed"),self.base)
        changed = self.base/"WrongRow.csv.json"
        value = json.loads(changed.read_text())
        for changes in ({"adoptable":True},{"sourceSha256":bs.D02[0][2]},{"verificationStatus":"VERIFIED"},
                        {"statistics":{"NLL_bits_per_dim":{"lastMinusFirst":-1.07}}}):
            changed.write_text(json.dumps({**value,**changes}))
            with self.assertRaises(ValueError):
                bs.chart_receipts(self.base)

if __name__=="__main__":
    unittest.main()
