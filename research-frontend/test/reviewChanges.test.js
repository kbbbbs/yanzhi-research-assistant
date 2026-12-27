import test from "node:test";
import assert from "node:assert/strict";
import { reviewChanges, selectedReview } from "../src/reviewChanges.js";

const draft = {
  draftRev: 3,
  lines: [
    { text: "人工导语", lineId: "manual", status: "UNVERIFIED" },
    { text: "短综述（待核）\n\n研究组\n实验结果为 2.90，由作者手改\n分歧待核", lineId: "review" },
    { text: "保留已采用句", lineId: "verified", status: "VERIFIED" },
    { text: "图 1", lineId: "caption", kind: "CAPTION" },
  ],
};

test("P10.05 compare each line, protect hand edits and append only checked changes", () => {
  const old = structuredClone(draft);
  const body = "短综述（待核）\n\n研究组\n实验结果为 2.99\n分歧待核\n新增限制";
  const rows = reviewChanges(draft, {}, body);
  const changed = rows.find(r => r.kind === "CHANGED");
  assert.equal(changed.before, "实验结果为 2.90，由作者手改");
  assert.equal(changed.after, "实验结果为 2.99");
  assert.equal(changed.checked, false);
  assert.equal(rows.filter(r => r.kind === "SAME").length, 3);
  assert.deepEqual(rows.filter(r => r.kind === "PRESERVED").map(r => r.before),
    ["人工导语", "保留已采用句"]);
  assert.equal(selectedReview(rows), "新增限制");
  changed.checked = true;
  assert.equal(selectedReview(rows), "实验结果为 2.99\n新增限制");
  assert.deepEqual(draft, old);
});

test("P10.05 initial body, identical regeneration and unchecked rows cannot duplicate text", () => {
  const body = "题目\n\n方法\n局限";
  const fresh = reviewChanges(null, {}, body);
  assert.equal(selectedReview(fresh), body);
  fresh.forEach(r => { r.checked = false; });
  assert.equal(selectedReview(fresh), "");
  const repeat = reviewChanges(null, { body: "手工段落\n\n" + body }, body);
  repeat.forEach(r => { r.checked = true; });
  assert.equal(selectedReview(repeat), "");
  assert.equal(repeat.find(r => r.kind === "PRESERVED").before, "手工段落");
  const moved = reviewChanges({lines: [{ text: "甲\n乙" }]}, {}, "乙\n甲");
  assert.equal(selectedReview(moved), "");
});

test("P10.05 same-origin lines are evaluated individually with no inferred verification", () => {
  const rows = reviewChanges({lines: [{ text: "结论 A\n结论 B", status: "VERIFIED" }]}, {},
    "结论 A\n结论 B\n结论 C");
  assert.equal(selectedReview(rows), "结论 C");
  assert.equal(rows.at(-1).kind, "ADDED");
  assert.equal(rows.at(-1).status, undefined);
});
