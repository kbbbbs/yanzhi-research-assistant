import test from "node:test";
import assert from "node:assert/strict";
import { readQuestionEvents, followQuestion } from "../src/questionSession.js";

function feed(...pieces) {
  return new ReadableStream({start(s){for (const p of pieces)s.enqueue(new TextEncoder().encode(p));s.close();}});
}
test("a partial model frame is replayed and a progress frame never becomes an answer", async () => {
  const rows=[];
  await readQuestionEvents(feed(': waiting\n\nid: 1\nevent: answer\ndata: {"runId":"r","seq":1,','"text":"正文"}\r\n\r\nid: 2\nevent: answer\ndata: {"runId":"r","seq":2}'),"r",true,row=>rows.push(row));
  assert.deepEqual(rows.map(x=>x.text),["正文"]);
  await assert.rejects(readQuestionEvents(feed('id: 2\nevent: task\ndata: {"runId":"r","seq":2}\n\n'),"r",true,()=>{}));
  await assert.rejects(readQuestionEvents(feed('id: 3\nevent: answer\ndata: {"runId":"r","seq":2}\n\n'),"r",true,()=>{}));
  await assert.rejects(readQuestionEvents(feed('event: task\ndata: {"id":"another"}\n\n'),"r",false,()=>{}));
});

test("progress switches to a single three-second fallback, recovers and stops at terminal", async () => {
  const timers=[], rows=[];
  let calls=0,polls=0;
  const stop=followQuestion("r",{
    async connect(receive) {
      if(++calls===1)throw new Error("disconnected");
      receive({id:"r",revision:1,status:"RUNNING"});
      receive({id:"r",revision:3,status:"SUCCEEDED"});
      receive({id:"r",revision:4,status:"RUNNING"});
    },
    async load(){polls++;return {id:"r",revision:2,status:"RUNNING"};},
    update(row){rows.push(row.status);},
    schedule(fn,ms){assert.equal(ms,3000);timers.push(fn);},
  });
  await new Promise(fn=>setTimeout(fn,0));
  assert.equal(timers.length,1);
  await timers.shift()();
  await new Promise(fn=>setTimeout(fn,0));
  assert.deepEqual(rows,["RUNNING","SUCCEEDED"]);
  assert.equal(polls,1);assert.equal(calls,2);assert.equal(timers.length,0);
  stop();
});

test("project switch invalidates delayed poll and prevents a second subscription", async () => {
  let later, release, changed=0;
  const stop=followQuestion("r",{
    async connect(){throw new Error("disconnected");},
    load(){return new Promise(ok=>{release=ok;});},update(){changed++;},
    schedule(fn){later=fn;},
  });
  await new Promise(fn=>setTimeout(fn,0));
  const done=later(); stop();
  release({id:"r",status:"SUCCEEDED"});
  await done;assert.equal(changed,0);
});
