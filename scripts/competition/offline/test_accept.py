"""Offline validator tests. No Docker, JDK, papers or external packages required."""
import hashlib
import json
import os
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import Mock, patch

import accept


ROUTE_HEADER = "Iface Destination Gateway Flags RefCnt Use Metric Mask MTU Window IRTT\n"
IPV6_NULL = f"{'0'*32} 00 {'0'*32} 00 {'0'*32} ffffffff 00000001 00000000 00200200 lo\n"
IPV6_LOCAL = f"{'0'*31}1 80 {'0'*32} 00 {'0'*32} 00000000 00000001 00000000 80200001 lo\n"
FOO = "com.cupk.research.FooTest"
BAR = "com.cupk.research.sub.BarIT"


class IsolationTests(unittest.TestCase):
    def test_loopback_and_kernel_unreachable_sentinel_are_allowed(self):
        accept.validate_network({"lo"}, ROUTE_HEADER, IPV6_NULL + IPV6_LOCAL)
        accept.validate_network({"lo"}, ROUTE_HEADER, None)

    def test_reject_any_nonlocal_interface_default_or_unknown_route(self):
        for links, v4, v6 in [
            ({"lo", "eth0"}, ROUTE_HEADER, None),
            (set(), ROUTE_HEADER, None),
            ({"lo"}, "", None),
            ({"lo"}, ROUTE_HEADER + "malformed", None),
            ({"lo"}, ROUTE_HEADER + "lo 00000000 00000000 0001 0 0 0 00000000 0 0 0", None),
            ({"lo"}, ROUTE_HEADER + "eth0 0000007F 00000000 0001 0 0 0 000000FF 0 0 0", None),
            ({"lo"}, ROUTE_HEADER, IPV6_NULL.replace("00200200", "00000001")),
            ({"lo"}, ROUTE_HEADER, IPV6_LOCAL.replace("lo", "eth0")),
            ({"lo"}, ROUTE_HEADER, "malformed"),
        ]:
            with self.subTest(links=links, v4=v4, v6=v6), self.assertRaises(accept.Rejected):
                accept.validate_network(links, v4, v6)

    def test_isolation_failure_stops_before_subprocess(self):
        with patch.object(accept, "check_isolation", side_effect=accept.Rejected("isolation")), \
             patch.object(accept, "check_inputs") as inputs, patch("subprocess.run") as run:
            with self.assertRaises(accept.Rejected):
                accept.execute({})
            inputs.assert_not_called()
            run.assert_not_called()

    def test_privilege_or_capability_leak_fails(self):
        status = "CapEff:\t00000000\nCapPrm:\t00000000\nCapBnd:\t00000000\nNoNewPrivs:\t1\n"
        accept.validate_identity(10001, status)
        for uid, text in [(0, status), (10001, ""), (10001, status.replace("00000000", "00000001")),
                          (10001, status.replace(":\t1", ":\t0"))]:
            with self.assertRaises(accept.Rejected):
                accept.validate_identity(uid, text)


class FilesTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.inputs = self.base / "inputs"
        self.papers = self.base / "papers"
        self.papers.mkdir()
        for name in accept.PAPERS:
            (self.papers / name).write_bytes(b"%PDF-1.5\n" + name.encode() + b"\n%%EOF\n")
        for path in [
            "classes/" + FOO.replace(".", "/") + ".class",
            "classes/" + BAR.replace(".", "/") + ".class",
            "classes/application-research.yml", "research-worker/chart_worker.py",
            "research-worker/pdf_tables.py",
        ]:
            file = self.inputs / path
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_bytes(b"\xca\xfe\xba\xbe")
        (self.inputs / "lib").mkdir()
        with zipfile.ZipFile(self.inputs / "lib/a.jar", "w") as archive:
            archive.writestr("a.class", b"fixture")
        self.policy = {"jars": ["a.jar"], "minimum_tests": {FOO: 1}}
        self.freeze()

    def freeze(self):
        for root, filename in [(self.papers, "papers.sha256"), (self.inputs, "SHA256SUMS")]:
            lines = [hashlib.sha256(p.read_bytes()).hexdigest() + "  " + p.relative_to(root).as_posix()
                     for p in sorted(root.rglob("*")) if p.is_file() and p.name != "SHA256SUMS"]
            (self.inputs / filename).write_bytes(("\r\n".join(lines) + "\r\n").encode())

    def test_all_classes_include_new_it_and_frozen_files(self):
        classes = accept.check_inputs(self.inputs, self.papers, self.policy)
        self.assertEqual({FOO, BAR}, set(classes))

    def test_missing_it_or_jar_even_with_matching_manifest_is_rejected(self):
        self.policy["minimum_tests"][BAR] = 1
        (self.inputs / ("classes/" + BAR.replace(".", "/") + ".class")).unlink()
        self.freeze()
        with self.assertRaises(accept.Rejected):
            accept.check_inputs(self.inputs, self.papers, self.policy)
        del self.policy["minimum_tests"][BAR]
        (self.inputs / "lib/a.jar").unlink()
        self.freeze()
        with self.assertRaises(accept.Rejected):
            accept.check_inputs(self.inputs, self.papers, self.policy)

    def test_failed_hash_or_unlisted_input(self):
        extra = self.inputs / "lib/unexpected.jar"
        extra.write_bytes(b"unlisted")
        with self.assertRaises(accept.Rejected):
            accept.check_inputs(self.inputs, self.papers, self.policy)
        extra.unlink()
        (self.papers / "parmar18a.pdf").write_bytes(b"%PDF-1.4\nother\n%%EOF")
        with self.assertRaises(accept.Rejected):
            accept.check_inputs(self.inputs, self.papers, self.policy)

    def test_reject_traversal_or_duplicate_manifest_entry(self):
        manifest = self.inputs / "SHA256SUMS"
        original = manifest.read_bytes()
        for bad in [b"0" * 64 + b"  ../other", original.splitlines()[0]]:
            manifest.write_bytes(original + bad + b"\n")
            with self.assertRaises(accept.Rejected):
                accept.check_inputs(self.inputs, self.papers, self.policy)

    def test_reject_invalid_jar_pdf_or_absent_worker(self):
        for file in [self.inputs / "lib/a.jar", self.papers / "parmar18a.pdf",
                     self.inputs / "research-worker/chart_worker.py"]:
            original = file.read_bytes()
            file.write_bytes(b"broken") if file.suffix != ".py" else file.unlink()
            self.freeze()
            with self.assertRaises(accept.Rejected):
                accept.check_inputs(self.inputs, self.papers, self.policy)
            file.write_bytes(original)

    def source_bundle(self):
        for name in [FOO, BAR]:
            relative = name.replace(".", "/")
            (self.inputs / ("classes/" + relative + ".class")).unlink()
            source = self.inputs / ("sources/test/" + relative + ".java")
            source.parent.mkdir(parents=True, exist_ok=True)
            source.write_text("class " + name.split(".")[-1] + " {}", encoding="utf-8")
        main = self.inputs / "sources/main/com/cupk/research"
        main.mkdir(parents=True)
        (main / "Product.java").write_text("class Product {}", encoding="utf-8")
        shared = self.inputs / "classes/com/cupk/aiacademy/Shared.class"
        shared.parent.mkdir(parents=True)
        shared.write_bytes(b"\xca\xfe\xba\xbe")
        self.freeze()

    def test_source_preflight_discovers_test_and_it_from_test_tree_only(self):
        self.source_bundle()
        (self.inputs / "sources/main/com/cupk/research/ProductTest.java").write_text(
            "class ProductTest {}", encoding="utf-8")
        self.freeze()
        self.assertEqual([FOO, BAR], accept.check_inputs(self.inputs, self.papers, self.policy))

    def test_source_mode_rejects_stale_product_or_test_class(self):
        self.source_bundle()
        for relative in ["classes/com/cupk/research/Product.class",
                         "classes/com/cupk/research/FooTest.class",
                         "sources/test/com/cupk/research/sub/BarIT.class"]:
            with self.subTest(relative=relative):
                stale = self.inputs / relative
                stale.write_bytes(b"\xca\xfe\xba\xbe")
                self.freeze()
                with self.assertRaises(accept.Rejected):
                    accept.check_inputs(self.inputs, self.papers, self.policy)
                stale.unlink()

    def test_source_mode_cannot_fall_back_to_compiled_or_missing_tree(self):
        (self.inputs / "sources").mkdir()
        with self.assertRaises(accept.Rejected):
            accept.check_inputs(self.inputs, self.papers, self.policy)
        self.source_bundle()
        (self.inputs / "sources/main/com/cupk/research/Product.java").unlink()
        self.freeze()
        with self.assertRaises(accept.Rejected):
            accept.check_inputs(self.inputs, self.papers, self.policy)

    def test_source_mode_rejects_old_research_bytecode_inside_jar(self):
        self.source_bundle()
        with zipfile.ZipFile(self.inputs / "lib/a.jar", "a") as archive:
            archive.writestr("META-INF/versions/21/com/cupk/research/Product.class", b"stale")
        self.freeze()
        with self.assertRaises(accept.Rejected):
            accept.check_inputs(self.inputs, self.papers, self.policy)

    def test_baseline_has_both_integrations_and_launcher(self):
        baseline = json.loads(Path(accept.__file__).with_name("suite.json").read_text("utf-8"))
        self.assertGreaterEqual(sum(baseline["minimum_tests"].values()), 295)
        for suffix in ["MixedMultipartIT", "RealPaperAcceptanceIT"]:
            self.assertTrue(any(name.endswith("." + suffix) for name in baseline["minimum_tests"]))
        self.assertIn("junit-platform-launcher-1.12.2.jar", baseline["jars"])
        self.assertIn("mockito-core-5.17.0.jar", baseline["jars"])
        self.assertGreaterEqual(len(set(baseline["jars"])), 182)


class ResultTests(unittest.TestCase):
    first = f"CASE\t{FOO}\tfoo\tSUCCESSFUL\n"
    second = f"CASE\t{BAR}\tbar\tSUCCESSFUL\n"
    total = "TOTAL\t2\t2\t2\t0\t0\t0\t0\t0\t0\n"

    def test_nonempty_success_with_more_tests_than_minimum(self):
        result = accept.validate_results(self.first + self.second + self.total, [FOO, BAR], {FOO: 1})
        self.assertEqual(2, result["succeeded"])

    def test_reject_skip_abort_failure_duplicate_truncated_or_lost_test(self):
        for text in [self.first + self.second, self.first + self.total, self.first * 2 + self.total,
                     self.first + self.second.replace("SUCCESSFUL", "ABORTED") + self.total,
                     self.first + self.second.replace("SUCCESSFUL", "FAILED") + self.total,
                     self.first + self.second.replace("SUCCESSFUL", "SKIPPED") + self.total,
                     self.first + self.second + self.total.rstrip()[:-1] + "1\n",
                     self.first + self.second + self.total.replace("TOTAL\t2", "TOTAL\t3"),
                     "TOTAL\t0\t0\t0\t0\t0\t0\t0\t0\t0\n"]:
            with self.assertRaises(accept.Rejected):
                accept.validate_results(text, [FOO, BAR], {FOO: 1})
        with self.assertRaises(accept.Rejected):
            accept.validate_results(self.first + self.second + self.total, [FOO, BAR], {FOO: 2})


class EntryTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name)
        self.summary = self.directory / "summary.json"
        self.tsv = self.directory / "tests.tsv"

    def test_refuses_existing_output_even_when_report_says_pass(self):
        self.summary.write_text('{"status":"PASS"}')
        with patch.object(accept, "RESULTS", self.directory), patch.object(accept, "execute") as execute, \
             patch("builtins.print"):
            self.assertNotEqual(0, accept.main())
            execute.assert_not_called()

    def test_rejects_unclaimed_export_already_present(self):
        (self.directory/"WrongRow.csv.json").touch()
        with patch.object(accept, "RESULTS", self.directory), patch.object(accept, "execute") as execute, \
             patch("builtins.print"):
            self.assertNotEqual(0, accept.main())
            execute.assert_not_called()

    def test_early_failure_is_reported_and_private_error_text_is_discarded(self):
        with patch.object(accept, "RESULTS", self.directory), \
             patch.object(accept, "check_isolation", side_effect=ValueError("private")), \
             patch("builtins.print"):
            self.assertNotEqual(0, accept.main())
        data = self.summary.read_text("utf-8")
        self.assertNotIn("private", data)
        self.assertEqual("FAIL", json.loads(data)["status"])

    def test_prepares_jdk_worker_and_both_classes_without_inheriting_jvm_options(self):
        policy = {"minimum_tests": {FOO: 1}, "jars": ["a.jar"]}
        commands = []
        links = []

        def fake_run(args, **options):
            commands.append(args)
            self.assertNotIn("JAVA_TOOL_OPTIONS", options["env"])
            self.assertEqual("Agg", options["env"]["MPLBACKEND"])
            self.assertEqual("ai-learning-backend", options["cwd"].name)
            if "--version" in args:
                return Mock(returncode=0, stdout=b"openjdk 21.0.7\n")
            if args[0] == "python":
                return Mock(returncode=0, stdout=b"3.10.0 2.1.3\n")
            if args[0] == "javac":
                self.assertIn("-proc:none", args)
                return Mock(returncode=0, stdout=b"")
            self.assertEqual([FOO, BAR], args[-2:])
            self.assertIn("-Dresearch.acceptance.ft=parmar18a.pdf", args)
            self.assertIn("-Dresearch.acceptance.dir=/papers", args)
            self.assertIn("-Dresearch.acceptance.receipt=/results/t06.json", args)
            self.assertIn("-javaagent:/inputs/lib/mockito-core-5.17.0.jar", args)
            self.tsv.write_text(ResultTests.first + ResultTests.second + ResultTests.total, encoding="utf-8")
            return Mock(returncode=0)

        def fake_link(self, target, **kwargs):
            links.append((self.name, str(target)))

        fake_python = str(self.directory / "interpreter" / "python3")
        scratch = self.directory / "test"
        scratch.mkdir()
        report = {}
        with patch.object(accept, "RESULTS", self.directory), patch.object(accept, "check_isolation"), \
             patch.object(sys, "executable", fake_python), \
             patch.dict(os.environ, {"JAVA_TOOL_OPTIONS": "must-not-be-used"}), \
             patch.object(Path, "symlink_to", fake_link), patch("shutil.which", return_value="/jdk"), \
             patch("subprocess.run", side_effect=fake_run):
            accept.run_suite(scratch, policy, [FOO, BAR], report)
        self.assertEqual(2, report["succeeded"])
        self.assertEqual(["javac", "java", "python", "javac", "java"], [args[0] for args in commands])
        self.assertIn(("python", fake_python), links)

    def test_joint_source_compilation_and_launch_use_fresh_output(self):
        inputs = self.directory / "inputs"
        sources = []
        for kind, name in [("main", "com.cupk.research.Product"), ("test", FOO), ("test", BAR)]:
            path = inputs / "sources" / kind / (name.replace(".", "/") + ".java")
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("class Stub {}", encoding="utf-8")
            sources.append(str(path))
        report = {}
        commands = []

        def fake_run(args, **options):
            if "--version" in args:
                return Mock(returncode=0, stdout=b"openjdk 21.0.7\n")
            if args[0] == "python":
                return Mock(returncode=0, stdout=b"3.10.0 2.1.3\n")
            commands.append(args)
            if args[0] == "javac":
                self.assertIn("-proc:none", args)
                self.assertIn("-parameters", args)
                self.assertEqual(args[args.index("--release") + 1], "21")
                self.assertEqual(args[args.index("-encoding") + 1], "UTF-8")
                self.assertIn(str(accept.RUNNER / "OfflineSuite.java"), args)
                self.assertTrue(set(sources).issubset(args))
                output = Path(args[args.index("-d") + 1])
                self.assertTrue(output.is_relative_to(self.directory))
                self.assertFalse(output.is_relative_to(inputs))
                for name in [FOO, BAR]:
                    file = output / (name.replace(".", "/") + ".class")
                    file.parent.mkdir(parents=True, exist_ok=True)
                    file.write_bytes(b"\xca\xfe\xba\xbe")
                return Mock(returncode=0, stdout=b"")
            compiler = commands[0]
            self.assertEqual(compiler[compiler.index("-d") + 1], args[args.index("-cp") + 1].split(os.pathsep)[0])
            self.tsv.write_text(ResultTests.first + ResultTests.second + ResultTests.total, encoding="utf-8")
            return Mock(returncode=0)

        policy = {"minimum_tests": {FOO: 1, BAR: 1}, "jars": ["a.jar"]}
        with patch.object(accept, "INPUTS", inputs), patch.object(accept, "RESULTS", self.directory), \
             patch.object(accept, "check_isolation"), patch.object(Path, "symlink_to"), \
             patch("shutil.which", return_value="/jdk"), patch("subprocess.run", side_effect=fake_run):
            accept.run_suite(self.directory, policy, [FOO, BAR], report)
        self.assertEqual(["javac", "java"], [args[0] for args in commands])
        self.assertEqual(report["source_count"], 3)

    def test_executable_alias_preserves_virtual_environment(self):
        # A relocated venv executable symlink alone loses pyvenv.cfg on Linux.
        python_bin = self.directory / "venv" / "bin"
        python_bin.mkdir(parents=True)
        (python_bin / "python").touch()
        (python_bin / "python3").touch()
        path = accept.worker_path(self.directory, python_bin / "python3")
        self.assertEqual(str(python_bin), path.split(os.pathsep)[0])


if __name__ == "__main__":
    unittest.main()
