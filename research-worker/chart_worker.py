"""Deterministic CSV charts. Only fixed plotting templates execute in this worker."""
from __future__ import annotations

import csv
import hashlib
import json
import math
from pathlib import Path
import re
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
SPEC_FIELDS = {"kind", "x", "y", "title", "xLabel", "yLabel", "xUnit", "yUnit"}
DECIMAL = re.compile(r"[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
NONFINITE = re.compile(r"[+-]?(?:nan|inf(?:inity)?)", re.I)
INVALID_UTF8 = re.compile(r"[\udc80-\udcff]")


def number(value):
    if not DECIMAL.fullmatch(value.strip()):
        return None
    parsed = float(value)
    return parsed if math.isfinite(parsed) else None


def checked_lines(stream):
    quoted = False
    for line, text in enumerate(stream, 1):
        # surrogateescape keeps invalid bytes on the physical line that contains them.
        if INVALID_UTF8.search(text):
            raise ValueError(f"CSV 第 {line} 行不是有效的 UTF-8 编码")
        # csv.reader(strict=True) still accepts bare quotes in unquoted fields.
        if '"' in text:
            for match in re.finditer('"', text):
                pos = match.start()
                if not quoted and pos and text[pos - 1] not in ',"':
                    raise ValueError(f"CSV 第 {line} 行第 {pos + 1} 个字符是未转义的引号")
                quoted = not quoted
        yield text


def read_csv(path, line_numbers=None):
    if path.stat().st_size > MAX_BYTES:
        raise ValueError("CSV exceeds 20 MiB")
    previous_limit = csv.field_size_limit(MAX_BYTES)
    try:
        with path.open(encoding="utf-8-sig", errors="surrogateescape", newline="") as stream:
            reader = csv.reader(checked_lines(stream), strict=True)
            line = 1
            header = [value.strip() for value in next(reader, [])]
            if not 1 <= len(header) <= MAX_COLUMNS:
                raise ValueError("CSV 第 1 行需包含 1–100 列")
            for index, name in enumerate(header, 1):
                if not name:
                    raise ValueError(f"CSV 第 1 行第 {index} 列列名为空")
                if name in header[:index - 1]:
                    raise ValueError(f"CSV 第 1 行第 {index} 列「{name}」列名重复 (duplicate)")
            rows = []
            while True:
                line = reader.line_num + 1
                raw = next(reader, None)
                if raw is None:
                    break
                if not raw:
                    continue
                if len(raw) != len(header):
                    raise ValueError(f"CSV 第 {line} 行有 {len(raw)} 列，表头有 {len(header)} 列")
                if len(rows) == MAX_ROWS:
                    raise ValueError(f"CSV 第 {line} 行超过 100000 行数据限制")
                rows.append(dict(zip(header, raw)))
                if line_numbers is not None:
                    line_numbers.append(line)
    except csv.Error as exc:
        raise ValueError(f"CSV 第 {line} 行格式无效，请检查引号和分隔符") from exc
    finally:
        csv.field_size_limit(previous_limit)
    if not rows:
        raise ValueError("CSV contains no data rows")
    return header, rows


def select_columns(spec, header, rows, kind):
    x = spec.get("x", header[0])
    if x not in header:
        raise ValueError(f"CSV 横轴列不存在 (column): {x}")
    ys = spec.get("y")
    if "y" not in spec:
        ys = [name for name in header if name != x and any(number(row[name]) is not None for row in rows)]
    if isinstance(ys, str):
        ys = [ys]
    if not isinstance(ys, list) or (not ys and kind != "table") or len(ys) > 12:
        raise ValueError("请选择 1–12 个纵轴列，表格允许不选纵轴")
    for index, name in enumerate(ys):
        if name not in header:
            raise ValueError(f"CSV 纵轴列不存在 (column): {name}")
        if name == x or name in ys[:index]:
            raise ValueError(f"横轴和纵轴不能重复选择列「{name}」")
    return x, ys


def parse_series(header, rows, lines, x, ys, kind):
    radar = kind in {"radar", "radar3d"}
    positions = {name: i for i, name in enumerate(header, 1)}
    series = {name: np.full(len(rows), np.nan) for name in [x, *ys]}
    missing_rows = []
    for index, (line, row) in enumerate(zip(lines, rows)):
        missing = False
        for name, values in series.items():
            cell = row[name].strip()
            if not cell:
                if name != x and not radar:
                    missing = True
                    continue
                reason = "横轴不能为空" if name == x else "雷达图数值不能为空"
            elif DECIMAL.fullmatch(cell):
                value = float(cell)
                if not math.isfinite(value):
                    reason = "不允许非有限值"
                elif radar and name != x and value < 0:
                    reason = "雷达图半径不能为负数"
                else:
                    values[index] = value
                    continue
            elif NONFINITE.fullmatch(cell):
                reason = "不允许非有限值"
            elif name == x:
                continue  # Non-numeric x values use categorical positions.
            else:
                reason = "数值无效 (numeric)"
            raise ValueError(f"CSV 第 {line} 行第 {positions[name]} 列「{name}」{reason}")
        if missing and kind == "table":
            missing_rows.append(index + 1)
    return series, missing_rows


TEX_ESCAPES = str.maketrans({
    "\\": r"\textbackslash{}", "^": r"\textasciicircum{}", "~": r"\textasciitilde{}",
    **{char: "\\" + char for char in "#$%&_{}"},
})


def tex_label(text):
    # Escape once, including both carets of any TeX character-code notation.
    return "".join(c if c.isprintable() else " " for c in text).translate(TEX_ESCAPES)


def write_line_tex(output, rows, x, ys, numeric, ticks, title, xlabel, ylabel):
    options = [
        "width=13cm", "height=8cm", "unbounded coords=jump", "ymajorgrids",
        "legend style={at={(0.5,-0.25)},anchor=north}", "legend columns=2",
        "title={" + tex_label(title) + "}", "xlabel={" + tex_label(xlabel) + "}",
        "ylabel={" + tex_label(ylabel) + "}",
    ]
    if ticks:
        if numeric:
            options.append("xtick={" + ",".join(rows[i][x].strip() for i in ticks) + "}")
        else:
            options.append("xtick={" + ",".join(map(str, ticks)) + "}")
            options.append("xticklabels={" + ",".join("{" + tex_label(rows[i][x]) + "}" for i in ticks) + "}")
        options.append("xticklabel style={rotate=55,anchor=east}")
    unicode_labels = any(not label.isascii() for label in [*options, *ys])
    engine = "xelatex" if unicode_labels else "pdflatex"
    with (output / "figure.tex").open("w", encoding="utf-8", newline="\n") as stream:
        stream.write("\\documentclass[border=5pt]{standalone}\n")
        if unicode_labels:
            stream.write("\\usepackage[UTF8,fontset=fandol]{ctex}\n")
        stream.write("\\usepackage{pgfplots}\n\\pgfplotsset{compat=1.18}\n")
        stream.write("\\begin{document}\n\\begin{tikzpicture}\n\\begin{axis}[\n")
        stream.write(",\n".join(options) + "\n]\n")
        for name in ys:
            mark = "*" if len(rows) <= 100 else "none"
            stream.write("\\addplot+[mark=" + mark + "] coordinates {\n")
            for index, row in enumerate(rows):
                # Only prevalidated decimal strings or generated indices enter coordinates.
                position = row[x].strip() if numeric else str(index)
                value = row[name].strip() or "nan"
                stream.write(f"({position},{value})\n")
            stream.write("};\n\\addlegendentry{" + tex_label(name) + "}\n")
        stream.write("\\end{axis}\n\\end{tikzpicture}\n\\end{document}\n")
    dependencies = "standalone、TikZ、PGFPlots 1.18 或更高版本"
    if unicode_labels:
        dependencies += "、ctex 和 Fandol 字体"
    (output / "compile.txt").write_text(
        f"使用 UTF-8 源码和 {engine}，需安装 {dependencies}。\n"
        "将 figure.tex 单独放入隔离的空目录，在该目录运行以下命令，避免覆盖下载的 figure.pdf。\n"
        f"{engine} -no-shell-escape -interaction=nonstopmode -halt-on-error figure.tex\n"
        "若已用 Tectonic 缓存所需宏包和字体，可在隔离目录改用以下离线命令。\n"
        "tectonic --untrusted --only-cached --keep-logs figure.tex\n"
        "生成 figure.pdf 和 figure.log。请对照 data.csv 和 spec.json 核对坐标、输入顺序、轴名和单位。\n"
        "离散横轴按输入顺序从 0 编号。空值用 nan 断线。编译成功不代表数据来源已核验。\n",
        encoding="utf-8",
    )


def render(csv_path, specification, output_dir, bundle=True):
    source = Path(csv_path).resolve()
    output = Path(output_dir).resolve()
    specification = {key: value for key, value in specification.items() if key in SPEC_FIELDS}
    lines = []
    header, rows = read_csv(source, lines)
    kind = specification.get("kind", "line")
    if kind == "3d-radar":
        kind = "radar3d"
    if kind not in KINDS:
        raise ValueError("Unsupported chart kind")
    x, ys = select_columns(specification, header, rows, kind)
    if kind != "line" and len(rows) > 100:
        raise ValueError("该图型最多支持 100 行，请先筛选数据")
    if kind in {"radar", "radar3d"} and len(rows) < 3:
        raise ValueError("雷达图至少需要 3 行数据")
    series, missing_rows = parse_series(header, rows, lines, x, ys, kind)
    statistics = {}
    for column in ys:
        values = series[column]
        finite = values[np.isfinite(values)].tolist()
        if not finite:
            if kind != "table":
                raise ValueError(f"CSV 第 {lines[0]} 行第 {header.index(column) + 1} 列「{column}」整列缺失，至少需要一个有效数值")
            statistics[column] = {"n": 0, "missing": len(rows), "min": None, "max": None,
                                  "mean": None, "first": None, "last": None, "lastMinusFirst": None}
            continue
        statistics[column] = {
            "n": len(finite), "missing": len(rows) - len(finite),
            "min": min(finite), "max": max(finite),
            "mean": sum(finite) / len(finite),
            "first": finite[0], "last": finite[-1],
            "lastMinusFirst": finite[-1] - finite[0],
        }
    output.mkdir(parents=True, exist_ok=True)
    available_fonts = {font.name for font in font_manager.fontManager.ttflist}
    preferred_fonts = (
        "Noto Sans CJK SC", "Microsoft YaHei", "SimHei",
        "Noto Sans CJK JP", "Noto Sans CJK TC", "Noto Sans CJK HK", "Noto Sans CJK KR",
        "Noto Serif CJK SC", "Noto Serif CJK JP", "Noto Serif CJK TC", "Noto Serif CJK KR",
        "DejaVu Sans",
    )
    chart_font = next((name for name in preferred_fonts if name in available_fonts), "DejaVu Sans")
    plt.rcParams.update({"font.family": chart_font, "font.size": 10, "axes.spines.top": False,
                         "axes.spines.right": False, "text.usetex": False, "text.parse_math": False})
    size = (8.4, 5.4)
    if kind == "table":
        # Matplotlib sizes table rows in points. Reserve space for every row and the header.
        size = (max(size[0], 1.35 * (len(ys) + 1)), max(size[1], .25 * (len(rows) + 1) + .5))
    figure = plt.figure(figsize=size, layout="constrained")
    title = str(specification.get("title", ""))[:240]
    xlabel = str(specification.get("xLabel") or x)[:160]
    ylabel = str(specification.get("yLabel") or "Value")[:160]
    if specification.get("xUnit"):
        xlabel += f" ({str(specification['xUnit'])[:60]})"
    if specification.get("yUnit"):
        ylabel += f" ({str(specification['yUnit'])[:60]})"
    if kind == "table":
        axes = figure.add_subplot()
        axes.axis("off")
        cells = [[row[name] if row[name].strip() else "Missing" for name in [x, *ys]] for row in rows]
        table = axes.table(cellText=cells, colLabels=[x, *ys], loc="center")
        for col_index in range(len(ys) + 1):
            table[0, col_index].set_facecolor("#e4edf5")
            table[0, col_index].get_text().set_weight("bold")
        for cell in table.get_celld().values():
            cell.set_edgecolor("#b5c4d1")
            cell.set_linewidth(.5)
        for row_index in missing_rows:
            for col_index in range(len(ys) + 1):
                table[row_index, col_index].set_facecolor("#fff0ce")
        table.auto_set_font_size(False)
        table.set_fontsize(9)
    elif kind in {"radar", "radar3d"}:
        angles = np.linspace(0, 2 * math.pi, len(rows), endpoint=False)
        closed_angles = np.r_[angles, angles[0]]
        labels = [row[x] for row in rows]
        if kind == "radar":
            axes = figure.add_subplot(projection="polar")
            for column in ys:
                values = series[column]
                closed = np.r_[values, values[0]]
                axes.plot(closed_angles, closed, marker="o", label=column)
                axes.fill(closed_angles, closed, alpha=.08)
            axes.set_xticks(angles, labels)
            axes.legend(loc="upper right", bbox_to_anchor=(1.35, 1.15))
        else:
            axes = figure.add_subplot(projection="3d")
            maximum = max(statistics[column]["max"] for column in ys)
            for level, column in enumerate(ys):
                values = series[column]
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
        all_numeric = np.isfinite(series[x]).all()
        positions = series[x] if all_numeric else np.arange(len(rows))
        for index, column in enumerate(ys):
            values = series[column]
            if kind == "line":
                axes.plot(positions, values, marker="o" if len(rows) <= 100 else None, markersize=3, linewidth=1.6, label=column)
            else:
                width = .8 / len(ys)
                valid = np.isfinite(values)
                centers = np.flatnonzero(valid) + (index - (len(ys) - 1) / 2) * width
                axes.bar(centers, values[valid], width=width, label=column)
        ticks = []
        if not all_numeric or kind == "bar":
            ticks = list(range(0, len(rows), math.ceil(len(rows) / 20)))
            axes.set_xticks(ticks, [rows[i][x] for i in ticks], rotation=35, ha="right")
        elif len(rows) <= 20:
            ticks = list(range(len(rows)))
            axes.set_xticks(positions, [row[x] for row in rows], rotation=55, ha="right")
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
    if kind == "line":
        write_line_tex(output, rows, x, ys, all_numeric, ticks, title, xlabel, ylabel)
    sentences = []
    for column, summary in statistics.items():
        if not summary["n"]:
            sentences.append(f"{column}: all {summary['missing']} values missing.")
            continue
        sentences.append(f"{column}: n={summary['n']} finite observations, {summary['missing']} missing values; range {summary['min']:.6g}–{summary['max']:.6g}, mean {summary['mean']:.6g}.")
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
    if len(ys) == 1 and len(rows) <= 100:
        result["plotPoints"] = [[row[x], row[ys[0]] if row[ys[0]].strip() else ""] for row in rows]
    if kind == "line":
        result["files"].extend(["figure.tex", "compile.txt"])
    elif kind == "table":
        result["missingRows"] = missing_rows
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
    sys.stderr.reconfigure(encoding="utf-8")
    try:
        main()
    except Exception as failure:
        print(json.dumps({"error": str(failure)}, ensure_ascii=False), file=sys.stderr)
        sys.exit(1)
