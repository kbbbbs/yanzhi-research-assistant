import test from "node:test";
import assert from "node:assert/strict";
import { planRequest, validatePreview } from "../src/planWorkbench.js";
import { evidenceScope } from "../src/supplementScope.js";

const claims = ["image","audio"].map(claimId => ({claimId, claimRev:1}));
const input = {goal:"VERIFY",objective:"核验",versions:[{versionId:"d0"}],
  grants:{externalSearch:true,queries:["audio"],sources:["arxiv"],generation:[],embedding:[],ocr:[]}};
test("every enabled query binds an explicit claim from this plan and the preview must echo it",()=>{
  for(const targets of [[],[7],[null],[""],[0,1]])
    assert.throws(()=>planRequest(input,claims,null,null,targets));
  const body=planRequest(input,claims,null,null,[1]);
  assert.deepEqual(body.supplementClaims,["audio"]);
  const preview={...body,scopeId:"S0",planId:"abc",planRev:1,maxExternalCalls:12,steps:[{stepId:"s1",tool:"prepare"}]};
  assert.doesNotThrow(()=>validatePreview(body,preview));
  for(const diff of [{maxExternalCalls:18},{supplementClaims:["image"]},{supplementClaims:undefined}])
    assert.throws(()=>validatePreview(body,{...preview,...diff}));
});
test("initial evidence cannot be promoted to a new scope or refer to a new document",()=>{
  const run={scopeId:"S1",initialScopeId:"S0",initialVersions:[{versionId:"d0"}],
    versions:[{versionId:"d0"},{versionId:"d2"}],decisions:[
      {stage:"INITIAL",evidenceIds:["before"]},{stage:"FINAL",evidenceIds:["after"]}]};
  assert.equal(evidenceScope(run,"before","d0"),"S0");
  assert.equal(evidenceScope(run,"after","d2"),"S1");
  assert.throws(()=>evidenceScope(run,"before","d2"));
  assert.throws(()=>evidenceScope(run,"invented","d0"));
});
