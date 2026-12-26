"""Check multipart accounting and PDF fixtures without uploading papers or starting a service."""
import io
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import upload_limits


class LimitsTest(unittest.TestCase):
    def test_exact_entity_bytes_include_every_header_boundary_and_payload(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            a = root / "paper.pdf"
            upload_limits.pdf(a, 2, 10_000)
            self.assertEqual(10_000, a.stat().st_size)
            data = a.read_bytes()
            xref = int(data.split(b"startxref\n")[1].splitlines()[0])
            self.assertEqual(b"xref", data[xref:xref + 4])
            self.assertIn(b"/Count 2", data)
            parts = [("a.pdf", a), ("b.pdf", a)]
            wire = b"".join(upload_limits.entity(parts))
            self.assertEqual(len(wire), upload_limits.wire_size(parts))
            self.assertGreater(len(wire), 20_000)
            self.assertTrue(wire.endswith(b"--\r\n"))
            extra = root / "extra.pdf"
            upload_limits.pdf(extra, 2, 10_001)
            self.assertEqual(len(wire) + 1, upload_limits.wire_size([("a.pdf", a),("b.pdf", extra)]))
