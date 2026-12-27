import test from "node:test";
import assert from "node:assert/strict";
import { compareEvidence } from "../src/evidenceChanges.js";

const original = {
  scopeId: "S0", evidenceId: "a", workId: "paper", role: "RESULT", direction: "FOR",
  anchor: { versionId: "v1", parseRev: 1, blockId: "b", page: 2, start: 2, end: 6 },
  quote: "3.00", conditions: { metric: "NLL", split: "A" },
};
const copy = {
  ...original, scopeId: "S1", evidenceId: "b", conditions: { split: "A", metric: "NLL" },
};
const counter = {
  ...copy, evidenceId: "c", anchor: { ...copy.anchor, versionId: "v2" },
  quote: "3.40", direction: "AGAINST",
};
const initial = {
  stage: "INITIAL", claimId: "q", claimRev: 1, evidenceIds: ["a"],
  checks: [{ versionId: "v1", reason: "DIRECT_SUPPORT", evidenceIds: ["a"] }],
};
const final = {
  stage: "FINAL", claimId: "q", claimRev: 1, evidenceIds: ["b", "c"],
  checks: [
    { versionId: "v1", reason: "DIRECT_SUPPORT", evidenceIds: ["b"] },
    { versionId: "v2", reason: "DIRECT_COUNTER", evidenceIds: ["c"] },
  ],
};
const load = async id => ({ a: original, b: copy, c: counter })[id];

test("P13.03 display only a matching frozen item and never derive a per-excerpt cause from checks", async () => {
  const frozen = {
    fromScopeId: "S0", toScopeId: "S1", fromStage: "INITIAL", fromDecisionRev: 1,
    kept: 1, items: [{ type: "ADDED", versionId: "v2", evidenceId: "c", reason: "VERSION_ADDED" }],
  };
  const compare = evidenceChanges => compareEvidence(
    { ...initial, decisionRev: 1 }, { ...final, evidenceChanges }, load);
  assert.equal((await compare(frozen)).added[0].reason, "VERSION_ADDED");
  assert.equal((await compare(undefined)).added[0].reason, undefined);
  for (const corrupt of [
    { ...frozen, fromScopeId: "S2" }, { ...frozen, toScopeId: "S2" },
    { ...frozen, fromDecisionRev: 7 }, { ...frozen, items: [] },
    { ...frozen, items: [{ ...frozen.items[0], versionId: "v1" }] },
    { ...frozen, items: [{ ...frozen.items[0], evidenceId: "other" }] },
    { ...frozen, items: [...frozen.items, ...frozen.items] },
  ]) await assert.rejects(compare(corrupt), /快照/);
});

test("P13.03 a prior final decision can supply withdrawals only with a linked frozen comparison", async () => {
  const previous = { ...initial, stage: "FINAL", decisionRev: 2 };
  const previousEvidenceChanges = {
    fromRunId: "p", fromScopeId: "S0", toScopeId: "S1", fromStage: "FINAL", fromDecisionRev: 2,
    kept: 0, items: [{ type: "WITHDRAWN", versionId: "v1", evidenceId: "a", reason: "VERSION_REMOVED" }],
  };
  const end = { ...final, evidenceIds: [], checks: [], previousEvidenceChanges };
  const result = await compareEvidence(previous, end, load, () => true,
    { previousRunId: "p", fromScopeId: "S0", toScopeId: "S1" });
  assert.equal(result.withdrawn[0].reason, "VERSION_REMOVED");
  await assert.rejects(compareEvidence(previous, end, load));
  await assert.rejects(compareEvidence(previous, end, load, () => true,
    { previousRunId: "other", fromScopeId: "S0", toScopeId: "S1" }));
});

test("P13.03 a new scope rekeys unchanged excerpts and adds only the new counterexample", async () => {
  const result = await compareEvidence(initial, final, load);
  assert.deepEqual(result.kept.map(row => [row.before.evidenceId, row.after.evidenceId]), [["a", "b"]]);
  assert.deepEqual(result.added.map(row => row.after.evidenceId), ["c"]);
  assert.equal(result.added[0].finalReason, "DIRECT_COUNTER");
  assert.equal(result.added[0].initialReason, undefined);
  assert.deepEqual(result.withdrawn, []);
});

test("P13.03 missing reasons stay missing and an explicit empty list can mark withdrawal", async () => {
  const end = { ...final, evidenceIds: [], reasonCodes: ["NO_DIRECT"], checks: [] };
  const result = await compareEvidence(initial, end, load);
  assert.deepEqual(result.withdrawn.map(row => row.before.evidenceId), ["a"]);
  assert.equal(result.withdrawn[0].initialReason, "DIRECT_SUPPORT");
  assert.equal(result.withdrawn[0].finalReason, undefined);
  const checked = await compareEvidence(initial, {
    ...end, checks: [{ versionId: "v1", reason: "PAGE_FAILED", evidenceIds: [] }],
  }, load);
  assert.equal(checked.withdrawn[0].finalReason, "PAGE_FAILED");
});

test("P13.03 a reused ID in an unexpanded scope is loaded once, and empty lists are valid", async () => {
  let calls = 0;
  const result = await compareEvidence(initial, { ...final, evidenceIds: ["a"] }, async id => {
    calls++;
    return load(id);
  });
  assert.equal(result.kept.length, 1);
  assert.equal(calls, 1);
  assert.deepEqual(await compareEvidence({ ...initial, evidenceIds: [] }, { ...final, evidenceIds: [] }, load),
    { added: [], withdrawn: [], kept: [] });
});

test("P13.03 same words with a different anchor, condition or direction do not count as unchanged", async () => {
  for (const change of [
    { anchor: { ...copy.anchor, parseRev: 2 } },
    { anchor: { ...copy.anchor, cell: { row: 3 } } },
    { conditions: { ...copy.conditions, split: "B" } },
    { quote: "2.99" }, { direction: "AGAINST" },
  ]) {
    const result = await compareEvidence(initial, { ...final, evidenceIds: ["b"] },
      id => id === "b" ? { ...copy, ...change } : load(id));
    assert.equal(result.kept.length, 0);
    assert.equal(result.added.length, 1);
    assert.equal(result.withdrawn.length, 1);
  }
});

test("P13.03 incomplete history and unrelated revisions never appear as a withdrawal", async () => {
  for (const change of [
    { evidenceIds: undefined }, { claimId: "other" }, { claimRev: 2 }, { stage: "INITIAL" },
  ]) await assert.rejects(compareEvidence(initial, { ...final, ...change }, load));
  await assert.rejects(compareEvidence(initial, final, () => original));
  await assert.rejects(compareEvidence(initial, final, id => ({ ...copy, evidenceId: id, anchor: {} })));
  await assert.rejects(compareEvidence(initial, final, async () => { throw new Error("404"); }));
});

test("P13.03 a retired view stops loading before the next batch of four", async () => {
  let current = true, calls = 0;
  const many = { ...final, evidenceIds: Array.from({length: 8}, (_, i) => "e" + i) };
  await assert.rejects(compareEvidence(initial, many, async id => {
    current = false;
    calls++;
    return { ...copy, evidenceId: id };
  }, () => current));
  assert.ok(calls <= 4);
});
