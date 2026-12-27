"""Run a locally cached Linux image only after inspecting the created container."""
import argparse
import json
import os
import re
import shutil
import subprocess
from pathlib import Path

import accept
import browser_suite
import stage

TMPFS = "rw,exec,nosuid,nodev,size=3g"
TARGETS = {"/runner", "/inputs", "/papers", "/results"}
HERE = Path(__file__).resolve().parent


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def docker(*args, timeout=30):
    # A named desktop context is checked once, then pin the local pipe directly.
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith("DOCKER_")}
    env.update(DOCKER_CLI_TELEMETRY_DISABLED="true", DOCKER_CLI_HINTS="false")
    prefix = [] if args[0] == "context" else ["--host", "npipe:////./pipe/dockerDesktopLinuxEngine"]
    return subprocess.run(["docker", *prefix, *args], check=True, stdin=subprocess.DEVNULL,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE, encoding="utf-8",
                          errors="replace", timeout=timeout, env=env).stdout.strip()


def check_engine(host):
    require(host == "npipe:////./pipe/dockerDesktopLinuxEngine", "local Docker Desktop pipe required")


def match_sources(inputs, src):
    """A valid old manifest still cannot certify new source."""
    expected = {}
    for kind in ("main", "test"):
        root = src / kind / "java"
        group = sorted((root / "com/cupk/research").rglob("*.java"))
        require(group, "research source tree is incomplete")
        for path in group:
            expected[Path(kind)/path.relative_to(root)] = stage.digest(path)
    base = inputs / "sources"
    actual = {p.relative_to(base): stage.digest(p) for p in base.rglob("*.java")}
    require(actual == expected, "frozen sources differ from checkout")
    return len(actual)


def create_args(image, paths):
    require(re.fullmatch("sha256:[0-9a-f]{64}", image), "use local immutable image ID")
    require(paths.keys() == TARGETS, "unexpected bind targets")
    args = ["create", "--pull", "never", "--network", "none", "--read-only",
            "--user", "10001:10001", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
            "--ipc", "private", "--no-healthcheck", "--tmpfs", "/tmp:"+TMPFS,
            "--pids-limit", "512", "--entrypoint", "python3", "--workdir", "/tmp"]
    for target, path in paths.items():
        require(path.is_absolute() and "," not in str(path) and path.is_dir(), "invalid mount source")
        mode = "" if target == "/results" else ",readonly"
        args.extend(["--mount", f"type=bind,source={path},target={target}{mode}"])
    return args+[image, "-I", "-B", "/runner/accept.py"]


def normal_path(value):
    # Docker Desktop can present a bind as a Windows path or a Linux VM translation.
    name = str(value).replace("\\", "/")
    name = re.sub(r"^/(?:run/desktop/mnt/host|host_mnt)/([a-zA-Z])/", r"\1:/", name)
    return name.casefold() if re.match(r"^[A-Za-z]:/", name) else name


def validate(spec, cid, image, paths, *, scenario="suite"):
    require(spec["Id"] == cid and spec["Image"] == image and spec["State"]["Status"] == "created",
            "unexpected container identity or state")
    conf = spec["Config"]
    entry = {"suite": ["-I", "-B", "/runner/accept.py"],
             "intake": ["-I", "-B", "/runner/paper_http_probe.py"],
             "real-default": ["-I", "-B", "/runner/paper_http_probe.py", "--real-default"],
             "real-scope": ["-I", "-B", "/runner/paper_http_probe.py", "--real-scope"],
             "limits": ["-I", "-B", "/runner/paper_http_probe.py", "--limits"]}[scenario]
    require(conf["User"] == "10001:10001" and conf["Entrypoint"] == ["python3"]
            and conf["Cmd"] == entry, "unexpected container entry")
    host = spec["HostConfig"]
    require(host["NetworkMode"] == "none" and not host["PortBindings"] and not host["PublishAllPorts"]
            and host["PidMode"] == "" and host["IpcMode"] == "private", "unexpected network or namespaces")
    require(host["Privileged"] is False and host["ReadonlyRootfs"] is True
            and host["CapDrop"] == ["ALL"] and not host["CapAdd"]
            and host["SecurityOpt"] in (["no-new-privileges"], ["no-new-privileges=true"])
            and host["Tmpfs"] == {"/tmp": TMPFS}, "unexpected isolation settings")
    mounts = spec["Mounts"]
    require(len(mounts) == len(paths) and {m["Destination"] for m in mounts} == TARGETS,
            "unexpected mount set")
    for mount in mounts:
        name = mount["Destination"]
        require(mount["Type"] == "bind" and mount["RW"] == (name == "/results")
                and normal_path(mount["Source"]) == normal_path(paths[name]), "unexpected mount source or mode")


def verify_papers(proof):
    tags = ("A", "B", "C", "F7_FT", "D01")
    for key in ("runId", "scopeId"):
        values = [proof[tag][key] for tag in tags]
        require(all(values) and len(set(values)) == len(tags), "missing or reused run or scope")
    versions = {}
    for tag, count in zip(tags, (2, 3, 2, 2, 3)):
        item = proof[tag]
        versions[tag] = set(item["versionIds"])
        require(all(versions[tag]) and len(versions[tag]) == len(item["versionIds"]) == count,
                "wrong number of papers")
        expected = ["INSUFFICIENT"] * (3 if tag in ("A", "B", "C") else 1)
        if tag == "B":
            expected[0] = "SUPPORTED"
        require(item["verdicts"] == expected and item["externalCalls"] == 0, "unexpected verdict or call")
    require(versions["A"] == versions["C"] < versions["B"] == versions["D01"]
            and versions["F7_FT"] < versions["B"] and versions["F7_FT"] != versions["A"],
            "T06 scope mismatch")
    d13 = dict(sourceScope=proof["B"]["scopeId"], targetScope=proof["C"]["scopeId"],
               acceptedRev=2, targetRevBefore=1, targetRevAfter=1, status=422,
               code="NOT_ADOPTABLE", reason="OUT_OF_SCOPE", unchanged=True,
               retaggedStatus=422, retaggedCode="NOT_ADOPTABLE", retaggedReason="NOT_VERIFIED",
               unchangedAfterRetag=True)
    require(json.dumps(proof.get("D13"), sort_keys=True) == json.dumps(d13, sort_keys=True),
            "missing positive adoption or failed B-to-C isolation")
    expected_reads = {
        tag: dict(readVersionIds=sorted(versions[tag]), unselectedReads=0, bulkReads=0,
                  externalInvocations=0, foreignStatus=404)
        for tag in ("A", "B", "C")
    }
    require(json.dumps(proof.get("readAudit"), sort_keys=True) == json.dumps(expected_reads, sort_keys=True),
            "missing or inconsistent T06 reads, external invocations or access checks")
    anchors = proof["anchors"]
    require({5, 6}.issubset({a["page"] for a in anchors})
            and all(a["blockId"] and a["evidenceId"] and 0 <= a["start"] < a["end"] for a in anchors),
            "missing page anchors")


def run_container(image, paths):
    cid = docker(*create_args(image, paths))
    require(re.fullmatch("[0-9a-f]{64}", cid), "invalid new container ID")
    try:
        spec, = json.loads(docker("inspect", "--type", "container", cid))
        validate(spec, cid, image, paths)
        docker("start", cid)
        full = (paths["/inputs"]/"ui").is_dir()
        status = docker("wait", cid, timeout=5500 if full else 2100)
        require(status == "0", "container stopped without passing; inspect results/summary.json")
        results = paths["/results"]
        report = json.loads((results / "summary.json").read_text("utf-8"))
        require(report["status"] == "PASS" and report["interfaces"] == ["lo"]
                and report["default_route"] is False and report["java_exit"] == 0
                and report["policy_sha256"] == stage.digest(HERE / "suite.json")
                and report["inputs_sha256"] == stage.digest(paths["/inputs"] / "SHA256SUMS"),
                "incomplete isolation or input receipt")
        policy = json.loads((HERE / "suite.json").read_text("utf-8"))
        classes = accept.check_inputs(paths["/inputs"], paths["/papers"], policy)
        totals = accept.validate_results((results / "tests.tsv").read_text("utf-8"),
                                         classes, policy["minimum_tests"])
        require(all(report[k] == v for k, v in totals.items()), "JUnit receipt mismatch")
        verify_papers(json.loads((results / "t06.json").read_text("utf-8")))
        if full:
            browser_suite.verify_receipt(report, results)
        return dict(report, image=image, network_mode="none", container=cid, full_stack=full,
                    paper_proof_sha256=stage.digest(results / "t06.json"))
    finally:
        docker("rm", "--force", cid)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("inputs", "papers", "out"):
        parser.add_argument("--"+name, type=Path, required=True)
    parser.add_argument("--image", required=True, help="locally reviewed image ID, sha256:...")
    parser.add_argument("--with-ui", action="store_true", help="require frontend and real browser results")
    args = parser.parse_args(argv)
    inputs, papers, out = args.inputs.resolve(), args.papers.resolve(), args.out.resolve()
    require(not out.exists() and not out.is_relative_to(inputs) and not out.is_relative_to(papers),
            "use a fresh output directory outside the inputs")
    require(re.fullmatch("sha256:[0-9a-f]{64}", args.image), "immutable local image required")
    policy = json.loads((HERE / "suite.json").read_text("utf-8"))
    src = HERE.parents[2] / "ai-learning-backend/src"
    accept.check_inputs(inputs, papers, policy)
    count = match_sources(inputs, src)
    require(args.with_ui == (inputs/"ui").is_dir(), "frontend scope and frozen inputs differ")
    if args.with_ui:
        browser_suite.match(HERE.parents[2]/"research-frontend",inputs/"ui")
    require(accept.verify_manifest(papers, inputs / "papers.sha256") == stage.PAPERS,
            "acceptance paper revision changed")
    check_engine(docker("context", "inspect", "desktop-linux", "--format", "{{.Endpoints.docker.Host}}"))
    image, = json.loads(docker("image", "inspect", args.image))
    require(image["Os"] == "linux" and image["Id"] == args.image, "local Linux image required")
    out.mkdir(parents=True, exist_ok=False)
    runner, results = out / "runner", out / "results"
    runner.mkdir()
    results.mkdir()
    for name in ("accept.py", "OfflineSuite.java", "suite.json", "browser_suite.py"):
        shutil.copyfile(HERE / name, runner / name)
    receipt = run_container(args.image, {"/runner": runner, "/inputs": inputs, "/papers": papers,
                                         "/results": results})
    require(count == receipt["source_count"] == match_sources(inputs, src), "sources changed during run")
    if args.with_ui:
        browser_suite.match(HERE.parents[2]/"research-frontend",inputs/"ui")
        require(receipt["full_stack"], "missing full-stack receipt")
    (out / "verified.json").write_text(json.dumps(receipt, sort_keys=True)+"\n", encoding="utf-8")
    print("Verified successful JUnit cases:", receipt["succeeded"])


if __name__ == "__main__":
    main()
