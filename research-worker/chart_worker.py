"""Deterministic CSV charts. Only fixed plotting templates execute in this worker."""
from __future__ import annotations

import csv
import hashlib
import json
import math
from pathlib import Path
import shutil
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib import font_manager
from mpl_toolkits.mplot3d.art3d import Poly3DCollection
import numpy as np


MAX_BYTES = 20 * 1024 * 1024
MAX_ROWS = 100_000
MAX_COLUMNS = 100
KINDS = {"table", "line", "bar", "radar", "radar3d"}


def number(value):
    try:
        parsed = float(value)
        return parsed if math.isfinite(parsed) else None
    except (ValueError, TypeError):
        return None


def read_csv(path):
    if path.stat().st_size > MAX_BYTES:
        raise ValueError("CSV exceeds 20 MiB")
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.reader(stream)
        header = next(reader, None)
        if not header or len(header) > MAX_COLUMNS:
            raise ValueError("CSV needs 1–100 columns")
        header = [value.strip() for value in header]
        if any(not value for value in header) or len(set(header)) != len(header):
            raise ValueError("CSV contains empty or duplicate headers")
        rows = []
        for raw in reader:
            if not raw or all(not value.strip() for value in raw):
                continue
            if len(raw) != len(header):
                raise ValueError(f"CSV row {len(rows) + 2} has a different column count")
            rows.append(dict(zip(header, raw)))
            if len(rows) > MAX_ROWS:
                raise ValueError("CSV exceeds 100000 rows")
    if not rows:
        raise ValueError("CSV contains no data rows")
    return header, rows


def render(csv_path, specification, output_dir, bundle=True):
    source = Path(csv_path).resolve()
    output = Path(output_dir).resolve()
    header, rows = read_csv(source)
    kind = specification.get("kind", "line")
    if kind == "3d-radar":
        kind = "radar3d"
    if kind not in KINDS:
        raise ValueError("Unsupported chart kind")
    x = specification.get("x") or header[0]
    ys = specification.get("y") or [column for column in header if column != x and any(number(row[column]) is not None for row in rows)]
    if isinstance(ys, str):
        ys = [ys]
    if x not in header or not ys or len(ys) > 12 or any(column not in header for column in ys):
        raise ValueError("Select valid x and numeric y column names (at most 12 series)")
    if len(set(ys)) != len(ys):
        raise ValueError("Selected y columns contain duplicates")
    statistics = {}
    for column in ys:
        values = [number(row[column]) for row in rows]
        finite = [value for value in values if value is not None]
        if not finite:
            raise ValueError(f"Column {column} contains no finite numeric data")
        statistics[column] = {
            "n": len(finite), "missing": len(values) - len(finite),
            "min": min(finite), "max": max(finite),
            "mean": sum(finite) / len(finite),
            "first": finite[0], "last": finite[-1],
            "lastMinusFirst": finite[-1] - finite[0],
        }
    if kind in {"bar", "radar", "radar3d", "table"} and len(rows) > 100:
        raise ValueError("This chart kind supports at most 100 rows. Filter the dataset explicitly.")
    if kind in {"radar", "radar3d"}:
        if len(rows) < 3:
            raise ValueError("Radar charts need at least three axes/rows")
        if any(number(row[column]) is None for row in rows for column in ys):
            raise ValueError("Radar charts require complete numeric values. Resolve missing values explicitly.")
        if any(number(row[column]) < 0 for row in rows for column in ys):
            raise ValueError("Radar radii must be non-negative")
    output.mkdir(parents=True, exist_ok=True)
    available_fonts = {font.name for font in font_manager.fontManager.ttflist}
    preferred_fonts = (
        "Noto Sans CJK SC", "Microsoft YaHei", "SimHei",
        "Noto Sans CJK JP", "Noto Sans CJK TC", "Noto Sans CJK HK", "Noto Sans CJK KR",
        "Noto Serif CJK SC", "Noto Serif CJK JP", "Noto Serif CJK TC", "Noto Serif CJK KR",
        "DejaVu Sans",
    )
    chart_font = next((name for name in preferred_fonts if name in available_fonts), "DejaVu Sans")
    plt.rcParams.update({"font.family": chart_font, "font.size": 10, "axes.spines.top": False, "axes.spines.right": False})
    figure = plt.figure(figsize=(8.4, 5.4), layout="constrained")
    title = str(specification.get("title", ""))[:240]
    xlabel = str(specification.get("xLabel", x))[:160]
    ylabel = str(specification.get("yLabel", "Value"))[:160]
    if specification.get("xUnit"):
        xlabel += f" ({str(specification['xUnit'])[:60]})"
    if specification.get("yUnit"):
        ylabel += f" ({str(specification['yUnit'])[:60]})"
    if kind == "table":
        axes = figure.add_subplot()
        axes.axis("off")
        table = axes.table(cellText=[[row[column] for column in [x] + ys] for row in rows], colLabels=[x] + ys, loc="center")
        table.auto_set_font_size(False)
        table.set_fontsize(max(5, min(10, 250 / (len(rows) + 1))))
    elif kind in {"radar", "radar3d"}:
        angles = np.linspace(0, 2 * math.pi, len(rows), endpoint=False)
        closed_angles = np.r_[angles, angles[0]]
        labels = [row[x] for row in rows]
        if kind == "radar":
            axes = figure.add_subplot(projection="polar")
            for column in ys:
                values = [number(row[column]) for row in rows]
                closed = values + [values[0]]
                axes.plot(closed_angles, closed, marker="o", label=column)
                axes.fill(closed_angles, closed, alpha=.08)
            axes.set_xticks(angles, labels)
            axes.legend(loc="upper right", bbox_to_anchor=(1.35, 1.15))
        else:
            axes = figure.add_subplot(projection="3d")
            maximum = max(statistics[column]["max"] for column in ys)
            for level, column in enumerate(ys):
                values = np.array([number(row[column]) for row in rows])
                vx = values * np.cos(angles)
                vy = values * np.sin(angles)
                axes.plot(np.r_[vx, vx[0]], np.r_[vy, vy[0]], zs=level, label=column, marker="o")
                axes.add_collection3d(Poly3DCollection([list(zip(vx, vy, np.full(len(vx), level)))], alpha=.10))
            for angle, label in zip(angles, labels):
                axes.plot([0, maximum * math.cos(angle)], [0, maximum * math.sin(angle)], zs=0, color="gray", alpha=.3)
                axes.text(maximum * 1.1 * math.cos(angle), maximum * 1.1 * math.sin(angle), 0, label[:32], fontsize=8)
            axes.set_zlabel("Series")
            axes.set_zticks(range(len(ys)), ys)
            axes.set_xlabel("Radial x")
            axes.set_ylabel("Radial y")
            axes.legend()
    else:
        axes = figure.add_subplot()
        xnumeric = [number(row[x]) for row in rows]
        all_numeric = all(value is not None for value in xnumeric)
        positions = np.array(xnumeric if all_numeric else range(len(rows)))
        for index, column in enumerate(ys):
            values = np.array([number(row[column]) if number(row[column]) is not None else np.nan for row in rows])
            if kind == "line":
                axes.plot(positions, values, marker="o" if len(rows) <= 100 else None, markersize=3, linewidth=1.6, label=column)
            else:
                width = .8 / len(ys)
                axes.bar(np.arange(len(rows)) + (index - (len(ys) - 1) / 2) * width, values, width=width, label=column)
        if not all_numeric or kind == "bar":
            stride = max(1, len(rows) // 20)
            ticks = list(range(0, len(rows), stride))
            axes.set_xticks(ticks, [rows[i][x] for i in ticks], rotation=35, ha="right")
        axes.set_xlabel(xlabel)
        axes.set_ylabel(ylabel)
        axes.grid(axis="y", alpha=.2)
        axes.legend()
    if title:
        axes.set_title(title)
    try:
        for extension in ["png", "svg", "pdf"]:
            figure.savefig(output / f"figure.{extension}", dpi=180, metadata={"Creator": "Research Assistant fixed chart template"})
    finally:
        plt.close(figure)
    sentences = []
    for column, summary in statistics.items():
        sentences.append(f"{column}: n={summary['n']} finite observations, {summary['missing']} missing/non-numeric values; range {summary['min']:.6g}–{summary['max']:.6g}, mean {summary['mean']:.6g}.")
        if kind == "line":
            sentences.append(f"The last minus first observed value in input row order is {summary['lastMinusFirst']:.6g}.")
    result = {
        "kind": kind, "rows": len(rows), "columns": header, "x": x, "y": ys,
        "sourceSha256": hashlib.sha256(source.read_bytes()).hexdigest(),
        "statistics": statistics,
        "axisLabels": {"x": xlabel, "y": ylabel},
        "caption": " ".join(sentences),
        "missingPolicy": "Line gaps and omitted bars remain missing; radar rejects incomplete values.",
        "files": ["figure.png", "figure.svg", "figure.pdf", "data.csv", "spec.json", "summary.json", "reproduce.py"],
    }
    (output / "summary.json").write_text(json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False), encoding="utf-8")
    (output / "spec.json").write_text(json.dumps(specification, ensure_ascii=False, indent=2), encoding="utf-8")
    if bundle:
        if source != output / "data.csv":
            shutil.copyfile(source, output / "data.csv")
        shutil.copyfile(Path(__file__), output / "reproduce.py")
    return result


def main():
    if len(sys.argv) not in {4, 5}:
        raise ValueError("Usage: chart_worker.py data.csv spec.json output_dir [--no-bundle]")
    specification = json.loads(Path(sys.argv[2]).read_text(encoding="utf-8-sig"))
    render(sys.argv[1], specification, sys.argv[3], bundle="--no-bundle" not in sys.argv)


if __name__ == "__main__":
    try:
        main()
    except Exception as failure:
        print(json.dumps({"error": str(failure)}, ensure_ascii=False), file=sys.stderr)
        sys.exit(1)
