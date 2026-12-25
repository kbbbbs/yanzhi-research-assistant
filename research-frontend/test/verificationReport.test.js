import test from "node:test";
import assert from "node:assert/strict";
import { verificationReport } from "../src/verificationReport.js";

test("a verification download binds its origins, evidence and both stages to the displayed snapshot", async () => {
  const a = { versionId: "edition-A", parseRev: 2, page: 3, blockId: "block1", start: 2, end: 7 };
  const run = {
    runId: "run-A", scopeId: "scope-A", status: "SUCCEEDED", versions: [{ versionId: "edition-A", parseRev: 2, workId: "study-A" }],
    origins: [{ claimId: "claim-A", text: "核验问题", origins: [{ ...a, quote: "权限内的原句" }] }],
    decisions: ["INITIAL", "FINAL"].map(stage => ({ claimId: "claim-A", stage, verdict: "SUPPORTED", evidenceIds: ["ev"] }))
  };
  const evidence = { evidenceId:"ev", scopeId:"scope-A", workId:"study-A", direction:"FOR", quote:"原表证据", anchor:a };
  let calls = 0;
  const md = await verificationReport(run, async () => { calls++; return evidence; }, () => true);
  assert.equal(calls, 1);
  for (const expected of ["run-A", "scope-A", "edition-A", "权限内的原句", "第 3 页", "初核", "终检", "原表证据"]) assert.ok(md.includes(expected), expected);
  await assert.rejects(verificationReport(run, async () => ({...evidence, scopeId:"scope-B"}), () => true));
  await assert.rejects(verificationReport(run, async () => ({...evidence, anchor:{...a,versionId:"excluded"}}), () => true));
  let same = true;
  await assert.rejects(verificationReport(run, async () => { same = false; return evidence; }, () => same));
  const history = {...run, readOnly:true, origins:[], decisions:[]};
  const empty = await verificationReport(history, async () => { throw Error("unexpected call"); }, () => true);
  assert.ok(empty.includes("只读") && empty.includes("未记录"));
});
