"""Measure the documented paper-intake limits against one loopback research service."""
import http.client
import json
from pathlib import Path
from zipfile import ZipFile

MIB = 1024 * 1024
LIMIT = 500 * MIB
BOUNDARY = b"research-p0-limit-fixture"
END = b"--" + BOUNDARY + b"--\r\n"


def header(name):
    return (b"--" + BOUNDARY + b'\r\nContent-Disposition: form-data; name="files"; filename="'
            + name.encode("ascii") + b'"\r\nContent-Type: application/octet-stream\r\n\r\n')


def wire_size(parts):
    return sum(len(header(name)) + path.stat().st_size + 2 for name, path in parts) + len(END)


def entity(parts):
    for name, path in parts:
        yield header(name)
        with path.open("rb") as reader:
            while block := reader.read(128 * 1024):
                yield block
        yield b"\r\n"
    yield END


def pdf(path, pages, size=None):
    """Write a valid native-text PDF. An unreferenced sparse stream sets the exact byte length."""
    text = b"BT /F1 11 Tf 20 700 Td (A synthetic research intake fixture with native text for document boundary validation and page counting.) Tj ET"
    refs = " ".join(f"{n + 5} 0 R" for n in range(pages))
    objects = [b"<< /Type /Catalog /Pages 2 0 R >>",
               f"<< /Type /Pages /Kids [{refs}] /Count {pages} >>".encode(),
               b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
               f"<< /Length {len(text)} >>\nstream\n".encode() + text + b"\nendstream"]
    objects.extend([b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 600 800] "
                    b"/Resources << /Font << /F1 3 0 R >> >> /Contents 4 0 R >>"] * pages)

    def emit(padding):
        with path.open("wb") as out:
            out.write(b"%PDF-1.4\n")
            offsets = []
            for index, obj in enumerate(objects, 1):
                offsets.append(out.tell())
                out.write(f"{index} 0 obj\n".encode() + obj + b"\nendobj\n")
            offsets.append(out.tell())
            out.write(f"{len(offsets)} 0 obj\n<< /Length {padding:010d} >>\nstream\n".encode())
            out.seek(padding, 1)
            out.write(b"\nendstream\nendobj\n")
            xref = out.tell()
            count = len(offsets) + 1
            out.write(f"xref\n0 {count}\n0000000000 65535 f \n".encode())
            for offset in offsets:
                out.write(f"{offset:010d} 00000 n \n".encode())
            out.write(f"trailer\n<< /Size {count} /Root 1 0 R >>\nstartxref\n{xref:010d}\n%%EOF\n".encode())

    emit(0)
    if size is not None:
        padding = size - path.stat().st_size
        if padding < 0:
            raise ValueError("PDF target size too small")
        emit(padding)
    return path


def submit(project, token, parts, *, chunked=False):
    conn = http.client.HTTPConnection("127.0.0.1", 8092, timeout=240)
    headers = {"Content-Type": "multipart/form-data; boundary=" + BOUNDARY.decode(),
               "Authorization": "Bearer " + token}
    if not chunked:
        headers["Content-Length"] = str(wire_size(parts))
    try:
        conn.request("POST", "/api/research" + project + "/papers", body=entity(parts),
                     headers=headers, encode_chunked=chunked)
        response = conn.getresponse()
        raw = response.read()
        return response.status, json.loads(raw) if "json" in (response.getheader("Content-Type") or "") else {}
    finally:
        conn.close()


def selection_limits(token, api, ok, expect, report, checkpoint):
    project = "/projects/" + ok("POST", "/projects", token, data={"title":"P0 selection boundaries"})["id"]
    ids = []
    with ZipFile("/inputs/classes/verification/batch100.zip") as files:
        for start, end in ((1, 51), (51, 101), (101, 102)):
            samples = [(name, files.read(name)) for i in range(start, end) for name in [f"B{i:03d}.txt"]]
            response = ok("POST", project + "/papers", token, files=samples)
            expect([r["status"] for r in response["receipts"]] == ["ACCEPTED"] * len(samples),
                   "controlled selection batch intake")
            ids.extend(r["paperId"] for r in response["receipts"])
    expect(len(set(ids)) == 101, "distinct paper IDs required for selection boundaries")
    results = report["selection"] = {}
    checks = (("compare", "/runs", 2, 30), ("ask", "/ask", 1, 30),
              ("graph", "/analysis/graph", 1, 100), ("review", "/analysis/review", 1, 100))
    for label, endpoint, low, high in checks:
        cases = results[label] = []
        for n in (low-1, low, high, high+1):
            before = len(ok("GET", project + "/tasks", token))
            request = {"paperIds":ids[:n]}
            if label == "compare":
                request.update(steps=["compare"], confirmed=True)
            if label == "ask":
                request["question"] = "Which papers were selected?"
            status, response = api("POST", project + endpoint, token, data=request)
            delta = len(ok("GET", project + "/tasks", token)) - before
            cases.append({"count":n, "status":status, "newTasks":delta})
            checkpoint(report, "selection " + label)
            if low <= n <= high:
                expect(200 <= status < 300 and delta == 1 and response.get("id"), label + " accepted range")
            else:
                expect(status == 422 and delta == 0, label + " out-of-range must not queue a task")


def run(work, project, token, api, ok, expect, report, checkpoint):
    selection_limits(token, api, ok, expect, report, checkpoint)
    results = report["boundaries"] = {}
    def counts():
        return [len(ok("GET", project + suffix, token)) for suffix in ("/papers", "/tasks")]
    def save(label, **facts):
        results[label] = facts
        checkpoint(report, label)

    tiny = work / "small.txt"
    tiny.write_text("Research intake fixture", encoding="utf-8")
    fifty = [(f"file-{i}.txt", tiny) for i in range(50)]
    status, _ = submit(project, token, fifty + [("extra.txt", tiny)])
    save("files51", status=status, counts=counts())
    expect(400 <= status < 500 and counts() == [0, 0], "51 files must reject whole batch")
    doc = pdf(work / "large.pdf", 1, 200*MIB)
    over = pdf(work / "large-extra.pdf", 1, 200*MIB + 1)
    too_many = pdf(work / "pages-extra.pdf", 1001)
    txt = work / "large.txt"
    with txt.open("wb") as out:
        # An OCR-free native text sample with bounded memory during construction.
        for _ in range(320):
            out.write(b" " * 65536)
        out.write(b"x")
    status, body = submit(project, token, [("pdf.pdf", over), ("text.txt", txt), ("pages.pdf", too_many)])
    rejected = [r["status"] for r in body.get("receipts", [])]
    save("singleFilesOver", status=status, pdfBytes=over.stat().st_size, textBytes=txt.stat().st_size,
         pages=1001, receipts=rejected, counts=counts())
    expect(status == 200 and rejected == ["REJECTED"] * 3 and counts() == [0,0], "individual over-limit files")

    with txt.open("r+b") as out:
        out.truncate(20*MIB)
        out.write(b"Research intake fixture.")
    balance = work / "balance.pdf"
    balance.touch()
    parts = [("pdf.pdf", doc), ("copy.pdf", doc), ("text.txt", txt), ("balance.pdf", balance)]
    remaining = LIMIT - wire_size(parts)
    pdf(balance, 1, remaining + 1)
    expect(wire_size(parts) == LIMIT + 1, "oversized HTTP entity setup")
    status, _ = submit(project, token, parts, chunked=True)
    save("requestOver", status=status, entityBytes=wire_size(parts), chunked=True, counts=counts())
    expect(400 <= status < 500 and counts() == [0,0], "500 MiB plus one must reject whole request")

    pdf(balance, 1, remaining)
    expect(wire_size(parts) == LIMIT, "exact HTTP entity setup")
    status, body = submit(project, token, parts)
    labels = [r["status"] for r in body.get("receipts", [])]
    save("requestExact", status=status, entityBytes=wire_size(parts), pdfBytes=doc.stat().st_size,
         textBytes=txt.stat().st_size, receipts=labels, counts=counts())
    expect(status == 200 and labels == ["ACCEPTED","DUPLICATE","ACCEPTED","ACCEPTED"]
           and counts() == [3,3], "500 MiB request with exact individual limits")
    status, body = submit(project, token, fifty)
    labels = [r["status"] for r in body.get("receipts", [])]
    save("files50", status=status, submitted=len(fifty), receipts=labels, counts=counts())
    expect(status == 200 and labels == ["ACCEPTED"] + ["DUPLICATE"] * 49
           and counts() == [4,4], "50 distinct submissions of one file")
    thousand = pdf(work / "pages.pdf", 1000)
    status, body = submit(project, token, [("pages.pdf", thousand)])
    save("pages1000", status=status, pages=1000, counts=counts())
    expect(status == 200 and body["receipts"][0]["status"] == "ACCEPTED" and counts() == [5,5],
           "exactly 1000 pages must be accepted")
