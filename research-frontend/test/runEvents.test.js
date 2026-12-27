import test from "node:test";
import assert from "node:assert/strict";
import {
  followRun, readRunEvents, runAction, safeLabel, latestDecisions, pageGaps,
} from "../src/runEvents.js";

function event(seq, type = "STEP", status = "RUNNING") {
  return { runId: "run-1", attempt: 1, seq, type, payload: { status } };
}
function running(extra = {}) {
  return { runId: "run-1", attempt: 1, status: "RUNNING", lastSeq: 1, events: [event(1)], ...extra };
}
const flush = () => new Promise(resolve => setImmediate(resolve));

test("SSE handles a split UTF-8 character and CRLF, heartbeat comments and mismatched ids", async () => {
  const e = { ...event(2), payload: { detail: "核对原文" } };
  function stream(id) {
    const data = new TextEncoder().encode(": ping\r\n\r\nid: " + id + "\r\nevent: STEP\r\ndata: " + JSON.stringify(e) + "\r\n\r\n");
    return new ReadableStream({
      start(c) {
        for (const b of data) c.enqueue(Uint8Array.of(b));
        c.close();
      },
    });
  }
  const seen = [];
  await readRunEvents(stream(2), row => seen.push(row));
  assert.deepEqual(seen, [e]);
  await assert.rejects(readRunEvents(stream(4), () => {}));
});

test("a gap triggers a fresh snapshot, replay ignores duplicates, END loads the final result once", async () => {
  let opens = 0, loads = 0;
  const frames = [];
  const stop = followRun({
    runId: "run-1",
    load: async () => (++loads === 1 ? running() : loads === 2
      ? running({ lastSeq: 3, events: [event(1), event(2), event(3)] })
      : running({ lastSeq: 4, status: "SUCCEEDED", result: { id: "artifact" },
          events: [event(1), event(2), event(3), event(4, "END", "SUCCEEDED")] })),
    connect: async (last, signal, emit) => {
      ++opens;
      if (last === 1) {
        emit(event(1));
        emit(event(2));
        emit(event(4));
      } else {
        assert.equal(last, 3);
        emit(event(3));
        emit(event(4, "END", "SUCCEEDED"));
      }
    },
    changed: r => frames.push(r),
  });
  await flush();
  stop();
  assert.equal(opens, 2);
  assert.equal(loads, 3);
  assert.equal(frames.at(-1).result.id, "artifact");
  assert.ok(frames.every(r => r.events.every((e, i) => e.seq === i + 1)));
});

test("on disconnection there is a single three-second poll, then a single live channel and no old project updates", async () => {
  const waits = [], frames = [];
  let attempts = 0, streamSignal, late;
  const stop = followRun({
    runId: "run-1",
    load: async () => running(),
    connect: async (last, signal, emit) => {
      if (++attempts === 1) throw new Error("offline");
      streamSignal = signal;
      late = emit;
      await new Promise(resolve => signal.addEventListener("abort", resolve));
    },
    changed: r => frames.push(r),
    schedule: (fn, ms) => waits.push({ fn, ms }),
  });
  await flush();
  assert.equal(waits.length, 1);
  assert.equal(waits[0].ms, 3000);
  waits.shift().fn();
  await flush();
  assert.equal(attempts, 2);
  assert.equal(waits.length, 0);
  const count = frames.length;
  stop();
  assert.ok(streamSignal.aborted);
  late(event(2));
  await flush();
  assert.equal(frames.length, count);
  assert.equal(waits.length, 0);
});

test("a terminal snapshot never subscribes, and switching during a pending read drops the old reply", async () => {
  let reply, calls = 0;
  const watch = {
    runId: "run-1", load: () => new Promise(resolve => { reply = resolve; }),
    changed: () => calls++, connect: () => calls++,
  };
  const stop = followRun(watch);
  await flush();
  stop();
  reply(running());
  await flush();
  assert.equal(calls, 0);
  const close = followRun({ ...watch, load: async () => running({ status: "CANCELLED" }) });
  await flush();
  close();
  assert.equal(calls, 1);
});

test("waiting confirmation is scoped to the pending item and retries use the same key only on identical input", () => {
  const keys = new Map();
  const task = running({ status: "WAITING_INPUT", pendingId: "p", actions: ["CONFIRM", "CANCEL"], deadline: new Date(3000).toISOString() });
  const first = runAction("resume", task, keys, 2000);
  assert.deepEqual(first.body, { attempt: 1, pendingId: "p", confirmed: true });
  assert.equal(first.headers["Idempotency-Key"], runAction("resume", task, keys, 2000).headers["Idempotency-Key"]);
  assert.throws(() => runAction("resume", task, keys, 3000));
  assert.throws(() => runAction("resume", { ...task, actions: ["REPLAN", "CANCEL"] }, keys, 2000));
  assert.throws(() => runAction("resume", { ...task, actions: undefined }, keys, 2000));
  assert.throws(() => runAction("resume", { ...task, readOnly: true }, keys, 2000));
  assert.throws(() => runAction("retry", running({ status: "PARTIAL", scopeValid: false }), keys));
  assert.deepEqual(runAction("cancel", { ...task, readOnly: true }, keys, 2000).body, { attempt: 1 });
  assert.throws(() => runAction("retry", running({ status: "FAILED", retryable: false }), keys));
  assert.throws(() => runAction("retry", running({ status: "SUCCEEDED" }), keys));
  const next = runAction("retry", running({ status: "CANCELLED", attempt: 2 }), keys);
  assert.notEqual(first.headers["Idempotency-Key"], next.headers["Idempotency-Key"]);
  assert.deepEqual(next.body, { attempt: 2 });
});

test("waiting for a quiet stream does not lock an already loaded confirmation", async () => {
  const links = [];
  const stop = followRun({
    runId: "run-1",
    load: async () => running({ status: "WAITING_INPUT" }),
    changed: () => {},
    connect: (_, signal) => new Promise(resolve => signal.addEventListener("abort", resolve)),
    link: value => links.push(value),
  });
  await flush();
  stop();
  assert.deepEqual(links, ["ready"]);
});

test("a finished task does not imply academic support and diagnostic values are not rendered", () => {
  const final = { claimId: "q", stage: "FINAL", verdict: "CONFLICT" };
  assert.deepEqual(latestDecisions([{ claimId: "q", stage: "INITIAL", verdict: "SUPPORTED" }, final]), [final]);
  assert.equal(safeLabel("核对来源"), "核对来源");
  for (const s of ["https://internal.invalid/private", "Bearer example", "C:\\private\\example", { token: "value" }])
    assert.equal(safeLabel(s), "");
});

test("page gaps list the affected pages, distinguish unreadable text and omit parser details", () => {
  const p = [
    { versionId: "ok", missingPages: [] },
    { versionId: "scan", title: "论文", missingPages: [
      { page: 12, reason: "PAGE_FAILED" }, { page: 15, reason: "BLANK" },
      { page: 17, reason: "NEEDS_REVIEW" }, { page: 19, reason: "internal diagnostic" },
    ] },
  ];
  assert.deepEqual(pageGaps(p), [{ versionId: "scan", title: "论文",
    message: "第 12 页识别失败、第 15 页空白、第 17 页待复核、第 19 页状态未知" }]);
});
test("T14 abandon requires the current plan, action, attempt and deadline", () => {
  const run = { runId:"r", goal:"VERIFY", status:"WAITING_INPUT", scopeValid:false, actions:["ABANDON_SUPPLEMENT","CANCEL"],
    attempt:1, planRev:2, pendingId:"p", deadline:new Date(3000).toISOString() };
  const keys=new Map();
  const request=runAction("abandon",run,keys,2000);
  assert.deepEqual(request.body,{attempt:1,planRev:2,pendingId:"p",confirmed:true,decision:"ABANDON_SUPPLEMENT"});
  assert.throws(()=>runAction("resume",run,keys,2000));
  assert.throws(()=>runAction("abandon",run,keys,3000));
  assert.throws(()=>runAction("abandon",{...run,actions:["REVIEW"]},keys,2000));
  assert.throws(()=>runAction("abandon",{...run,readOnly:true},keys,2000));
});
