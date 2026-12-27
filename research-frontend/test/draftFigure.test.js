import test from "node:test";
import assert from "node:assert/strict";
import { resolveObjectURL } from "node:buffer";
import { setImmediate } from "node:timers/promises";
import * as writing from "../src/verifiedWriting.js";

const figure = {
  chartId: "chart-1",
  chartRev: 3,
  imageFileRef: "png-3",
  dataSha256: "input-hash",
  figureSha256: "image-hash",
  spec: { kind: "line" },
  source: {
    versionId: "paper-a",
    parseRevision: 1,
    page: 6,
    tableNumber: "4",
    unit: "bits/dim",
  },
};
const caption = {
  lineId: "line-a",
  lineRev: 2,
  kind: "CAPTION",
  text: "原表重绘，末点 2.99",
  status: "VERIFIED",
  evidenceIds: ["e"],
  figure,
};
const draft = {
  draftId: "draft",
  draftRev: 7,
  scopeId: "scope",
  lines: [caption],
};

test("a bound caption is editable, loses approval immediately, and never submits the figure or proof", () => {
  const edited = { ...caption, text: "末点 2.90" };
  assert.equal(writing.actualStatus(edited, draft), "INVALIDATED");
  const allowed = {
    lineId: "line-a",
    lineRev: 2,
    kind: "CAPTION",
    text: edited.text,
  };
  assert.deepEqual(writing.editPayload(draft, [edited]), {
    draftRev: 7,
    lines: [allowed],
  });
  assert.deepEqual(
    writing.copyRequest(draft, "副本", { draftRev: 7, rows: [edited] }),
    {
      title: "副本",
      draftRev: 7,
      lines: [allowed],
    },
  );
  assert.throws(
    () => writing.editPayload(draft, [{ ...allowed, kind: "BODY" }]),
    /图注/,
  );
  assert.deepEqual(writing.editPayload(draft, []).lines, []);
});

test("a sentence decision cannot replace the provenance of a bound figure", () => {
  const run = {
    runId: "run",
    artifactRev: 1,
    scopeId: "scope",
    scopeValid: true,
    status: "SUCCEEDED",
  };
  const decision = {
    claimId: "c",
    claimRev: 1,
    decisionRev: 1,
    verdict: "SUPPORTED",
    stage: "FINAL",
    adoptable: true,
    sentenceId: "s",
    sentence: caption.text,
    sentenceRev: 1,
    evidenceIds: ["e"],
  };
  const line = { ...caption, status: "INVALIDATED" };
  assert.throws(
    () =>
      writing.recheckPayload(
        run,
        { ...draft, lines: [line] },
        decision,
        line.lineId,
      ),
    /图注/,
  );
  const ordinary = { ...line };
  delete ordinary.figure;
  assert.equal(
    writing.recheckPayload(
      run,
      { ...draft, lines: [ordinary] },
      decision,
      line.lineId,
    ).selected[0].replaceLineId,
    line.lineId,
  );
});

test("recovered edits take bound images and types only from the active draft revision", () => {
  const other = { ...figure, chartRev: 8, imageFileRef: "png-8" };
  const local = [
    {
      ...caption,
      localId: "local-a",
      kind: "BODY",
      text: "手改",
      figure: other,
    },
    {
      localId: "local-b",
      text: "普通新增图注",
      kind: "CAPTION",
      figure: other,
    },
  ];
  const restored = writing.restoreWritingRows(draft, local);
  assert.equal(restored[0].figure, figure);
  assert.equal(restored[0].kind, "CAPTION");
  assert.equal(restored[0].text, "手改");
  assert.equal(restored[0].localId, "local-a");
  assert.equal(restored[1].figure, undefined);
  assert.equal(restored[1].kind, "CAPTION");
  assert.equal(writing.actualStatus(restored[0], draft), "INVALIDATED");
  assert.equal(local[0].figure, other);
  assert.equal(caption.text, "原表重绘，末点 2.99");
});

test("an earlier save cannot replace a newer caption edit or the server copy of its figure", () => {
  const sent = { ...caption, localId: "editor" };
  const current = {
    ...sent,
    text: "后一次编辑",
    figure: { ...figure, chartRev: 100 },
    kind: "BODY",
  };
  const [next] = writing.reconcile([sent], [current], draft);
  assert.equal(next.text, current.text);
  assert.equal(next.kind, "CAPTION");
  assert.equal(next.figure, figure);
  assert.equal(writing.actualStatus(next, draft), "INVALIDATED");
});

test("late image requests cannot replace a switched project or revision, and URLs are revoked", async () => {
  let release;
  const stale = new Promise((resolve) => {
    release = resolve;
  });
  const blob = new Blob(["fixture"], { type: "image/png" });
  const shown = [];
  const disposeFirst = writing.mountDraftImage(
    "old",
    "png-1",
    () => stale,
    (url) => shown.push(url),
  );
  disposeFirst();
  let path;
  const disposeSecond = writing.mountDraftImage(
    "new project",
    "png-3",
    async (name) => {
      path = name;
      return blob;
    },
    (url) => shown.push(url),
  );
  await setImmediate();
  release(blob);
  await setImmediate();
  assert.equal(path, "/projects/new%20project/files/png-3");
  assert.equal(shown.length, 1);
  assert.equal(resolveObjectURL(shown[0]).type, "image/png");
  disposeSecond();
  assert.equal(resolveObjectURL(shown[0]), undefined);
});

test("failed image authorization or a non-image response leaves no fallback to an unrelated picture", async () => {
  for (const load of [
    async () => {
      throw new Error("internal access detail");
    },
    async () => new Blob(["{}"], { type: "application/json" }),
  ]) {
    const results = [];
    const dispose = writing.mountDraftImage("project", "image", load, (url) =>
      results.push(url),
    );
    await setImmediate();
    assert.deepEqual(results, [""]);
    dispose();
  }
});
