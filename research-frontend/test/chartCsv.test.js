import test from "node:test";
import assert from "node:assert/strict";
import {
  parseChartCsv,
  assessChartCsv,
  readChartFile,
} from "../src/chartCsv.js";

const line = { kind: "line", x: "x", y: ["y"] };
const assess = (csv, spec = line) => assessChartCsv(parseChartCsv(csv), spec);

test("X11 previews exact points in input order and keeps the original transcription", async () => {
  const points = [
    ["8", "4.06"],
    ["16", "3.47"],
    ["64", "3.13"],
    ["256", "2.99"],
  ];
  const source =
    "\ufeffbsize,NLL_bits_per_dim\r\n" + points.join("\r\n") + "\r\n";
  const data = await readChartFile(new Blob([source]));
  assert.deepEqual(data.headers, ["bsize", "NLL_bits_per_dim"]);
  assert.equal(data.rowCount, 4);
  assert.deepEqual(
    data.preview.map((row) => row.values),
    points,
  );
  assert.equal(
    assessChartCsv(data, { kind: "line", x: "bsize", y: ["NLL_bits_per_dim"] })
      .valid,
    true,
  );
  const unsorted = parseChartCsv("x,y\n256,2.90\n8,4.06");
  assert.deepEqual(unsorted.rowAt(0).values, ["256", "2.90"]);
  assert.deepEqual(unsorted.rowAt(1).values, ["8", "4.06"]);
});

test("rejects oversized files before reading and reports the line of malformed UTF-8", async () => {
  await assert.rejects(readChartFile({ size: 20 * 1024 * 1024 + 1 }), /20 MiB/);
  await assert.rejects(
    readChartFile(new Blob(["x,y\r\n1,2\r\n", new Uint8Array([0xff])])),
    /第 3 行.*UTF-8/,
  );
  assert.throws(() => parseChartCsv("x\n" + "字".repeat(7_000_000)), /20 MiB/);
});

test("handles quoted headers, embedded newlines, escaped quotes, blanks and raw text", () => {
  const csv = '" 条,件 ","数""值"\r\n\r\n"A\r\nB", 2 \r"C""D",.\n';
  const data = parseChartCsv(csv);
  assert.deepEqual(data.headers, ["条,件", '数"值']);
  assert.equal(data.rowCount, 2);
  assert.deepEqual(data.rowAt(0).values, ["A\r\nB", " 2 "]);
  assert.deepEqual(data.rowAt(1).values, ['C"D', "."]);
  assert.equal(data.rowAt(1).line, 5);
  const result = assessChartCsv(data, {
    kind: "line",
    x: "条,件",
    y: ['数"值'],
  });
  assert.match(result.error, /第 5 行.*第 2 列.*数"值.*无效数字/);
});

test("pinpoints malformed CSV, missing or duplicate headers and ragged records", () => {
  for (const [text, reason] of [
    ["", /表头/],
    ["x,y\n\n", /数据行/],
    ["x, ,z\n1,2,3", /第 2 列.*空列名/],
    ["x, x \n1,2", /CSV包含重复列名.*第 2 列.*x/],
    ['x,y\n1,"2', /第 2 行.*第 2 列.*引号/],
    ['x,y\n1,"2"x', /第 2 行.*第 2 列.*引号/],
    ['x,y\n1,2"3', /第 2 行.*第 2 列.*引号/],
    ['x,y\n"x\nx",1\n2', /第 4 行.*第 2 列.*列数/],
    ["x,y\n1,2,3", /第 2 行.*第 3 列.*列数/],
  ])
    assert.throws(() => parseChartCsv(text), reason);
});

test("checks column and series limits and allows a single-column table", () => {
  const names = Array.from({ length: 100 }, (_, i) => "v" + i);
  const data = parseChartCsv(names.join() + "\n" + names.map(() => 1).join());
  assert.equal(data.headers.length, 100);
  assert.throws(() => parseChartCsv(names.join() + ",extra\n1"), /100 列/);
  assert.equal(
    assessChartCsv(data, { kind: "line", x: "v0", y: names.slice(1, 13) })
      .valid,
    true,
  );
  assert.match(
    assessChartCsv(data, { kind: "line", x: "v0", y: names.slice(1, 14) })
      .error,
    /12/,
  );
  assert.equal(assess("x\n文字", { kind: "table", x: "x", y: [] }).valid, true);
  assert.equal(assessChartCsv(null, line).valid, false);
  for (const change of [
    { x: "z" },
    { y: ["missing"] },
    { y: ["x"] },
    { y: [] },
    { y: ["y", "y"] },
    { kind: "unknown" },
  ]) {
    assert.equal(assess("x,y\n1,2", { ...line, ...change }).valid, false);
  }
});

test("100000 rows are checked beyond the preview without retaining a matrix of strings", () => {
  const csv = "x,y\n" + "1,2\n".repeat(99_998) + "2,\n3,broken";
  const data = parseChartCsv(csv);
  assert.equal(data.rowCount, 100_000);
  assert.ok(data.preview.length > 0 && data.preview.length <= 10);
  const result = assessChartCsv(data, line);
  assert.equal(result.valid, false);
  assert.match(result.error, /第 100001 行.*第 2 列.*y.*无效数字/);
  assert.equal(result.missingCount, 1);
  assert.deepEqual(Array.from(result.issueRows), [99_998, 99_999]);
  assert.equal(result.firstError, 1);
  const index = result.issueRows[result.firstError];
  assert.deepEqual(data.rowAt(index).values, ["3", "broken"]);
  assert.equal(result.problem(index, 1), "无效数字");
  assert.throws(() => parseChartCsv(csv + "\n4,5"), /第 100002 行.*100000/);
});

test("switching kinds or selected series rechecks every row and keeps blanks distinct from zero", () => {
  const data = parseChartCsv("x,y,z\nA,0,1\nB, ,\nC,2,broken\nD,3,4");
  for (const kind of ["line", "bar", "table", "radar", "radar3d"]) {
    const result = assessChartCsv(data, { ...line, kind });
    const radar = kind.startsWith("radar");
    assert.equal(result.valid, !radar);
    assert.equal(result.missingCount, 1);
    assert.equal(result.missingRowCount, 1);
    assert.equal(result.problem(0, 1), "");
    assert.equal(result.problem(1, 1), "缺失");
    assert.equal(result.problem(2, 2), "");
    if (radar) assert.match(result.error, /第 3 行.*y.*缺失/);
  }
  const both = assessChartCsv(data, { ...line, y: ["y", "z"] });
  assert.equal(both.missingCount, 2);
  assert.equal(both.missingRowCount, 1);
  assert.match(both.error, /第 4 行.*z.*无效数字/);
  assert.equal(assessChartCsv(data, line).valid, true);
  assert.match(assess("x,y\nA,\nB, ").error, /y.*有效数/);
  assert.equal(assess("x,y\nA,\nB, ", { ...line, kind: "table" }).valid, true);
});

test("decimal validation distinguishes invalid input, non-finite values and categorical labels", () => {
  for (const value of ["-0", "+.5", "1.", "1e-12", " -1.23E+4 "]) {
    assert.equal(assess("x,y\n模型A," + value).valid, true);
  }
  for (const value of ["0x10", "1_000", "--1", "1e", "null", "N/A", "12元"]) {
    assert.match(assess("x,y\nA," + value).error, /第 2 行.*y.*无效数字/);
  }
  for (const value of [
    "NaN",
    "-Inf",
    "+INF",
    "Infinity",
    "-infinity",
    "1e999",
  ]) {
    assert.match(assess("x,y\nA," + value).error, /第 2 行.*y.*非有限/);
    assert.match(assess("x,y\n" + value + ",2").error, /第 2 行.*x.*非有限/);
  }
  assert.match(assess("x,y\nA,1\n,\nB,2").error, /第 3 行.*x.*缺失/);
});

test("radar checks every radius, and only lines allow more than 100 data rows", () => {
  for (const kind of ["radar", "radar3d"]) {
    const spec = { ...line, kind };
    assert.match(assess("x,y\nA,1\nB,2", spec).error, /至少 3 行/);
    assert.match(assess("x,y\nA,1\nB,2\nC,-.5", spec).error, /第 4 行.*y.*负/);
    assert.equal(assess("x,y\nA,0\nB,2\nC,3", spec).valid, true);
  }
  const data = parseChartCsv("x,y\n" + "1,2\n".repeat(101));
  assert.equal(assessChartCsv(data, line).valid, true);
  for (const kind of ["table", "bar", "radar", "radar3d"]) {
    assert.match(assessChartCsv(data, { ...line, kind }).error, /最多 100 行/);
  }
});

test("very long quoted cells preserve escaped quotes, CRLF, and Unicode across chunks", () => {
  const raw = '研😀"\r\n'.repeat(25000) + '"';
  const csv = 'x,y\n"' + raw.replaceAll('"', '""') + '",2\nB,NaN';
  const data = parseChartCsv(csv);
  assert.equal(data.preview[0].values[0], raw);
  assert.equal(data.rowAt(1).line, 25003);
  assert.match(assessChartCsv(data, line).error, /第 25003 行.*非有限/);
});

test("a row limit error keeps the affected source rows available for inspection", () => {
  const data = parseChartCsv("x,y\n" + "1,2\n".repeat(100) + "3,\n");
  const result = assessChartCsv(data, { ...line, kind: "bar" });
  assert.match(result.error, /最多 100 行/);
  assert.equal(result.missingCount, 1);
  assert.deepEqual(Array.from(result.issueRows), [100]);
});

test("legacy single-series strings are exact names; absent and cleared selections remain distinct", () => {
  const data = parseChartCsv("x,y,yy\nA,word,2\nB,more,3");
  assert.equal(assessChartCsv(data, { ...line, y: "yy" }).valid, true);
  assert.equal(assessChartCsv(data, { kind: "line", x: "x" }).valid, true);
  assert.equal(assessChartCsv(data, { ...line, y: [] }).valid, false);
  assert.equal(assessChartCsv(data, { ...line, y: null }).valid, false);
});
