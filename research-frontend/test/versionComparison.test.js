import test from "node:test";
import assert from "node:assert/strict";
import { resolveLocation } from "../src/researchHandoff.js";
import {
  comparisonCandidate,
  compareVersions,
  loadComparison,
  versionDate,
} from "../src/versionComparison.js";

const paper = {
  id: "a",
  projectId: "p",
  workId: "new",
  parseRevision: 3,
  status: "READY",
  duplicateCandidates: [{ paperId: "b" }],
  pageCount: 6,
};
const previous = {
  id: "b",
  projectId: "p",
  workId: "prior",
  parseRevision: 1,
  preferred: false,
};
const preferred = { ...previous, id: "c", preferred: true };
const blocks = (text, page = 1) => [{ id: "paragraph", text, page }];
const snapshot = (row, text, page) => ({ ...row, blocks: blocks(text, page) });

test("P05.03 automatically compares the preferred member of the one matching work, never changing disposition", () => {
  const choices = [previous, preferred];
  assert.equal(comparisonCandidate(paper, choices), preferred);
  assert.equal(comparisonCandidate(paper, choices, "b"), previous);
  assert.equal(
    comparisonCandidate({ ...paper, workId: "prior" }, choices),
    preferred,
  );
  assert.equal(previous.preferred, false);
  assert.equal(preferred.preferred, true);
  assert.equal(comparisonCandidate(paper, choices, "removed"), null);
  assert.equal(
    comparisonCandidate(paper, [{ ...previous, archived: true }]),
    null,
  );
  assert.equal(comparisonCandidate({ id: "z" }, choices), null);
  assert.equal(
    comparisonCandidate(
      { ...paper, duplicateCandidates: [{ id: "b" }, { id: "d" }] },
      [...choices, { id: "d", workId: "else", preferred: true }],
    ),
    null,
  );
});

test("P05.03 dates must belong to this version and cannot be upload dates", () => {
  const issue = (date) => ({
    sourceVersion: "1706.03762v1",
    metadata: { arxivStamp: { version: "1706.03762v1", date } },
  });
  assert.equal(versionDate(issue("2017-06-12")), "2017-06-12");
  assert.equal(versionDate(issue("2024-02-31")), "日期待核");
  assert.equal(
    versionDate({ ...issue("2017-06-12"), sourceVersion: "1706.03762v7" }),
    "日期待核",
  );
  assert.equal(
    versionDate({ createdAt: "2018-01-01", metadata: { year: "2017" } }),
    "日期待核",
  );
});

test("P05.03 changed sentences retain whitespace, Unicode offsets, decimal values, revisions and pages for P06", () => {
  const a = snapshot(paper, "🌏相同。  NLL 为 3.14。后句不变。", 2);
  const b = snapshot(previous, "🌏相同。NLL 为 3.01。后句不变。", 5);
  const result = compareVersions(a, b);
  assert.equal(result.rows.length, 1);
  const { current, other } = result.rows[0];
  assert.equal(current.quote, "NLL 为 3.14。");
  assert.equal(other.quote, "NLL 为 3.01。");
  assert.equal(current.start, 6);
  assert.equal(current.page, 2);
  assert.equal(other.page, 5);
  assert.equal(resolveLocation(a, a.blocks, current).block.id, "paragraph");
  assert.equal(resolveLocation(b, b.blocks, other).block.id, "paragraph");
  assert.ok(resolveLocation(a, a.blocks, other).error);
});

test("P05.03 additions do not shift unchanged sentences or invent opposite-side passages", () => {
  const a = snapshot(paper, "First. This is a new result. Last.", 3);
  const b = snapshot(previous, "First. Last.", 4);
  const row = compareVersions(a, b).rows;
  assert.equal(row.length, 1);
  assert.equal(row[0].current.quote, "This is a new result.");
  assert.equal(row[0].other, null);
  assert.deepEqual(compareVersions(a, { ...b, blocks: a.blocks }).rows, []);
});

test("P05.03 summary is bounded and states omitted sentences, failed pages and unreliable anchors", () => {
  const a = {
    ...paper,
    failedPages: [4],
    blocks: [
      { text: "Missing block id.", page: 2 },
      { id: "blank", text: "No page." },
      ...Array.from({ length: 600 }, (_, i) => ({
        id: "x" + i,
        text: "Current sentence " + i + ".",
        page: 1,
      })),
    ],
  };
  const result = compareVersions(a, snapshot(previous, "Different passage."));
  assert.ok(result.rows.length && result.rows.length <= 12);
  assert.ok(result.omitted > 0);
  assert.ok(result.current.truncated);
  assert.deepEqual(result.current.failedPages, [4]);
  assert.equal(result.current.skipped, 2);
  assert.ok(result.rows.every((row) => row.current?.blockId?.startsWith("x")));
});

test("P05.03 empty or unlocatable versions are not reported as matching", () => {
  for (const invalid of [
    [],
    [{ text: "Incomplete" }],
    [{ id: "one", text: "Bad page.", page: 0 }],
  ]) {
    const result = compareVersions(
      { ...paper, blocks: invalid },
      snapshot(previous, "OK."),
    );
    assert.equal(result.unavailable, true);
    assert.deepEqual(result.rows, []);
  }
});

test("P05.03 a changed, archived, or different document cannot silently replace the selected version", async () => {
  const documents = [snapshot(paper, "A."), snapshot(previous, "B.")];
  const paths = [];
  const result = await loadComparison(
    async (path) => {
      paths.push(path);
      return documents[paths.length - 1];
    },
    "p",
    paper,
    previous,
  );
  assert.deepEqual(paths, ["/projects/p/papers/a", "/projects/p/papers/b"]);
  assert.equal(result.rows[0].other.paperId, "b");
  for (const diff of [
    { parseRevision: 2 },
    { id: "a" },
    { archived: true },
    { projectId: "other" },
  ]) {
    await assert.rejects(
      () =>
        loadComparison(
          async (path) =>
            path.endsWith("/a") ? documents[0] : { ...documents[1], ...diff },
          "p",
          paper,
          previous,
        ),
      /版本|修订/,
    );
  }
});

test("P05.03 a sentence split by PDF line breaks stays readable, with a precise hit in the changed block", () => {
  const doc = (edition, label) => ({
    ...edition,
    blocks: [
      { id: "start", page: 1, type: "paragraph", text: "Our model achieves" },
      {
        id: "score",
        page: 1,
        type: "paragraph",
        text: label + " BLEU on WMT.",
      },
      { id: "next", page: 2, type: "paragraph", text: "Identical ending." },
    ],
  });
  const a = doc(paper, "28.4"),
    b = doc(previous, "28.9");
  const { rows } = compareVersions(a, b);
  assert.equal(rows.length, 1);
  assert.equal(
    rows[0].current.sentence,
    "Our model achieves 28.4 BLEU on WMT.",
  );
  assert.equal(rows[0].other.sentence, "Our model achieves 28.9 BLEU on WMT.");
  assert.equal(rows[0].current.quote, "28.4 BLEU on WMT.");
  assert.equal(resolveLocation(a, a.blocks, rows[0].current).block.id, "score");
});

test("P05.03 content before the abstract is excluded from the sentence summary only when the heading is reliable", () => {
  const doc = (edition, author, result) => ({
    ...edition,
    blocks: [
      { id: "title", page: 1, type: "paragraph", text: author },
      { id: "abstract", page: 1, type: "heading", text: "Abstract" },
      { id: "result", page: 1, type: "paragraph", text: result },
    ],
  });
  const { rows, current } = compareVersions(
    doc(paper, "A", "First claim."),
    doc(previous, "B", "Second claim."),
  );
  assert.equal(rows.length, 1);
  assert.equal(rows[0].current.quote, "First claim.");
  assert.equal(current.fromAbstract, true);
});

test("P05.03 cross-page fragments are never joined or attributed to the wrong page", () => {
  const partial = {
    ...paper,
    blocks: [
      { id: "before", page: 1, type: "paragraph", text: "A fragment on" },
      { id: "after", page: 2, type: "paragraph", text: "another page." },
    ],
  };
  const { rows } = compareVersions(partial, snapshot(previous, "Different."));
  assert.equal(rows.length, 2);
  assert.equal(rows[1].current.page, 2);
  assert.equal(rows[1].current.quote, "another page.");
});

test("P05.03 a long run of front matter cannot hide both sides of a later modified claim", () => {
  const intro = Array.from({ length: 15 }, (_, i) => ({
    id: "intro-" + i,
    text: "Footnote " + i + ".",
    page: 1,
  }));
  const divider = { id: "divider", text: "Shared methods heading.", page: 2 };
  const phrase = (score) => ({
    id: "answer",
    page: 2,
    text: "The model scored " + score + " BLEU.",
  });
  const report = compareVersions(
    { ...paper, blocks: [...intro, divider, phrase("28.4")] },
    { ...previous, blocks: [divider, phrase("28.9")] },
  );
  assert.ok(
    report.rows.some(
      (row) =>
        row.current?.blockId === "answer" && row.other?.blockId === "answer",
    ),
  );
  assert.equal(report.omitted, 4);
});

test("P05.03 the displayed sentence preserves source whitespace inside each block", () => {
  const a = {
    ...paper,
    blocks: [
      { id: "s1", page: 1, type: "paragraph", text: "The   result  is" },
      { id: "s2", page: 1, type: "paragraph", text: "4.90." },
    ],
  };
  const report = compareVersions(a, snapshot(previous, "The result is 4.80."));
  assert.equal(report.rows[0].current.sentence, "The   result  is 4.90.");
});

test("P05.03 a real wording change ranks ahead of punctuation-only edits when the sample is full", () => {
  const doc = (edition, comma, word) => ({
    ...edition,
    blocks: [
      ...Array.from({ length: 12 }, (_, i) => ({
        id: "comma-" + i,
        page: 1,
        text: "The same phrase remains" + comma + " in clause " + i + ".",
      })),
      {
        id: "note",
        page: 2,
        text: "The dominant sequence models use " + word + " components.",
      },
    ],
  });
  const report = compareVersions(
    doc(paper, ",", "recurrent"),
    doc(previous, "", "convolutional"),
  );
  assert.ok(
    report.rows.some(
      (row) => row.current?.blockId === "note" && row.other?.blockId === "note",
    ),
  );
});
