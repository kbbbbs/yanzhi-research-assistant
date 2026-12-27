import { test } from "node:test";
import assert from "node:assert/strict";
import {
  sourceFromEvidence,
  buildChartSource,
  chartKey,
  chartInsert,
  previewSeries,
  verifiedChart,
  emptyOrigin,
} from "../src/chartFlow.js";

const paper = {
  id: "ft",
  title: "Image Transformer",
  parseRevision: 3,
  status: "READY",
};
const spec = {
  kind: "line",
  x: "bsize",
  y: ["NLL_bits_per_dim"],
  yUnit: "bits/dim",
};
const ev = {
  anchor: {
    versionId: "ft",
    parseRev: 3,
    page: 6,
    cell: {
      table: "4",
      row: "9",
      unit: "bits/dim",
      column: "NLL",
      configuration: "8 layers",
    },
  },
  conditions: { dataset: "CIFAR-10", split: "test" },
};
const chart = {
  type: "chart",
  id: "c",
  revision: 1,
  verificationStatus: "VERIFIED",
  adoptable: true,
  content: "exact",
  imageFileRef: "img",
  data: {
    verificationStatus: "VERIFIED",
    adoptable: true,
    caption: "exact",
    source: { versionId: "ft", parseRevision: 3, page: 6 },
    tableRows: [{ x: "8", y: "4.06" }],
  },
};
const draft = { draftId: "d", draftRev: 2, lines: [{ lineId: "abc" }] };
test("a history copy or a missing original page prevents chart reuse", () => {
  assert.equal(verifiedChart(chart), true);
  assert.equal(verifiedChart({...chart, readOnly:true}), false);
  for (const page of [null,0,-1,1.5,undefined]) {
    const data={...chart.data,source:{...chart.data.source,page}};
    assert.equal(verifiedChart({...chart,data}), false);
  }
});
test("source-free CSV never claims paper evidence", () => {
  assert.equal(buildChartSource(emptyOrigin(), [], spec), undefined);
  assert.equal(verifiedChart({ ...chart, adoptable: false }), false);
  assert.equal(verifiedChart({ ...chart, content: "modified" }), false);
});
test("table evidence pre-fills provenance, never values or approval", () => {
  const src = sourceFromEvidence(ev, [paper]);
  assert.equal(src.tableNumber, "4");
  assert.equal(src.page, 6);
  assert.equal(src.confirmed, false);
  assert.equal(src.dataset, "CIFAR-10");
  assert.throws(() => buildChartSource(src, [paper], spec), /核对/);
  const sent = buildChartSource(
    { ...src, confirmed: true, points: [42] },
    [paper],
    spec,
  );
  assert.equal(sent.versionId, "ft");
  assert.equal(sent.xColumn, "bsize");
  assert.equal(sent.yColumn, "NLL_bits_per_dim");
  assert.ok(!("points" in sent));
  assert.throws(
    () =>
      buildChartSource(
        { ...src, confirmed: true },
        [{ ...paper, parseRevision: 4 }],
        spec,
      ),
    /修订/,
  );
  assert.throws(() => sourceFromEvidence(ev, []));
});
test("axis, origin, file or chart kind invalidate an old preview", () => {
  const key = chartKey("a", spec, { versionId: "ft" });
  for (const [f, c, o] of [
    ["b", spec, { versionId: "ft" }],
    ["a", { ...spec, kind: "bar" }, { versionId: "ft" }],
    ["a", spec, { versionId: "v7" }],
    ["a", { ...spec, yUnit: "ms" }, { versionId: "ft" }],
  ])
    assert.notEqual(chartKey(f, c, o), key);
});
test("only explicit confirmation of the exact caption and draft position can insert", () => {
  assert.throws(() => chartInsert(chart, draft, "abc", false));
  assert.throws(() => chartInsert(chart, draft, "missing", true));
  assert.throws(() =>
    chartInsert(
      { ...chart, verificationStatus: "REVIEW_REQUIRED" },
      draft,
      "",
      true,
    ),
  );
  assert.deepEqual(chartInsert(chart, draft, "abc", true), {
    draftRev: 2,
    confirmed: true,
    chartId: "c",
    chartRev: 1,
    caption: "exact",
    afterLineId: "abc",
  });
});
test("preview keeps numeric positions and unfilled gaps; bars stay in file order", () => {
  const data = {
    headers: ["bsize", "NLL_bits_per_dim"],
    rowCount: 4,
    rowAt: (i) => ({
      values: [
        ["8", "4.06"],
        ["16", ""],
        ["256", "2.99"],
        ["64", "3.13"],
      ][i],
    }),
  };
  const line = previewSeries(data, spec);
  assert.equal(line.points[1].y, null);
  assert.ok(line.points[2].x > line.points[3].x);
  assert.ok(line.points[0].y < line.points[2].y);
  const bars = previewSeries(data, { ...spec, kind: "bar" });
  assert.ok(bars.points[2].x < bars.points[3].x);
  assert.equal(bars.points[1].y, null);
  assert.ok(bars.zero > bars.points[0].y);
  assert.equal(previewSeries({ ...data, rowCount: 100000 }, spec), null);
});
