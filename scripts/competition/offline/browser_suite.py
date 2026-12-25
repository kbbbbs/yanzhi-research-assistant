"""Optional full-stack checks in the same already isolated Linux namespace as JUnit."""
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import time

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
            delta = data["statistics"]["NLL_bits_per_dim"]["lastMinusFirst"]
            require(data.get("verificationStatus")=="REVIEW_REQUIRED" and data.get("adoptable") is False
                    and data.get("sourceSha256")==sha and data.get("rows")==4
                    and abs(delta-(last-4.06))<1e-6, "wrong chart source, data or review status")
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


def verify_receipt(report, results):
    require(report.get("ui_build") is True and report.get("ui_mock",0) >= 72
            and report.get("ui_unit",0) >= 32 and report.get("ui_live",0) >= 5,
            "missing or incomplete browser results")
    require(chart_receipts(results)==report.get("d02"), "missing or changed D02 proof")
    require(writing_receipt(results)==report.get("writing"), "missing or changed D11 or T08 proof")
    chart = results/"live-research-chart.png"
    require(chart.is_file() and not chart.is_symlink() and chart.stat().st_size < 16*1024**2
            and chart.read_bytes().startswith(b"\x89PNG\r\n\x1a\n") and report.get("chart")==digest(chart)
            and downloads(results)==report.get("downloads"), "missing or changed chart or downloads")


def execute(inputs, scratch, results, cp, env, report, verify_isolation):
    verify_isolation()
    report["stage"] = "frontend-dependencies"
    front = scratch/"research-frontend"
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
            command_env.update(RESEARCH_LIVE_TEST="1", RESEARCH_TEST_USER="teacher", RESEARCH_TEST_PASSWORD=live)
        task = subprocess.run(args,cwd=front,env=command_env,stdin=subprocess.DEVNULL,
                              stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,timeout=timeout)
        require(task.returncode == 0, "frontend command failed")
        return task.stdout.decode("utf-8")

    report["stage"] = "frontend-unit"
    tests = sorted(str(p) for p in (front/"test").glob("*.test.js"))
    report["ui_unit"] = check_tap(run(["node", "--test", "--test-reporter=tap", *tests]))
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
        report[name] = check_playwright(json.loads(raw),specs,minimum)
        return folder

    mock = {p.name for p in (front/"e2e").glob("*.spec.js")} - LIVE
    require(not any(name.startswith("live-") for name in mock), "unclassified live file")
    browser(mock,"ui_mock",72)
    report["stage"] = "backend-start"
    password=secrets.token_urlsafe(24)
    service_env=dict(env, RESEARCH_BOOTSTRAP_PASSWORD=password, RESEARCH_JWT_SECRET=secrets.token_hex(32),
                     RESEARCH_BIND="127.0.0.1", RESEARCH_PORT="8091")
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
        folder = browser(LIVE,"ui_live",5,password)
        require(proc.poll() is None, "backend did not remain available")
        report["stage"]="downloads"
        report["downloads"]=downloads(folder)
        report["d02"]=chart_receipts(folder)
        report["writing"] = writing_receipt(folder)
        for name in (*report["downloads"], *report["d02"], "writing-safety.json"):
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
