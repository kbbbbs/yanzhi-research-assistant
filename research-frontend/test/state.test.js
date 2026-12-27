import { test } from "node:test";
import assert from "node:assert/strict";
import {
  normalizeList,
  anchoredTranslation,
  isTerminalTask,
  conflictMessage,
  safeFigureSpec,
  formatStatus,
  restoreDraft,
} from "../src/state.js";

test("list envelopes and pending tasks retain real states", () => {
  assert.deepEqual(normalizeList({ papers: [{ id: "p" }] }, "papers"), [
    { id: "p" },
  ]);
  assert.equal(isTerminalTask({ status: "PARTIAL" }), true);
  assert.equal(isTerminalTask({ status: "WAITING_INPUT" }), false);
  assert.equal(formatStatus("METADATA_ONLY"), "仅元数据");
});
test("translation follows original source ids rather than array position", () => {
  const source = [
    { id: "a", text: "Original A" },
    { id: "b", text: "Original B" },
  ];
  const paired = anchoredTranslation(source, {
    data: { blocks: [{ id: "b", translation: "译文 B" }] },
  });
  assert.equal(paired[0].translation, "");
  assert.equal(paired[1].translation, "译文 B");
});
test("editing conflicts preserve recoverable local text", () => {
  assert.match(conflictMessage(409), /本地/);
  assert.equal(
    safeFigureSpec({ kind: "line", x: "epoch", y: "loss", title: "Training" })
      .kind,
    "line",
  );
  assert.throws(() => safeFigureSpec({ kind: "exec", x: "a", y: "b" }), /图/);
});

test("recovered local edits keep their original revision to prevent overwriting newer remote content", () => {
  assert.deepEqual(
    restoreDraft(
      { content: "local edit", revision: 1 },
      { content: "remote edit", revision: 2 },
    ),
    { content: "local edit", revision: 1, recovered: true },
  );
});
