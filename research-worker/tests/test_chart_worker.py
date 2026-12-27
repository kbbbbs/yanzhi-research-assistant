import hashlib
import importlib.util
import json
from pathlib import Path
import re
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
        self.assertNotIn("plotPoints", result)
        self.assertTrue({"figure.tex", "compile.txt"}.issubset(result["files"]))
        for name in ("figure.tex", "compile.txt"):
            self.assertEqual((output / name).read_bytes(), (output / "reproduced" / name).read_bytes())

    def test_all_supported_figures_render(self):
        for kind in ["table", "bar", "radar", "radar3d"]:
            with self.subTest(kind=kind):
                result = worker.render(self.csv, {"kind": kind, "x": "epoch", "y": ["loss"]}, self.root / kind)
                self.assertEqual(kind, result["kind"])
                self.assertTrue((self.root / kind / "figure.png").exists())
                self.assertEqual(7, len(result["files"]))
                self.assertFalse((self.root / kind / "figure.tex").exists())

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

    def test_invalid_and_nonfinite_are_not_missing_points(self):
        for bad in ["NaN", "-Inf", "+Infinity", "1e999", "1_2", "1.2%"]:
            with self.subTest(bad=bad):
                self.csv.write_text(f"x,y\n1,2\n\n2,{bad}\n", encoding="utf-8")
                with self.assertRaisesRegex(ValueError, r"第 4 行.*第 2 列.*y"):
                    worker.render(self.csv, {"kind": "bar", "x": "x", "y": ["y"]}, self.root / "bad")
        for bad in ["NaN", "-Infinity", "1e999", ""]:
            with self.subTest(x=bad):
                self.csv.write_text(f"x,y\n1,2\n{bad},3\n", encoding="utf-8")
                with self.assertRaisesRegex(ValueError, r"第 3 行.*第 1 列.*x"):
                    worker.render(self.csv, {"x": "x", "y": ["y"]}, self.root / "bad")

    def test_csv_errors_locate_fields_and_bad_records(self):
        for csv_text, reason in [
            ("x, ,z\n1,2,3\n", "第 2 列"),
            ("x, x ,z\n1,2,3\n", "第 2 列.*x"),
            ("x,y\n\n4,5\n1,2,3\n", "第 4 行"),
            ('x,y\n"unclosed,1\n', "第 2 行"),
            ('x,y\nabc"def,1\n', "第 2 行"),
            ("x,y\n1,2\n,\n", "第 3 行.*第 1 列"),
        ]:
            with self.subTest(csv_text=csv_text):
                self.csv.write_text(csv_text, encoding="utf-8")
                with self.assertRaisesRegex(ValueError, reason):
                    worker.render(self.csv, {"x": "x", "y": ["y"]}, self.root / "bad")
        self.csv.write_bytes(b"x,y\r\n1,2\r\n3,\xff\n")
        with self.assertRaisesRegex(ValueError, "第 3 行.*UTF-8"):
            worker.read_csv(self.csv)

    def test_csv_limits_and_quoted_physical_lines(self):
        self.assertEqual((20 * 1024 * 1024, 100_000, 100), (worker.MAX_BYTES, worker.MAX_ROWS, worker.MAX_COLUMNS))
        csv_bytes = b'x,y\r\n"A,\r\n""B""",0\r\nC,.5e-2\r\n'
        self.csv.write_bytes(csv_bytes)
        lines = []
        with patch.object(worker, "MAX_BYTES", len(csv_bytes)), patch.object(worker, "MAX_ROWS", 2):
            header, rows = worker.read_csv(self.csv, lines)
            self.assertEqual(["x", "y"], header)
            self.assertEqual('A,\r\n"B"', rows[0]["x"])
            self.assertEqual([2, 4], lines)
            self.csv.write_bytes(csv_bytes + b"D,2\n")
            with self.assertRaisesRegex(ValueError, "20 MiB"):
                worker.read_csv(self.csv)
        with patch.object(worker, "MAX_ROWS", 2), self.assertRaisesRegex(ValueError, "第 5 行"):
            worker.read_csv(self.csv)
        for width in (100, 101):
            content = ",".join(f"c{i}" for i in range(width)) + "\n" + ",".join(["1"] * width)
            self.csv.write_text(content, encoding="utf-8")
            if width == 100:
                self.assertEqual(width, len(worker.read_csv(self.csv)[0]))
            else:
                with self.assertRaisesRegex(ValueError, "100"):
                    worker.read_csv(self.csv)
        self.csv.write_text("x,y,notes\nA,1," + "z" * 140_000, encoding="utf-8")
        self.assertEqual(140_000, len(worker.read_csv(self.csv)[1][0]["notes"]))

    def test_chart_limits_and_invalid_column_selection(self):
        for columns in ([], ["epoch"], ["loss", "loss"], ["loss"] * 13):
            with self.subTest(columns=columns), self.assertRaises(ValueError):
                worker.render(self.csv, {"kind": "line", "x": "epoch", "y": columns}, self.root / "bad")
        self.csv.write_text("x,y\n" + "a,1\n" * 101, encoding="utf-8")
        for kind in ["bar", "table", "radar", "radar3d"]:
            with self.subTest(kind=kind), self.assertRaisesRegex(ValueError, "100"):
                worker.render(self.csv, {"kind": kind, "x": "x", "y": "y"}, self.root / "bad")
        result = worker.render(self.csv, {"x": "x", "y": ["y"]}, self.root / "long")
        self.assertNotIn("plotPoints", result)
        header = ["group", *[f"v{i}" for i in range(13)]]
        self.csv.write_text(",".join(header) + "\n" + ",".join(["0"] * len(header)), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "12"):
            worker.render(self.csv, {"y": header[1:]}, self.root / "bad")
        with self.assertRaisesRegex(ValueError, "横轴"):
            worker.render(self.csv, {"x": "", "y": header[1:2]}, self.root / "bad")

    def test_radar_requires_three_complete_nonnegative_rows(self):
        for kind in ["radar", "radar3d", "3d-radar"]:
            for extra, reason in [("", "3|three"), ("z,\n", "第 4 行.*y"), ("z,-1\n", "第 4 行.*y")]:
                with self.subTest(kind=kind, extra=extra):
                    self.csv.write_text("x,y\na,0\nb,1\n" + extra, encoding="utf-8")
                    with self.assertRaisesRegex(ValueError, reason):
                        worker.render(self.csv, {"kind": kind, "x": "x", "y": ["y"]}, self.root / "bad")

    def test_table_missing_rows_and_single_column(self):
        result = worker.render(self.csv, {"kind": "table", "x": "epoch", "y": ["accuracy (%)"]}, self.root / "table")
        self.assertEqual([2], result["missingRows"])
        self.assertEqual(["2", ""], result["plotPoints"][1])
        self.assertIn("Missing", (self.root / "table" / "figure.svg").read_text(encoding="utf-8"))
        self.csv.write_text("label\nA\nB\n", encoding="utf-8")
        result = worker.render(self.csv, {"kind": "table", "x": "label", "y": []}, self.root / "labels")
        self.assertEqual([], result["y"])
        self.assertNotIn("plotPoints", result)
        self.csv.write_text("label,y,notes\nA,,NaN\nB, ,text\n", encoding="utf-8")
        config = {"kind": "table", "y": ["y"]}
        result = worker.render(self.csv, config, self.root / "blank")
        self.assertEqual([1, 2], result["missingRows"])
        self.assertIsNone(result["statistics"]["y"]["mean"])
        with self.assertRaisesRegex(ValueError, "第 2 行.*第 2 列"):
            worker.render(self.csv, {**config, "kind": "line"}, self.root / "bad")

    def test_bar_skips_missing_instead_of_plotting_invalid_bars(self):
        with patch.object(worker.plt, "close") as close:
            result = worker.render(self.csv, {"kind": "bar", "x": "epoch", "y": ["accuracy (%)"]}, self.root / "bar")
            figure = close.call_args.args[0]
        self.addCleanup(worker.plt.close, figure)
        bars = figure.axes[0].patches
        self.assertEqual([70.0, 90.0], [bar.get_height() for bar in bars])
        self.assertEqual([0.0, 2.0], [bar.get_x() + bar.get_width() / 2 for bar in bars])
        self.assertEqual([["1", "70"], ["2", ""], ["3", "90"]], result["plotPoints"])

    def test_hundred_row_table_keeps_header_and_last_missing_row_visible(self):
        self.csv.write_text("x,y\n" + "".join(f"{i},{i}\n" for i in range(1, 100)) + "100,\n", encoding="utf-8")
        with patch.object(worker.plt, "close") as close:
            result = worker.render(self.csv, {"kind": "table", "x": "x", "y": "y"}, self.root / "large")
            figure = close.call_args.args[0]
        self.addCleanup(worker.plt.close, figure)
        self.assertEqual([100], result["missingRows"])
        figure.canvas.draw()
        table = figure.axes[0].tables[0]
        bounds = table.get_window_extent().transformed(figure.transFigure.inverted())
        self.assertGreaterEqual(bounds.y0, 0)
        self.assertLessEqual(bounds.y1, 1)
        self.assertEqual("Missing", table[100, 1].get_text().get_text())

    def test_t09_numeric_points_in_input_order_and_unverified_source(self):
        points = [["8", "4.06"], ["16", "3.47"], ["64", "3.13"], ["256", "2.99"]]
        self.csv.write_text("bsize,NLL_bits_per_dim\n" + "".join(f"{x},{y}\n" for x, y in points), encoding="utf-8-sig")
        output = self.root / "t09"
        config = {"x": "bsize", "y": "NLL_bits_per_dim", "title": "Table 4", "xLabel": "Memory block size",
                  "yLabel": "CIFAR-10 test NLL", "yUnit": "bits/dim", "code": "raise RuntimeError('never')",
                  "verificationStatus": "VERIFIED", "plotPoints": [["42", "0"]]}
        result = worker.render(self.csv, config, output)
        self.assertEqual(9, len(result["files"]))
        self.assertEqual(points, result["plotPoints"])
        self.assertNotEqual("VERIFIED", result.get("verificationStatus"))
        self.assertFalse(result.get("adoptable"))
        saved = json.loads((output / "spec.json").read_text(encoding="utf-8"))
        self.assertTrue({"verificationStatus", "plotPoints", "code"}.isdisjoint(saved))
        tex = (output / "figure.tex").read_text(encoding="utf-8")
        self.assertEqual(points, [list(p) for p in re.findall(r"\((\d+),([0-9.]+)\)", tex)])
        self.assertIn("Memory block size", tex)
        self.assertIn("CIFAR-10 test NLL (bits/dim)", tex)
        self.assertIn(r"NLL\_bits\_per\_dim", tex)
        self.assertNotIn("RuntimeError", tex)
        instructions = (output / "compile.txt").read_text(encoding="utf-8")
        self.assertIn("pdflatex -no-shell-escape", instructions)
        self.assertIn("tectonic --untrusted --only-cached --keep-logs figure.tex", instructions)

    def test_line_order_gaps_and_escaped_discrete_ticks(self):
        self.csv.write_text('category,y\n"b,c",2.90\n"a", \n"b,c",1\n', encoding="utf-8")
        output = self.root / "discrete"
        worker.render(self.csv, {"x": "category", "y": "y"}, output)
        tex = (output / "figure.tex").read_text(encoding="utf-8")
        self.assertRegex(tex, r"\(0,2.90?\)\s+\(1,nan\)\s+\(2,1\)")
        self.assertIn("unbounded coords=jump", tex)
        self.assertIn("xticklabels={{b,c},{a},{b,c}}", tex)
        self.csv.write_text("x,y\n12,7\n1,3\n5,9\n", encoding="utf-8")
        worker.render(self.csv, {"x": "x", "y": "y"}, output)
        self.assertRegex((output / "figure.tex").read_text(encoding="utf-8"), r"\(12,7\)\s+\(1,3\)\s+\(5,9\)")

    def test_malicious_labels_are_literal_in_all_tex_fields(self):
        label = r"]}\input{fake}%#&_$~^^5cwrite18"
        self.csv.write_text(f"分类,{label}\n{label},2\nx,1\n", encoding="utf-8")
        output = self.root / "escaped"
        worker.render(self.csv, {"x": "分类", "y": [label], "xUnit": label, "yLabel": label,
                                 "title": "原表重绘\n" + label, "yUnit": r"$\notACommand$"}, output)
        tex = (output / "figure.tex").read_text(encoding="utf-8")
        for fragment in [r"\input", r"\write18", r"\notACommand", "^^", "}\n" + label]:
            self.assertNotIn(fragment, tex)
        self.assertEqual(5, tex.count(r"\textbackslash{}input\{fake\}\%\#\&\_\$"))
        self.assertIn("原表重绘", tex)
        self.assertIn("xelatex -no-shell-escape", (output / "compile.txt").read_text(encoding="utf-8"))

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
