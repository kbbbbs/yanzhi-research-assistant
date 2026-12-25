import test from "node:test";
import assert from "node:assert/strict";
import {
  newDraft,
  candidateRows,
  insertPayload,
  editPayload,
  actualStatus,
  reconcile,
} from "../src/verifiedWriting.js";
const base = {
  lineId: "l",
  lineRev: 1,
  text: "0.1 kg",
  status: "VERIFIED",
  evidenceIds: ["e"],
};
const draft = { draftId: "d", draftRev: 4, lines: [base], scopeId: "s" };
const decision = {
  claimId: "c",
  claimRev: 3,
  decisionRev: 2,
  verdict: "SUPPORTED",
  stage: "FINAL",
  adoptable: true,
  sentenceId: "i",
  sentence: "观察",
  sentenceRev: 1,
  evidenceIds: ["e"],
};
const run = {
  runId: "r",
  artifactRev: 7,
  scopeId: "s",
  scopeValid: true,
  status: "SUCCEEDED",
};
test("new drafts count code points, reject blank names and omit empty optional fields", () => {
  const input = {
    title: "  日志  ",
    idea: "🌐".repeat(6000),
    abstract: "研".repeat(3000),
    body: " ",
  };
  assert.deepEqual(newDraft(input, "s"), {
    title: "日志",
    idea: input.idea,
    abstract: input.abstract,
    scopeId: "s",
  });
  for (const e of [
    { idea: input.idea + "1" },
    { abstract: input.abstract + "1" },
    { title: "  " },
  ])
    assert.throws(() => newDraft({ ...input, ...e }, "s"));
});
test("only an available final sentence goes into a versioned insert and never includes client text", () => {
  const records = [
    { final: decision },
    { final: { ...decision, verdict: "CONFLICT" } },
    { initial: decision },
    { final: { ...decision, adoptable: false } },
  ];
  assert.deepEqual(
    candidateRows(records, run).map((o) => o.number),
    [1],
  );
  assert.deepEqual(candidateRows(records, { ...run, scopeValid: false }), []);
  const payload = insertPayload(run, draft, [decision], "l");
  assert.deepEqual(payload, {
    draftRev: 4,
    scopeId: "s",
    runId: "r",
    artifactRev: 7,
    afterLineId: "l",
    selected: [
      {
        claimId: "c",
        claimRev: 3,
        decisionRev: 2,
        sentenceId: "i",
        sentenceRev: 1,
      },
    ],
  });
  for (const selected of [
    [],
    [decision, decision],
    [{ ...decision, stage: "INITIAL" }],
    [{ ...decision, sentence: "0.1 kg" }],
  ])
    assert.throws(() => insertPayload(run, draft, selected));
  assert.throws(() =>
    insertPayload({ ...run, scopeId: "foreign" }, draft, [decision]),
  );
});
test("editing keeps line revisions and removes local approval immediately, IDs never leak for new lines", () => {
  const changed = { ...base, text: "0.1 g" };
  assert.equal(actualStatus(changed, draft), "INVALIDATED");
  assert.equal(actualStatus({ text: "added" }, draft), "UNVERIFIED");
  assert.deepEqual(
    editPayload(draft, [changed, { text: "added", status: "VERIFIED" }]),
    {
      draftRev: 4,
      lines: [{ lineId: "l", lineRev: 1, text: "0.1 g" }, { text: "added" }],
    },
  );
  assert.throws(() => editPayload(draft, [{ text: " " }]));
});
test("save acknowledgement cannot overwrite later input, even after an unsaved line moves", () => {
  const sent = [
    { ...base, localId: "a" },
    { text: "first", localId: "x" },
  ];
  const current = [
    { text: "latest", localId: "x" },
    { ...sent[0], text: "modified" },
  ];
  const ack = {
    ...draft,
    draftRev: 5,
    lines: [
      base,
      { lineId: "m", lineRev: 1, text: "first", status: "UNVERIFIED" },
    ],
  };
  const next = reconcile(sent, current, ack);
  assert.deepEqual(editPayload(ack, next).lines, [
    { lineId: "m", lineRev: 1, text: "latest" },
    { lineId: "l", lineRev: 1, text: "modified" },
  ]);
  assert.equal(actualStatus(next[1], ack), "INVALIDATED");
});
