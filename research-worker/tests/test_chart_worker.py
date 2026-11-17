import hashlib
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch


MODULE = Path(__file__).resolve().parents[1] / "chart_worker.py"
spec = importlib.util.spec_from_file_location("chart_worker", MODULE)
worker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(worker)


class ChartWorkerTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.csv = self.root / "source.csv"
        self.csv.write_text("epoch,accuracy (%),loss\n1,70,0.8\n2,,0.6\n3,90,0.4\n", encoding="utf-8")

    def test_real_data_statistics_missing_and_standalone_reproduction(self):
        output = self.root / "out"
        result = worker.render(self.csv, {"kind": "line", "x": "epoch", "y": ["accuracy (%)", "loss"]}, output)
        self.assertEqual(3, result["rows"])
        accuracy = result["statistics"]["accuracy (%)"]
        self.assertEqual(2, accuracy["n"])
        self.assertEqual(1, accuracy["missing"])
        self.assertEqual(80.0, accuracy["mean"])
        self.assertEqual(20.0, accuracy["lastMinusFirst"])
        self.assertEqual(hashlib.sha256(self.csv.read_bytes()).hexdigest(), result["sourceSha256"])
        self.assertTrue((output / "figure.png").stat().st_size > 100)
        for name in ["figure.svg", "figure.pdf", "reproduce.py", "data.csv", "spec.json", "summary.json"]:
            self.assertTrue((output / name).exists(), name)
        run = subprocess.run([sys.executable, "reproduce.py", "data.csv", "spec.json", "reproduced", "--no-bundle"], cwd=output, capture_output=True, text=True)
        self.assertEqual(0, run.returncode, run.stderr)
        rerun = json.loads((output / "reproduced" / "summary.json").read_text(encoding="utf-8"))
        self.assertEqual(result["statistics"], rerun["statistics"])

    def test_all_supported_figures_render(self):
        for kind in ["table", "bar", "radar", "radar3d"]:
            with self.subTest(kind=kind):
                result = worker.render(self.csv, {"kind": kind, "x": "epoch", "y": ["loss"]}, self.root / kind)
                self.assertEqual(kind, result["kind"])
                self.assertTrue((self.root / kind / "figure.png").exists())

    def test_duplicate_headers_rejected(self):
        self.csv.write_text("x,y,y\n1,2,3\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "duplicate"):
            worker.render(self.csv, {"kind": "bar", "x": "x", "y": ["y"]}, self.root / "bad")

    def test_non_numeric_or_missing_column_rejected(self):
        with self.assertRaisesRegex(ValueError, "column"):
            worker.render(self.csv, {"kind": "line", "x": "epoch", "y": ["absent"]}, self.root / "bad")
        self.csv.write_text("x,y\na,word\nb,other\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "numeric"):
            worker.render(self.csv, {"kind": "bar", "x": "x", "y": ["y"]}, self.root / "bad2")

    def test_nonfinite_and_untrusted_code_never_executed(self):
        self.csv.write_text("x,y\n1,NaN\n2,inf\n3,1\n", encoding="utf-8")
        result = worker.render(self.csv, {"kind": "bar", "x": "x", "y": ["y"], "code": "raise RuntimeError('never')"}, self.root / "finite")
        self.assertEqual(1, result["statistics"]["y"]["n"])
        self.assertEqual(2, result["statistics"]["y"]["missing"])

    def test_explicit_axis_units_are_preserved(self):
        result = worker.render(self.csv, {"kind": "line", "x": "epoch", "y": ["loss"], "xUnit": "step", "yUnit": "a.u."}, self.root / "units")
        self.assertEqual("epoch (step)", result["axisLabels"]["x"])
        self.assertEqual("Value (a.u.)", result["axisLabels"]["y"])

    def test_noto_collection_faces_are_cjk_fallbacks(self):
        font_path = worker.font_manager.findfont("DejaVu Sans")
        for name in ["Noto Sans CJK JP", "Noto Sans CJK TC", "Noto Sans CJK KR"]:
            fonts = [worker.font_manager.FontEntry(fname=font_path, name=value) for value in [name, "DejaVu Sans"]]
            with (
                self.subTest(font=name),
                worker.plt.rc_context(),
                patch.object(worker.font_manager.fontManager, "ttflist", fonts),
            ):
                worker.render(self.csv, {"kind": "line", "x": "epoch", "y": ["loss"]}, self.root / name, bundle=False)
                self.assertEqual([name], worker.plt.rcParams["font.family"])

    def test_simplified_chinese_face_has_priority(self):
        font_path = worker.font_manager.findfont("DejaVu Sans")
        names = ["Noto Sans CJK JP", "Noto Sans CJK SC", "DejaVu Sans"]
        fonts = [worker.font_manager.FontEntry(fname=font_path, name=name) for name in names]
        with worker.plt.rc_context(), patch.object(worker.font_manager.fontManager, "ttflist", fonts):
            worker.render(self.csv, {"kind": "line", "x": "epoch", "y": ["loss"]}, self.root / "preferred", bundle=False)
            self.assertEqual(["Noto Sans CJK SC"], worker.plt.rcParams["font.family"])


if __name__ == "__main__":
    unittest.main()
