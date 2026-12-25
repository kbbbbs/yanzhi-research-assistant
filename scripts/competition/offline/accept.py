#!/usr/bin/env python3
"""Run the research JUnit suite inside a disposable, network-disabled Linux container."""
import hashlib
import importlib.util
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import zipfile
from collections import Counter
from pathlib import Path

RUNNER = Path("/runner")
INPUTS = Path("/inputs")
PAPERS_DIR = Path("/papers")
RESULTS = Path("/results")
PAPERS = {
    "1706.03762v1.pdf", "1706.03762v7.pdf", "1706.03762v1_img.pdf",
    "UnderstandingDeepLearning_02_09_26_C.pdf", "parmar18a.pdf",
}
TOTALS = ("found", "started", "succeeded", "failed", "skipped", "aborted",
          "failed_containers", "skipped_containers", "aborted_containers")


class Rejected(Exception):
    """A fixed, safe diagnostic suitable for the public result file."""


def require(condition, reason):
    if not condition:
        raise Rejected(reason)


def validate_network(links, ipv4_routes, ipv6_routes):
    require(links == {"lo"}, "network interfaces are not loopback-only")
    rows = ipv4_routes.splitlines()
    require(rows and rows[0].split() == (
        "Iface Destination Gateway Flags RefCnt Use Metric Mask MTU Window IRTT".split()
    ), "cannot verify IPv4 routing table")
    for row in rows[1:]:
        fields = row.split()
        require(len(fields) == 11 and fields[0] == "lo"
                and re.fullmatch(r"[0-9a-fA-F]{8}", fields[7])
                and fields[7] != "00000000", "unexpected or default IPv4 route")
    for row in (ipv6_routes or "").splitlines():
        fields = row.split()
        require(len(fields) == 10 and fields[-1] == "lo"
                and re.fullmatch(r"[\da-fA-F]{32}", fields[0])
                and re.fullmatch(r"[\da-fA-F]{2}", fields[1]), "unexpected IPv6 route")
        if fields[1] == "00":
            # Linux records its unreachable null route through lo even with --network none.
            require(fields[:5] == ["0" * 32, "00", "0" * 32, "00", "0" * 32]
                    and fields[5].lower() == "ffffffff" and fields[8] == "00200200",
                    "default IPv6 route")


def validate_identity(uid, status):
    fields = dict(row.split(":", 1) for row in status.splitlines() if ":" in row)
    require(uid == 10001 and fields.get("NoNewPrivs", "").strip() == "1",
            "require uid 10001 and no-new-privileges")
    for field in ("CapEff", "CapPrm", "CapBnd"):
        require(re.fullmatch("0+", fields.get(field, "").strip()), "require --cap-drop ALL")


def check_isolation():
    require(sys.platform == "linux", "Linux container required")
    validate_identity(os.geteuid(), Path("/proc/self/status").read_text())
    interfaces = {name for _, name in socket.if_nameindex()}
    require(interfaces == {path.name for path in Path("/sys/class/net").iterdir()},
            "interface lists do not agree")
    v6 = Path("/proc/net/ipv6_route")
    validate_network(interfaces, Path("/proc/net/route").read_text(),
                     v6.read_text() if v6.exists() else None)
    for path in (Path("/"), RUNNER, INPUTS, PAPERS_DIR):
        require(os.statvfs(path).f_flag & os.ST_RDONLY, "read-only root and input mounts required")
    for path in (RESULTS, Path("/tmp")):
        require(path.is_dir() and os.access(path, os.W_OK), "writable /results and /tmp required")


def sha256(path):
    with path.open("rb") as source:
        digest = hashlib.sha256()
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
        return digest.hexdigest()


def verify_manifest(root, manifest):
    expected = {}
    for line in manifest.read_text("utf-8-sig").splitlines():
        checksum, separator, name = line.partition("  ")
        require(separator and re.fullmatch("[a-fA-F0-9]{64}", checksum) and name
                and "\\" not in name and ":" not in name and name not in expected
                and not set(name.split("/")) & {"", ".", ".."}, "malformed SHA256 manifest")
        expected[name] = checksum.lower()
    actual = {}
    for path in root.rglob("*"):
        require(not path.is_symlink(), "symbolic links forbidden in frozen inputs")
        if path != manifest and not path.is_dir():
            require(path.is_file(), "invalid input type")
            actual[path.relative_to(root).as_posix()] = path
    require(expected and actual.keys() == expected.keys(), "input file list mismatch")
    for name, path in actual.items():
        require(sha256(path) == expected[name], "frozen input hash mismatch")
    return expected


def research_sources(inputs):
    root = inputs / "sources"
    if not root.exists():
        return []
    sources = []
    for scope in ("main", "test"):
        tree = root / scope / "com/cupk/research"
        group = sorted(tree.rglob("*.java"))
        require(group, "incomplete research source tree")
        sources.extend(group)
    return sources


def check_inputs(inputs, papers, policy):
    files = verify_manifest(inputs, inputs / "SHA256SUMS")
    pdfs = verify_manifest(papers, inputs / "papers.sha256")
    require(pdfs.keys() == PAPERS and len(set(pdfs.values())) == len(PAPERS),
            "five distinct reference papers required")
    for filename in pdfs:
        with (papers / filename).open("rb") as source:
            require(b"%PDF-" in source.read(1024), "missing PDF header")
    required = {"research-worker/chart_worker.py", "research-worker/pdf_tables.py"}
    required.update("classes/" + resource for resource in policy.get("resources", []))
    require(required.issubset(files), "worker or fixture missing")
    sources = research_sources(inputs)
    if sources:
        expected_sources = {path.relative_to(inputs).as_posix() for path in sources}
        require({name for name in files if name.startswith("sources/") or name.endswith(".java")}
                == expected_sources, "unexpected compiler input")
        require(all(not name.lower().endswith(".class") or name.startswith("classes/com/cupk/aiacademy/")
                    for name in files), "stale bytecode in source bundle")
    jars = {"lib/" + name for name in policy["jars"]}
    require({name for name in files if name.startswith("lib/")} == jars,
            "missing or unrecognized library")
    for name in jars:
        try:
            with zipfile.ZipFile(inputs / name) as archive:
                require(archive.namelist() and archive.testzip() is None, "invalid library archive")
                if sources:
                    require(not any(entry.endswith(".class") and "/com/cupk/research/" in "/" + entry
                                    for entry in archive.namelist()), "research bytecode in dependency")
        except zipfile.BadZipFile as exc:
            raise Rejected("invalid library archive") from exc
    classes = []
    tree, suffix = ("sources/test/", ".java") if sources else ("classes/", ".class")
    for name in files:
        if not name.startswith(tree + "com/cupk/research/") or not name.endswith(suffix):
            continue
        if not sources:
            with (inputs / name).open("rb") as source:
                require(source.read(4) == b"\xca\xfe\xba\xbe", "invalid research class")
        stem = name[len(tree):-len(suffix)]
        if "$" not in stem and stem.endswith(("Test", "Tests", "IT")):
            classes.append(stem.replace("/", "."))
    require(classes and set(policy["minimum_tests"]).issubset(classes), "required test class missing")
    return sorted(classes)


def validate_results(text, classes, minimum_tests):
    rows = [line.split("\t") for line in text.splitlines()]
    require(rows and rows[-1][0] == "TOTAL" and len(rows[-1]) == len(TOTALS) + 1
            and all(value.isdecimal() for value in rows[-1][1:]), "missing JUnit summary")
    totals = dict(zip(TOTALS, map(int, rows[-1][1:])))
    count = len(rows) - 1
    require(count > 0 and list(totals.values()) == [count] * 3 + [0] * 6,
            "JUnit failure, skip, abort or incomplete execution")
    seen = set()
    counts = Counter()
    for row in rows[:-1]:
        require(len(row) == 4 and row[0] == "CASE" and row[3] == "SUCCESSFUL" and row[2]
                and (row[1], row[2]) not in seen, "invalid, duplicate or unsuccessful test")
        seen.add((row[1], row[2]))
        counts[row[1]] += 1
    require(set(counts) == set(classes) and all(counts[name] >= n for name, n in minimum_tests.items()),
            "JUnit coverage below baseline")
    return totals


def worker_path(binary, interpreter):
    # A symlink outside the virtual environment can hide pyvenv.cfg.
    if interpreter.with_name("python").is_file():
        first = interpreter.parent
    else:
        (binary / "python").symlink_to(interpreter)
        first = binary
    return str(first) + os.pathsep + os.environ.get("PATH", os.defpath)


def run_suite(scratch, policy, classes, report):
    cwd = scratch / "ai-learning-backend"
    binary = scratch / "bin"
    compiled = scratch / "launcher"
    for folder in (cwd, binary, compiled):
        folder.mkdir()
    (scratch / "research-worker").symlink_to(INPUTS / "research-worker", target_is_directory=True)
    env = {
        "HOME": str(scratch), "LANG": "C.UTF-8", "TZ": "UTC",
        "PATH": worker_path(binary, Path(sys.executable)),
        "PYTHONNOUSERSITE": "1", "PYTHONDONTWRITEBYTECODE": "1",
        "MPLBACKEND": "Agg", "MPLCONFIGDIR": str(scratch / "matplotlib"),
        "OPENBLAS_NUM_THREADS": "1", "OMP_NUM_THREADS": "1",
    }

    def run(args, timeout=60):
        result = subprocess.run(args, cwd=cwd, env=env, timeout=timeout, stdin=subprocess.DEVNULL,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        require(result.returncode == 0, "dependency or compilation check failed")
        return result.stdout.decode("utf-8", errors="replace")

    for tool in ("javac", "java"):
        require(shutil.which(tool, path=env["PATH"]), "missing Java tool")
        version = run([tool, "--version"])
        require(re.search(r"(?m)^(?:openjdk|java|javac) 21(?:\.|\s|$)", version), "JDK 21 required")
        report[tool] = 21
    packages = run(["python", "-c", "import matplotlib.pyplot, numpy; "
                    "print(matplotlib.__version__, numpy.__version__)"]).strip().splitlines()[-1]
    require(re.fullmatch(r"[\w.+-]+ [\w.+-]+", packages), "invalid chart worker dependencies")
    report["matplotlib"], report["numpy"] = packages.split()
    cp = os.pathsep.join(map(str, [compiled, INPUTS / "classes"] +
                             [INPUTS / "lib" / jar for jar in policy["jars"]]))
    report["stage"] = "compile"
    sources = research_sources(INPUTS)
    report["source_count"] = len(sources)
    run(["javac", "-proc:none", "-parameters", "--release", "21", "-encoding", "UTF-8", "-cp", cp,
         "-d", str(compiled), str(RUNNER / "OfflineSuite.java"), *map(str, sources)], timeout=180)
    if sources:
        require(all((compiled / (name.replace(".", "/") + ".class")).is_file() for name in classes),
                "compiled test class missing")
    report["stage"] = "junit"
    tsv = RESULTS / "tests.tsv"
    # Recheck immediately before starting tests. Don't persist Spring logs or input text.
    check_isolation()
    process = subprocess.run([
        "java", "-Djava.awt.headless=true", "-Dfile.encoding=UTF-8", "-Duser.home=" + str(scratch),
        "-Xmx2g", "-javaagent:/inputs/lib/mockito-core-5.17.0.jar",
        "-Dresearch.acceptance.dir=/papers", "-Dresearch.acceptance.ft=parmar18a.pdf",
        "-Dresearch.acceptance.receipt=/results/t06.json",
        "-cp", cp, "OfflineSuite", str(tsv), *classes,
    ], cwd=cwd, env=env, timeout=1800, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL)
    report["java_exit"] = process.returncode
    require(process.returncode == 0, "JUnit process terminated abnormally")
    report.update(validate_results(tsv.read_text("utf-8"), classes, policy["minimum_tests"]))
    if (INPUTS/"ui").is_dir():
        report["stage"]="frontend"
        # -I removes the script directory from sys.path. Load the reviewed read-only module by path.
        spec = importlib.util.spec_from_file_location("browser_suite", RUNNER/"browser_suite.py")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        try:
            module.execute(INPUTS, scratch, RESULTS, cp, env, report, check_isolation)
        except module.BrowserCheck as exc:
            raise Rejected(str(exc)) from exc


def execute(report):
    report["stage"] = "isolation"
    check_isolation()
    report["interfaces"] = ["lo"]
    report["default_route"] = False
    report["stage"] = "inputs"
    policy = json.loads((RUNNER / "suite.json").read_text("utf-8"))
    classes = check_inputs(INPUTS, PAPERS_DIR, policy)
    report.update(class_count=len(classes), jar_count=len(policy["jars"]), paper_count=len(PAPERS),
                  inputs_sha256=sha256(INPUTS / "SHA256SUMS"), policy_sha256=sha256(RUNNER / "suite.json"))
    report["stage"] = "dependencies"
    with tempfile.TemporaryDirectory(dir="/tmp", prefix="research-") as directory:
        run_suite(Path(directory), policy, classes, report)
    report["stage"] = "complete"


def main():
    report = {"status": "FAIL"}
    try:
        if any(RESULTS.iterdir()):
            print("FAIL: previous output exists, use a fresh results directory", file=sys.stderr)
            return 1
        execute(report)
        report["status"] = "PASS"
    except Exception as exc:
        report["reason"] = str(exc) if isinstance(exc, Rejected) else type(exc).__name__
    text = json.dumps(report, sort_keys=True)
    print(text, flush=True)
    with (RESULTS / "summary.json").open("x", encoding="utf-8") as output:
        output.write(text + "\n")
    return 0 if report["status"] == "PASS" else 1


if __name__ == "__main__":
    raise SystemExit(main())
