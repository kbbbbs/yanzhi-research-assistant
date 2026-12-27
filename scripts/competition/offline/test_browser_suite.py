"""Offline checks for the acceptance harness. No product or browser process is launched."""
import copy
import json
import re
from pathlib import Path
import tarfile
import io
import os
import tempfile
import unittest
from unittest.mock import patch
import browser_suite as bs
from test_real_demo import demo_draft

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

    def test_replayable_case_receipts_omit_sensitive_output_and_reject_drift(self):
        tap = "TAP version 13\n" + "".join(
            f"# Subtest: case {i}\nok {i} - case {i}\n  ---\n  duration_ms: 3\n  ...\n" for i in range(1,36))
        tap += "# private diagnostic\n1..35\n# tests 35\n# pass 35\n# fail 0\n# cancelled 0\n# skipped 0\n# todo 0\n"
        file = "live.spec.js"
        case = dict(title="A → B → C", line=123, ok=True, tests=[dict(status="expected",
            expectedStatus="passed", results=[dict(status="passed", retry=0, stdout=["private diagnostic"])])])
        raw = dict(errors=[], suites=[dict(file="/tmp/e2e/"+file,suites=[dict(specs=[case])])],
                   stats=dict(expected=1,unexpected=0,flaky=0,skipped=0))
        clean = bs.tap_receipt(tap)
        with self.assertRaises(ValueError):
            bs.tap_receipt(tap.replace("ok 1 - case 1", ""))
        cases = bs.playwright_receipt(raw,[file],1)
        self.assertEqual(cases,[dict(file=file,title=case["title"],line=123,status="passed",retry=0)])
        self.assertNotIn("private diagnostic",clean+json.dumps(cases))
        self.assertIn("ok 35 - case 35",clean)
        paths = {"ui_unit":self.base/"ui_unit.tap","ui_mock":self.base/"ui_mock.json",
                 "ui_live":self.base/"ui_live.json"}
        paths["ui_unit"].write_text(clean,encoding="utf-8")
        for key in ("ui_mock","ui_live"):
            paths[key].write_text(json.dumps(cases),encoding="utf-8")
        report = dict(ui_unit=35,ui_mock=1,ui_live=1,ui_receipts={k:bs.digest(v) for k,v in paths.items()})
        bs.verify_cases(report,self.base)
        paths["ui_mock"].write_text("[]",encoding="utf-8")
        with self.assertRaises(ValueError): bs.verify_cases(report,self.base)
        report["ui_receipts"]["ui_mock"]=bs.digest(paths["ui_mock"])
        with self.assertRaises(ValueError): bs.verify_cases(report,self.base)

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

    def test_runtime_extracts_normal_files_and_internal_bin_link(self):
        archive = self.base / "runtime.tgz"
        with tarfile.open(archive, "w:gz") as output:
            file = tarfile.TarInfo("node_modules/example/cli.js")
            file.size = 2
            file.mode = 0o755
            output.addfile(file, io.BytesIO(b"ok"))
            link = tarfile.TarInfo("node_modules/.bin/example")
            link.type = tarfile.SYMTYPE
            link.linkname = "../example/cli.js"
            output.addfile(link)
        target = self.base / "runtime"
        if os.name == "nt":
            # Host may lack permission to create symlinks. Validate the reviewed
            # destination in that case; the real archives are extracted on Linux.
            with patch.object(Path, "symlink_to") as create:
                bs.extract_runtime(archive, target)
                create.assert_called_once_with("../example/cli.js")
        else:
            bs.extract_runtime(archive, target)
            self.assertEqual(b"ok", (target / "node_modules/.bin/example").read_bytes())
        self.assertEqual(b"ok", (target / "node_modules/example/cli.js").read_bytes())

    def test_runtime_rejects_escaping_targets_and_overwrites(self):
        for index, names in enumerate((("../outside",), ("/absolute",), ("one", "one"), ("badlink",))):
            archive = self.base / "bad.tgz"
            with tarfile.open(archive, "w:gz") as output:
                for name in names:
                    item = tarfile.TarInfo(name)
                    if name == "badlink":
                        item.name = "node_modules/.bin/example"
                        item.type = tarfile.SYMTYPE
                        item.linkname = "../../../outside"
                    output.addfile(item)
            with self.assertRaises(ValueError):
                bs.extract_runtime(archive, self.base / str(index))

    def reader_files(self):
        quote = "A grounded paragraph reports a repeated image measurement."
        for name, payload in (
            ("reader-location.json", json.dumps({"pdf": {"page": 2, "quote": quote, "mode": "page-and-quote"},
                                                  "text": {"page": 1, "quote": quote, "mode": "page-and-quote"}}).encode()),
            ("reader-revision.json", json.dumps({"interrupted": 1, "before": 1, "current": 2, "reopened": 1,
                "original": "b1", "currentBlock": "b1", "reopenedBlock": "b1", "requestedRevisions": ["1"],
                "page": 2, "quote": "A preserved quotation identifies the historical edition."}).encode()),
            ("reader-archived-page.png", b"\x89PNG\r\n\x1a\narchived"),
            ("reader-pdf-unavailable.png", b"\x89PNG\r\n\x1a\ntext"),
            ("pdf-page-two.png", b"\x89PNG\r\n\x1a\nexample"),
            ("核验结果.md", "# 核验结果\n冻结范围 S1\n第 1 页：future ablation experiment".encode()),
        ):
            (self.base / name).write_bytes(payload)

    def test_reader_receipts_reject_wrong_real_page(self):
        self.reader_files()
        self.assertEqual(6, len(bs.reader_receipts(self.base)))
        proof = self.base / "reader-location.json"
        observed = json.loads(proof.read_text())
        observed["pdf"]["page"] = 1
        proof.write_text(json.dumps(observed))
        with self.assertRaises(ValueError):
            bs.reader_receipts(self.base)

    def test_real_ui_evidence_binds_three_independent_runs_to_the_final_download(self):
        proof = dict(runs=[dict(tag=tag,id="run"+tag,scope="scope"+tag,
                         versions=["v7","v1"]+(["ft"] if tag=="B" else []),
                         verdicts=["SUPPORTED" if tag=="B" else "INSUFFICIENT","INSUFFICIENT","INSUFFICIENT"],
                         calls=0,adoptable=[tag=="B",False,False]) for tag in "ABC"], historicalRun="runB",pages=[5,6])
        download=self.base/"B-draft.md"
        proof["followup"]=dict(versionId="ft",parseRev=1,workId="ft")
        download.write_text(demo_draft("scopeB","ft"),encoding="utf-8")
        proof["markdown"]=bs.digest(download)
        for tag in "ABC":
            (self.base/f"real-{tag}.png").write_bytes(b"\x89PNG\r\n\x1a\n"+tag.encode())
        index=self.base/"real-ui.json"
        index.write_text(json.dumps(proof))
        self.assertEqual(5,len(bs.real_ui_receipts(self.base)))
        for bad in ("# 图像",demo_draft("scopeC","ft"), demo_draft("scopeB","v7"),
                    demo_draft("scopeB","ft").replace("第 6 页","第 4 页")):
            download.write_text(bad,encoding="utf-8")
            proof["markdown"]=bs.digest(download)
            index.write_text(json.dumps(proof))
            with self.subTest(case=bad[:50]),self.assertRaises(ValueError):
                bs.real_ui_receipts(self.base)
        download.write_text(demo_draft("scopeB","ft"),encoding="utf-8")
        proof["markdown"]=bs.digest(download)
        proof["runs"][0]["adoptable"][0] = True
        index.write_text(json.dumps(proof))
        with self.assertRaises(ValueError): bs.real_ui_receipts(self.base)
        proof["runs"][0]["adoptable"][0] = False
        proof["historicalRun"]="runC"
        index.write_text(json.dumps(proof))
        with self.assertRaises(ValueError): bs.real_ui_receipts(self.base)
        proof["historicalRun"]="runB"
        proof["runs"][2]["versions"].append("ft")
        index.write_text(json.dumps(proof))
        with self.assertRaises(ValueError): bs.real_ui_receipts(self.base)

    def test_summary_requires_live_artifacts_and_test_counts(self):
        self.reader_files()
        for name, txt in (("核验稿.md","2.80 测试组乙 2022 D2.txt"),("工作稿.md","待核 9.99")):
            (self.base/name).write_text(txt,encoding="utf-8")
        (self.base/"live-research-chart.png").write_bytes(b"\x89PNG\r\n\x1a\nother")
        report=dict(reader=bs.reader_receipts(self.base),ui_unit=36,ui_mock=74,ui_build=True,ui_live=8,downloads=bs.downloads(self.base),
                    chart=bs.digest(self.base/"live-research-chart.png"))
        demo = {"runs":[dict(tag=tag,id="run"+tag,scope="s"+tag,versions=list("123" if tag=="B" else "12"),
                          verdicts=["SUPPORTED" if tag=="B" else "INSUFFICIENT","INSUFFICIENT","INSUFFICIENT"],
                          calls=0,adoptable=[tag=="B",False,False]) for tag in "ABC"], "historicalRun":"runB","pages":[5,6]}
        demo["followup"]=dict(versionId="3",parseRev=1,workId="3")
        (self.base/"B-draft.md").write_text(demo_draft("sB","3"),encoding="utf-8")
        demo["markdown"] = bs.digest(self.base/"B-draft.md")
        for tag in "ABC":
            (self.base/f"real-{tag}.png").write_bytes(b"\x89PNG\r\n\x1a\n" + tag.encode())
        (self.base/"real-ui.json").write_text(json.dumps(demo))
        report["real_ui"] = bs.real_ui_receipts(self.base)
        report["ui_receipts"] = {}
        tap = self.base/"ui_unit.tap"
        tap.write_bytes(("TAP version 13\n"+"".join(f"ok {i} - item {i}\n" for i in range(1,37))+
                         "1..36\n# tests 36\n# pass 36\n# fail 0\n# cancelled 0\n# skipped 0\n# todo 0\n").encode())
        report["ui_receipts"]["ui_unit"] = bs.digest(tap)
        for kind in ("ui_mock","ui_live"):
            path = self.base/(kind+".json")
            path.write_text(json.dumps([dict(file="check.spec.js",title="test",line=i+1,status="passed",retry=0)
                                        for i in range(report[kind])]))
            report["ui_receipts"][kind]=bs.digest(path)
        for name, last, sha in bs.D02:
            observed = {"n": 4, "missing": 0, "min": last, "max": 4.06,
                        "first": 4.06, "last": last, "mean": (4.06 + 3.47 + 3.13 + last) / 4,
                        "lastMinusFirst": last - 4.06}
            (self.base/(name+".json")).write_text(json.dumps(dict(sourceSha256=sha,rows=4,adoptable=False,
                columns=["bsize","NLL_bits_per_dim"], x="bsize", y=["NLL_bits_per_dim"],
                verificationStatus="REVIEW_REQUIRED", statistics={"NLL_bits_per_dim": observed})))
            (self.base/(name+".md")).write_text("图注待核",encoding="utf-8")
        report["d02"] = bs.chart_receipts(self.base)
        (self.base/"writing-safety.json").write_text(json.dumps(self.make_writing_evidence()))
        report["writing"] = bs.writing_receipt(self.base)
        with self.assertRaises((ValueError, FileNotFoundError)):
            bs.verify_receipt(report,self.base)
        session = self.base/"session-recovery.json"
        session.write_text(json.dumps(dict(rejectedSaves=[401,401],serverRevision=4,unchanged=True,
                    restoredByOwner=True,otherAccountRecovery=False,otherAccountDraft=[404,"NOT_FOUND"])))
        report["session_recovery"] = bs.digest(session)
        bs.verify_receipt(report,self.base)
        for k,v in (("ui_live",4),("ui_mock",71),("ui_build",False),("ui_unit",0),("downloads",{}),("chart","")):
            with self.assertRaises(ValueError):
                bs.verify_receipt(dict(report,**{k:v}),self.base)
        with self.assertRaises(ValueError):
            bs.verify_receipt(dict(report,writing="changed"),self.base)
        changed = self.base/"WrongRow.csv.json"
        value = json.loads(changed.read_text())
        for changes in ({"adoptable":True},{"sourceSha256":bs.D02[0][2]},{"verificationStatus":"VERIFIED"},
                        {"x":"NLL_bits_per_dim"}, {"y":["bsize"]}, {"columns":["bsize","score"]},
                        {"statistics":{"NLL_bits_per_dim":{"lastMinusFirst":-1.07}}}):
            changed.write_text(json.dumps({**value,**changes}))
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                bs.chart_receipts(self.base)
        for changes in ({"first":5.06,"last":3.90}, {"mean":3.13}, {"min":2.99},
                        {"n":3,"missing":1}, {"missing":False}):
            stats = {**value["statistics"]["NLL_bits_per_dim"], **changes}
            changed.write_text(json.dumps({**value,"statistics":{"NLL_bits_per_dim":stats}}))
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                bs.chart_receipts(self.base)

if __name__=="__main__":
    unittest.main()
