"""Exercise Windows staging with temporary fixtures. Do not invoke a JDK."""
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import stage


def put(path, content=b"fixture"):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(content)
    return path


class StagingTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        base = Path(tmp.name).resolve() / "repo with spaces"
        self.repo, self.m2 = base / "source", base / "cache"
        self.out, self.papers = base / "inputs", base / "papers"
        self.javac = put(base / "bin/javac.exe")
        self.jar = put(self.m2 / "g/a/1/a-1.jar")
        launcher = put(self.m2 / stage.LAUNCHER)
        self.args = put(base / "args", f'-cp "stale/classes;{self.jar};" fakeMain'.encode())
        self.policy = {"jars": [self.jar.name, launcher.name],
                       "resources": ["application-research.yml", "verification/data.txt"]}
        self.app = self.repo / "ai-learning-backend"
        config = put(self.app / "src/main/resources/application-research.yml")
        put(self.app / "src/test/resources/verification/data.txt")
        put(self.app / "src/test/resources/verification/private.env")
        put(self.app / "src/main/java/com/cupk/research/Product.java")
        put(self.app / "src/test/java/com/cupk/research/sub/NewIT.java")
        put(self.app / "target/classes/com/cupk/aiacademy/Needed.class")
        put(self.app / "target/classes/com/cupk/aiacademy/key.properties")
        put(self.app / "target/classes/com/cupk/research/Stale.class")
        for worker in ["chart_worker.py", "pdf_tables.py"]:
            put(self.repo / "research-worker" / worker)
        sample = put(self.papers / "Paper.pdf", b"%PDF-1.5\n%%EOF")
        for name, value in [("PAPERS", {sample.name: stage.digest(sample)}),
                            ("CONFIG_SHA", stage.digest(config))]:
            override = patch.object(stage, name, value)
            override.start()
            self.addCleanup(override.stop)

    def prepare(self):
        return stage.prepare(self.repo, self.args, self.out, self.papers,
                             self.javac, self.m2, self.policy)

    @patch("subprocess.run", side_effect=AssertionError("no host compiler"))
    def test_browser_sources_pinned_with_backend_and_no_private_config(self, run):
        for name in ("package.json","package-lock.json","index.html","vite.config.js","playwright.config.js",
                     "src/main.js","test/source.test.js","e2e/live-d06.spec.js","e2e/live-verification.spec.js",
                     "e2e/live-workspace.spec.js",".env.local"):
            put(self.repo / "research-frontend" / name)
        stage.prepare(self.repo,self.args,self.out,self.papers,None,self.m2,self.policy,with_ui=True)
        checks = (self.out/"SHA256SUMS").read_text("utf-8")
        self.assertIn("  ui/e2e/live-d06.spec.js", checks)
        self.assertNotIn(".env", checks)
        run.assert_not_called()

    @patch("subprocess.run", side_effect=AssertionError("host process forbidden"))
    def test_source_only_freezes_java_without_host_compiler_or_stale_classes(self, run):
        put(self.app / "src/main/java/com/cupk/research/secret.txt")
        put(self.app / "src/main/java/com/cupk/unrelated/Skip.java")
        put(self.app / "src/test/java/com/cupk/research/Bad.class")
        counts = stage.prepare(self.repo, self.args, self.out, self.papers, None, self.m2, self.policy)
        run.assert_not_called()
        self.assertEqual((2, 2), counts[:2])
        expected = {
            "sources/main/com/cupk/research/Product.java", "sources/test/com/cupk/research/sub/NewIT.java",
            "classes/com/cupk/aiacademy/Needed.class", "classes/application-research.yml",
            "classes/verification/data.txt", "lib/a-1.jar", "lib/" + stage.LAUNCHER.name,
            "research-worker/chart_worker.py", "research-worker/pdf_tables.py", "papers.sha256",
        }
        files = {p.relative_to(self.out).as_posix() for p in self.out.rglob("*") if p.is_file()}
        self.assertEqual(expected | {"SHA256SUMS"}, files)
        self.assertEqual((self.out / "SHA256SUMS").read_bytes(), "".join(
            stage.digest(self.out / p) + "  " + p + "\n" for p in sorted(expected)).encode())

    @patch("sys.stderr")
    def test_cli_requires_exactly_one_staging_mode(self, _stderr):
        args = ["--args", str(self.args), "--out", str(self.out), "--papers", str(self.papers)]
        compiler = ["--javac", str(self.javac)]
        self.assertIsNone(stage.parse_args(args + ["--source-only"]).javac)
        self.assertEqual(self.javac, stage.parse_args(args + compiler).javac)
        for extra in [[], ["--source-only"] + compiler]:
            with self.subTest(extra=extra), self.assertRaises(SystemExit) as exit_code:
                stage.parse_args(args + extra)
            self.assertEqual(2, exit_code.exception.code)

    @patch.dict(os.environ, {"JDK_JAVAC_OPTIONS": "-processor should-not-run"})
    @patch("subprocess.run")
    def test_compiles_only_fresh_sources_and_freezes_exact_tree(self, run):
        def compile_fixture(command, *, cwd, env, check):
            self.assertTrue(check)
            self.assertNotIn("JDK_JAVAC_OPTIONS", env)
            self.assertEqual(self.javac, Path(command[0]))
            self.assertIn("-proc:none", command)
            self.assertEqual(self.out, cwd)
            sources = Path(command[-1][1:]).read_text(encoding="utf-8")
            self.assertIn("Product.java", sources)
            self.assertIn("sub/NewIT.java", sources)
            self.assertNotIn("stale/classes", sources)
            put(cwd / "classes/com/cupk/research/Product.class")
            put(cwd / "classes/com/cupk/research/sub/NewIT.class")
        run.side_effect = compile_fixture
        self.prepare()
        run.assert_called_once()
        files = {p.relative_to(self.out).as_posix() for p in self.out.rglob("*") if p.is_file()}
        self.assertEqual(files, {
            "classes/com/cupk/aiacademy/Needed.class",
            "classes/com/cupk/research/Product.class", "classes/com/cupk/research/sub/NewIT.class",
            "classes/application-research.yml", "classes/verification/data.txt",
            "lib/a-1.jar", "lib/" + stage.LAUNCHER.name, "research-worker/chart_worker.py",
            "research-worker/pdf_tables.py", "SHA256SUMS", "papers.sha256",
        })
        for root, manifest, expected in [(self.out, "SHA256SUMS", files - {"SHA256SUMS"}),
                                         (self.papers, "papers.sha256", {"Paper.pdf"})]:
            lines = (self.out / manifest).read_bytes()
            self.assertNotIn(b"\r", lines)
            self.assertEqual(lines.decode(), "".join(
                hashlib.sha256((root / p).read_bytes()).hexdigest() + "  " + p + "\n"
                for p in sorted(expected)))

    @patch("subprocess.run")
    def test_preexisting_destination_is_never_reused(self, run):
        put(self.out / "old.class")
        with self.assertRaises(FileExistsError):
            self.prepare()
        run.assert_not_called()

    @patch("subprocess.run")
    def test_modified_or_extra_papers_cannot_be_frozen(self, run):
        put(self.papers / "Paper.pdf", b"changed")
        with self.assertRaisesRegex(ValueError, "paper"):
            self.prepare()
        put(self.papers / "Paper.pdf", b"%PDF-1.5\n%%EOF")
        put(self.papers / "hidden.env")
        with self.assertRaisesRegex(ValueError, "paper"):
            self.prepare()
        run.assert_not_called()

    @patch("subprocess.run")
    def test_rejects_non_cache_duplicate_and_missing_classpath(self, run):
        outside = put(self.repo / self.jar.name)
        for cp in [outside, f"{self.jar};{self.jar}", "", self.jar.parent / "missing.jar"]:
            with self.subTest(cp=cp):
                self.args.write_text(f'-cp "{cp};"', encoding="utf-8")
                with self.assertRaises((ValueError, FileNotFoundError)):
                    self.prepare()
        run.assert_not_called()

    @patch("subprocess.run")
    def test_local_configuration_and_traversal_are_not_included(self, run):
        self.policy["resources"].append("../private.env")
        with self.assertRaises(ValueError):
            self.prepare()
        self.policy["resources"].pop()
        put(self.app / "src/main/resources/application-research.yml", b"private")
        with self.assertRaisesRegex(ValueError, "config"):
            self.prepare()
        run.assert_not_called()

    @patch("subprocess.run", side_effect=subprocess.CalledProcessError(1, "javac"))
    def test_failed_compile_never_creates_a_passable_manifest(self, run):
        with self.assertRaises(subprocess.CalledProcessError):
            self.prepare()
        self.assertFalse((self.out / "SHA256SUMS").exists())


if __name__ == "__main__":
    unittest.main()
