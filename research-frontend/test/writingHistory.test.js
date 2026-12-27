import { test } from "node:test";
import assert from "node:assert/strict";
import {
  copyRequest,
  localReferences,
  reviewRequest,
  reviewProposal,
  editPayload,
  reconcile,
  canEditHistory,
} from "../src/verifiedWriting.js";
const line = {
  lineId: "a",
  lineRev: 2,
  text: "A",
  kind: "BODY",
  evidenceIds: ["e1", "e3"],
  status: "VERIFIED",
};
const caption = {
  lineId: "c",
  lineRev: 3,
  text: "C",
  kind: "CAPTION",
  evidenceIds: ["e2"],
  status: "VERIFIED",
};
const second = {
  lineId: "b",
  lineRev: 1,
  text: "B",
  kind: "BODY",
  evidenceIds: ["e4"],
  status: "VERIFIED",
};
const first = {
  workId: "wA",
  title: "Study A",
  locations: [
    { versionId: "v1", evidenceId: "e1" },
    { versionId: "v7", evidenceId: "e4" },
  ],
};
const other = {
  workId: "wC",
  title: "Study C",
  locations: [
    { versionId: "v2", evidenceId: "e2" },
    { versionId: "v2", evidenceId: "e3" },
  ],
};
const draft = {
  draftId: "d",
  draftRev: 3,
  title: "历史稿",
  scopeId: "B",
  lines: [line, caption, second],
  references: [first, other],
  referenceIds: ["wA", "wC"],
};
const run = { scopeId: "B", scopeValid: true, status: "SUCCEEDED" };

test("explicit history copies pin the viewed revision without re-posting approvals", () => {
  assert.deepEqual(copyRequest(draft, " 恢复稿 "), {
    draftRev: 3,
    title: "恢复稿",
  });
  assert.deepEqual(copyRequest(draft, "C 稿", undefined, "C"), {
    draftRev: 3,
    title: "C 稿",
    scopeId: "C",
  });
  assert.throws(() => copyRequest(draft, "   "));
  assert.throws(() => copyRequest({ ...draft, draftRev: 0 }, "旧稿"));
  assert.throws(() => copyRequest(draft, "草稿", [{ text: " " }]));
});
test("a stale recovery buffer copies its own revision and strips evidence and status", () => {
  const recovered = {
    draftRev: 2,
    rows: [
      { ...caption, text: "2.90" },
      { text: "新句", localId: "p", status: "VERIFIED" },
    ],
  };
  assert.deepEqual(copyRequest(draft, "冲突副本", recovered), {
    title: "冲突副本",
    draftRev: 2,
    lines: [
      { lineId: "c", lineRev: 3, kind: "CAPTION", text: "2.90" },
      { text: "新句" },
    ],
  });
  assert.throws(() =>
    copyRequest(draft, "冲突副本", { draftRev: 0, rows: [] }),
  );
  assert.throws(() =>
    copyRequest(draft, "冲突副本", { draftRev: 4, rows: [] }),
  );
});
test("caption-only reference remains; last use removes that work and stale version locators", () => {
  assert.deepEqual(
    localReferences(draft, [caption, second]).map((r) => r.workId),
    ["wC", "wA"],
  );
  assert.deepEqual(localReferences(draft, [caption, second])[1].locations, [
    first.locations[1],
  ]);
  assert.deepEqual(localReferences(draft, [caption]), [
    { ...other, locations: [other.locations[0]] },
  ]);
  assert.deepEqual(
    localReferences(draft, [{ ...caption, text: "Edited" }]),
    [],
  );
  assert.deepEqual(
    localReferences(draft, [
      { text: "fake", status: "VERIFIED", evidenceIds: ["e1"] },
    ]),
    [],
  );
  assert.deepEqual(
    localReferences(draft, [{ ...second, evidenceIds: ["e3"] }])[0].locations,
    [first.locations[1]],
  );
  assert.deepEqual(
    localReferences(draft, [line, caption, second]).map(
      (r) => r.locations.length,
    ),
    [2, 2],
  );
});
test("save preserves later caption toggle without restoring a stale text edit", () => {
  const baseline = { ...line, localId: "x" };
  const ack = { ...draft, draftRev: 4, lines: [{ ...line, lineRev: 3 }] };
  const [latest] = reconcile(
    [baseline],
    [{ ...baseline, kind: "CAPTION", text: "new" }],
    ack,
  );
  assert.equal(latest.kind, "CAPTION");
  assert.deepEqual(editPayload(ack, [latest]), {
    draftRev: 4,
    lines: [{ lineId: "a", lineRev: 3, text: "new", kind: "CAPTION" }],
  });
  assert.throws(() => editPayload(ack, [{ ...latest, kind: "forged" }]));
});
test("history, invalid scopes, and imported read-only runs cannot edit", () => {
  assert.equal(canEditHistory(run, false), true);
  assert.equal(canEditHistory(run, true), false);
  assert.equal(canEditHistory({ ...run, readOnly: true }, false), false);
  assert.equal(canEditHistory({ ...run, scopeValid: false }, false), false);
});
const fields = { idea: "图像实验", abstract: "", body: "已有手改" };
const plan = {
  mode: "REVIEW_PLAN",
  scopeId: "B",
  outlineId: "O",
  status: "UNVERIFIED",
  externalCalls: 0,
  components: [{ component: 1, papers: [{ nodeId: "p", versionId: "v" }] }],
};
test("review approval pins outline and scope, never transmits existing draft text", () => {
  assert.deepEqual(reviewRequest(run, fields), {
    mode: "REVIEW_PLAN",
    scopeId: "B",
    confirmed: true,
    idea: "图像实验",
  });
  const request = reviewRequest(run, fields, plan);
  assert.deepEqual(request, {
    mode: "REVIEW",
    scopeId: "B",
    confirmed: true,
    idea: "图像实验",
    outlineId: "O",
  });
  assert.throws(() => reviewRequest({ ...run, readOnly: true }, fields));
  assert.throws(() => reviewRequest({ ...run, scopeId: "X" }, fields, plan));
  assert.throws(() => reviewRequest(run, fields, { ...plan, mode: "REVIEW" }));
});
test("review responses cannot substitute another outline, request remote work or claim approval", () => {
  const request = reviewRequest(run, fields);
  assert.equal(reviewProposal(plan, request), plan);
  for (const patch of [
    { status: "VERIFIED" },
    { scopeId: "elsewhere" },
    { body: "提前写入" },
    { components: [] },
    { externalCalls: 1 },
    { outlineId: "" },
  ])
    assert.throws(() => reviewProposal({ ...plan, ...patch }, request));
  const body = { ...plan, mode: "REVIEW", body: "受控综述" };
  const approved = reviewRequest(run, fields, plan);
  assert.equal(reviewProposal(body, approved), body);
  assert.throws(() => reviewProposal({ ...body, outlineId: "Y" }, approved));
  assert.throws(() => reviewProposal({ ...body, body: "  " }, approved));
});
