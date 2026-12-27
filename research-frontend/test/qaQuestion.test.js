import { test } from "node:test";
import assert from "node:assert/strict";
import { resolveLocation } from "../src/researchHandoff.js";
import {
  newPreview,
  applyEvent,
  followPreview,
  answerView,
  previewRequest,
  safeSelection,
  questionIssue,
  retryKey,
  comparisonView,
  originalChoices,
  samePreview,
  canSave,
} from "../src/qa/question.js";

const taskId = "task-v2";
const anchor = { versionId: "v1", parseRev: 5, blockId: "b2", page: 2, start: 3, end: 6 };
const quote = "🗺原句";
const check = {
  claimIndex: 1,
  attempt: 1,
  paperId: "v1",
  citation: 1,
  text: "模型概括",
  accepted: true,
  adoptable: true,
  code: "ACCEPTED",
  quote,
  anchor,
};
const rejected = {
  ...check,
  claimIndex: 2,
  accepted: false,
  code: "NUMBER_UNSUPPORTED",
  message: "数值不符",
};
const answer = {
  status: "ANSWERED",
  claimChecks: [check, rejected],
  citations: [
    { paperId: "v1", parseRevision: 5, page: 2, title: "旧版", blockId: "b2", text: "见图 🗺原句" },
  ],
  hitPaperIds: ["v1", "v2"],
  supportedPaperIds: ["v1"],
  failedPaperIds: ["v3"],
};
const task = { id: taskId, type: "ask", revision: 7, status: "SUCCEEDED", result: answer };
const delta = (seq, text, extra = {}) => ({ runId: taskId, seq, type: "DELTA", text, ...extra });

test("a retry may begin with a new RESET after the discarded attempt, never accept a stale reset", () => {
  const reset = delta(8, "", { type: "RESET" });
  const start = applyEvent(newPreview(taskId), reset);
  assert.equal(start.seq, 8);
  const current = applyEvent(start, delta(9, "重试结果"));
  assert.equal(current.text, "重试结果");
  assert.equal(applyEvent(current, reset), current);
  assert.equal(applyEvent(current, delta(11, "断档")), current);
});

test("D12 accepts only contiguous model events and keeps the first meaningful latency", () => {
  let view = newPreview(taskId);
  for (const event of [
    delta(1, "污染", { runId: "another" }),
    delta(1, "进度", { type: "STEP" }),
    delta(2, "gap"),
  ])
    assert.equal(applyEvent(view, event), view);
  view = applyEvent(view, delta(1, "  ", { elapsedMs: 22 }));
  assert.equal(view.firstMs, null);
  view = applyEvent(view, delta(2, "文", { elapsedMs: 26 }));
  for (const event of [
    delta(2, "文"),
    delta(1, "  "),
    delta(3, "献", { elapsedMs: 50 }),
    delta(3, "献"),
  ])
    view = applyEvent(view, event);
  assert.equal(view.text.trim(), "文献");
  assert.equal(view.seq, 3);
  assert.equal(view.firstMs, 26);
  view = applyEvent(view, delta(4, "", { type: "RESET", attempt: 2 }));
  assert.equal(view.text, "");
  assert.equal(view.attempt, 2);
  view = applyEvent(view, delta(5, "改用等待完整响应", { type: "FALLBACK" }));
  assert.equal(view.fallback, "改用等待完整响应");
  assert.equal(view.text, "");
  view = applyEvent(view, delta(6, "", { type: "DONE" }));
  assert.equal(view.done, true);
  assert.equal(applyEvent(view, delta(7, "迟到")), view);
});

test("T12 expired answer or sequence gap clears the preview and resumes from the authoritative snapshot", async () => {
  for (const mode of ["expired","gap","attempt"]) {
    const requests=[], jobs=[];
    let state, reads=0;
    const stop=followPreview({
      taskId, changed: s=>state=s, schedule: fn=>jobs.push(fn),
      snapshot: async (id, signal)=>{
        assert.equal(id, taskId);
        assert.equal(signal.aborted,false);
        reads++;
        return {id,lastSeq:8,status:"RUNNING"};
      },
      subscribe: async (id, seq, emit)=>{
        requests.push(seq);
        if(seq===0){
          emit(delta(1,"不可截取的半句",{attempt:1}));
          if(mode==="expired")throw Object.assign(new Error("expired"),{status:409});
          emit(mode==="gap" ? delta(7,"尾句") : delta(2,"另一代",{attempt:2}));
          return;
        }
        emit(delta(9,"后半截"));
        emit(delta(10,"",{type:"DONE"}));
      },
    });
    await new Promise(resolve=>setImmediate(resolve));
    assert.equal(state.text,"");
    assert.equal(state.seq,8);
    assert.equal(reads,1);
    assert.equal(jobs.length,1);
    await jobs.shift()();
    assert.deepEqual(requests,[0,8]);
    assert.equal(state.text,"");
    assert.equal(state.done,true);
    stop();
  }
});

test("D12 retries only once after disconnect or gap; late responses from retired streams cannot append", async () => {
  const calls = [],
    jobs = [];
  let state;
  const stop = followPreview({
    taskId,
    schedule: (fn, ms) => {
      jobs.push([fn, ms]);
      return jobs.length;
    },
    changed: (next) => (state = next),
    subscribe: async (id, seq, accept, signal) => {
      calls.push({ id, seq, accept, signal });
      if (calls.length === 1) {
        accept(delta(1, "A"));
        throw Error("disconnect");
      }
      if (calls.length === 2) {
        accept(delta(1, "A"));
        accept(delta(3, "C"));
        accept(delta(2, "BAD"));
        return;
      }
      accept(delta(2, "B"));
      accept(delta(3, "C"));
      accept(delta(4, "", { type: "DONE" }));
    },
  });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(jobs.length, 1);
  assert.equal(jobs[0][1], 3000);
  calls[0].accept(delta(2, "stale"));
  await jobs.shift()[0]();
  assert.equal(state.text, "A");
  assert.equal(jobs.length, 1);
  await jobs.shift()[0]();
  assert.equal(state.text, "ABC");
  assert.deepEqual(
    calls.map((c) => c.seq),
    [0, 1, 1],
  );
  assert.equal(jobs.length, 0);
  stop();
  calls[2].accept(delta(5, "D"));
  assert.equal(state.text, "ABC");
});

test("D12 project change stops the stream and authentication failures do not loop", async () => {
  const jobs = [];
  let old, newState;
  const stop = followPreview({
    taskId,
    subscribe: async (id, seq, accept, signal) => {
      old = { accept, signal };
      await new Promise((resolve) => signal.addEventListener("abort", resolve));
    },
    schedule: (fn) => jobs.push(fn),
    changed: (next) => (newState = next),
  });
  stop();
  old.accept(delta(1, "stale"));
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(old.signal.aborted, true);
  assert.ok(!newState?.text);
  followPreview({
    taskId,
    subscribe: async () => {
      throw Object.assign(Error("auth"), { status: 401 });
    },
    schedule: (fn) => jobs.push(fn),
    changed: (next) => (newState = next),
  });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(newState.link, "unavailable");
  assert.equal(jobs.length, 0);
});

test("P07 exposes precise original source and separate retrieval, support and failure coverage", () => {
  const view = answerView(task);
  assert.equal(view.claims.length, 1);
  assert.equal(view.failures[0].message, "数值不符");
  assert.deepEqual(
    view.coverage.map((c) => c.ids),
    [["v1", "v2"], ["v1"], ["v3"]],
  );
  const row = view.claims[0];
  assert.equal(row.writable, true);
  assert.equal(row.source.quote, quote);
  assert.notEqual(row.source.quote, row.text);
  assert.deepEqual(row.source.anchor, anchor);
  assert.equal(row.source.parseRevision, 5);
  assert.equal(row.source.paperId, "v1");
});

test("Generation states, cancellation, unverified and mismatched revisions stay read-only", () => {
  for (const status of ["RUNNING", "QUEUED", "CANCELLED", "FAILED"]) {
    assert.equal(answerView({ ...task, status }).claims.length, 0);
    assert.throws(() =>
      previewRequest({ ...task, status }, ["1:1"], { draftId: "NEW", draftRev: 0 }),
    );
  }
  for (const patch of [
    { anchor: null },
    { anchor: { ...anchor, versionId: "v2" } },
    { anchor: { ...anchor, end: 7 } },
    { anchor: { ...anchor, parseRev: 6 } },
    { adoptable: false },
    { adoptable: undefined },
  ]) {
    const item = { ...task, result: { ...answer, claimChecks: [{ ...check, ...patch }] } };
    assert.equal(answerView(item).claims[0].writable, false);
  }
  assert.equal(
    answerView({ ...task, result: { ...answer, status: "NO_EVIDENCE" } }).claims[0].writable,
    false,
  );
});

test("Only selected facts carry their task and draft revisions, never client wording", () => {
  const target = { draftId: "existing", draftRev: 3 };
  assert.deepEqual(previewRequest(task, ["1:1"], target, "L"), {
    taskRev: 7,
    draftId: "existing",
    draftRev: 3,
    selected: [{ attempt: 1, claimIndex: 1 }],
    afterLineId: "L",
  });
  for (const ids of [[], ["1:2"], ["1:1", "1:1"], ["1:1", "2:1"]])
    assert.throws(() => previewRequest(task, ids, target));
  const partial = { ...task, status: "PARTIAL", result: { ...answer, status: "PARTIAL" } };
  assert.deepEqual(
    previewRequest(partial, ["1:1"], { draftId: "NEW", draftRev: 0, title: "问答草稿" }),
    {
      taskRev: 7,
      draftId: "NEW",
      draftRev: 0,
      title: "问答草稿",
      selected: [{ attempt: 1, claimIndex: 1 }],
    },
  );
  const keys = new Map();
  assert.equal(retryKey(keys, ["write", 1]), retryKey(keys, ["write", 1]));
  assert.notEqual(retryKey(keys, ["write", 1]), retryKey(keys, ["write", 2]));
});

test("One to thirty explicit documents, code-point question limit, two versions remain two comparison rows", () => {
  assert.deepEqual(safeSelection(["v1", { id: "v1" }, "v2"]), ["v1", "v2"]);
  assert.ok(questionIssue("ask", [], "题"));
  assert.ok(questionIssue("ask", ["v"], " "));
  assert.ok(!questionIssue("ask", ["v"], "💬".repeat(4000)));
  assert.ok(questionIssue("ask", ["v"], "💬".repeat(4001)));
  assert.ok(questionIssue("compare", ["v"], ""));
  assert.ok(!questionIssue("compare", ["a", "b"], ""));
  assert.ok(
    questionIssue(
      "ask",
      Array.from({ length: 31 }, (_, i) => "v" + i),
      "题",
    ),
  );
  const result = {
    type: "comparison",
    status: "INCOMPARABLE",
    workCount: 1,
    differences: ["split"],
    rows: ["v1", "v2"].map((versionId) => ({
      versionId,
      workId: "work",
      cells: { split: { value: "test", different: true, reported: true } },
    })),
  };
  const view = comparisonView(result);
  assert.equal(view.rows.length, 2);
  assert.equal(view.workCount, 1);
  assert.equal(view.rows[0].cells.length, 6);
  assert.equal(view.rows[1].cells[2].different, true);
  assert.equal(view.rows[0].cells[3].value, "未报告");
  assert.equal(view.canRank, false);
  assert.equal(comparisonView({ ...result, status: "CONFLICT", canRank: true }).canRank, false);
});

test("P07.06 sentence picker uses original Unicode positions, including a second source block", () => {
  const spans = [
    { anchor: { ...anchor, start: 5, end: 19 }, quote: "🧭图。 未来要验证可行性！" },
    { ...anchor, blockId: "b3", start: 0, end: 3, quote: "第二句" },
  ];
  spans[0].anchor.end = 5 + Array.from(spans[0].quote).length;
  const choices = originalChoices({
    paperId: "v1",
    parseRevision: 5,
    text: "可能的模型概括",
    anchors: spans,
  });
  assert.deepEqual(
    choices.map((x) => x.quote),
    ["🧭图。", "未来要验证可行性！", "第二句"],
  );
  assert.equal(choices[1].anchor.start, 9);
  assert.equal(choices[1].anchor.end, spans[0].anchor.end);
  assert.equal(choices[2].anchor.blockId, "b3");
  assert.equal(originalChoices({ paperId: "v1", quote: "模型概括" }).length, 0);
  assert.equal(originalChoices({ paperId: "v2", anchors: spans }).length, 0);
  assert.equal(originalChoices({ paperId: "v1", parseRevision: 6, anchors: spans }).length, 0);
});

test("P07.07 stale drafts cannot confirm and only unresolved questions may be saved", () => {
  const payload = previewRequest(task, ["1:1"], { draftId: "d", draftRev: 2 });
  const preview = {
    ...payload,
    taskId,
    previewId: "p",
    lines: [{ text: "句", sources: [{ quote }] }],
  };
  assert.ok(samePreview(task, payload, preview));
  assert.ok(!samePreview(task, payload, { ...preview, draftRev: 3 }));
  assert.ok(!samePreview({ ...task, status: "CANCELLED" }, payload, preview));
  assert.ok(!samePreview(task, payload, { ...preview, taskId: "foreign" }));
  assert.ok(!samePreview(task, payload, { ...preview, lines: [] }));
  assert.ok(!canSave({ ...task, result: { ...answer, claimChecks: [check] } }));
  assert.ok(canSave(task));
  assert.ok(
    canSave({ ...task, result: { ...answer, claimChecks: [{ ...check, adoptable: false }] } }),
  );
  assert.ok(canSave({ ...task, result: { status: "NO_EVIDENCE" } }));
  assert.ok(canSave({ ...task, status: "PARTIAL", result: { status: "PARTIAL" } }));
  assert.ok(!canSave({ ...task, status: "CANCELLED", result: { status: "NO_EVIDENCE" } }));
});

test("Mismatched source labels and missing pages must not enable writing", () => {
  const citation = { ...answer.citations[0], label: 1, indexVersion: "a", documentVersion: 2 };
  for (const patch of [
    { indexVersion: "b" },
    { documentVersion: 1 },
    { anchor: { ...anchor, page: undefined } },
  ]) {
    const result = { ...answer, citations: [citation], claimChecks: [{ ...check, ...patch }] };
    assert.equal(answerView({ ...task, result }).claims[0].writable, false);
  }
  assert.equal(
    answerView({ ...task, result: { ...answer, citations: [{ ...citation, label: 2 }] } }).claims[0]
      .writable,
    false,
  );
});

test("An accepted sentence only forwards its own original excerpt, while retrieval can inspect every source block", () => {
  const detail = { ...anchor, quote };
  const unrelated = { ...detail, blockId: "other", quote: "另一句" };
  const result = {
    ...answer,
    citations: [{ ...answer.citations[0], quote, anchor: detail, anchors: [unrelated, detail] }],
  };
  const view = answerView({ ...task, result });
  assert.deepEqual(
    originalChoices(view.claims[0].source).map((s) => s.quote),
    [quote],
  );
  assert.deepEqual(
    originalChoices(view.sources[0]).map((s) => s.quote),
    ["另一句", quote],
  );
});

test("a cross-block quote navigates by physical segment without creating a writable source", () => {
  const first = { ...anchor, quote };
  const last = { ...anchor, blockId: "b3", start: 0, end: 3, quote: "下一段" };
  const citation = {
    ...answer.citations[0], label: 1, text: "见图 " + quote + "\n下一段末尾",
    sourceBlockIds: ["b2", "b3"],
    anchors: [
      { ...first, start: 0, quote: "见图 " + quote },
      { ...last, end: 5, quote: "下一段末尾" },
    ],
  };
  const full = quote + "\n下一段";
  const item = {
    ...check, anchor: undefined, adoptable: false, page: 2, parseRevision: 5,
    quote: full, quoteStart: 3, quoteEnd: 3 + full.length, readingAnchors: [first, last],
  };
  const resultFor = (patch = {}, source = citation) => ({
    ...task, result: { ...answer, citations: [source], claimChecks: [{ ...item, ...patch }] },
  });
  const valid = answerView(resultFor()).claims[0];
  assert.equal(valid.source.quote, full);
  assert.equal(valid.writable, false);
  assert.equal(valid.source.anchor, null);
  assert.deepEqual(originalChoices(valid.source), []);
  assert.deepEqual(valid.source.readingParts.map(p => [p.blockId, p.quote, p.start, p.end]),
    [["b2", quote, 3, 6], ["b3", "下一段", 0, 3]]);
  const blocks = citation.anchors.map(a => ({ id: a.blockId, page: a.page, text: a.quote }));
  for (const part of valid.source.readingParts) {
    assert.deepEqual(originalChoices(part), []);
    assert.equal(resolveLocation({ id: "v1", parseRevision: 5 }, blocks, part).block.id, part.blockId);
    assert.ok(resolveLocation({ id: "v1", parseRevision: 6 }, blocks, part).error);
  }
  for (const bad of [
    { readingAnchors: [first] }, { readingAnchors: [] }, { readingAnchors: null },
    { readingAnchors: [last, first] }, { quote: quote + "插入下一段" },
    { quoteStart: 0 }, { page: 1 }, { parseRevision: 6 }, { paperId: "v2" },
    ...[{ page: 0 }, { page: 3 }, { parseRev: 6 }, { versionId: "v2" }, { blockId: "b7" },
      { documentVersion: 4 }, { indexVersion: "other" }, { paperId: "v2" },
      { start: -1 }, { start: 0.5 }, { end: 4 }, { start: 1, end: 4 },
      { quote: "假引句" }, { quote: null }].map(patch => ({ readingAnchors: [first, { ...last, ...patch }] })),
  ]) {
    const malformed = resultFor({
      ...bad, adoptable: true, anchor: { ...first, end: first.start + Array.from(full).length },
    });
    const claim = answerView(malformed).claims[0];
    assert.deepEqual(claim.source.readingParts, [], JSON.stringify(bad));
    assert.equal(claim.source.anchor, null);
    assert.equal(claim.writable, false);
    assert.deepEqual(originalChoices(claim.source), []);
    assert.throws(() => previewRequest(malformed, ["1:1"], { draftId: "d", draftRev: 2 }));
  }
  const spoof = answerView(resultFor({ adoptable: true, anchor: { ...first, end: 10 } })).claims[0];
  assert.equal(spoof.writable, false);
  assert.equal(spoof.source.anchor, null);
  for (const patch of [
    { label: 2 }, { anchors: [] }, { text: "不相符" }, { versionId: "v2" }, { parseRev: 7 },
    { sourceBlockIds: ["b3", "b2"] }, { sourceBlockIds: ["b2", "missing", "b3"] },
    { sourceBlockIds: undefined }, { text: citation.text + "多余原文" },
  ])
    assert.deepEqual(answerView(resultFor({}, { ...citation, ...patch })).claims[0].source.readingParts, []);
  const duplicate = {
    ...citation, sourceBlockIds: ["b2", "b2"], anchors: citation.anchors.map(a => ({ ...a, blockId: "b2" })),
  };
  const repeated = resultFor({ readingAnchors: [first, { ...last, blockId: "b2" }] }, duplicate);
  assert.deepEqual(answerView(repeated).claims[0].source.readingParts, []);
  const twice = {
    ...citation, text: [citation.text, citation.text].join("\n"),
    sourceBlockIds: ["b2", "b3", "b4", "b5"],
    anchors: [...citation.anchors, ...citation.anchors.map((a, i) => ({ ...a, blockId: "b" + (4 + i) }))],
  };
  assert.deepEqual(answerView(resultFor({}, twice)).claims[0].source.readingParts, []);
});

test("show the current comparison scope without turning it into a claim or stale preview", () => {
  const comparisonNote = "所引片段一致，不能据此判断完整方法相同。";
  const current = { ...task, result: { ...answer, comparisonNote } };
  assert.equal(answerView(current).comparisonNote, comparisonNote);
  assert.equal(answerView(current).claims.length, 1);
  for (const status of ["FAILED", "CANCELLED", "RUNNING"])
    assert.equal(answerView({ ...current, status }).comparisonNote, "");
  assert.equal(answerView(task).comparisonNote, "");
});

test("no preview is distinct from zero model calls", () => {
  const mode = (generationAttempts) =>
    answerView({ ...task, result: { ...answer, streamMode: "NONE", generationAttempts } }).modeLabel;
  assert.equal(mode([]), "未调用生成模型");
  assert.equal(mode([{ attempt: 1 }]), "未显示流式正文");
});

const timedOut = {
  ...task,
  status: "FAILED",
  error: "internal transport log",
  result: {
    ...answer,
    status: "FAILED",
    answer: "internal provider detail",
    hitPaperIds: ["v1", "v2", "v1"],
    supportedPaperIds: [],
    failedPaperIds: ["v3", "v3"],
    generationAttempts: [{ attempt: 1, status: "TIMED_OUT", paperIds: ["v1", "v2"] }],
    claimChecks: [{ attempt: 1, code: "GENERATION_TIMEOUT", message: "internal timeout detail" }],
  },
};

test("D12 generation timeout retains distinct retrieval and failure counts without draft actions", () => {
  const view = answerView(timedOut);
  assert.equal(view.failure?.title, "回答生成超时");
  assert.match(view.failure.message, /重试/);
  assert.doesNotMatch(JSON.stringify(view), /internal|依据不足/);
  assert.deepEqual(
    view.coverage.map((row) => row.ids),
    [["v1", "v2"], [], ["v3"]],
  );
  assert.deepEqual(view.claims, []);
  assert.deepEqual(view.sources, []);
  assert.equal(canSave(timedOut), false);
  assert.throws(() => previewRequest(timedOut, ["1:1"], { draftId: "NEW", draftRev: 0 }));
});

test("D12 failed answers never render stale accepted text or server internals", () => {
  for (const [code, title] of [
    ["GENERATION_FAILED", "回答生成失败"],
    ["INVALID_JSON", "回答格式错误"],
    ["INVALID_SCHEMA", "回答格式错误"],
  ]) {
    const current = {
      ...timedOut,
      result: {
        ...answer,
        status: "FAILED",
        claimChecks: [check, { attempt: 2, code, message: "internal detail" }],
      },
    };
    const view = answerView(current);
    assert.equal(view.failure?.title, title);
    assert.doesNotMatch(JSON.stringify(view), /internal|模型概括/);
    assert.equal(view.claims.length, 0);
    assert.equal(canSave(current), false);
  }
});

test("D12 legacy failure follows the last attempt, preserving legal empty retries and partial answers", () => {
  const legacy = { ...task, result: { ...timedOut.result, status: "NO_EVIDENCE" } };
  assert.equal(canSave(legacy), false);
  assert.equal(answerView(legacy).failure?.title, "回答生成超时");
  const retry = {
    ...legacy,
    result: {
      ...legacy.result,
      generationAttempts: [
        ...legacy.result.generationAttempts,
        { attempt: 2, status: "COMPLETED" },
      ],
      claimChecks: [...legacy.result.claimChecks, { attempt: 2, code: "NO_CLAIMS" }],
    },
  };
  for (const current of [
    retry,
    { ...retry, result: { ...retry.result, claimChecks: legacy.result.claimChecks } },
  ]) {
    assert.equal(answerView(current).failure, null);
    assert.equal(canSave(current), true);
  }
  const partial = {
    ...task,
    status: "PARTIAL",
    result: {
      ...answer,
      status: "PARTIAL",
      claimChecks: [check, { attempt: 2, code: "GENERATION_TIMEOUT" }],
    },
  };
  assert.equal(answerView(partial).failure, null);
  assert.ok(answerView(partial).claims[0].writable);
  assert.equal(canSave(partial), true);
  assert.equal(answerView({ ...legacy, status: "CANCELLED" }).failure, null);
  assert.equal(canSave({ ...legacy, status: "CANCELLED" }), false);
});

test("D12 handles invalid response metadata and a budget stop before the next model attempt", () => {
  const failed = (attemptStatus, checks) => ({
    ...timedOut,
    result: {
      ...timedOut.result,
      generationAttempts: [{ attempt: 1, status: attemptStatus }],
      claimChecks: checks,
    },
  });
  assert.equal(answerView(failed("INVALID_RESPONSE", [])).failure?.title, "回答格式错误");
  const stop = failed("COMPLETED", [{ attempt: 2, code: "BUDGET_EXHAUSTED" }]);
  assert.equal(answerView(stop).failure?.title, "回答生成超时");
  const retrievalFailure = failed("FAILED", []);
  assert.equal(answerView(retrievalFailure).failure?.title, "回答生成失败");
});

test("D12 copied answer templates cannot be saved as a source gap", () => {
  const legacy = { ...task, result: { ...timedOut.result, status: "NO_EVIDENCE",
    generationAttempts: [{ attempt: 1, status: "COMPLETED" }],
    claimChecks: [
      { attempt: 1, code: "QUOTE_NOT_FOUND", text: "中文事实", submittedQuote: "支持该陈述的完整原句" },
      { attempt: 1, code: "NO_CLAIMS" },
    ] } };
  assert.equal(canSave(legacy), false);
  assert.equal(answerView(legacy).failure?.title, "回答格式错误");
  legacy.result.generationAttempts.push({ attempt: 2, status: "COMPLETED" });
  assert.equal(canSave(legacy), true);
});
