import test from "node:test";
import assert from "node:assert/strict";
import {
  selection,
  originFromQuote,
  scopeKey,
  splitBatches,
  confirmBody,
} from "../src/verificationScope.js";

const papers = ["a", "b", "c"].map((id, i) => ({
  id,
  title: id,
  status: "READY",
  documentVersion: 1,
  parseRevision: 2,
  indexVersion: "ix-" + id,
  sha256: String(i + 1).padStart(64, "0"),
}));

test("the frozen order follows explicit selection, never the whole library", () => {
  const pins = selection(papers, ["b", "a"]);
  assert.deepEqual(
    pins.map((x) => x.versionId),
    ["b", "a"],
  );
  assert.equal(pins[0].indexRev, "ix-b");
  assert.equal(pins[0].parseRev, 2);
  assert.equal(pins[0].workId, "b");
  assert.equal(pins[0].workRev, 1);
  assert.throws(() => selection(papers, []));
  assert.throws(() => selection(papers, ["a", "a"]));
  assert.throws(() => selection(papers, ["missing"]));
  assert.throws(() => selection([{ ...papers[0], archived: true }], ["a"]));
  assert.throws(() => selection([{ ...papers[0], indexVersion: "" }], ["a"]));
  assert.throws(() => selection(papers, Array(101).fill("a")));
});
test("a changed source, scope, or project invalidates confirmation, rebuild counters do not", () => {
  const key = (p, docs = papers) => scopeKey(p, selection(docs, ["a"]));
  assert.notEqual(key("j"), key("k"));
  assert.equal(key("j"), key("j", [{ ...papers[0], indexRevision: 63 }]));
  assert.notEqual(
    key("j"),
    key("j", [{ ...papers[0], indexVersion: "ix-new" }]),
  );
  assert.notEqual(key("j"), key("j", [{ ...papers[0], workRev: 2 }]));
  assert.deepEqual(
    confirmBody({ planId: "p", planRev: 2, versions: ["untrusted"] }),
    { confirmed: true, planId: "p", planRev: 2 },
  );
});
test("quote must be unique within its block, offsets are Unicode code points", () => {
  const block = { id: "q", page: 12, text: "🌊研究方向。" };
  assert.deepEqual(originFromQuote(papers[1], block, "研究方向"), {
    versionId: "b",
    parseRev: 2,
    blockId: "q",
    page: 12,
    start: 1,
    end: 5,
  });
  for (const q of ["", "假引用"])
    assert.throws(() => originFromQuote(papers[1], block, q));
  assert.throws(() =>
    originFromQuote(papers[1], { ...block, text: "论文论文" }, "论文"),
  );
});
test("100 selected files retain both the second and last batch", () => {
  assert.deepEqual(splitBatches(100), [30, 30, 30, 10]);
  assert.deepEqual(splitBatches(1), [1]);
  assert.throws(() => splitBatches(101));
});
