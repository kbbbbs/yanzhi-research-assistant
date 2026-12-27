import importlib.util
import json
from pathlib import Path
import tempfile
import unittest


class PdfTablesTest(unittest.TestCase):
    def test_dense_attention_plot_grid_is_review_candidate(self):
        spec = importlib.util.spec_from_file_location("pdf_tables", Path(__file__).parents[1] / "pdf_tables.py")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        self.assertEqual("DENSE_GRID_REQUIRES_REVIEW", module.table_problem([[""] * 39 for _ in range(9)]))

    def test_extracts_source_cells_and_normalized_geometry(self):
        module_path = Path(__file__).parents[1] / "pdf_tables.py"
        spec = importlib.util.spec_from_file_location("pdf_tables", module_path)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "synthetic-table.pdf"
            write_pdf(source)
            result = module.extract(source, [{"page": 1, "bbox": [0, 0, 1, 1]}])
            table = result["tables"][0]
            self.assertEqual(["Method", "Score"], table["rows"][0])
            self.assertEqual(["Model A", "42.5"], table["rows"][1])
            self.assertEqual("EXTRACTED", table["status"])
            self.assertEqual(1, table["page"])
            self.assertTrue(all(0 <= value <= 1 for value in table["bbox"]))
            self.assertEqual(4, len(table["cells"]))


def write_pdf(path):
    # A real minimal one-page PDF fixture, with explicit borders and source strings.
    content = b"0.5 w 50 600 m 350 600 l S 50 650 m 350 650 l S 50 700 m 350 700 l S 50 600 m 50 700 l S 200 600 m 200 700 l S 350 600 m 350 700 l S BT /F1 12 Tf 60 670 Td (Method) Tj 150 0 Td (Score) Tj ET BT /F1 12 Tf 60 620 Td (Model A) Tj 150 0 Td (42.5) Tj ET"
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 800] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        b"<< /Length " + str(len(content)).encode() + b" >>\nstream\n" + content + b"\nendstream",
    ]
    data = bytearray(b"%PDF-1.4\n")
    offsets = [0]
    for number, value in enumerate(objects, 1):
        offsets.append(len(data))
        data.extend(str(number).encode() + b" 0 obj\n" + value + b"\nendobj\n")
    cross_reference = len(data)
    data.extend(b"xref\n0 6\n0000000000 65535 f \n")
    for offset in offsets[1:]:
        data.extend(f"{offset:010} 00000 n \n".encode())
    data.extend(b"trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n" + str(cross_reference).encode() + b"\n%%EOF")
    path.write_bytes(data)


if __name__ == "__main__":
    unittest.main()
