const MAX_BYTES = 20 * 1024 * 1024;
const MAX_ROWS = 100_000;
const MAX_COLUMNS = 100;
const PREVIEW_ROWS = 8;
const SIZE_ERROR = "CSV 文件最多 20 MiB。";

// One byte per cell, including unselected columns. A new selection only
// reads the relevant bytes, without parsing the source again.
const NUMBER = 0,
  NEGATIVE = 1,
  MISSING = 2,
  TEXT = 3,
  NONFINITE = 4;
const DECIMAL = /^[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?$/;
const NONFINITE_LITERAL = /^[+-]?(?:nan|inf(?:inity)?)$/i;

function classify(raw) {
  const value = raw.trim();
  if (!value) return MISSING;
  if (value.length === 1 && value >= "0" && value <= "9") return NUMBER;
  if (!DECIMAL.test(value))
    return NONFINITE_LITERAL.test(value) ? NONFINITE : TEXT;
  const n = Number(value);
  return !Number.isFinite(n) ? NONFINITE : n < 0 ? NEGATIVE : NUMBER;
}

function newLineEnd(text, pos) {
  return text[pos] === "\r" && text[pos + 1] === "\n" ? pos + 2 : pos + 1;
}

// Only reached after strict decoding fails. CR and LF are single bytes
// in UTF-8, so no valid code point can straddle either line separator.
function badEncodingLine(bytes, decoder) {
  let line = 1,
    start = 0;
  for (let i = 0; i <= bytes.length; i++) {
    if (i < bytes.length && bytes[i] !== 10 && bytes[i] !== 13) continue;
    try {
      if (i > start) decoder.decode(bytes.subarray(start, i));
    } catch {
      return line;
    }
    if (bytes[i] === 13 && bytes[i + 1] === 10) i++;
    start = i + 1;
    line++;
  }
  return line;
}

export async function readChartFile(file) {
  if (file.size > MAX_BYTES) throw new Error(SIZE_ERROR);
  const bytes = new Uint8Array(await file.arrayBuffer());
  if (bytes.byteLength > MAX_BYTES) throw new Error(SIZE_ERROR);
  const decoder = new TextDecoder("utf-8", { fatal: true });
  let text;
  try {
    text = decoder.decode(bytes);
  } catch {
    throw new Error(
      "CSV 第 " +
        badEncodingLine(bytes, decoder) +
        " 行不是有效的 UTF-8 编码。",
    );
  }
  return indexCsv(text);
}

export function parseChartCsv(text) {
  // String callers have no file size. Count only when multi-byte characters
  // could push this string over the limit, without allocating a second buffer.
  if (text.length > MAX_BYTES) throw new Error(SIZE_ERROR);
  if (text.length * 3 > MAX_BYTES) {
    let size = 0;
    for (const char of text) {
      const code = char.codePointAt(0);
      size += code < 128 ? 1 : code < 2048 ? 2 : code < 65536 ? 3 : 4;
      if (size > MAX_BYTES) throw new Error(SIZE_ERROR);
    }
  }
  return indexCsv(text.replace(/^\uFEFF/, ""));
}

function csvError(line, column, message) {
  return new Error(
    "CSV 第 " + line + " 行，第 " + (column + 1) + " 列" + message + "。",
  );
}

// A legal field can contain millions of escaped quotes. Decode in fixed
// blocks so that we don't create an intermediate string per escape.
function unquote(raw) {
  if (raw.length < 8192) return raw.replaceAll('""', '"');
  const block = new Uint16Array(8192);
  const parts = [];
  let count = 0;
  for (let i = 0; i < raw.length; i++) {
    const code = raw.charCodeAt(i);
    block[count++] = code;
    if (code === 34) i++;
    if (count === block.length) {
      parts.push(String.fromCharCode(...block));
      count = 0;
    }
  }
  if (count) parts.push(String.fromCharCode(...block.subarray(0, count)));
  return parts.join("");
}

// Read one logical record. Embedded CR, LF or CRLF remain part of the
// quoted field. Track physical line numbers independently of data indexes.
function readRecord(text, pos, line, visit, decode = true) {
  let count = 0;
  for (;;) {
    const start = pos;
    let value;
    if (text[pos] === '"') {
      pos++;
      let escaped = false;
      for (;;) {
        if (pos === text.length) throw csvError(line, count, "的引号未闭合");
        const char = text[pos];
        if (char === '"') {
          if (text[pos + 1] !== '"') break;
          escaped = true;
          pos += 2;
        } else if (char === "\r" || char === "\n") {
          pos = newLineEnd(text, pos);
          line++;
        } else pos++;
      }
      value = text.slice(start + 1, pos++);
      if (escaped && decode) value = unquote(value);
      if (pos < text.length && !",\r\n".includes(text[pos]))
        throw csvError(line, count, "的闭引号后有多余字符");
    } else {
      while (pos < text.length && !",\r\n".includes(text[pos])) {
        if (text[pos] === '"') throw csvError(line, count, "含未转义的引号");
        pos++;
      }
      value = text.slice(start, pos);
    }
    visit(value, count++);
    if (text[pos] !== ",") break;
    pos++;
  }
  if (pos < text.length) {
    pos = newLineEnd(text, pos);
    line++;
  }
  return { pos, line, count };
}

function indexCsv(text) {
  if (!text.length) throw new Error("CSV 需要表头和至少一行数据。");
  const headers = [];
  let { pos, line } = readRecord(text, 0, 1, (raw, column) => {
    if (column >= MAX_COLUMNS) throw csvError(1, column, "超限，最多 100 列");
    const header = raw.trim();
    if (!header) throw csvError(1, column, "为空列名");
    if (headers.includes(header))
      throw new Error(
        "CSV包含重复列名，第 1 行第 " +
          (column + 1) +
          " 列「" +
          header +
          "」与第 " +
          (headers.indexOf(header) + 1) +
          " 列相同。",
      );
    headers.push(header);
  });

  const width = headers.length;
  // A record needs at least width - 1 commas plus a newline (except at EOF).
  const capacity = Math.min(
    MAX_ROWS,
    Math.floor((text.length - pos) / width) + 1,
  );
  const offsets = new Uint32Array(capacity);
  const lines = new Uint32Array(capacity);
  const flags = new Uint8Array(capacity * width);
  const numeric = new Uint8Array(width);
  let rowCount = 0;
  function visit(value, column) {
    if (column >= width) throw csvError(line, column, "多余，列数与表头不符");
    const flag = classify(value);
    flags[rowCount * width + column] = flag;
    if (flag === NUMBER || flag === NEGATIVE) numeric[column] = 1;
  }
  while (pos < text.length) {
    if (text[pos] === "\n" || text[pos] === "\r") {
      pos = newLineEnd(text, pos);
      line++;
      continue;
    }
    if (rowCount >= MAX_ROWS)
      throw new Error("CSV 第 " + line + " 行超限，最多 100000 行数据。");
    offsets[rowCount] = pos;
    lines[rowCount] = line;
    // Escaped quotes always imply text. Unescape only on display.
    const record = readRecord(text, pos, line, visit, false);
    if (record.count !== width)
      throw csvError(line, record.count, "缺少字段，列数与表头不符");
    pos = record.pos;
    line = record.line;
    rowCount++;
  }
  if (!rowCount) throw new Error("CSV 没有数据行。");

  function rowAt(index) {
    if (!Number.isInteger(index) || index < 0 || index >= rowCount) return null;
    const values = [];
    readRecord(text, offsets[index], lines[index], (value) =>
      values.push(value),
    );
    return { index, line: lines[index], values };
  }
  const preview = Array.from(
    { length: Math.min(rowCount, PREVIEW_ROWS) },
    (_, i) => rowAt(i),
  );
  return { headers, rowCount, preview, rowAt, lines, flags, numeric };
}

function invalidSpec(error) {
  return {
    valid: false,
    error,
    missingCount: 0,
    missingRowCount: 0,
    issueRows: [],
    firstError: -1,
    problem: () => "",
  };
}

export function assessChartCsv(data, spec = {}) {
  if (!data) return invalidSpec("请先上传 CSV 文件。");
  const { headers, rowCount, lines, flags, numeric } = data;
  const { kind = "line", x = headers[0] } = spec;
  if (!["line", "bar", "radar", "radar3d", "table"].includes(kind))
    return invalidSpec("请选择支持的图表类型。");
  const xIndex = headers.indexOf(x);
  if (xIndex < 0) return invalidSpec("请选择有效的横轴或分组列。");
  let y = spec.y;
  if (y === undefined)
    y = headers.filter((name, i) => name !== x && numeric[i]);
  if (typeof y === "string") y = [y];
  if (!Array.isArray(y) || (!y.length && kind !== "table"))
    return invalidSpec("请至少选择一列纵轴指标。");
  if (y.length > 12) return invalidSpec("纵轴最多选择 12 列。");
  if (y.includes(x)) return invalidSpec("横轴与纵轴不能选择同一列。");
  if (new Set(y).size !== y.length)
    return invalidSpec("纵轴不能重复选择同一列。");
  const selected = [xIndex, ...y.map((name) => headers.indexOf(name))];
  if (selected.includes(-1))
    return invalidSpec("纵轴包含不存在的列，请重新选择。");
  const radar = kind === "radar" || kind === "radar3d";
  let limitError = "";
  if (kind !== "line" && rowCount > 100)
    limitError = "当前图型最多 100 行，请先筛选数据或切换折线图。";
  if (radar && rowCount < 3) limitError = "雷达图至少 3 行数据。";

  function problem(row, column) {
    if (!selected.includes(column)) return "";
    const flag = flags[row * headers.length + column];
    if (flag === MISSING) return "缺失";
    if (flag === NONFINITE) return "非有限值";
    if (column !== xIndex) {
      if (flag === TEXT) return "无效数字";
      if (radar && flag === NEGATIVE) return "负半径";
    }
    return "";
  }

  let error = "",
    firstError = -1,
    missingCount = 0,
    missingRowCount = 0;
  const issues = new Uint32Array(rowCount);
  let issueCount = 0;
  for (let row = 0; row < rowCount; row++) {
    let affected = false,
      missing = false;
    for (const column of selected) {
      const reason = problem(row, column);
      if (!reason) continue;
      affected = true;
      if (reason === "缺失") {
        missingCount++;
        missing = true;
        if (column !== xIndex && !radar) continue;
      }
      if (!error) {
        firstError = issueCount;
        error = csvError(
          lines[row],
          column,
          "「" + headers[column] + "」" + reason,
        ).message;
      }
    }
    if (missing) missingRowCount++;
    if (affected) issues[issueCount++] = row;
  }
  if (!error && kind !== "table") {
    const empty = selected.find((i) => i !== xIndex && !numeric[i]);
    if (empty !== undefined) {
      firstError = 0;
      error = csvError(
        lines[0],
        empty,
        "「" + headers[empty] + "」整列缺失，至少需要一个有效数值",
      ).message;
    }
  }
  return {
    valid: !limitError && !error,
    error: limitError + error,
    x,
    y,
    missingCount,
    missingRowCount,
    issueRows: issues.subarray(0, issueCount),
    firstError,
    problem,
  };
}
