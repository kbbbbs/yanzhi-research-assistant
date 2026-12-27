import test from "node:test";
import assert from "node:assert/strict";
import {
  referencePlan,
  referenceRequest,
  referenceAdditions,
} from "../src/referenceImport.js";

const version = { paperId: "a", documentVersion: 1, parseRevision: 3, paperRevision: 7 };
const reference = (id, category, extra = {}) => ({
  ...version, id, category, selectable: true, title: id, ...extra,
});
const refs = [
  reference("first", "METHOD_DEPENDENCY"),
  reference("second", "EXPERIMENTAL_COMPARISON"),
  reference("background", "BACKGROUND"),
  reference("unknown", "UNKNOWN"),
  reference("book", "BIBLIOGRAPHY"),
  reference("unavailable", "METHOD_DEPENDENCY", { selectable: false }),
];

test("use up to five priority rows and never fill the remainder with weak citations", () => {
  assert.deepEqual(referencePlan("a", refs).selected, ["first", "second"]);
  const plan = referencePlan("a", Array.from({ length: 23 }, (_, i) => reference("r" + i, "METHOD_DEPENDENCY")));
  assert.deepEqual(plan.selected, ["r0", "r1", "r2", "r3", "r4"]);
  const ids = plan.items.map(item => item.id);
  assert.equal(referenceRequest(plan, ids.slice(0, 20)).maxPapers, 20);
  assert.equal(referenceRequest(plan, ids.slice(0, 21)), null);
});

test("manual edits send only approved IDs and the displayed version", () => {
  const plan = referencePlan("a", refs);
  assert.deepEqual(referenceRequest(plan, ["background", "second"]), {
    ...version, confirmed: true, referenceIds: ["background", "second"], maxPapers: 5,
  });
  for (const ids of [[], ["first", "first"], ["other"], ["unavailable"]])
    assert.equal(referenceRequest(plan, ids), null);
});

test("mixed revisions or duplicate keys cannot silently change the selection", () => {
  assert.throws(() => referencePlan("b", refs));
  assert.throws(() => referencePlan("a", [...refs, { ...refs[1], parseRevision: 2 }]));
  const plan = referencePlan("a", [...refs, { ...refs[0] }]);
  assert.deepEqual(plan.selected, ["second"]);
  assert.equal(referenceRequest(plan, ["first"]), null);
  assert.equal(referenceRequest(referencePlan("a", []), []), null);
});

test("only completed imports tied to the open supplement can add pending copies", () => {
  const jobs = [
    { id: "one", type: "reference_import", status: "PARTIAL", result: { papers: [{ id: "added" }], missing: [{ id: "missing" }] } },
    { id: "two", type: "reference_import", status: "RUNNING", result: { papers: [{ id: "pending" }] } },
    { id: "three", type: "reference_import", status: "SUCCEEDED", result: { papers: [{ id: "foreign" }] } },
  ];
  assert.deepEqual(referenceAdditions(jobs, ["one", "two"]), ["added"]);
  assert.deepEqual(referenceAdditions(jobs, []), []);
});
