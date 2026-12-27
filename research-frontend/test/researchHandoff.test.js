import { test } from "node:test";
import assert from "node:assert/strict";
import {
  uploadLimit,
  uploadEntries,
  groupedPapers,
  actionLimit,
  passages,
  resolveLocation,
  boxCorners,
} from "../src/researchHandoff.js";
import { candidateRows } from "../src/verifiedWriting.js";

test("multipart overhead leaves less than 500 decimal MB for file bytes", () => {
  const files = size => [200_000_000, 200_000_000, size].map(size => ({ name: "p.pdf", size }));
  assert.equal(uploadLimit(files(99_999_000)), "");
  assert.match(uploadLimit(files(100_000_000)), /500 MB/);
  assert.match(uploadLimit(files(100_000_001)), /500 MB/);
});

test("one batch and individual sizes have distinct limits", () => {
  const txt = { name: "t.MD", size: 20 * 1024 * 1024 };
  const pdf = { name: "p.pdf", size: 200 * 1024 * 1024 };
  assert.equal(uploadLimit([txt, pdf]), "");
  assert.ok(uploadLimit([]));
  assert.ok(uploadLimit(Array(51).fill({ name: "f.pdf", size: 10 })));
  assert.ok(uploadLimit([pdf, pdf, pdf]));
  const inputs = [
    txt,
    { ...txt, size: txt.size + 1 },
    pdf,
    { ...pdf, size: pdf.size + 1 },
  ];
  const rows = uploadEntries(inputs);
  assert.deepEqual(
    rows.map((r) => r.status),
    ["PENDING", "REJECTED", "PENDING", "REJECTED"],
  );
});
test("collapsed groups expose only preferred edition and ignore archived editions", () => {
  const rows = [
    { id: "a", workId: "x" },
    { id: "c", workId: "x", preferred: true },
    { id: "b" },
    { id: "old", archived: true },
  ];
  assert.deepEqual(
    groupedPapers(rows, []).map((x) => x.id),
    ["c", "b"],
  );
  assert.deepEqual(
    groupedPapers(rows, ["x"]).map((x) => x.id),
    ["c", "a", "b"],
  );
  assert.equal(actionLimit("ask", 30), "");
  assert.ok(actionLimit("ask", 31));
  assert.ok(actionLimit("compare", 1));
  assert.equal(actionLimit("compare", 2), "");
  assert.ok(actionLimit("graph", 101));
});
const paper = { id: "a", parseRevision: 4 };
const blocks = [
  { id: "q", text: "🌍今朝。今朝。", page: 1, translation: "Today." },
  { id: "z", text: "明天。", page: 2, translation: "Today." },
];
test("ambiguous translations require a choice and exact offsets use code points", () => {
  const twice = passages(paper, blocks, "今朝", { blockId: "q" });
  assert.deepEqual(
    twice.map((p) => p.anchor.start),
    [1, 4],
  );
  assert.deepEqual(
    passages(paper, blocks, "Today", { translated: true }).map((p) => p.quote),
    blocks.map((p) => p.text),
  );
  assert.deepEqual(
    passages(paper, blocks, "unmapped", { translated: true }),
    [],
  );
  assert.deepEqual(passages(paper, blocks, "今朝", { page: 2 }), []);
  assert.equal(
    resolveLocation(paper, blocks, { ...twice[1].anchor, quote: "今朝" }).block
      .id,
    "q",
  );
  assert.ok(
    resolveLocation(paper, blocks, { ...twice[1].anchor, quote: "今晨" }).error,
  );
  assert.ok(
    resolveLocation(paper, blocks, { ...twice[1].anchor, parseRev: 3 }).error,
  );
  assert.ok(
    resolveLocation(paper, blocks, { ...twice[1].anchor, page: 2 }).error,
  );
  assert.ok(
    resolveLocation(paper, blocks, { ...twice[1].anchor, versionId: "b" })
      .error,
  );
});
test("a shared translation cannot be adopted as evidence for any one line", () => {
  const group = blocks.map((b) => ({ ...b, groupIds: ["q", "z"] }));
  assert.deepEqual(passages(paper, group, "Today", { translated: true }), []);
  assert.deepEqual(passages(paper, group, "Today", { translated: true, blockId: "q" }), []);
  assert.equal(passages(paper, group, "明天", { blockId: "z" })[0].anchor.blockId, "z");
});
test("invalid rectangles never create a fake highlight", () => {
  assert.equal(boxCorners([0.4, 0.5, 0.3, 0.6]), null);
  assert.equal(boxCorners({ x: 1, y: 2, width: NaN, height: 2 }), null);
  assert.deepEqual(
    boxCorners({ x: 5, y: 6, width: 12, height: 10 }),
    [5, 6, 17, 16],
  );
});
test("partial execution can expose only completed, verified claims", () => {
  const d = {
    verdict: "SUPPORTED",
    stage: "FINAL",
    adoptable: true,
    sentence: "xyz",
    claimId: "a",
    claimRev: 1,
    decisionRev: 2,
    sentenceRev: 1,
    sentenceId: "x",
    evidenceIds: ["a"],
  };
  const records = [
    { final: d },
    { final: { ...d, verdict: "PENDING", adoptable: false } },
  ];
  assert.equal(
    candidateRows(records, { status: "PARTIAL", scopeValid: true }).length,
    1,
  );
});

import { row, serialize, fields } from "../src/verificationClaims.js";
function measured() {
  const item = {
    ...row(),
    text: "八层模型是否节省显存？",
    claimType: "EFFICIENCY",
    sources: [{ anchor: { versionId: "a" } }],
  };
  item.conditions = {
    object: "图像",
    method: "A",
    metric: "峰值显存",
    efficiencyType: "MEMORY",
    workload: "batch 2",
    environment: "GPU",
    direction: "LOWER",
    baseline: "B",
  };
  return item;
}
test("efficiency requires baseline and direction for measurement only", () => {
  const item = measured();
  const spec = fields(item);
  for (const field of ["direction", "baseline"]) {
    assert.ok(spec.required.includes(field));
    assert.ok(!spec.optional.includes(field));
    const q = measured();
    delete q.conditions[field];
    assert.throws(() => serialize(q, ["a"]));
    assert.equal(serialize(q, ["a"], true).conditions[field], undefined);
  }
  assert.equal(serialize(item, ["a"]).conditions.metric, "峰值显存");
  item.conditions = { object: "图像", method: "A", efficiencyType: "THEORY" };
  assert.doesNotThrow(() => serialize(item, ["a"]));
});
test("a positive table number is a string and requires a scoped target edition", () => {
  const item = measured();
  item.conditions.tableNumber = "4";
  assert.throws(() => serialize(item, ["a"]), /目标版本/);
  item.conditions.versionIds = ["a"];
  assert.equal(serialize(item, ["a"]).conditions.tableNumber, "4");
  item.claimType = "VALUE";
  Object.assign(item.conditions, {
    dataset: "D",
    configuration: "八层",
    unit: "GB",
    target: "2.9",
    precision: "1",
  });
  assert.equal(serialize(item, ["a"]).conditions.tableNumber, "4");
  for (const bad of ["0", "-1", "2.5", "四", "04"]) {
    item.conditions.tableNumber = bad;
    assert.throws(() => serialize(item, ["a"]), /正整数/);
  }
  item.claimType = "EXISTS";
  item.conditions.workType = "实验";
  assert.equal(serialize(item, ["a"]).conditions.tableNumber, undefined);
});

import { projectName } from "../src/state.js";
test("project whitespace includes NEL and BOM without touching interior text", () => {
  assert.deepEqual(
    projectName("\u0085abc \uFEFF", [{ title: "  abc\u0085" }]),
    { title: "abc", valid: true, duplicate: true },
  );
  assert.equal(projectName("\u0085\uFEFF", []).valid, false);
});

import { recheckPayload } from "../src/verifiedWriting.js";
test("recheck matches the exact saved line revision and is unavailable for old rules", () => {
  const d = {
    verdict: "SUPPORTED",
    stage: "FINAL",
    adoptable: true,
    sentence: "3 kg",
    claimId: "c",
    claimRev: 1,
    decisionRev: 2,
    sentenceRev: 1,
    sentenceId: "x",
    evidenceIds: ["e"],
  };
  const run = {
    status: "PARTIAL",
    runId: "r",
    scopeValid: true,
    artifactRev: 4,
    scopeId: "s",
  };
  const line = {
    lineId: "l1",
    lineRev: 3,
    status: "INVALIDATED",
    text: "3 kg",
  };
  const draft = { draftRev: 5, scopeId: "s", lines: [line] };
  const body = recheckPayload(run, draft, d, line.lineId);
  assert.deepEqual(body.selected, [
    {
      claimId: "c",
      claimRev: 1,
      decisionRev: 2,
      sentenceRev: 1,
      sentenceId: "x",
      replaceLineId: "l1",
      replaceLineRev: 3,
    },
  ]);
  assert.equal(
    candidateRows([{ final: d }], { ...run, readOnly: true }).length,
    0,
  );
  assert.throws(() =>
    recheckPayload({ ...run, readOnly: true }, draft, d, line.lineId),
  );
  for (const changed of [
    { ...line, status: "VERIFIED" },
    { ...line, text: "3 kg " },
    { ...line, lineRev: 0 },
  ]) {
    assert.throws(() =>
      recheckPayload(run, { ...draft, lines: [changed] }, d, line.lineId),
    );
  }
});
