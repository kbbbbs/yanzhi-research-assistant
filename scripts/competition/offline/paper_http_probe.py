"""Additional P0 HTTP checks on a fresh loopback-only research service and file database.

Run inside the same isolated Linux environment as the offline suite with the
reviewed /inputs, /papers and /runner mounts. Only measurements leave tmpfs.
"""
import concurrent.futures
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import threading
import time

sys.path.insert(0, "/runner")
import accept


def expect(condition, label):
    if not condition:
        raise ValueError(label)


def checkpoint(report, stage):
    report["stage"] = stage
    path = Path("/results/http-progress.json")
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    tmp.replace(path)


def api(method, path, auth=None, data=None, files=None, operation=False):
    connection = http.client.HTTPConnection("127.0.0.1", 8092, timeout=160)
    headers = {"Authorization": "Bearer " + auth} if auth else {}
    if operation:
        headers["Idempotency-Key"] = secrets.token_hex(16)
    payload = None
    if data is not None:
        payload = json.dumps(data).encode()
        headers["Content-Type"] = "application/json"
    if files is not None:
        boundary = secrets.token_hex(20)
        chunks = []
        for name, content in files:
            chunks.extend([(f'--{boundary}\r\nContent-Disposition: form-data; name="files"; '
                            f'filename="{name}"\r\nContent-Type: application/pdf\r\n\r\n').encode(),
                           content, b"\r\n"])
        chunks.append(f"--{boundary}--\r\n".encode())
        payload = b"".join(chunks)
        headers["Content-Type"] = "multipart/form-data; boundary=" + boundary
    try:
        connection.request(method, "/api/research" + path, body=payload, headers=headers)
        response = connection.getresponse()
        content = response.read()
        if "json" in (response.getheader("Content-Type") or ""):
            content = json.loads(content)
        return response.status, content
    finally:
        connection.close()


def ok(method, path, auth, **kwargs):
    status, body = api(method, path, auth, **kwargs)
    expect(200 <= status < 300, f"{method} request returned {status}")
    return body


def serve(work, cp, env):
    log = tempfile.TemporaryFile(mode="w+b", dir=work)
    proc = subprocess.Popen(["java", "-XX:ActiveProcessorCount=2", "-Xmx2800m", "-Djava.awt.headless=true",
                             "-Duser.home=" + str(work), "-cp", cp, "com.cupk.research.ResearchApplication"],
                            cwd=work, env=env, stdin=subprocess.DEVNULL, stdout=log,
                            stderr=subprocess.STDOUT)
    try:
        for _ in range(120):
            if proc.poll() is not None:
                log.seek(0)
                lines = log.read().decode("utf-8", errors="replace")
                exception_types = re.findall(r"Caused by: ([\w.]+)", lines)
                bean_names = re.findall(r"creating bean with name '([\w.]+)'", lines)
                raise ValueError("service startup failed: " + ", ".join(dict.fromkeys(bean_names + exception_types)))
            try:
                if api("GET", "/health")[0] == 200:
                    return proc
            except OSError:
                pass
            time.sleep(.5)
        raise TimeoutError("service did not start")
    except BaseException:
        stop(proc)
        raise
    finally:
        log.close()


def stop(proc):
    if proc.poll() is None:
        proc.terminate()
        try:
            proc.wait(timeout=25)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait()


def wait_for_paper(project, paper_id, auth):
    start = time.monotonic()
    while time.monotonic() - start < 900:
        papers = ok("GET", project + "/papers", auth)
        row = next(p for p in papers if p["id"] == paper_id)
        if row["status"] in {"READY", "PARTIAL", "FAILED"}:
            return row, round(time.monotonic() - start, 2)
        time.sleep(2)
    raise TimeoutError("paper did not finish")


def read_book(project, auth, record):
    import pypdfium2 as pdfium

    book_path = Path("/papers/UnderstandingDeepLearning_02_09_26_C.pdf")
    upload = ok("POST", project + "/papers", auth, files=[("long.pdf", book_path.read_bytes())])
    paper_id = upload["receipts"][0]["paperId"]
    doc, elapsed = wait_for_paper(project, paper_id, auth)
    record.update(paperId=paper_id, status=doc["status"], pages=doc.get("pageCount"), secondsAfterUpload=elapsed)
    expect(doc.get("pageCount") == 541 and doc["status"] in ("PARTIAL", "READY"), "long book parse")
    record["samples"] = []
    with pdfium.PdfDocument(str(book_path)) as original:
        expect(len(original) == 541, "unexpected reference edition")
        for number in (50, 270, 500, 541):
            reference = original[number - 1].get_textpage().get_text_range()
            route = project + "/papers/" + paper_id + "/pages/" + str(number)
            page = ok("GET", route, auth)
            def words(text):
                return re.findall(r"[a-z]{3,}", text.casefold())
            ref_words = words(reference)
            text = " ".join(words(page.get("text", "")))
            # Count independently extracted consecutive words, not the printed page number.
            segments = {" ".join(ref_words[i:i+4]) for i in range(len(ref_words)-3)}
            hits = sum(phrase in text for phrase in segments)
            record["samples"].append(dict(page=number, status=page["status"], referenceMatches=hits,
                                          referencePhrases=len(segments)))
            expect(page["page"] == number and hits >= 1 and page["status"] == "TEXT_READY",
                   f"unconfirmed long book page {number}")
    repeat = ok("POST", project + "/papers", auth, files=[("renamed.pdf", book_path.read_bytes())])
    expect(repeat["receipts"][0]["status"] == "DUPLICATE" and not repeat["tasks"] and
           repeat["receipts"][0]["paperId"] == paper_id, "long book duplicate scheduled")
    record["duplicateTasks"] = len(repeat["tasks"])


def check_real_scope(project, owner, other, report):
    papers = []
    for filename in ("1706.03762v7.pdf", "1706.03762v1.pdf", "parmar18a.pdf"):
        data = (Path("/papers") / filename).read_bytes()
        upload = ok("POST", project + "/papers", owner, files=[(filename, data)])
        paper_id = upload["receipts"][0]["paperId"]
        row, _ = wait_for_paper(project, paper_id, owner)
        expect(row["status"] in ("READY", "PARTIAL"), "paper did not produce usable pages")
        papers.append(ok("GET", project + "/papers/" + paper_id, owner))
    late, early, followup = papers
    ok("POST", project + "/papers/" + early["id"] + "/duplicate", owner, data={
        "decision":"KEEP_BOTH", "candidateId":late["id"], "expectedRevision":early["revision"],
        "expectedCandidateRevision":late["revision"], "preferredVersionId":late["id"]})
    papers = [ok("GET", project + "/papers/" + item["id"], owner) for item in papers]
    pins = [dict(workId=d.get("workId", d["id"]), workRev=d.get("workRev", 1), versionId=d["id"],
                 parseRev=d["parseRevision"], indexRev=d["indexVersion"], sha256=d["sha256"]) for d in papers]
    block = next(b for b in late["blocks"] if b.get("page") == 10 and "local, restricted attention" in b["text"])
    start = block["text"].index("local, restricted attention")
    quote = block["text"][start:].split(".", 1)[0]
    anchor = dict(versionId=late["id"], parseRev=late["parseRevision"], blockId=block["id"],
                  start=start, end=start + len(quote))
    claims = []
    for target in ("图像", "音频", "视频"):
        result = ok("POST", project + "/claims", owner, operation=True, data={
            "text":quote, "origins":[anchor], "claimType":"EXISTS", "quantifier":"ANY",
            "conditions":{"method":"局部注意力","object":target,"workType":"实验"}})
        claims.append({k:result[k] for k in ("claimId","claimRev")})
    history = []
    proof = report["realHTTP"] = {}
    for tag, versions in (("A",pins[:2]), ("B",pins), ("C",pins[:2])):
        request = dict(goal="VERIFY", claims=claims, versions=versions,
                       grants=dict(externalSearch=False,generation=[],embedding=[],ocr=[]))
        if history:
            request["parentRunId"] = history[-1]["runId"]
        plan = ok("POST", project + "/plans?include=scope", owner, operation=True, data=request)
        ticket = ok("POST", project + "/runs", owner, operation=True,
                    data={"planId":plan["planId"],"planRev":plan["planRev"],"confirmed":True})
        uri = project + "/runs/" + ticket["runId"] + "?include=scope"
        for _ in range(180):
            snap = ok("GET", uri, owner)
            if snap["status"] not in ("RUNNING","QUEUED"):
                break
            time.sleep(1)
        final = [d for d in snap["decisions"] if d["stage"] == "FINAL"]
        verdicts = [d["verdict"] for d in final]
        proof[tag] = dict(runId=snap["runId"], scopeId=snap["scopeId"], verdicts=verdicts,
                          parentRunId=snap.get("parentRunId"), adoptable=[d["adoptable"] for d in final],
                          versions=[{k:v[k] for k in ("workId","versionId","parseRev","sha256")}
                                    for v in snap["versions"]],
                          checked=[d["checkedCount"] for d in final], calls=snap["externalCalls"],
                          originals=[v["sha256"] for v in snap["versions"]])
        checkpoint(report, "real papers " + tag)
        expect(snap["status"] == "SUCCEEDED" and verdicts == [
            "SUPPORTED" if tag == "B" else "INSUFFICIENT","INSUFFICIENT","INSUFFICIENT"] and
            all(d["checkedCount"] == len(versions) for d in final) and snap["externalCalls"] == 0, "real judgments " + tag)
        history.append(snap)
    b, c = history[1:]
    d = next(d for d in b["decisions"] if d["stage"] == "FINAL" and d["adoptable"])
    evidence = project + "/evidence/" + d["evidenceIds"][0]
    expect(ok("GET", evidence, owner) and api("GET", evidence, other)[0] == 404, "evidence account isolation")
    insert = dict(draftRev=1, runId=b["runId"], scopeId=b["scopeId"], artifactRev=b["artifactRev"],
                  selected=[{k:d[k] for k in ("claimId","claimRev","decisionRev","sentenceId","sentenceRev")}])
    drafts = [ok("POST", project + "/drafts", owner, operation=True, data={"scopeId":run["scopeId"],
              "title":"HTTP " + tag}) for tag, run in (("B",b), ("C",c))]
    bpath, cpath = (project + "/drafts/" + item["draftId"] for item in drafts)
    written = ok("POST", bpath + "/insert", owner, operation=True, data=insert)
    before = ok("GET", cpath, owner)
    code, rejection = api("POST", cpath + "/insert", owner, operation=True, data=insert)
    expect(code == 422 and rejection["code"] == "NOT_ADOPTABLE" and before == ok("GET", cpath, owner),
           "scope C accepted stale conclusion or changed draft")
    check = ok("POST", bpath + "/preflight", owner, operation=True, data={"draftRev":written["draftRev"],"mode":"VERIFIED"})
    download = bpath + "/exports/" + check["ticket"]
    file = ok("GET", download, owner)
    expect(d["sentence"] in file.decode("utf-8") and api("GET", download, other)[0] == 404,
           "verified download or ticket account isolation")
    Path("/results/real-B.md").write_bytes(file)
    proof["writing"] = dict(bRevision=written["draftRev"], cStatus=code, cUnchanged=True,
                            foreignEvidence=404, foreignTicket=404, markdownSha256=hashlib.sha256(file).hexdigest())
    early_path = project + "/papers/" + early["id"]
    late_path = project + "/papers/" + late["id"]
    old_early = ok("GET", early_path, owner)
    old_late = ok("GET", late_path, owner)
    expect(old_late["preferred"] and not old_early["preferred"], "initial preferred edition")
    switch = dict(decision="KEEP_BOTH", candidateId=late["id"], expectedRevision=old_early["revision"],
                  expectedCandidateRevision=old_late["revision"], preferredVersionId=early["id"])
    ok("POST", early_path + "/duplicate", owner, data=switch)
    stale, _ = api("POST", early_path + "/duplicate", owner, data=switch)
    expect(stale == 409, "stale preferred-edition update")
    new_early = ok("GET", early_path, owner)
    new_late = ok("GET", late_path, owner)
    expect(new_early["preferred"] and not new_late["preferred"] and
           new_early["workRev"] == old_early["workRev"], "preferred edition changed membership")
    for path, original in ((late_path, old_late), (early_path, old_early)):
        expect(hashlib.sha256(ok("GET", path + "/file", owner)).hexdigest() == original["sha256"],
               "original edition changed")
    previous = ok("GET", project + "/runs/" + b["runId"] + "?include=scope", owner)
    expect(previous["decisions"] == b["decisions"] and previous["versions"] == b["versions"],
           "changing preferred edition modified the historical run")
    proof["preference"] = dict(fromVersion=late["id"], toVersion=early["id"], preservedRun=b["runId"],
                               staleUpdate=stale, originalHashes=[old_late["sha256"], old_early["sha256"]])
    return history, bpath, ok("GET", bpath, owner), file


def check_restart(project, owner, other, report, state):
    history, draft, original, file = state
    for snap in history:
        uri = project + "/runs/" + snap["runId"] + "?include=scope"
        current = ok("GET", uri, owner)
        expect(current.get("parentRunId")==snap.get("parentRunId") and all(current[key] == snap[key] for key in
                   ("runId","scopeId","versions","decisions","artifactRev","externalCalls")),
               "scope changed after restart")
        expect(api("GET",uri,other)[0] == 404, "foreign scope readable after restart")
    expect(api("GET",draft,other)[0]==404 and ok("GET",draft,owner)==original, "draft changed after restart")
    check = ok("POST", draft+"/preflight",owner,operation=True,
               data={"draftRev":original["draftRev"],"mode":"VERIFIED"})
    again = ok("GET",draft+"/exports/"+check["ticket"],owner)
    expect(again==file,"verified export changed after restart")
    report["realHTTP"]["restart"]=dict(unchanged=list("ABC"),sameDraft=True,sameExport=True,foreignDraft=404)


def run(work, report):
    accept.check_isolation()
    policy = json.loads(Path("/runner/suite.json").read_text())
    accept.check_inputs(Path("/inputs"), Path("/papers"), policy)
    report["inputs"] = accept.sha256(Path("/inputs/SHA256SUMS"))
    checkpoint(report, "compile")
    classes = work / "classes"
    classes.mkdir()
    cp = ":".join([str(classes), "/inputs/classes", *("/inputs/lib/" + item for item in policy["jars"])])
    sources = sorted(Path("/inputs/sources/main").rglob("*.java"))
    subprocess.run(["javac", "-proc:none", "-parameters", "--release", "21", "-encoding", "UTF-8",
                    "-cp", cp, "-d", str(classes), *map(str, sources)], check=True, timeout=180,
                   env=dict(os.environ, JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2"))
    pw = secrets.token_urlsafe(24)
    env = dict(PATH=os.environ["PATH"], HOME=str(work), LANG="C.UTF-8", RESEARCH_PORT="8092",
               RESEARCH_BIND="127.0.0.1", RESEARCH_BOOTSTRAP_PASSWORD=pw, RESEARCH_JWT_SECRET=secrets.token_hex(32),
               GROBID_URL="", RESEARCH_OCR_POLICY="native-first", RESEARCH_TABLE_WORKER="/inputs/research-worker/pdf_tables.py",
               MPLCONFIGDIR=str(work/"matplotlib"))
    if sys.argv[1:]==["--real-default"]:
        # Exercise the application default, without injecting an override.
        del env["RESEARCH_OCR_POLICY"]
    report["ocrPolicy"] = env.get("RESEARCH_OCR_POLICY","auto")
    checkpoint(report, "startup")
    proc = serve(work, cp, env)
    try:
        checkpoint(report, "accounts")
        owner, other = (ok("POST", "/auth/login", None, data={"username": user, "password": pw})["token"]
                        for user in ("teacher", "admin"))
        bad = api("POST", "/auth/login", data={"username":"teacher", "password":pw + "x"})[0]
        title = "p0-http-" + secrets.token_hex(8)
        gate = threading.Barrier(2)
        def create():
            gate.wait(timeout=5)
            return api("POST", "/projects", owner, data={"title": title})
        with concurrent.futures.ThreadPoolExecutor(2) as pool:
            results = list(pool.map(lambda _: create(), range(2)))
        statuses = sorted(code for code, _ in results)
        expect(bad == 401 and statuses == [200,409], "concurrent project create or login")
        expect(next(body for code, body in results if code == 409).get("code") == "DUPLICATE_PROJECT",
               "duplicate project error")
        project = "/projects/" + next(body["id"] for code, body in results if code == 200)
        ok("POST", "/projects", other, data={"title":title})
        private_status, private = api("GET", project, other)
        expect(private_status == 404 and private["code"] == "NOT_FOUND" and title not in json.dumps(private),
               "private project isolation")
        expect(api("GET", project)[0] == 401, "missing login")
        report["accounts"] = dict(concurrent=statuses, wrongPassword=bad, foreignProject=private_status, unsigned=401)
        if sys.argv[1:] == ["--limits"]:
            import upload_limits
            checkpoint(report, "upload boundaries")
            upload_limits.run(work, project, owner, api, ok, expect, report, checkpoint)
            report.update(stage="complete", status="PASS")
            return
        if sys.argv[1:] in (["--real-scope"],["--real-default"]):
            checkpoint(report, "real paper uptake")
            state = check_real_scope(project, owner, other, report)
            checkpoint(report, "real paper restart")
            stop(proc)
            accept.check_isolation()
            proc = serve(work, cp, env)
            check_restart(project, owner, other, report, state)
            report.update(stage="complete", status="PASS")
            return
        checkpoint(report, "mixed and scanned paper")
        scan = Path("/papers/1706.03762v1_img.pdf").read_bytes()
        mixed = ok("POST", project + "/papers", owner, files=[("same.pdf", scan),("same.pdf", b"damaged")])
        observed = [(r["inputIndex"], r["status"]) for r in mixed["receipts"]]
        expect(observed == [(0,"ACCEPTED"),(1,"REJECTED")] and len(mixed["tasks"]) == 1, "mixed receipts")
        failed = ok("POST", project + "/papers", owner, files=[("same.pdf",b"x"),("same.pdf",b"y")])
        expect([r["inputIndex"] for r in failed["receipts"]] == [0,1] and
               all(r["status"] == "REJECTED" for r in failed["receipts"]) and not failed["tasks"],
               "failed-only upload scheduled")
        paper_id = mixed["receipts"][0]["paperId"]
        row, elapsed = wait_for_paper(project, paper_id, owner)
        route = project + "/papers/" + paper_id
        expect(row.get("pageCount") == 15, "scanned PDF page count")
        page = ok("GET", route + "/pages/12", owner)
        png = ok("GET", route + "/pages/12/image", owner)
        expect(png.startswith(b"\x89PNG\r\n\x1a\n") and api("GET", route + "/pages/12", other)[0] == 404,
               "scanned original page or account isolation")
        expect(page["status"] == "FAILED" and not page.get("text") and row["status"] == "PARTIAL",
               "unconfigured OCR must expose missing text")
        digest = hashlib.sha256(scan).hexdigest()
        expect(hashlib.sha256(ok("GET", route + "/file", owner)).hexdigest() == digest, "original PDF changed")
        report["scan"] = dict(status=row["status"], pages=15, page12=page["status"], originalSha256=digest,
                              page12ImageSha256=hashlib.sha256(png).hexdigest(), secondsAfterUpload=elapsed,
                              receipts=observed, rejectedRetryTasks=len(failed["tasks"]), foreignPage=404)
        checkpoint(report, "restart")
        stop(proc)
        proc = serve(work, cp, env)
        expect(ok("GET", project, owner)["title"] == title, "project lost on restart")
        expect(hashlib.sha256(ok("GET", route + "/file", owner)).hexdigest() == digest, "file lost on restart")
        expect(api("GET", route + "/file", other)[0] == 404, "restart account isolation")
        report["restart"] = dict(sameProject=True, sameOriginal=True, foreignOriginal=404)
        checkpoint(report, "long book")
        report["book"] = {}
        read_book(project, owner, report["book"])
        report.update(stage="complete", status="PASS")
    finally:
        stop(proc)


if __name__ == "__main__":
    report = dict(status="RUNNING")
    try:
        with tempfile.TemporaryDirectory(dir="/tmp") as directory:
            run(Path(directory), report)
    except Exception as failure:
        report["status"] = "FAIL"
        report["failure"] = str(failure) if isinstance(failure,(ValueError, accept.Rejected, TimeoutError)) else type(failure).__name__
    path = Path("/results/http-proof.json")
    with path.open("x", encoding="utf-8") as out:
        json.dump(report, out, ensure_ascii=False, indent=2)
    print(json.dumps(report, ensure_ascii=False))
    sys.exit(report["status"] != "PASS")
