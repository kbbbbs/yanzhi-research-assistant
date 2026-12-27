"""Tests for combining independent container receipts and refusing to reuse an old build."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import stage
import repair_gate as gate


class RepairGateTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)
        self.kit=self.base/"kit"
        self.kit.mkdir()
        (self.kit/"inputs.zip").write_bytes(b"not the pinned release")

    def test_changed_environment_is_rejected_before_extraction_or_docker(self):
        with patch("launch.docker") as docker, self.assertRaises(ValueError):
            gate.prepare(self.kit,self.base/"work")
        docker.assert_not_called()
        self.assertFalse((self.base/"work").exists())

    def test_gate_joins_only_clean_runs_bound_to_same_inputs(self):
        for name in ("inputs","http"):
            (self.base/name).mkdir()
            (self.base/name/"SHA256SUMS").write_text("hashes "+name)
        for i,stage_name in enumerate(("suite","real-default","real-scope","intake","limits")):
            location = self.base/stage_name
            location.mkdir()
            identity = {"container":str(i+1)*64}
            if i:
                results = location/"results"
                results.mkdir()
                (results/"http-proof.json").write_text(json.dumps(dict(status="PASS",stage="complete")))
                identity.update(scenario=stage_name, image=gate.JAVA, network="none",
                                proof=stage.digest(results/"http-proof.json"), inputs=stage.digest(self.base/"http/SHA256SUMS"))
            else:
                identity.update(image=gate.UI,network_mode="none",full_stack=True,status="PASS",
                                inputs_sha256=stage.digest(self.base/"inputs/SHA256SUMS"),stage="complete")
            (location/"verified.json").write_text(json.dumps(identity))
        # Counters and success flags are insufficient without the original files.
        with self.assertRaises((ValueError, KeyError, FileNotFoundError)):
            gate.join(self.base)
        checks = patch.object(gate,"verify_artifacts")
        verify = checks.start()
        self.addCleanup(checks.stop)
        summary=gate.join(self.base)
        self.assertEqual(5,len(summary))
        self.assertEqual(5,verify.call_count)
        path=self.base/"real-default"/"verified.json"
        original=json.loads(path.read_text())
        for key,value in (("container","1"*64), ("image",gate.UI), ("network","bridge"),
                          ("scenario","real-scope"), ("inputs","stale"), ("proof","wrong")):
            path.write_text(json.dumps(dict(original,**{key:value})))
            with self.assertRaises(ValueError): gate.join(self.base)
        path.unlink()
        with self.assertRaises(FileNotFoundError): gate.join(self.base)
