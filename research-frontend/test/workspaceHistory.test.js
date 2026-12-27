import test from "node:test";
import assert from "node:assert/strict";
import {
  libraryRows, missingPages, rankProjects, nextStep, historyRows, filterHistory,
  historyView, mergeRevisions, recentItems,
} from "../src/workspaceHistory.js";

test("project timestamps beat creation order and missing dates do not select a false visit", () => {
  const p = [{id:"A"}, {id:"B",lastVisitedAt:"2026-10-02T01:00:00Z"}, {id:"C",lastVisitedAt:"2026-10-02T02:00:00Z"}];
  assert.deepEqual(rankProjects(p).map(x=>x.id), ["C","B","A"]);
  assert.equal(p[0].id,"A");
  assert.deepEqual(rankProjects([]), []);
});

test("readability matches the count and searching by original filename never loses a titled paper", () => {
  const papers = [{id:"b",status:"PARTIAL",title:"New",filename:"OLD.PDF",missingPages:[2,5,2]},
    {id:"c",status:"READY",title:"Old study"}, {id:"a",status:"FAILED",title:"old"}];
  assert.deepEqual(libraryRows(papers," old ","READABLE").map(p=>p.id),["b","c"]);
  assert.deepEqual(libraryRows(papers,"","PARTIAL"),[papers[0]]);
  assert.deepEqual(libraryRows(papers,"new","ALL"),[papers[0]]);
  assert.deepEqual(missingPages(papers[0]),[2,5]);
  assert.deepEqual(missingPages({pages:[{status:"FAILED",page:7},{page:3,error:"failed"}]}),[3,7]);
  assert.deepEqual(missingPages({failedPages:2}),[]);
});

test("continuation routes use the original run, paper or draft, never submit another task", () => {
  const pending={id:"w",status:"WAITING_INPUT",input:{paperIds:["v"]}};
  assert.equal(nextStep({...pending,step:"等待补充全文"}).tab,"discovery");
  assert.equal(nextStep({...pending,step:"请选择原句"}).tab,"reader");
  assert.equal(nextStep({...pending,result:{acquisition:"METADATA_ONLY"}}).tab,"discovery");
  assert.equal(nextStep({...pending,type:"verify_scope",step:"请重新确认范围"}).tab,"tasks");
  assert.equal(nextStep({...pending,type:"verify_scope",status:"PARTIAL",result:{decisions:[{}]}}).tab,"analysis");
  assert.equal(nextStep({draftId:"d"}).tab,"writing");
  assert.equal(nextStep({...pending,status:"FAILED"}).tab,"tasks");
  assert.deepEqual(recentItems([{id:"a",updatedAt:"2026-01-01"},{id:"b",updatedAt:"2026-02-01"}],1).map(x=>x.id),["b"]);
});

const base={id:"a",title:"Table 4",type:"review",createdAt:"2026-04-01T10:00:00",revision:1,content:"original"};
const current={...base,revision:2,content:"edit",updatedAt:"2026-04-02T19:23:59"};
const tasks=[{id:"r",type:"review",result:{id:"a",type:"review",revision:1}},
  {id:"r2",type:"run",result:{artifacts:[{id:"a"}]}},
  {id:"r3",type:"verify_scope",status:"SUCCEEDED",input:{topic:"Claim"}}];

test("history groups revisions, derives task links, includes drafts and runs, and combines four filters", () => {
  const rows=historyRows([base,current],tasks,[{draftId:"d",title:"draft",draftRev:2,runId:"r"}]);
  assert.equal(rows.length,3);
  const match=filterHistory(rows,{query:" table ",type:"review",from:"2026-04-02",to:"2026-04-02",task:"r"});
  assert.equal(match.length,1);
  assert.equal(match[0].item.content,"edit");
  assert.deepEqual(match[0].tasks,["r","r2"]);
  assert.equal(filterHistory(rows,{task:"r"}).length,2);
  assert.equal(filterHistory(rows,{to:"2026-03-01"}).length,0);
  assert.equal(filterHistory(rows,{from:"2026-04-03",to:"2026-04-02"}).length,0);
  assert.equal(filterHistory(rows,{type:"verify_scope"})[0].item.id,"r3");
  assert.deepEqual(mergeRevisions(match[0],[base,{...base,id:"another"},current]).map(x=>x.revision),[2,1]);
});

test("incomplete or historic results cannot carry verified markers into a new context", () => {
  const raw={...current,scopeId:"s",verificationStatus:"VERIFIED",adoptable:true,
    data:{adoptable:true,verificationStatus:"VERIFIED"},evidence:[{paperId:"p",page:3}]};
  assert.equal(historyView(raw).incomplete,false);
  for(const a of [{...raw,scopeId:""},{...raw,evidence:[]},{...raw,evidence:[{page:0}]},{...raw,evidence:[{paperId:"p",page:3},{paperId:"q"}]}]){
    const view=historyView(a);
    assert.equal(view.incomplete,true);
    assert.equal(view.readOnly,true);
    assert.equal(view.adoptable,false);
    assert.equal(view.data.verificationStatus,"REVIEW_REQUIRED");
    assert.equal(view.verificationStatus,"REVIEW_REQUIRED");
    assert.equal(view.content,"edit");
  }
  assert.equal(raw.data.adoptable,true);
  assert.equal(historyView({...raw,type:"chart",evidence:[],data:{source:{versionId:"p",parseRevision:3,page:6}}}).incomplete,false);
});
