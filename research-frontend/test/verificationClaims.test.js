import test from "node:test";
import assert from "node:assert/strict";
import {
  row,
  splitQuestions,
  serialize,
  eligibility,
  versionDelta,
  mergeSources,
} from "../src/verificationClaims.js";

const origin = {
  versionId: "v1",
  parseRev: 1,
  blockId: "b",
  page: 1,
  start: 1,
  end: 2,
};
const base = () => ({
  ...row(),
  text: "是否有图像实验？",
  conditions: { object: "图像建模", method: "局部注意力", workType: "实验" },
  sources: [{ anchor: origin, quote: "图" }],
});
test("translations stay with their source anchors and never replace original quotes or questions", () => {
  const item = base();
  item.sources.push({ anchor: { ...origin, start: 2, end: 3 }, quote: "像", translation: "reference" });
  for (const draft of [true, false]) {
    const body = serialize(item, ["v1"], draft);
    assert.equal(body.text, item.text);
    assert.deepEqual(body.origins, [origin, { ...item.sources[1].anchor, translation: "reference" }]);
    assert.equal(item.sources[1].anchor.translation, undefined);
  }
  item.sources[1].translation = "🌐".repeat(4000);
  assert.doesNotThrow(() => serialize(item, ["v1"]));
  item.sources[1].translation += "a";
  assert.throws(() => serialize(item, ["v1"]), /译文/);
  item.sources = [{ translation: "a" }];
  assert.throws(() => serialize(item, ["v1"]), /原句/);
});
test("rebinding the same original does not silently discard or replace its translation", () => {
  const plain = base().sources[0];
  const translated = { ...plain, translation: "reference" };
  const reordered = { ...plain, anchor: { blockId: origin.blockId, ...origin } };
  assert.deepEqual(mergeSources([translated, reordered]), [translated]);
  assert.deepEqual(mergeSources([reordered, translated]), [translated]);
  assert.throws(() => mergeSources([translated, { ...translated, translation: "other" }]), /译文/);
  assert.throws(() => mergeSources([translated, { ...plain, quote: "改" }]), /原文/);
});
test("split suggestions preserve original anchors and do not share editable state", () => {
  const q = base();
  q.text = "图像有实验吗？音频有实验吗？";
  const parts = splitQuestions(q);
  assert.deepEqual(
    parts.map((p) => p.text),
    ["图像有实验吗？", "音频有实验吗？"],
  );
  parts[0].conditions.object = "图像";
  assert.equal(parts[1].conditions.object, "图像建模");
  assert.deepEqual(serialize(parts[0], ["v1"]).origins, [origin]);
  assert.throws(() => serialize(parts[0], ["v2"]));
});
test("only active conditions are posted, a zero precision is valid, and missing controls block comparison", () => {
  const q = base();
  Object.assign(q.conditions, {
    baseline: "Global-A",
    configuration: "八层",
    direction: "LOWER",
    metric: "NLL",
    dataset: "TestImage",
    unit: "bits/dim",
  });
  assert.deepEqual(Object.keys(serialize(q, ["v1"]).conditions).sort(), [
    "method",
    "object",
    "workType",
  ]);
  q.claimType = "VALUE";
  assert.throws(() => serialize(q, ["v1"]));
  Object.assign(q.conditions, {
    versionIds: ["v1"],
    target: "3",
    precision: "0",
  });
  assert.equal(serialize(q, ["v1"]).conditions.precision, 0);
  q.claimType = "EFFECT";
  delete q.conditions.baseline;
  assert.throws(() => serialize(q, ["v1"]));
  q.claimType = "RELATION";
  q.conditions.relationType = "CITES";
  q.conditions.versionIds = ["v1", "v1"];
  assert.throws(() => serialize(q, ["v1"]));
  q.claimType = "EFFICIENCY";
  q.conditions.efficiencyType = "MEMORY";
  assert.throws(() => serialize(q, ["v1"]));
});
test("named versions must still be visible, uncertainty never unlocks adoption", () => {
  const q = base();
  q.quantifier = "NAMED";
  q.conditions.versionIds = ["x"];
  assert.throws(() => serialize(q, ["v1"]));
  const d = {
    stage: "FINAL",
    adoptable: true,
    verdict: "SUPPORTED",
    sentence: "仅在选定条件下。",
    sentenceId: "s",
    sentenceRev: 1,
  };
  assert.equal(eligibility(d, true), true);
  for (const v of [
    { stage: "INITIAL" },
    { verdict: "CONFLICT" },
    { sentence: "" },
    { adoptable: false },
  ])
    assert.equal(eligibility({ ...d, ...v }, true), false);
  assert.equal(eligibility(d, false), false);
});
test("manual edits separate removed, changed and added versions", () => {
  const p = (id, parseRev = 1) => ({ versionId: id, parseRev });
  assert.deepEqual(
    versionDelta([p("a"), p("b"), p("c")], [p("a"), p("c", 2), p("d")]),
    { kept: ["a"], removed: ["b"], changed: ["c"], added: ["d"] },
  );
});
