import test from "node:test";
import assert from "node:assert/strict";
import {
  selectionBox,
  canConfirmRegion,
  reviewGroups,
  changedFragment,
  rangeForBox,
} from "../src/regionReview.js";

test("crop uses the unscrolled page rectangle in either drag direction and clamps outside it", () => {
  const frame = { left: 50, top: -40, width: 500, height: 1000 };
  assert.deepEqual(
    selectionBox(frame, [450, 660], [150, 60]),
    [200, 100, 799, 699],
  );
  assert.deepEqual(
    selectionBox(frame, [-50, -50], [600, 1100]),
    [0, 0, 999, 999],
  );
  assert.equal(selectionBox(frame, [100, 30], [100, 80]), null);
  assert.equal(
    selectionBox({ ...frame, width: 0 }, [100, 30], [130, 80]),
    null,
  );
});

test("confirm binds to this preview, page, selection, target and revision only", () => {
  const state = {
    paperId: "F",
    page: 12,
    parseRevision: 2,
    bbox: [1, 2, 3, 4],
    start: 10,
    end: 20,
  };
  const preview = { ...state, previewId: "bound", newText: "[36] Added" };
  assert.ok(canConfirmRegion(preview, state));
  for (const change of [
    { paperId: "other" },
    { page: 1 },
    { parseRevision: 3 },
    { bbox: [0, 1, 2, 3] },
    { bbox: null },
    { start: 9 },
    { end: 19 },
  ])
    assert.ok(!canConfirmRegion(preview, { ...state, ...change }));
  assert.ok(!canConfirmRegion(null, state));
  assert.ok(!canConfirmRegion({ ...preview, newText: "  " }, state));
  assert.deepEqual(changedFragment("year 2011.", "year 2013."), {
    prefix: "year 201",
    removed: "1",
    added: "3",
    suffix: ".",
  });
});

test("review groups stay on their source page, separate missing fields and preserve formula markup", () => {
  const result = reviewGroups(
    {
      blocks: [
        { page: 1, type: "title", text: "Other" },
        { page: 2, type: "formula", text: "$a^2$" },
      ],
      references: [{ page: 2, raw: "[1] Entry" }],
    },
    2,
  );
  const joined = JSON.stringify(result);
  assert.ok(!joined.includes("Other"));
  assert.ok(joined.includes("$a^2$"));
  assert.ok(joined.includes("[1] Entry"));
  assert.ok(result.some((g) => g.label.includes("标题") && !g.items.length));
});

test("discontinuous two-column matches never select the intervening reference", () => {
  const ranges = [
    { start: 0, end: 3, bbox: [0, 0.1, 0.4, 0.15] },
    { start: 4, end: 6, bbox: [0.56, 0.1, 0.91, 0.15] },
    { start: 7, end: 9, bbox: [0, 0.2, 0.4, 0.25] },
  ];
  assert.equal(rangeForBox(ranges, [0, 0, 450, 300]), null);
  assert.deepEqual(rangeForBox(ranges, [0, 0, 999, 300]), { start: 0, end: 9 });
  assert.deepEqual(rangeForBox(ranges, [0, 0, 400, 180]), { start: 0, end: 3 });
});

test("a Chinese abstract is shown with the text in its own section", () => {
  const groups = reviewGroups(
    {
      sections: [{ id: "a", page: 1, title: "摘要" }],
      blocks: [
        { page: 1, type: "paragraph", sectionId: "a", text: "摘要内容" },
      ],
    },
    1,
  );
  assert.deepEqual(groups.find((g) => g.label === "摘要").items, ["摘要内容"]);
});
