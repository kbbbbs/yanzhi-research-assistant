import test from "node:test";
import assert from "node:assert/strict";
import { groupDraft, graphVersions, reviewedAnchor, visibleIdeas, confirmedScope } from "../src/ideaHandoff.js";
import { serialize } from "../src/verificationClaims.js";
const papers = ["a","b","c"].map(id => ({ id, status:"READY", parseRevision:2 }));
const versions = papers.map(({ id }) => ({ versionId:id, parseRev:2 }));
const group = {
  id:"candidate", state:"CONFIRMED", category:"OPEN",
  question:"图像是否有局部注意力实验", claimType:"EXISTS", quantifier:"ANY",
  conditions:{object:"图像建模", method:"局部注意力", workType:"实验"},
  members:["a","b"].map(id=>({quote:"图像🔎实验",origin:{versionId:id,parseRev:2,blockId:id+"1",start:2,end:7,page:1}})),
};
test("an approved group registers all immutable sources, even after question correction",()=>{
 const draft=groupDraft(group,papers,["a","c","b"]);
 const body=serialize(draft,["a","c","b"]);
 assert.equal(body.text,group.question);
 assert.deepEqual(body.origins.map(o=>o.versionId),["a","b"]);
 assert.deepEqual(draft.sources.map(o=>o.quote),["图像🔎实验","图像🔎实验"]);
 draft.conditions.object="其他";
 assert.equal(group.conditions.object,"图像建模");
});
test("no silent loss of coauthors, stale pins or unapproved suggestions",()=>{
 for (const g of [{...group,state:"SUGGESTED"},{...group,state:"EXCLUDED"},{...group,members:[]}])
   assert.throws(()=>groupDraft(g,papers,["a","b"]));
 assert.throws(()=>groupDraft(group,papers,["a"]));
 assert.throws(()=>groupDraft(group,[papers[0],{...papers[1],parseRevision:3}],["a","b"]));
 assert.throws(()=>groupDraft({...group,members:[{...group.members[0],quote:"替换后的内容"}]},papers,["a"]));
});
test("graph scope never adds an unselected version or merges an archived one",()=>{
 const ids=graphVersions({nodes:[{versions:[versions[1],versions[0]]},{versions:[versions[1]]}]});
 assert.deepEqual(ids,["b","a"]);
 assert.deepEqual(confirmedScope(ids,["c","a"],papers),["b","a","c"]);
 assert.throws(()=>confirmedScope(ids,[],[papers[1],{...papers[0],archived:true}]));
 assert.throws(()=>confirmedScope(["a"],["missing"],papers));
});
test("a graph citation uses code point positions when the original includes emoji",()=>{
 const row={versionId:"a",parseRev:2,blockId:"e",page:4,start:3,end:5,codePointStart:2,codePointEnd:4,quote:"[一"};
 assert.deepEqual(reviewedAnchor(row),{versionId:"a",parseRev:2,blockId:"e",page:4,start:2,end:4});
});
test("covered and removed candidates are recoverable outside the active review list",()=>{
 const groups=[group,{state:"CONFIRMED",category:"COVERED"},{state:"EXCLUDED",category:"OPEN"},{state:"CONFIRMED",category:"CONFLICT"},{state:"SUGGESTED",category:"INCOMPLETE"}];
 assert.deepEqual(visibleIdeas(groups,"pending"),[groups[0],groups[3],groups[4]]);
 assert.deepEqual(visibleIdeas(groups,"covered"),[groups[1]]);
 assert.deepEqual(visibleIdeas(groups,"excluded"),[groups[2]]);
});