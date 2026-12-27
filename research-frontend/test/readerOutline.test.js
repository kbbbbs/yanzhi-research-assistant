import test from "node:test";
import assert from "node:assert/strict";
import { readerOutline } from "../src/readerOutline.js";

const pair = [
  {id:"n",page:3,type:"paragraph",text:"3.2.1",bbox:[.17,.4,.21,.41]},
  {id:"title",page:3,type:"paragraph",text:"Scaled Dot-Product Attention",bbox:[.23,.4,.65,.41]},
];
test("recover split headings at the original title block without rewriting evidence",()=>{
  const sections = [{id:"abstract",title:"Abstract",page:1},{id:"refs",title:"References",page:12}];
  const before=JSON.stringify(pair);
  const outline=readerOutline(sections,pair);
  assert.deepEqual(outline.map(s=>s.title),["Abstract","3.2.1 Scaled Dot-Product Attention","References"]);
  assert.equal(outline[1].level,3);
  assert.equal(outline[1].blockId,"title");
  assert.equal(outline[1].page,3);
  assert.equal(JSON.stringify(pair),before);
  assert.equal(readerOutline(outline,pair).length,3);
  const pageTop = [{...pair[0],type:"header",text:"7"},{...pair[1],text:"Conclusion"}];
  assert.equal(readerOutline([],pageTop)[0]?.title,"7 Conclusion");
});

test("reject unrelated pages, columns, table cells, numbers, and source stamps",()=>{
  for(const change of [{page:4},{bbox:[.23,.43,.52,.45]},{bbox:[.55,.4,.93,.41]},{type:"table"},{text:"4.06"}])
    assert.deepEqual(readerOutline([], [pair[0],{...pair[1],...change}]),[]);
  const entries=["1. Methods","2014 English-French data","3.5 days.","1.4 · 1020","arXiv:1706.03762v7  [cs.CL]","p2","概述"];
  const sections=entries.map((title,i)=>({title,id:String(i),levelBasis:i===5?"SOURCE_FONT_SIZE":"SOURCE_NUMBERING"}));
  assert.deepEqual(readerOutline(sections,[]).map(s=>s.title),["1. Methods","概述"]);
  assert.deepEqual(readerOutline([{title:"2026 Results",levelBasis:"MARKDOWN_ATX"}],[]).map(s=>s.title),["2026 Results"]);
});
