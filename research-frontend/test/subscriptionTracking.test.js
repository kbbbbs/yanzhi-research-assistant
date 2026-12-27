import test from "node:test";
import assert from "node:assert/strict";
import {
  subscriptionTopic, recommendationInputs, recommendationReasons, createRecommendationLoader,
} from "../src/subscriptionTracking.js";

test("count Unicode characters after trimming and reject an empty or excessive arXiv topic", () => {
  assert.deepEqual(subscriptionTopic(" a "), {query:"a", count:1, valid:true});
  assert.equal(subscriptionTopic("    ").valid, false);
  assert.equal(subscriptionTopic("🧪".repeat(300)).valid, true);
  assert.equal(subscriptionTopic("文".repeat(301)).valid, false);
});

test("show the full reasons list and tolerate pre-existing single reasons", () => {
  const reasons = ["订阅主题匹配「图学习」", "本项目反馈为感兴趣"];
  assert.deepEqual(recommendationReasons({reasons, reason:"旧说明"}),reasons);
  assert.deepEqual(recommendationReasons({recommendationReason:"旧说明"}),["旧说明"]);
  assert.deepEqual(recommendationReasons({}),[]);
});

test("an ordinary poll and a failed refresh do not rescore, a success or library change does", () => {
  const paper = {id:"p",revision:1};
  const item = {id:"x",query:"graph",lastSuccessAt:"2026-01-01",revision:2};
  const inputs = (s=item,p=paper) => recommendationInputs([s],[p]);
  assert.equal(inputs(),inputs({...item,revision:3,error:"retry"}));
  assert.equal(inputs(),inputs({...item},{...paper}));
  assert.notEqual(inputs(),inputs({...item,lastSuccessAt:"2026-01-02"}));
  assert.notEqual(inputs(),inputs(item,{...paper,revision:2}));
  assert.notEqual(inputs(),inputs(item,{...paper,archived:true}));
});

test("deduplicate polls, ignore stale requests on feedback, failure and A → B → A", async () => {
  const calls = [], rendered = [], errors = [];
  const loader = createRecommendationLoader(
    () => new Promise((resolve,reject) => calls.push({resolve,reject})),
    result => rendered.push(result),
    error => errors.push(error.message),
  );
  const first = loader.update("A");
  const poll = loader.update("A");
  assert.equal(calls.length,1);
  const feedback = loader.update("A",true);
  calls[1].resolve("feedback");
  await feedback;
  calls[0].resolve("late");
  await Promise.all([poll,first]);
  await loader.update("A");
  assert.equal(calls.length,2);
  assert.deepEqual(rendered,["feedback"]);
  const old = loader.update("B");
  const failed = loader.update("C");
  calls[3].reject(new Error("offline"));
  await failed;
  calls[2].resolve("late B");
  await old;
  await loader.update("C");
  assert.equal(calls.length,4);
  const priorProject = loader.update("A");
  loader.reset();
  const back = loader.update("A");
  calls[5].resolve("new project");
  calls[4].reject(new Error("stale error"));
  await Promise.all([priorProject,back]);
  assert.deepEqual(errors,["offline"]);
  assert.deepEqual(rendered,["feedback","new project"]);
});
