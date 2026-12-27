"""Optional full-stack checks in the same already isolated Linux namespace as JUnit."""
import hashlib
import json
import math
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import time
import tarfile
from pathlib import PurePosixPath

DEPS = Path("/opt/research-ui")
LIVE = {"live-d06.spec.js", "live-verification.spec.js", "live-workspace.spec.js"}
CONFIGS = ("package.json", "package-lock.json", "index.html", "vite.config.js", "playwright.config.js")
D02 = (
    ("ImageTransformer_Table4_CIFAR10.csv", 2.99, "b603c7c547653ae683ca0560bea77b8a9f0df7af9c9ff3b4b5e31564b8496cf3"),
    ("WrongRow.csv", 2.90, "b510025b9fde6718e8d2c24cbffd4f7ccdec8a897d2e0b55f6511de91ec36842"),
)


class BrowserCheck(ValueError):
    """Only constant, non-sensitive diagnostics may be included in a receipt."""


def require(condition, reason):
    if not condition:
        raise BrowserCheck(reason)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def files(front):
    paths = [front / n for n in CONFIGS]
    for tree, types in (("src", {".vue", ".js", ".css"}), ("test", {".js"}), ("e2e", {".js"})):
        paths.extend(p for p in (front/tree).rglob("*") if p.suffix in types and p.is_file())
    require(all(p.is_file() and not p.is_symlink() and p.resolve().is_relative_to(front.resolve())
                and not any(s.startswith(".") or s == "node_modules" for s in p.relative_to(front).parts)
                for p in paths), "unexpected frontend source")
    selected = {p.relative_to(front) for p in paths}
    require(all(Path("e2e")/name in selected for name in LIVE) and Path("src/main.js") in selected
            and any(p.name.endswith(".test.js") for p in selected), "required UI sources missing")
    return selected


def freeze(front, destination):
    selected = files(front)
    destination.mkdir(parents=True, exist_ok=False)
    for relative in selected:
        target = destination/relative
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(front/relative, target)
    match(front, destination)


def match(front, frozen):
    expected = {p: digest(front/p) for p in files(front)}
    actual = {p.relative_to(frozen): digest(p) for p in frozen.rglob("*") if p.is_file()}
    require(actual == expected, "UI snapshot does not match the working tree")


def check_tap(text):
    counts = {}
    for key in ("tests", "pass", "fail", "cancelled", "skipped", "todo"):
        found = re.findall(rf"^# {key} (\d+)\s*$", text, re.M)
        require(len(found) == 1, "missing or repeated TAP total")
        counts[key] = int(found[0])
    require(counts["tests"] == counts["pass"] >= 32 and not any(
        counts[k] for k in ("fail", "cancelled", "skipped", "todo")), "unit test failure or skip")
    return counts["pass"]


def spec_filters(specs):
    # Playwright interprets positional arguments as regexes against full paths.
    return [r"(?:^|/)" + re.escape(name) + "$" for name in sorted(specs)]


def check_playwright(report, specs, minimum):
    stats = report["stats"]
    require(report["errors"] == [] and all(stats[k] == 0 for k in ("skipped", "flaky", "unexpected")),
            "incomplete browser run")
    found = set()
    count = 0

    def visit(suite, filename=""):
        nonlocal count
        filename = Path(suite.get("file") or filename).name
        for spec in suite.get("specs", []):
            require(spec["ok"] and spec["tests"], "unsuccessful browser spec")
            for test in spec["tests"]:
                results = test["results"]
                require(test["expectedStatus"] == "passed" and test["status"] == "expected"
                        and len(results) == 1 and results[0]["status"] == "passed" and results[0]["retry"] == 0,
                        "browser test skipped, retried or failed")
                found.add(filename)
                count += 1
        for child in suite.get("suites", []):
            visit(child, filename)

    for suite in report["suites"]:
        visit(suite)
    require(found == set(specs) and count == stats["expected"] >= minimum, "missing browser coverage")
    return count


def downloads(folder):
    files = {}
    for name in ("核验稿.md", "工作稿.md"):
        hits = list(folder.rglob(name))
        require(len(hits) == 1 and not hits[0].is_symlink() and hits[0].stat().st_size < 2**20,
                "missing or duplicate download")
        files[name] = hits[0].read_text("utf-8")
    verified, working = files.values()
    require(all(t in verified for t in ("2.80", "测试组乙", "2022", "D2.txt"))
            and not any(t in verified for t in ("9.99", "3.00", "D1.txt"))
            and "待核" in working and "9.99" in working, "unexpected download contents")
    return {k: hashlib.sha256(v.encode()).hexdigest() for k, v in files.items()}


def extract_runtime(archive, destination):
    destination.mkdir(parents=True, exist_ok=False)
    seen = set()
    links = []
    total = 0
    with tarfile.open(archive, "r|gz") as source:
        for item in source:
            relative = PurePosixPath(item.name)
            if not relative.parts and item.isdir():
                continue
            require(relative.parts and not relative.is_absolute() and ".." not in relative.parts
                    and "\\" not in item.name and ":" not in item.name and relative not in seen,
                    "invalid or repeated runtime archive member")
            seen.add(relative)
            total += item.size
            require(len(seen) < 50000 and total < 1200 * 1024**2, "runtime archive exceeds budget")
            path = destination / relative
            if item.isdir():
                path.mkdir(parents=True, exist_ok=True)
                continue
            path.parent.mkdir(parents=True, exist_ok=True)
            if item.issym():
                target = PurePosixPath(item.linkname)
                require(path.parent.name == ".bin" and not target.is_absolute()
                        and "\\" not in item.linkname and ":" not in item.linkname
                        and (path.parent / target).resolve().is_relative_to(destination.resolve()),
                        "invalid runtime executable link")
                links.append((path, item.linkname))
                continue
            require(item.isfile(), "unexpected runtime archive member type")
            with source.extractfile(item) as contents, path.open("xb") as target:
                shutil.copyfileobj(contents, target)
            path.chmod(0o755 if item.mode & 0o111 else 0o644)
    for path, target in links:
        require((path.parent / target).is_file() and not path.exists(), "missing or duplicate runtime link")
        path.symlink_to(target)


def runtime_hashes():
    return {'browser.tgz': 'd118d349c02d7bcd690c04581400b3451af275435b208432843f757d4adab8e7',
     'libs.tgz': 'efc18486e2741393f849705ff8f4fdc1176ba9485898667259e5e69330c16072',
     'modules.tgz': 'fb2fa67e07c7bf0a6c4e6f4084fd599c621c6e565cbad5d7dc940aaf308b962f',
     'node.tgz': 'aeeec7b8a2e7c2a27c173262366acd5a14c0298545e6b7de778805c5452506e9',
     'npm.tgz': 'e7ba7f949848d0375f29ad33586d2584cb92366f9808002091e66906b6ae04e9'}


def stage_runtime(source, destination):
    destination.mkdir(exist_ok=False)
    for name, expected in runtime_hashes().items():
        path = source / name
        require(path.is_file() and not path.is_symlink(), "runtime archive missing")
        target = destination / name
        shutil.copyfile(path, target)
        require(digest(target) == expected, "unrecognized runtime archive")


def prepare_runtime(inputs):
    archives = inputs / "ui-archives"
    if not archives.exists():
        return
    expected = runtime_hashes()
    require({p.name for p in archives.iterdir()} == set(expected), "runtime archive set changed")
    for name, checksum in expected.items():
        require(digest(archives / name) == checksum, "unrecognized runtime archive")
    root = Path("/tmp/research-ui-tools")
    root.mkdir(mode=0o700, exist_ok=False)
    for name in expected:
        extract_runtime(archives / name, root / name.removesuffix(".tgz"))


def dependencies(front):
    require((DEPS/"node_modules/.bin/playwright").is_file() and (DEPS/"node_modules/.bin/vite").is_file()
            and (DEPS/"package-lock.json").is_file(), "Linux UI dependencies missing")
    require((front/"package-lock.json").read_bytes().replace(b"\r\n", b"\n") ==
            (DEPS/"package-lock.json").read_bytes().replace(b"\r\n", b"\n"), "image lockfile differs")
    for command in ("node", "npm"):
        require(shutil.which(command), "Node and npm required")


def browser_env(env):
    return {"HOME": env["HOME"], "PATH":env["PATH"], "LANG":"C.UTF-8", "CI":"1",
            "PLAYWRIGHT_BROWSERS_PATH":"/ms-playwright", "PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD":"1",
            "npm_config_offline":"true", "npm_config_audit":"false", "npm_config_update_notifier":"false"}


def link_modules(front):
    modules = front/"node_modules"
    modules.mkdir(parents=True)
    for package in (DEPS/"node_modules").iterdir():
        if package.name.startswith(".") and package.name != ".bin":
            continue
        (modules/package.name).symlink_to(package, target_is_directory=package.is_dir())


def chart_receipts(folder):
    proofs = {}
    for name, last, sha in D02:
        for ext in (".json",".md"):
            hits = list(folder.rglob(name+ext))
            require(len(hits)==1 and not hits[0].is_symlink() and hits[0].stat().st_size < 2**20,
                    "missing, oversized or duplicate D02 export")
            text = hits[0].read_text("utf-8")
            proofs[name+ext] = digest(hits[0])
            if ext == ".md":
                require("图注待核" in text,"lost review warning")
                continue
            data = json.loads(text)
            measure = "NLL_bits_per_dim"
            require(data.get("verificationStatus")=="REVIEW_REQUIRED" and data.get("adoptable") is False
                    and data.get("sourceSha256")==sha and data.get("rows")==4
                    and data.get("columns") == ["bsize", measure]
                    and data.get("x") == "bsize" and data.get("y") == [measure],
                    "wrong chart source, axes or review status")
            stats = data.get("statistics", {}).get(measure, {})
            expected = {"n": 4, "missing": 0, "first": 4.06, "last": last,
                        "min": last, "max": 4.06, "mean": (4.06 + 3.47 + 3.13 + last) / 4,
                        "lastMinusFirst": last - 4.06}
            require(all(type(stats.get(key)) in (int, float)
                        and math.isclose(stats[key], target, rel_tol=0, abs_tol=1e-9)
                        for key, target in expected.items()), "wrong D02 chart statistics")
    return proofs


def writing_receipt(folder):
    paths = list(folder.rglob("writing-safety.json"))
    require(len(paths) == 1 and not paths[0].is_symlink() and paths[0].stat().st_size < 1024,
            "missing, duplicate or oversized writing evidence")
    evidence = json.loads(paths[0].read_text("utf-8"))
    expected = {
        "mixed": [422, "NOT_ADOPTABLE"], "unchanged": True, "lostResponse": True,
        "replay": [200, 200], "sameKey": True, "sameReceipt": True,
        "keyConflict": [409, "KEY_CONFLICT"], "inserted": 2, "afterReplay": 2,
        "oldTicket": [409, "REV_CONFLICT"], "emptyVerified": False, "noTicket": True,
    }
    require(json.dumps(evidence, sort_keys=True) == json.dumps(expected, sort_keys=True),
            "incomplete D11 or T08 writing evidence")
    return digest(paths[0])


def session_receipt(folder):
    files = list(folder.rglob("session-recovery.json"))
    require(len(files) == 1 and not files[0].is_symlink() and files[0].stat().st_size < 1024,
            "missing session recovery evidence")
    data = json.loads(files[0].read_text("utf-8"))
    revision = data.pop("serverRevision", None)
    expected = dict(rejectedSaves=[401,401], unchanged=True, restoredByOwner=True,
                    otherAccountRecovery=False, otherAccountDraft=[404,"NOT_FOUND"])
    require(type(revision) is int and revision >= 2 and
            json.dumps(data, sort_keys=True) == json.dumps(expected, sort_keys=True),
            "incomplete session recovery evidence")
    return digest(files[0])


def reader_receipts(folder):
    paths = {}
    for name in ("reader-location.json", "pdf-page-two.png", "核验结果.md", "reader-revision.json",
                 "reader-pdf-unavailable.png", "reader-archived-page.png"):
        matches = list(folder.rglob(name))
        require(len(matches) == 1 and not matches[0].is_symlink()
                and matches[0].stat().st_size < 16 * 1024**2, "missing or duplicate reader proof")
        paths[name] = matches[0]
    modes = json.loads(paths["reader-location.json"].read_text("utf-8"))
    quote = "A grounded paragraph reports a repeated image measurement."
    require(modes["pdf"]["page"] == 2 and modes["text"]["page"] == 1
            and modes["pdf"]["quote"] == modes["text"]["quote"] == quote
            and modes["pdf"]["mode"] in ("overlapping-box", "page-and-quote")
            and modes["text"]["mode"] == "page-and-quote", "unexpected reader location")
    revision = json.loads(paths["reader-revision.json"].read_text("utf-8"))
    require(revision["interrupted"] >= 1 and revision["current"] > revision["before"] == revision["reopened"]
            and revision["original"] == revision["reopenedBlock"] and revision["page"] == 2
            and set(revision["requestedRevisions"]) == {str(revision["before"])}
            and revision["quote"] == "A preserved quotation identifies the historical edition.",
            "unexpected historical reader revision")
    for name, path in paths.items():
        if name.endswith(".png"):
            require(path.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"), "missing reader screenshot")
    markdown = paths["核验结果.md"].read_text("utf-8")
    require(all(part in markdown for part in ("# 核验结果", "冻结范围", "第 1 页", "future ablation experiment"))
            and "unselected-study" not in markdown, "unexpected verification report")
    return {name: digest(path) for name, path in paths.items()}


def tap_receipt(text):
    count = check_tap(text)
    # Do not archive child-process diagnostics, stack traces or environment values.
    lines = re.findall(r"^ok (\d+) - ([^\r\n]+)$", text.replace("\r\n", "\n"), re.M)
    require([int(n) for n, _ in lines] == list(range(1,count+1)), "missing or repeated TAP case")
    return ("TAP version 13\n" + "".join(f"ok {n} - {name}\n" for n,name in lines)
            + f"1..{count}\n# tests {count}\n# pass {count}\n# fail 0\n# cancelled 0\n# skipped 0\n# todo 0\n")


def playwright_receipt(raw, specs, minimum):
    expected = check_playwright(raw,specs,minimum)
    rows = []
    def walk(suite, file=""):
        file = Path(suite.get("file") or file).name
        for spec in suite.get("specs",[]):
            for test in spec["tests"]:
                result = test["results"][0]
                rows.append(dict(file=file, title=spec["title"], line=spec["line"],
                                 status=result["status"], retry=result["retry"]))
        for child in suite.get("suites",[]):
            walk(child,file)
    for suite in raw["suites"]:
        walk(suite)
    require(len(rows)==expected,"missing browser case")
    return rows


def verify_cases(report, results):
    for key in ("ui_unit","ui_live","ui_mock"):
        path = results/(key+(".tap" if key=="ui_unit" else ".json"))
        require(path.is_file() and not path.is_symlink() and path.stat().st_size < 2**20
                and digest(path)==report["ui_receipts"].get(key), "missing or changed case receipt")
        text=path.read_text("utf-8")
        if key=="ui_unit":
            require(tap_receipt(text)==text and check_tap(text)==report[key],"TAP count or content changed")
            continue
        rows=json.loads(text)
        require(isinstance(rows,list) and len(rows)==report[key] and all(
            set(row)=={"file","title","line","status","retry"} and row["status"]=="passed" and row["retry"]==0
            and type(row["line"]) is int and row["line"]>0 and row["title"]
            and Path(row["file"]).name==row["file"] and row["file"].endswith(".spec.js") for row in rows)
            and len({(r["file"],r["line"],r["title"]) for r in rows})==len(rows),
            "case count, identity or status changed")


def verify_real_draft(path, scope, followup):
    """Verify the downloaded B draft itself, even if a bad file has a matching receipt."""
    sections = path.read_text("utf-8").strip().split("\n\n")
    sentence = "在本次选定的资料中，图像的局部注意力实验已有报告。 [1]"
    require(len(sections) >= 9 and sections[0].startswith("# ") and "\n" not in sections[0]
            and sections[1:4] == ["核验稿 · 范围 " + scope, sentence, "## 来源"]
            and sections[4].startswith("[1] ") and sections[4].endswith("研究 " + followup["workId"])
            and "\n" not in sections[4] and len(sections[5:]) % 2 == 0, "wrong scope, sentence or bibliography")
    version, rev = followup["versionId"], followup["parseRev"]
    require(version and type(rev) is int and rev > 0, "invalid FT revision")
    prefix = re.escape(f"版本 {version}，解析修订 {rev}，第 ")
    pages = set()
    for line, quote in zip(sections[5::2], sections[6::2]):
        match = re.fullmatch(r"(?:parmar18a\.pdf，)?" + prefix + r"(\d+) 页，块 [^，\n]+，码点 \[\d+,\d+\).*", line)
        require(match and quote.startswith("> ") and quote[2:].strip() and "\n" not in quote, "foreign FT source")
        pages.add(int(match[1]))
    require({5,6} <= pages, "missing FT method or experiment")


def real_ui_receipts(folder):
    files = {}
    for name in ("real-ui.json","B-draft.md","real-A.png","real-B.png","real-C.png"):
        paths = list(folder.rglob(name))
        require(len(paths)==1 and not paths[0].is_symlink() and 0<paths[0].stat().st_size<16*1024**2,
                "missing real-paper browser evidence")
        files[name]=paths[0]
        if name.endswith(".png"):
            require(files[name].read_bytes().startswith(b"\x89PNG\r\n\x1a\n"),"invalid browser screenshot")
    proof=json.loads(files["real-ui.json"].read_text("utf-8"))
    runs=proof["runs"]
    require([r["tag"] for r in runs]==list("ABC") and proof["historicalRun"]==runs[1]["id"]
            and all(len({r[k] for r in runs})==3 and all(r[k] for r in runs) for k in ("id","scope"))
            and {5,6}.issubset(proof["pages"]), "missing real-paper history or anchors")
    a,b,c = [set(r["versions"]) for r in runs]
    require(len(a)==2 and a==c and len(b)==3 and a<b,"unrelated browser paper sets")
    for r in runs:
        require(len(r["versions"])==len(set(r["versions"])) and r["calls"]==0
                and r["adoptable"]==[r["tag"]=="B", False, False]
                and all(type(flag) is bool for flag in r["adoptable"])
                and r["verdicts"]==["SUPPORTED" if r["tag"]=="B" else "INSUFFICIENT",
                                    "INSUFFICIENT","INSUFFICIENT"], "unexpected browser verdicts")
    require(digest(files["B-draft.md"])==proof["markdown"] and b-a=={proof["followup"]["versionId"]},
            "real-paper draft missing or changed")
    verify_real_draft(files["B-draft.md"],runs[1]["scope"],proof["followup"])
    return {name:digest(file) for name,file in files.items()}


def verify_receipt(report, results):
    verify_cases(report,results)
    require(report.get("real_ui")==real_ui_receipts(results),"real-paper browser evidence changed")
    require(report.get("reader") == reader_receipts(results), "reader or report evidence changed")
    require(report.get("ui_build") is True and report.get("ui_mock",0) >= 74
            and report.get("ui_unit",0) >= 36 and report.get("ui_live",0) >= 8,
            "missing or incomplete browser results")
    require(chart_receipts(results)==report.get("d02"), "missing or changed D02 proof")
    require(writing_receipt(results)==report.get("writing"), "missing or changed D11 or T08 proof")
    require(report.get("session_recovery") == session_receipt(results), "session receipt changed")
    chart = results/"live-research-chart.png"
    require(chart.is_file() and not chart.is_symlink() and chart.stat().st_size < 16*1024**2
            and chart.read_bytes().startswith(b"\x89PNG\r\n\x1a\n") and report.get("chart")==digest(chart)
            and downloads(results)==report.get("downloads"), "missing or changed chart or downloads")


def execute(inputs, scratch, results, cp, env, report, verify_isolation):
    verify_isolation()
    report["stage"] = "frontend-dependencies"
    front = scratch/"research-frontend"
    prepare_runtime(inputs)
    dependencies(inputs/"ui")
    shutil.copytree(inputs/"ui", front)
    # The cache stays in tmpfs. The original config is unchanged.
    link_modules(front)
    fixture = scratch/"ai-learning-backend/src/test/resources/verification"
    fixture.parent.mkdir(parents=True, exist_ok=True)
    fixture.symlink_to(inputs/"classes/verification",target_is_directory=True)
    environment = browser_env(env)

    def run(args, *, live=None, timeout=240):
        command_env = dict(environment)
        if live:
            command_env.update(RESEARCH_LIVE_TEST="1", RESEARCH_PAPER_DIR="/papers", RESEARCH_TEST_USER="teacher", RESEARCH_TEST_PASSWORD=live)
        task = subprocess.run(args,cwd=front,env=command_env,stdin=subprocess.DEVNULL,
                              stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=timeout)
        if task.returncode and "--reporter=json" in args:
            try:
                details = json.loads(task.stdout)
            except (ValueError, UnicodeError):
                details = {}
            failures = []
            pending = list(details.get("suites", []))
            while pending:
                suite = pending.pop()
                pending.extend(suite.get("suites", []))
                for spec in suite.get("specs", []):
                    name = Path(spec.get("file", "")).name
                    if spec.get("ok") or name not in {p.name for p in (front / "e2e").glob("*.spec.js")}:
                        continue
                    lines = []
                    for test in spec.get("tests", []):
                        for result in test.get("results", []):
                            for err in result.get("errors", []):
                                loc = err.get("location") or {}
                                if Path(loc.get("file", "")).name == name and type(loc.get("line")) is int:
                                    lines.append(loc["line"])
                    failures.append({"file": name, "test_line": spec.get("line"), "assertion_lines": lines})
            report["ui_failures"] = failures
        require(task.returncode == 0, "frontend command failed")
        return task.stdout.decode("utf-8")

    report["stage"] = "frontend-unit"
    tests = sorted(str(p) for p in (front/"test").glob("*.test.js"))
    unit = tap_receipt(run(["node", "--test", "--test-reporter=tap", *tests]))
    report["ui_unit"] = check_tap(unit)
    (results/"ui_unit.tap").write_bytes(unit.encode("utf-8"))
    report["ui_receipts"] = {"ui_unit":digest(results/"ui_unit.tap")}
    report["stage"] = "frontend-build"
    run(["node","node_modules/vite/bin/vite.js","build","--configLoader","runner"])
    require((front/"dist/index.html").is_file(), "missing production build")
    report["ui_build"] = True

    def browser(specs, name, minimum, password=None):
        verify_isolation()
        report["stage"] = name
        folder = scratch/name
        args = ["node", "node_modules/@playwright/test/cli.js", "test", *spec_filters(specs),
                "--retries=0","--workers=1","--reporter=json","--output="+str(folder)]
        raw = run(args,live=password, timeout=1200)
        rows = playwright_receipt(json.loads(raw),specs,minimum)
        report[name] = len(rows)
        path = results/(name+".json")
        path.write_bytes(json.dumps(rows,ensure_ascii=False,indent=2).encode("utf-8"))
        report["ui_receipts"][name] = digest(path)
        return folder

    mock = {p.name for p in (front/"e2e").glob("*.spec.js")} - LIVE
    require(not any(name.startswith("live-") for name in mock), "unclassified live file")
    browser(mock,"ui_mock",74)
    report["stage"] = "backend-start"
    password=secrets.token_urlsafe(24)
    service_env=dict(env, RESEARCH_BOOTSTRAP_PASSWORD=password, RESEARCH_JWT_SECRET=secrets.token_hex(32),
                     RESEARCH_BIND="127.0.0.1", RESEARCH_PORT="8091")
    # Sign a deliberately expired teacher session using the disposable server's own JWT library.
    # The browser receives only the expired credential, never the signing key.
    fixture_source = scratch/"ExpiredSession.java"
    fixture_source.write_text("""import java.time.Instant;
import java.util.Date;
import java.nio.charset.StandardCharsets;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
class ExpiredSession {
    public static void main(String[] args) {
        var secret = System.getenv("RESEARCH_JWT_SECRET").getBytes(StandardCharsets.UTF_8);
        System.out.print(Jwts.builder().subject("2")
            .expiration(Date.from(Instant.now().minusSeconds(300)))
            .signWith(Keys.hmacShaKeyFor(secret)).compact());
    }
}
""", encoding="utf-8")
    expired = subprocess.run(["java", "-cp", cp, str(fixture_source)], env=service_env,
                             check=True, capture_output=True, timeout=45)
    environment["RESEARCH_TEST_EXPIRED_SESSION"] = expired.stdout.decode("ascii").strip()
    verify_isolation()
    proc = subprocess.Popen(["java","-Xmx1500m","-Djava.awt.headless=true","-Duser.home="+str(scratch),
                             "-cp",cp,"com.cupk.research.ResearchApplication"],
                            cwd=scratch/"ai-learning-backend",env=service_env,
                            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        for _ in range(160):
            require(proc.poll() is None, "backend exited")
            try:
                with socket.create_connection(("127.0.0.1",8091),timeout=.5):
                    break
            except OSError:
                time.sleep(.5)
        else:
            raise ValueError("backend did not start")
        folder = browser(LIVE,"ui_live",8,password)
        require(proc.poll() is None, "backend did not remain available")
        report["stage"]="downloads"
        report["downloads"]=downloads(folder)
        report["d02"]=chart_receipts(folder)
        report["writing"] = writing_receipt(folder)
        report["session_recovery"] = session_receipt(folder)
        report["reader"] = reader_receipts(folder)
        report["real_ui"] = real_ui_receipts(folder)
        for name in (*report["real_ui"], *report["reader"], *report["downloads"], *report["d02"], "writing-safety.json", "session-recovery.json"):
            shutil.copyfile(next(folder.rglob(name)), results/name)
        chart = front/"test-results/live-research-chart.png"
        require(chart.is_file() and chart.read_bytes().startswith(b"\x89PNG\r\n\x1a\n"), "missing live chart")
        shutil.copyfile(chart,results/"live-research-chart.png")
        report["chart"]=digest(chart)
        verify_receipt(report,results)
    finally:
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=5)
