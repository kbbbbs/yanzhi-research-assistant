"""Extract native PDF table cells with original geometry. No OCR or generated cells."""
import argparse
import json
from pathlib import Path

import pdfplumber


def extract(source, regions=None):
    tables = []
    errors = []
    with pdfplumber.open(source) as document:
        if len(document.pages) > 1000:
            raise ValueError("PDF exceeds 1000 pages")
        requested = regions or [{"page": number + 1} for number in range(len(document.pages))]
        for region in requested:
            number = int(region["page"])
            if not 1 <= number <= len(document.pages):
                raise ValueError("Table region page is outside document")
            page = document.pages[number - 1]
            try:
                bounds = region.get("bbox", [0, 0, 1, 1])
                if len(bounds) != 4 or not all(0 <= float(value) <= 1 for value in bounds):
                    raise ValueError("Table bounds must be normalized coordinates")
                absolute = (bounds[0] * page.width, bounds[1] * page.height,
                            bounds[2] * page.width, bounds[3] * page.height)
                area = page.crop(absolute)
                detected = area.find_tables()
                usable_lines = any(len(table.extract()) >= 2
                                   and max(map(len, table.extract()), default=0) >= 2
                                   and not table_problem(table.extract()) for table in detected)
                if not usable_lines and region.get("bbox"):
                    detected = area.find_tables({"vertical_strategy": "text", "horizontal_strategy": "text",
                                                 "min_words_vertical": 2})
                for table in detected:
                    rows = table.extract()
                    if len(rows) < 2 or max(map(len, rows), default=0) < 2:
                        continue
                    problem = table_problem(rows)
                    if problem:
                        errors.append({"page": number, "status": "REVIEW_REQUIRED", "message": problem,
                                       "bbox": normalize(table.bbox, page.width, page.height)})
                        continue
                    cells = []
                    for row_index, row in enumerate(table.rows):
                        for column_index, box in enumerate(row.cells):
                            if box is None:
                                continue
                            value = rows[row_index][column_index] if column_index < len(rows[row_index]) else None
                            cells.append({"row": row_index, "column": column_index,
                                          "text": value,
                                          "bbox": normalize(box, page.width, page.height)})
                    tables.append({"page": number, "bbox": normalize(table.bbox, page.width, page.height),
                                   "rows": rows, "cells": cells, "status": "EXTRACTED",
                                   "method": "PDFPLUMBER_NATIVE"})
            except Exception as failure:
                errors.append({"page": number, "status": "FAILED", "message": str(failure)[:300]})
            finally:
                page.close()
    return {"tables": tables, "errors": errors, "method": "PDFPLUMBER_NATIVE"}


def table_problem(rows):
    if max(map(len, rows), default=0) > 20:
        return "DENSE_GRID_REQUIRES_REVIEW"
    return None


def normalize(box, width, height):
    return [round(box[0] / width, 6), round(box[1] / height, 6),
            round(box[2] / width, 6), round(box[3] / height, 6)]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--input", required=True)
    parser.add_argument("--output", required=True)
    parser.add_argument("--regions", default="[]")
    args = parser.parse_args()
    source = Path(args.input).resolve(strict=True)
    if source.stat().st_size > 200 * 1024 * 1024:
        raise ValueError("PDF exceeds 200 MiB")
    result = extract(source, json.loads(args.regions))
    Path(args.output).write_text(json.dumps(result, ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    main()
