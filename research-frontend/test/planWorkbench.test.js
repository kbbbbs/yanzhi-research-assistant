import test from "node:test";
import assert from "node:assert/strict";
import {
  researchInput, explicitGrants, operationKeys, planRequest, validatePreview,
} from "../src/planWorkbench.js";

const papers = Array.from({ length: 101 }, (_, i) => ({
  id: "v" + i, projectId: "p", parseRevision: 2, indexVersion: "i2",
  sha256: "a".repeat(64), status: i ? "READY" : "PARTIAL",
}));
const local = { externalSearch: false, generation: [], embedding: [], ocr: [] };
const verify = { goal: "VERIFY", projectId:"p", objective: "  核验图像实证  ", papers, selectedIds:["v0"] };
const claims = [{claimId:"c1",claimRev:1}];
const options = { externalSearch:true, queries:[" 研究方向 ", "判定依据"], sources:["arxiv"] };

test("a preview cannot silently change the goal, claim revision, linked run or plan revision", () => {
  const input = planRequest(researchInput(verify), claims, "past", {planId:"p",planRev:2});
  const data = {...input,planId:"p",planRev:3,scopeId:"frozen",steps:[{stepId:"s1",tool:"prepare"}]};
  assert.doesNotThrow(()=>validatePreview(input,data));
  for(const update of [{goal:"COMPARE"},{objective:"另一个问题"},{claims:[{claimId:"c1",claimRev:2}]},
                       {parentRunId:"elsewhere"},{planId:"other"},{planRev:2},{maxExternalCalls:1}])
    assert.throws(()=>validatePreview(input,{...data,...update}));
});

test("queries reject private paths, credentials and normalized duplicates before preview", () => {
  for (const queries of [["/home/me/paper.pdf"],["https://localhost"],["Bearer example"],["user@example.org"],
                        ["local  ATTENTION","Local attention"],["A".repeat(241)]])
    assert.throws(()=>explicitGrants("VERIFY",{...options,queries}));
});

test("workbench uses only explicit, pinned project versions and trims Unicode goals", () => {
  const p = researchInput(verify);
  assert.equal(p.objective, "核验图像实证");
  assert.deepEqual(p.versions.map(v=>[v.versionId,v.parseRev,v.indexRev]), [["v0",2,"i2"]]);
  assert.deepEqual(p.grants,local);
  assert.throws(()=>researchInput({...verify,selectedIds:[]}));
  assert.throws(()=>researchInput({...verify,selectedIds:["v0","v0"]}));
  assert.throws(()=>researchInput({...verify,papers:[{...papers[0], projectId:"elsewhere"}]}));
  assert.throws(()=>researchInput({...verify,papers:[{...papers[0], archived:true}]}));
  assert.throws(()=>researchInput({...verify,objective:"   "}));
  assert.throws(()=>researchInput({...verify,objective:"🌐".repeat(4001)}));
  assert.doesNotThrow(()=>researchInput({...verify,objective:"🌐".repeat(4000)}));
});

test("comparison alone requires two papers, review accepts one, limits are enforced", () => {
  const input = (goal,n)=>researchInput({...verify,goal,selectedIds:papers.slice(0,n).map(p=>p.id)});
  for (const [goal,min,max] of [["COMPARE",2,30],["REVIEW",1,100],["VERIFY",1,100]]) {
    assert.throws(()=>input(goal,min-1));
    assert.equal(input(goal,min).versions.length,min);
    assert.equal(input(goal,max).versions.length,max);
    assert.throws(()=>input(goal,max+1));
  }
  assert.throws(()=>input("future",2));
});

test("supplement grant is narrow, opt-in, and never inherited by comparison or review", () => {
  assert.deepEqual(explicitGrants("VERIFY",options),{
    ...local,externalSearch:true,queries:["研究方向","判定依据"],sources:["arxiv"],
  });
  for (const goal of ["COMPARE","REVIEW"]) assert.deepEqual(explicitGrants(goal,options),local);
  for (const override of [{queries:[]},{queries:["  "]},{queries:["x"," x "]},{queries:["a","b","c"]},
                          {sources:[]},{sources:["private"]},{sources:["arxiv","arxiv"]}])
    assert.throws(()=>explicitGrants("VERIFY",{...options,...override}));
  assert.deepEqual(explicitGrants("VERIFY",{...options,externalSearch:false}),local);
});

test("verification binds registered claims, replacement and parent; other goals send no claims", () => {
  const input=researchInput(verify);
  assert.throws(()=>planRequest(input,[]));
  const previous={ planId:"prior", planRev:4 };
  const plan=planRequest(input,claims,"linked",previous);
  assert.deepEqual(plan,{ ...input,claims,parentRunId:"linked",replacePlanId:"prior",expectedPlanRev:4 });
  const review=researchInput({...verify,goal:"REVIEW"});
  assert.deepEqual(planRequest(review,claims),review);
  assert.throws(()=>planRequest(input,[{claimId:"x",claimRev:0}]));
});

test("same POST body reuses a request key after timeout, edited plans and new attempts do not", () => {
  let seq=0;
  const keys=operationKeys(()=>String(++seq));
  const request={planId:"p",planRev:1,confirmed:true};
  const key=keys.for("runs",request);
  assert.equal(key,keys.for("runs",{...request}));
  assert.notEqual(key,keys.for("plans",request));
  assert.notEqual(key,keys.for("runs",{...request,planRev:2}));
  keys.clear();
  assert.notEqual(key,keys.for("runs",request));
});

test("confirmation refuses a preview with altered pins, remote grants or no plan steps", () => {
  const input=researchInput(verify);
  const data={...input,planId:"p",planRev:1,scopeId:"s",steps:[{stepId:"s1",tool:"prepare"}]};
  assert.doesNotThrow(()=>validatePreview(input,data));
  for (const change of [{versions:[]},{versions:[{...input.versions[0],parseRev:3}]},
                        {grants:{...local,externalSearch:true}},{steps:[]},{planRev:0}])
    assert.throws(()=>validatePreview(input,{...data,...change}));
});

test("same-frame confirmations are single-flight and an old response cannot cross projects", async () => {
  const keys=operationKeys();
  let release,blocked=0,valid=true;
  let project="one";
  const pending=keys.run(()=>project,async (current)=>{
    await new Promise((resolve)=>{ release=resolve; });
    valid=current();
  });
  await keys.run(()=>project,async ()=>{ blocked++; });
  assert.equal(blocked,0);
  project="two";
  release();
  await pending;
  assert.equal(valid,false);
  await keys.run(()=>project,async (current)=>assert.equal(current(),true));
});

test("revising permissions while a claim is being saved prevents a stale plan request", async () => {
  const keys=operationKeys();
  let release,plans=0;
  const pending=keys.run(()=>"p",async (current)=>{
    await new Promise((resolve)=>{ release=resolve; });
    if (current()) plans++;
  });
  keys.clear();
  release();
  await pending;
  assert.equal(plans,0);
  await assert.rejects(keys.run(()=>"p",async()=>{throw new Error("network");}));
  await keys.run(()=>"p",async()=>{ plans++; });
  assert.equal(plans,1);
});
