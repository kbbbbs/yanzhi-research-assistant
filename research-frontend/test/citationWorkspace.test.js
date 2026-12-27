import { test } from "node:test";
import assert from "node:assert/strict";
import {
  snapshotView,
  visibleNetwork,
  rankedFollowups,
  buildSelection,
  resolveSource,
  pendingVersions,
  citationPosition,
  citationPurpose,
  graphPositions,
} from "../src/citationWorkspace.js";

function paper(id, year, position, type = "ARTICLE", extra = {}) {
  return {
    id,
    label: id + " · 研究",
    year,
    type,
    position,
    component: 1,
    versions: [{ versionId: id + "-v1", parseRev: 1, year }],
    ...extra,
  };
}
const original = paper("a", 2019, 1);
original.versions.push({ versionId: "a-v2", parseRev: 3, year: 2021 });
const nodes = [
  original,
  paper("b", 2020, 2),
  paper("c", 2021, 4),
  paper("d", 2020, 3),
  paper("e", 2022, 1, "BOOK", { component: 2 }),
  paper("f", 2017, 5),
  paper("g", null, 6),
  paper("h", 2023, 7),
];
const edge = (source, target, category) => ({
  source,
  target,
  id: source + "-" + target,
  relation: "CITES",
  citations: [{ category, versionId: source + "-v1", contexts: [] }],
});
const root = {
  nodes,
  fileCount: 9,
  edges: [
    edge("b", "a", "BACKGROUND"),
    edge("c", "a", "METHOD_DEPENDENCY"),
    edge("d", "a", "BIBLIOGRAPHY"),
    edge("a", "f", "BACKGROUND"),
    edge("h", "a", "EXPERIMENTAL_COMPARISON"),
  ],
  related: [{ id: "r", source: "a", target: "e", relation: "RELATED", reason: "共同主题" }],
};
test("topic links never enter directional counts or direct-only filters", () => {
  const state = snapshotView(root, "a-v2");
  assert.equal(state.primary, "a-v2");
  assert.equal(state.focus, "a");
  assert.equal(visibleNetwork(root, state).related.length, 0);
  state.related = true;
  const opened = visibleNetwork(root, state);
  assert.deepEqual(opened.related, root.related);
  assert.equal(opened.edges.length, 5);
  state.direct = true;
  const direct = visibleNetwork(root, state);
  assert.deepEqual(direct.related, []);
  assert.deepEqual(
    direct.nodes.map((n) => n.id),
    ["a", "b", "c", "d", "f", "h"],
  );
  assert.equal(root.edges.length, 5);
  assert.equal(root.nodes.length, 8);
  assert.equal(visibleNetwork(root, { ...state, direct: false, local: true }).nodes.length, 7);
});
test("filters respect years of alternative versions, paper type and endpoint consistency", () => {
  const state = snapshotView(root, "a-v1");
  const filtered = visibleNetwork(root, { ...state, from: 2021, to: 2022, type: "ARTICLE" });
  assert.deepEqual(
    filtered.nodes.map((n) => n.id),
    ["a", "c"],
  );
  assert.deepEqual(
    filtered.edges.map((e) => e.id),
    ["c-a"],
  );
  assert.equal(visibleNetwork(root, { ...state, type: "BOOK" }).nodes[0].id, "e");
  assert.equal(visibleNetwork(root, { ...state, from: 2024 }).nodes.length, 0);
});
test("later methods and experiments first, topic and independent work remain selectable", () => {
  const ranked = rankedFollowups(root, "a-v1");
  assert.deepEqual(
    ranked.map((r) => r.node.id),
    ["c", "h", "b", "d", "e", "g", "f"],
  );
  assert.equal(ranked.find((r) => r.node.id === "e").direct, false);
  assert.equal(ranked.find((r) => r.node.id === "f").direct, false);
  assert.equal(ranked.find((r) => r.node.id === "e").kind, "TOPIC");
  assert.equal(ranked.find((r) => r.node.id === "g").kind, "INDEPENDENT");
  assert.ok(ranked.every((r) => r.reason));
  const alternates = rankedFollowups(root, "a-v2");
  assert.equal(alternates[0].node.id, "h");
  assert.equal(alternates.find((r) => r.node.id === "c").later, false);
  assert.equal(
    citationPurpose({
      citations: [{ category: "BACKGROUND", contexts: [{ category: "METHOD_DEPENDENCY" }] }],
    }),
    "METHOD_DEPENDENCY",
  );
});
test("handoff only includes explicitly selected frozen versions, never arbitrary library files", () => {
  const chosen = buildSelection(root, "a-v2", ["e-v1", "e-v1", "alien", "a-v2", "g-v1"]);
  assert.deepEqual(chosen, { primaryId: "a-v2", paperIds: ["a-v2", "e-v1", "g-v1"] });
  assert.equal(buildSelection(root, "alien", ["g-v1"]), null);
  assert.deepEqual(
    pendingVersions(
      root,
      ["z", "q", "x", "r", "a-v2", "z"],
      [
        { id: "z", status: "READY" },
        { id: "q", archived: true, status: "READY" },
        { id: "x", status: "FAILED" },
        { id: "r", status: "PARTIAL" },
        { id: "a-v2", status: "READY" },
      ],
    ).map((p) => p.id),
    ["z", "r"],
  );
});
test("restore preserves valid selection, viewport and evidence, dropping stale identifiers", () => {
  const saved = {
    focus: "d",
    primary: "a-v2",
    selected: ["h-v1", "gone"],
    edge: "c-a",
    related: true,
    zoom: 1.6,
    pan: { x: 83, y: -2 },
    positions: { a: { x: 2, y: 4 }, stale: { x: 0, y: 1 } },
    from: 2017,
  };
  const restored = snapshotView(root, "a-v1", saved);
  assert.equal(restored.focus, "d");
  assert.equal(restored.edge, "c-a");
  assert.deepEqual(restored.pan, saved.pan);
  assert.equal(restored.zoom, 1.6);
  assert.equal(restored.from, 2017);
  assert.deepEqual(restored.selected, ["h-v1"]);
  assert.deepEqual(restored.positions, { a: { x: 2, y: 4 } });
  const stale = snapshotView(root, "a-v1", { edge: "gone", focus: "expired", zoom: -2 });
  assert.equal(stale.edge, "");
  assert.equal(stale.focus, "a");
  assert.equal(stale.zoom, null);
});
test("open the cited passage in the matching source revision without inventing offsets", () => {
  const c = {
    versionId: "a-v2",
    parseRev: 3,
    blockId: "r1",
    page: 2,
    start: 0,
    end: 6,
    quote: "原文[1]。",
  };
  assert.deepEqual(resolveSource(root, c), c);
  assert.equal(resolveSource(root, { ...c, parseRev: 2 }), null);
  assert.equal(resolveSource(root, { ...c, versionId: "out" }), null);
  assert.equal(resolveSource(root, { ...c, start: 7 }), null);
  assert.equal(resolveSource(root, { ...c, blockId: null }), null);
  assert.equal(citationPosition({ page: 2, start: 0, end: 6 }), "第 2 页 · 0–6");
});

test("overlapping date intervals cannot promote an undated version to later evidence", () => {
  const data = structuredClone(root);
  const [main, b, c, d] = data.nodes;
  main.versions[0].date = { start: "2020-02-01", end: "2020-02-29" };
  b.versions[0].date = { start: "2020-03-01", end: "2020-03-31" };
  c.versions[0].date = {};
  d.versions[0].date = { start: "2020-01-01", end: "2020-12-31" };
  const ranked = rankedFollowups(data, "a-v1");
  assert.equal(ranked.find((r) => r.node.id === "b").later, true);
  assert.equal(ranked.find((r) => r.node.id === "c").later, false);
  assert.equal(ranked.find((r) => r.node.id === "d").later, false);
});
test("astral characters before a citation use code points in the reading handoff", () => {
  const ctx = {
    versionId: "a-v2",
    parseRev: 3,
    blockId: "b",
    page: 2,
    start: 2,
    end: 6,
    codePointStart: 1,
    codePointEnd: 5,
    quote: "文[1]",
  };
  assert.deepEqual(resolveSource(root, ctx), {
    versionId: "a-v2",
    parseRev: 3,
    blockId: "b",
    page: 2,
    start: 1,
    end: 5,
    utf16Start: 2,
    utf16End: 6,
    quote: "文[1]",
  });
});
test("component layout allocates one non-overlapping slot per work, including isolates", () => {
  const many = {
    nodes: Array.from({ length: 20 }, (_, i) =>
      paper("long name ".repeat(12) + i, 2020, i + 1, "BOOK", {
        role: i === 0 ? "FOUNDATION" : i === 1 ? "BRIDGE" : i === 19 ? "ISOLATED" : "DERIVED",
      }),
    ),
  };
  many.edges = many.nodes
    .slice(1, 19)
    .map((n, i) => edge(n.id, many.nodes[i < 10 ? 0 : 1].id, "BACKGROUND"));
  for (const ratio of [0.45, 1, 2.4]) {
    const points = Object.values(graphPositions(many, ratio));
    assert.equal(points.length, 20);
    points.forEach((p, i) =>
      points.slice(i + 1).forEach((q) => {
        assert.ok(Math.abs(p.x - q.x) >= 105 || Math.abs(p.y - q.y) >= 80);
      }),
    );
  }
});

test("two neighboring citation hubs have a clear path rather than pointing through a third work", () => {
  const nodes = Array.from({ length: 20 }, (_, i) =>
    paper("item-" + i, 2021, i + 1, "ARTICLE", {
      role: i === 0 ? "FOUNDATION" : i === 1 ? "BRIDGE" : i === 19 ? "ISOLATED" : "DERIVED",
    }),
  );
  const edges = nodes
    .slice(1, 19)
    .map((n, i) => edge(n.id, nodes[i < 10 ? 0 : 1].id, "BACKGROUND"));
  for (const ratio of [0.5, 1, 1.3, 1.9]) {
    const p = graphPositions({ nodes, edges }, ratio);
    for (const e of edges) {
      const a = p[e.source],
        b = p[e.target],
        x = b.x - a.x,
        y = b.y - a.y;
      for (const n of nodes.filter((n) => n.id !== e.source && n.id !== e.target)) {
        const u = p[n.id].x - a.x,
          v = p[n.id].y - a.y;
        const t = (u * x + v * y) / (x * x + y * y);
        if (t > 0 && t < 1)
          assert.ok(Math.hypot(u - t * x, v - t * y) > 20, n.id + " overlaps " + e.id);
      }
    }
  }
});
test("direct-only omits an unrelated edge between two neighbors", () => {
  const linked = { ...root, edges: [...root.edges, edge("b", "c", "BACKGROUND")] };
  const state = { ...snapshotView(linked, "a-v1"), direct: true };
  assert.equal(visibleNetwork(linked, state).edges.length, 5);
  assert.equal(visibleNetwork(linked, { ...state, direct: false, local: true }).edges.length, 6);
});
test("date and publication type filters must match the same version", () => {
  const data = structuredClone(root);
  data.nodes[0].versions[1].type = "PREPRINT";
  const view = { ...snapshotView(data, "a-v1"), type: "PREPRINT", from: 2021 };
  assert.deepEqual(
    visibleNetwork(data, view).nodes.map((n) => n.id),
    ["a"],
  );
  assert.equal(visibleNetwork(data, { ...view, to: 2019, from: null }).nodes.length, 0);
  assert.equal(
    visibleNetwork(data, { ...view, type: "ARTICLE" }).nodes.some((n) => n.id === "a"),
    false,
  );
  assert.equal(snapshotView(data, "a-v1", view).type, "PREPRINT");
});
