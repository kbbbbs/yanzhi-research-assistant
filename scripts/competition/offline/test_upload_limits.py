"""Check multipart accounting and PDF fixtures without uploading papers or starting a service."""
from types import SimpleNamespace
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import upload_limits


class LimitsTest(unittest.TestCase):
    def test_decimal_batch_limit_includes_headers_even_when_payloads_alone_fit(self):
        self.assertEqual(upload_limits.LIMIT, 500_000_000)
        self.assertEqual(upload_limits.MIB, 1_048_576)
        def sized(n):
            return SimpleNamespace(stat=lambda: SimpleNamespace(st_size=n))
        parts = [("v1.pdf", sized(200 * upload_limits.MIB)),
                 ("v7.pdf", sized(200 * upload_limits.MIB))]
        room = upload_limits.LIMIT - upload_limits.wire_size(parts + [("extra.pdf", sized(0))])
        for extra in (0, 1):
            batch = parts + [("extra.pdf", sized(room + extra))]
            self.assertLess(sum(p.stat().st_size for _, p in batch), 500_000_000)
            self.assertEqual(upload_limits.wire_size(batch), 500_000_000 + extra)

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
