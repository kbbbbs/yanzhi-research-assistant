import { test } from "node:test";
import assert from "node:assert/strict";
import {
  citationLabel,
  citationElements,
  citationStyles,
  citationLayout,
} from "../src/citationGraph.js";

test("long scientific titles use bounded multiline labels while preserving full source titles", () => {
  const title =
    "Exploring the Limits of Transfer Learning with a Unified Text-to-Text Transformer";
  const label = citationLabel(title);
  assert.ok(label.split("\n").length <= 3);
  assert.ok(label.split("\n").every((line) => Array.from(line).length <= 22));
  assert.ok(label.includes("…"));
  const data = {
    nodes: [{ id: "p1", label: title, rank: 0.123456, year: 2019 }],
    edges: [],
  };
  const before = structuredClone(data);
  const [element] = citationElements(data);
  assert.equal(element.data.fullTitle, title);
  assert.equal(element.data.label, title);
  assert.equal(element.data.rank, 0.123456);
  assert.equal(element.data.displayLabel, label);
  assert.deepEqual(data, before);
  const unicode = citationLabel("研究📚".repeat(30));
  assert.equal(unicode.split("\n").length, 3);
  assert.ok(unicode.split("\n").every((line) => Array.from(line).length <= 22));
});

test("citation display preserves 20 identities, all 61 directed edges and exact ranks", () => {
  const data = {
    nodes: Array.from({ length: 20 }, (_, index) => ({
      id: `p${index}`,
      label: `A long research paper title ${index} with many descriptive words`,
      rank: index / 197,
    })),
    edges: Array.from({ length: 61 }, (_, index) => ({
      source: `p${index % 20}`,
      target: `p${(index + 1) % 20}`,
      evidence: { page: index + 1 },
    })),
  };
  const elements = citationElements(data);
  assert.deepEqual(
    elements.slice(0, 20).map((item) => [item.data.id, item.data.rank]),
    data.nodes.map((item) => [item.id, item.rank]),
  );
  assert.deepEqual(
    elements
      .slice(20)
      .map((item) => [item.data.source, item.data.target, item.data.evidence]),
    data.edges.map((item) => [item.source, item.target, item.evidence]),
  );
  const layout = citationLayout(20, 1040, 620);
  assert.equal(layout.avoidOverlap, true);
  assert.equal(layout.nodeDimensionsIncludeLabels, true);
  const nodeStyle = citationStyles().find(
    (item) => item.selector === "node",
  ).style;
  assert.equal(nodeStyle.label, "data(displayLabel)");
  assert.ok(nodeStyle["text-max-width"] <= 140);
});
