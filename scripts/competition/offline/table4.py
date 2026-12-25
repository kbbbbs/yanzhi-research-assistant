"""Independent D02 reference check for the frozen FT edition, never an application verdict."""
import argparse
import csv
import hashlib
import io
import json
import re
import zipfile
from pathlib import Path

from stage import PAPERS, digest

SIZES = [8, 16, 64, 256]


def one(items):
    values = list(items)
    if len(values) != 1:
        raise ValueError("ambiguous or missing reference cell")
    return values[0]


def extract(rows):
    """Rows are ordered by baseline. A cell is (left edge in pt, printed text)."""
    def token(text):
        return "".join(text.lower().split())

    def field(row, x):
        return one(token(text) for start, text in row if abs(start-x) <= 2)

    head = one(i for i, row in enumerate(rows)
               if [token(t) for _, t in row] == ["modeltype", "bsize", "nll"])
    model, size, _ = (x for x, _ in rows[head])
    if head+2 >= len(rows):
        raise ValueError("missing column labels")
    score = one(x for x, text in rows[head+1] if token(text) == "cifar-10")
    if not model < size < score or field(rows[head+2], score) != "(test)":
        raise ValueError("unexpected dataset split")
    start = one(i for i, row in enumerate(rows) if i > head+2 and any(
        abs(x-model) <= 2 and token(t) == "ours1dlocal(8l,cat)" for x, t in row))
    values = []
    for row, expected in zip(rows[start:start+4], SIZES):
        if expected != SIZES[0] and any(x < size-2 for x, _ in row):
            raise ValueError("model changed before final point")
        val = field(row, score)
        if field(row, size) != str(expected) or not re.fullmatch(r"\d+\.\d{2}", val):
            raise ValueError("block size or value ambiguous")
        values.append(val)
    if len(values) != 4 or (start+4 < len(rows) and not any(x < size-2 for x, _ in rows[start+4])):
        raise ValueError("ambiguous model group boundary")
    return values


def compare(reference, text):
    rows = [r for r in csv.reader(io.StringIO(text, newline=""), strict=True) if r]
    if len(rows) != 5 or rows[0] != ["bsize", "NLL_bits_per_dim"] or len(reference) != len(SIZES):
        raise ValueError("wrong CSV schema or row count")
    issues = []
    for row, size, expected in zip(rows[1:], SIZES, reference):
        if len(row) != 2 or row[0] != str(size) or not re.fullmatch(r"\d+\.\d{2}", row[1]):
            raise ValueError("invalid row order, precision or block size")
        if row[1] != expected:
            issues.append(dict(size=size, reference=expected, supplied=row[1]))
    return issues


def read_table(path):
    import pdfplumber
    if digest(path) != PAPERS["parmar18a.pdf"]:
        raise ValueError("unrecognized paper edition")
    with pdfplumber.open(path) as pdf:
        page = pdf.pages[5]
        # This rectangle is edition-specific. Do not generalize it to uploaded papers.
        lines = []
        for char in sorted(page.chars, key=lambda c: -c["matrix"][5]):
            y = page.height - char["matrix"][5]
            if not (307 <= char["x0"] < 556 and 128 < y < 296):
                continue
            if not lines or y-lines[-1][0] > 1.65:
                lines.append((y, []))
            lines[-1][1].append(char)
        rows = []
        for y, chars in lines:
            cells = []
            for ch in sorted(chars, key=lambda c: c["x0"]):
                if not cells or ch["x0"]-cells[-1][-1]["x1"] > 6:
                    cells.append([])
                cells[-1].append(ch)
            rows.append([(cell[0]["x0"], "".join(c["text"] for c in cell)) for cell in cells])
        return extract(rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("paper", type=Path)
    parser.add_argument("fixtures", type=Path)
    args = parser.parse_args()
    reference = read_table(args.paper)
    result = dict(source=digest(args.paper), page=6, table=4, sizes=SIZES,
                  reference=reference, scope="D02 reference only, not chart or product acceptance")
    with zipfile.ZipFile(args.fixtures) as archive:
        for name in ("ImageTransformer_Table4_CIFAR10.csv", "WrongRow.csv"):
            entry = one(e for e in archive.infolist() if e.filename == "表4取数/"+name and e.file_size < 4096)
            data = archive.read(entry)
            result[name] = dict(sha256=hashlib.sha256(data).hexdigest(),
                                mismatches=compare(reference, data.decode("utf-8-sig")))
    print(json.dumps(result, indent=2))
    if result["ImageTransformer_Table4_CIFAR10.csv"]["mismatches"] or \
            result["WrongRow.csv"]["mismatches"] != [dict(size=256, reference="2.99", supplied="2.90")]:
        raise SystemExit("D02 fixture contract changed")


if __name__ == "__main__":
    main()
