"""Policy and CLI-contract tests. No Docker or actual application is started."""
import json
import tempfile
import unittest
from copy import deepcopy
from pathlib import Path
from unittest.mock import patch

import launch

IMAGE = "sha256:"+"b"*64
CID = "1"*64


class LaunchTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.paths = {"/"+n: self.root / n for n in ["inputs", "papers", "runner", "results"]}
        for path in self.paths.values():
            path.mkdir()
        self.spec = {
            "Id": CID, "Image": IMAGE, "State": {"Status": "created"},
            "Config": {"User": "10001:10001", "Entrypoint": ["python3"],
                       "Cmd": ["-I", "-B", "/runner/accept.py"]},
            "HostConfig": {"NetworkMode": "none", "CapDrop": ["ALL"], "CapAdd": None,
                           "Privileged": False, "ReadonlyRootfs": True, "PortBindings": {},
                           "SecurityOpt": ["no-new-privileges"], "PublishAllPorts": False,
                           "Tmpfs": {"/tmp": launch.TMPFS}, "PidMode": "", "IpcMode": "private"},
            "Mounts": [{"Destination": name, "Type": "bind", "Source": str(path),
                        "RW": name == "/results"} for name, path in self.paths.items()],
        }

    def test_only_local_engine_and_immutable_image(self):
        launch.check_engine("npipe:////./pipe/dockerDesktopLinuxEngine")
        for host in ("ssh://example", "tcp://127.0.0.1:2375", "npipe:////./pipe/other"):
            with self.assertRaises(ValueError):
                launch.check_engine(host)
        with self.assertRaises(ValueError):
            launch.create_args("some/image:latest", self.paths)
        args = launch.create_args(IMAGE, self.paths)
        self.assertEqual("never", args[args.index("--pull")+1])
        self.assertEqual("none", args[args.index("--network")+1])
        self.assertEqual(4, args.count("--mount"))
        self.assertEqual(3, sum(s.endswith(",readonly") for s in args))
        self.assertEqual([IMAGE, "-I", "-B", "/runner/accept.py"], args[-4:])
        self.assertNotIn("--privileged", args)

    def test_source_snapshot_must_match_entire_checkout_before_docker(self):
        inputs = self.paths["/inputs"]
        src = self.root / "backend" / "src"
        with self.assertRaises(ValueError):
            launch.match_sources(inputs, src)
        for kind in ("main", "test"):
            path = Path("com/cupk/research/Case.java")
            for folder in (src/kind/"java", inputs/"sources"/kind):
                target = folder/path
                target.parent.mkdir(parents=True)
                target.write_text("class Case {}", encoding="utf-8")
        self.assertEqual(2, launch.match_sources(inputs, src))
        (src/"main/java"/path).write_text("class New {}", encoding="utf-8")
        with self.assertRaises(ValueError):
            launch.match_sources(inputs, src)
        (inputs/"sources/main"/path).write_text("class New {}", encoding="utf-8")
        (inputs/"sources/main"/path).with_name("Extra.java").write_text("extra", encoding="utf-8")
        with self.assertRaises(ValueError):
            launch.match_sources(inputs, src)

    def test_verify_effective_container_before_start(self):
        launch.validate(self.spec, CID, IMAGE, self.paths)
        for key, value in (("NetworkMode", "bridge"), ("Privileged", True), ("CapAdd", ["ALL"]),
                           ("PortBindings", {"80": []}), ("PidMode", "host"), ("CapDrop", []),
                           ("SecurityOpt", []), ("ReadonlyRootfs", False), ("PublishAllPorts", True),
                           ("IpcMode", "host"), ("Tmpfs", {"/inputs": "rw"})):
            spec = deepcopy(self.spec)
            spec["HostConfig"][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                launch.validate(spec, CID, IMAGE, self.paths)

    def test_http_scenario_requires_its_own_exact_entry(self):
        self.spec["Config"]["Cmd"] = ["-I", "-B", "/runner/paper_http_probe.py", "--real-scope"]
        with self.assertRaises(ValueError):
            launch.validate(self.spec, CID, IMAGE, self.paths)
        launch.validate(self.spec, CID, IMAGE, self.paths, scenario="real-scope")
        with self.assertRaises(ValueError):
            launch.validate(self.spec, CID, IMAGE, self.paths, scenario="intake")

    def test_default_profile_does_not_accept_the_native_first_command(self):
        self.spec["Config"]["Cmd"] = ["-I","-B","/runner/paper_http_probe.py","--real-default"]
        launch.validate(self.spec, CID, IMAGE, self.paths, scenario="real-default")
        with self.assertRaises(ValueError):
            launch.validate(self.spec, CID, IMAGE, self.paths, scenario="real-scope")

    def test_unapproved_mount_or_entrypoint_never_runs(self):
        for change in ("socket", "source", "write", "command", "other", "running"):
            spec = deepcopy(self.spec)
            if change == "socket":
                spec["Mounts"].append({"Destination": "/var/run/docker.sock"})
            if change == "source":
                spec["Mounts"][0]["Source"] = str(self.root)
            if change == "write":
                spec["Mounts"][1]["RW"] = True
            if change == "command":
                spec["Config"]["Entrypoint"] = ["sh"]
            if change == "other":
                spec["Image"] = "sha256:"+"2"*64
            if change == "running":
                spec["State"]["Status"] = "running"
            with self.subTest(change=change), self.assertRaises(ValueError):
                launch.validate(spec, CID, IMAGE, self.paths)

    def test_mismatched_inspect_cleans_up_only_just_created_container(self):
        self.spec["HostConfig"]["NetworkMode"] = "bridge"
        with patch.object(launch, "docker", side_effect=[CID, json.dumps([self.spec]), ""]) as cli:
            with self.assertRaises(ValueError):
                launch.run_container(IMAGE, self.paths)
        calls = [c.args for c in cli.call_args_list]
        self.assertEqual(["create", "inspect", "rm"], [c[0] for c in calls])
        self.assertEqual(CID, calls[-1][-1])

    def test_exit_zero_cannot_mask_missing_results(self):
        with patch.object(launch, "docker", side_effect=[CID, json.dumps([self.spec]), "", "0", ""]):
            with self.assertRaises((ValueError, FileNotFoundError)):
                launch.run_container(IMAGE, self.paths)

    def test_t06_requires_independent_runs_scope_changes_and_original_anchors(self):
        good = {}
        for tag, ids in (("A","12"), ("B","123"), ("C","12"), ("F7_FT","23"), ("D01","123")):
            verdicts = ["INSUFFICIENT"] * (3 if tag in ("A","B","C") else 1)
            if tag == "B":
                verdicts[0] = "SUPPORTED"
            good[tag] = dict(runId=tag+"-id", scopeId=tag+"-scope", versionIds=list(ids),
                             verdicts=verdicts, externalCalls=0)
        good["anchors"] = [dict(page=n, start=0, end=5, blockId=str(n), evidenceId=str(n)) for n in [5, 6]]
        good["readAudit"] = {
            tag: dict(readVersionIds=good[tag]["versionIds"], unselectedReads=0, bulkReads=0,
                      externalInvocations=0, foreignStatus=404)
            for tag in ("A", "B", "C")
        }
        good["D13"] = dict(sourceScope="B-scope", targetScope="C-scope", acceptedRev=2,
                           targetRevBefore=1, targetRevAfter=1, status=422, code="NOT_ADOPTABLE",
                           reason="OUT_OF_SCOPE", unchanged=True, retaggedStatus=422,
                           retaggedCode="NOT_ADOPTABLE", retaggedReason="NOT_VERIFIED",
                           unchangedAfterRetag=True)
        launch.verify_papers(good)
        for tag in ("A","B","C"):
            for change in (None, {"foreignStatus":200}, {"bulkReads":1}, {"externalInvocations":1},
                           {"unselectedReads":1}, {"readVersionIds":["1","2","archived"]}):
                bad = deepcopy(good)
                if change is None:
                    del bad["readAudit"][tag]
                else:
                    bad["readAudit"][tag].update(change)
                with self.subTest(tag=tag, change=change), self.assertRaises(ValueError):
                    launch.verify_papers(bad)
        for change in (None, {"targetScope":"B-scope"}, {"sourceScope":"A-scope"}, {"acceptedRev":1},
                       {"targetRevAfter":2}, {"status":200}, {"code":"OK"}, {"reason":"NOT_VERIFIED"},
                       {"unchanged":False}, {"retaggedStatus":200}, {"retaggedCode":"OK"},
                       {"retaggedReason":"OUT_OF_SCOPE"}, {"unchangedAfterRetag":False}):
            bad = deepcopy(good)
            if change is None:
                del bad["D13"]
            else:
                bad["D13"].update(change)
            with self.subTest(d13=change), self.assertRaises(ValueError):
                launch.verify_papers(bad)
        for case in ("scope", "external", "anchor", "verdict", "history", "missing", "wrong"):
            bad = deepcopy(good)
            if case == "scope": bad["A"]["versionIds"] = ["1","3"]
            if case == "external": bad["B"]["externalCalls"] = 1
            if case == "anchor": bad["anchors"][0]["end"] = 0
            if case == "verdict": bad["D01"]["verdicts"] = ["SUPPORTED"]
            if case == "history": bad["C"]["runId"] = bad["B"]["runId"]
            if case == "missing": bad["anchors"].pop()
            if case == "wrong": bad["F7_FT"]["versionIds"] = ["1","2"]
            with self.subTest(case=case), self.assertRaises(ValueError):
                launch.verify_papers(bad)


if __name__ == "__main__":
    unittest.main()
