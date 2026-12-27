import test from "node:test";
import assert from "node:assert/strict";
import { rerunApproval, scopeForDraft, destinations } from "../src/runHistory.js";

const preview = {
  runId: "B", scopeId: "scope-B", changed: [], kept: [{versionId:"v1"}], unavailable: [],
  previewHash: "pin", blockers: [], canRun: true, externalSearch: false,
};
test("only an explicit, local, unblocked preview of the active run can be confirmed", () => {
  assert.deepEqual(rerunApproval("B", preview, true), {confirmed:true,previewHash:"pin"});
  assert.equal(rerunApproval("B", preview, false), null);
  for (const update of [{externalSearch:true},{runId:"C"},{blockers:["changed"]},{kept:[]},{previewHash:""},{canRun:false}])
    assert.equal(rerunApproval("B", {...preview,...update}, true),null);
});

test("a historical draft must never inherit the current execution's eligibility", () => {
  const b = {scopeId:"scope-B",runId:"B",draftId:"draft-B"};
  const result = {scopeId:"scope-B",runId:"B",status:"SUCCEEDED",scopeValid:true};
  assert.equal(scopeForDraft(b,result).scopeValid,true);
  for (const change of [{scopeId:"scope-C"},{runId:"C"},{scopeValid:false},{readOnly:true},{status:"RUNNING"}]) {
    const old=scopeForDraft(b,{...result,...change});
    assert.equal(old.scopeValid,false);
    assert.equal(old.readOnly,true);
    assert.equal(old.scopeId,"scope-B");
  }
  assert.equal(scopeForDraft(b,null).readOnly,true);
});

test("only independent confirmed scopes are offered as copy destinations",()=>{
  const runs = [
    {type:"verify_scope",id:"B",status:"SUCCEEDED",result:{scopeId:"scope-B"}},
    {type:"verify_scope",id:"C",status:"SUCCEEDED",result:{scopeId:"scope-C"},input:{scopeId:"old"}},
    {type:"verify_scope",id:"D",status:"RUNNING",input:{scopeId:"pending"}},
    {type:"ask",id:"Q",status:"SUCCEEDED",result:{scopeId:"other"}},
  ];
  assert.deepEqual(destinations(runs,"scope-B").map(x=>x.scopeId),["scope-C"]);
});
