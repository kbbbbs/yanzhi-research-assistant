import test from "node:test";
import assert from "node:assert/strict";
import { verificationReport } from "../src/verificationReport.js";

test("the report lists only missing frozen versions by batch and drops the warning after recovery", async () => {
  const versions = Array.from({ length: 100 }, (_, i) => ({ versionId: "B" + String(i + 1).padStart(3, "0") }));
  const batches = [1, 2, 3, 4].map(batch => ({
    batch, versionIds: versions.slice(30 * (batch - 1), 30 * batch).map(v => v.versionId),
  }));
  const run = {
    runId: "run", scopeId: "scope", status: "PARTIAL", versions, batches,
    preparation: versions.map(({ versionId }) => ({ versionId, title: versionId + ".txt" })),
    missingVersionIds: batches[2].versionIds,
  };
  const render = () => verificationReport(run, () => assert.fail("no evidence expected"), () => true);
  const failed = (await render()).split("## 未加载的文献版本")[1]?.split("## ")[0];
  assert.ok(failed?.includes("第 3 批") && failed.includes("30 份"));
  for (const id of batches[2].versionIds) assert.ok(failed.includes(id + ".txt"), id);
  for (const id of ["B031", "B060", "B091", "B100"]) assert.ok(!failed.includes(id));
  run.missingVersionIds = ["foreign"];
  await assert.rejects(render(), /冻结范围/);
  run.missingVersionIds = [];
  run.status = "SUCCEEDED";
  assert.ok(!(await render()).includes("## 未加载的文献版本"));
});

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
