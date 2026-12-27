// All identities are scoped to the immutable graph artifact. Paper IDs are versions,
// not necessarily the work IDs used by Cytoscape.
export function versionRows(data) {
  return data.nodes.flatMap((node) => node.versions.map((version) => ({ node, version })));
}

export function versionTitle(version) {
  const tag =
    version.sourceVersion || (version.documentVersion && "版本 " + version.documentVersion);
  const suffix = version.sha256?.slice(0, 8);
  return (
    [tag, version.published || version.year, version.parseRev && "修订 " + version.parseRev, suffix]
      .filter(Boolean)
      .join(" · ") || version.versionId
  );
}

export const purposes = {
  EXPERIMENTAL_COMPARISON: "实验对比",
  METHOD_DEPENDENCY: "方法引用",
  BACKGROUND: "背景介绍",
  UNKNOWN: "用途待核",
  BIBLIOGRAPHY: "仅列书目",
};

export function citationPurpose(edge) {
  const found = new Set();
  for (const citation of edge.citations || []) {
    found.add(citation.category);
    for (const ctx of citation.contexts || []) found.add(ctx.category);
  }
  return Object.keys(purposes).find((key) => found.has(key)) || "UNKNOWN";
}

function point(p) {
  return Number.isFinite(p?.x) && Number.isFinite(p?.y) ? { x: p.x, y: p.y } : null;
}

function year(value) {
  const n = Number(value);
  return Number.isInteger(n) && n > 0 ? n : null;
}

export function snapshotView(data, focusId, saved = {}) {
  saved ||= {};
  const rows = versionRows(data);
  const byFile = new Map(rows.map(({ node, version }) => [version.versionId, node]));
  const nodes = new Map(data.nodes.map((node) => [node.id, node]));
  const initial = byFile.get(focusId) || nodes.get(focusId) || data.nodes[0];
  const primary = byFile.has(saved.primary)
    ? saved.primary
    : byFile.has(focusId)
      ? focusId
      : initial?.versions[0]?.versionId || "";
  const pointList = Object.entries(saved.positions || {})
    .filter(([id, p]) => nodes.has(id) && point(p))
    .map(([id, p]) => [id, point(p)]);
  const focus = nodes.has(saved.focus) ? saved.focus : initial?.id || "";
  const edge = [...data.edges, ...(data.related || [])].find((e) => e.id === saved.edge);
  return {
    focus,
    primary,
    edge: edge?.id || "",
    selected: buildSelection(data, primary, saved.selected)?.paperIds.slice(1) || [],
    version:
      byFile.get(saved.version)?.id === focus
        ? saved.version
        : byFile.get(primary)?.id === focus
          ? primary
          : nodes.get(focus)?.versions[0]?.versionId,
    pan: point(saved.pan),
    positions: Object.fromEntries(pointList),
    zoom: Number.isFinite(saved.zoom) && saved.zoom > 0 ? saved.zoom : null,
    related: !!saved.related,
    direct: !!saved.direct,
    local: !!saved.local,
    strong: !!saved.strong,
    from: year(saved.from),
    to: year(saved.to),
    type: rows.some(({ node, version }) => (version.type || node.type) === saved.type)
      ? saved.type
      : "",
    list: !!saved.list,
    showMore: !!saved.showMore,
    tab: ["papers", "citations", "related"].includes(saved.tab) ? saved.tab : "papers",
    query: typeof saved.query === "string" ? saved.query : "",
  };
}

function substantive(category) {
  return category === "METHOD_DEPENDENCY" || category === "EXPERIMENTAL_COMPARISON";
}

function neighbor(edge, focus) {
  return edge.source === focus ? edge.target : edge.target === focus ? edge.source : null;
}

export function visibleNetwork(data, state) {
  let edges = data.edges;
  if (state.direct) edges = edges.filter((e) => neighbor(e, state.focus));
  if (state.strong) edges = edges.filter((e) => substantive(citationPurpose(e)));
  const related = state.related && !state.direct ? data.related || [] : [];
  let around;
  if (state.local || state.direct) {
    around = new Set([state.focus]);
    for (const edge of [...edges, ...related]) {
      const id = neighbor(edge, state.focus);
      if (id) around.add(id);
    }
  }
  const q = (state.query || "").trim().toLowerCase();
  const nodes = data.nodes.filter((n) => {
    if (around && !around.has(n.id)) return false;
    return n.versions.some((v) => {
      if (state.type && (v.type || n.type) !== state.type) return false;
      if (q && !(v.label || n.label || "").toLowerCase().includes(q)) return false;
      if (!state.from && !state.to) return true;
      const value = year(v.year ?? n.year);
      return value && (!state.from || value >= state.from) && (!state.to || value <= state.to);
    });
  });
  const ids = new Set(nodes.map((n) => n.id));
  const included = (e) => ids.has(e.source) && ids.has(e.target);
  return { nodes, edges: edges.filter(included), related: related.filter(included) };
}

function dateBounds(version) {
  if (version.date !== undefined) {
    const { start, end } = version.date || {};
    return start && end && start <= end ? { start, end } : null;
  }
  const value = year(version.year);
  return value && { start: value + "-01-01", end: value + "-12-31" };
}

export function rankedFollowups(data, primary) {
  const rows = versionRows(data);
  const origin = rows.find((r) => r.version.versionId === primary);
  if (!origin) return [];
  const base = dateBounds(origin.version);
  const cited = new Map(
    data.edges.filter((e) => e.target === origin.node.id).map((e) => [e.source, e]),
  );
  const topics = new Set((data.related || []).map((e) => neighbor(e, origin.node.id)));
  return rows
    .filter((r) => r.node !== origin.node)
    .map(({ node, version }) => {
      const date = dateBounds(version);
      const later = !!(date && base && date.start > base.end);
      const earlier = !!(date && base && date.end < base.start);
      const edge = cited.get(node.id);
      const references = edge?.citations?.filter((c) => c.versionId === version.versionId) || [];
      const direct = !!references.length;
      const category = direct ? citationPurpose({ citations: references }) : null;
      const kind = direct ? "CITATION" : topics.has(node.id) ? "TOPIC" : "INDEPENDENT";
      const sort = direct ? (substantive(category) ? 0 : 1) : kind === "TOPIC" ? 2 : 3;
      const timing = later ? "较晚发表" : earlier ? "较早发表" : "时间待核";
      const explanation = direct
        ? purposes[category]
        : kind === "TOPIC"
          ? "主题相关 · 未直接引用"
          : "未直接引用 · 可独立核对";
      return {
        node,
        version,
        later,
        direct,
        kind,
        category,
        date,
        edgeId: direct ? edge.id : null,
        order: later ? sort : earlier ? 5 : 4,
        reason: [timing, explanation, node.position && "分量内第 " + node.position + " 位"]
          .filter(Boolean)
          .join(" · "),
      };
    })
    .sort(
      (a, b) =>
        a.order - b.order ||
        (a.node.position ?? Infinity) - (b.node.position ?? Infinity) ||
        (b.date?.start || "").localeCompare(a.date?.start || "") ||
        a.node.id.localeCompare(b.node.id) ||
        a.version.versionId.localeCompare(b.version.versionId),
    );
}

export function buildSelection(data, primary, selected = []) {
  const ids = new Set(versionRows(data).map((r) => r.version.versionId));
  if (!ids.has(primary)) return null;
  const paperIds = [...new Set([primary, ...(Array.isArray(selected) ? selected : [])])].filter(
    (id) => ids.has(id),
  );
  return { primaryId: primary, paperIds };
}

export function pendingVersions(data, ids = [], papers = []) {
  const frozen = new Set(versionRows(data).map((r) => r.version.versionId));
  const available = new Map(
    papers
      .filter((p) => !p.archived && (p.status === "READY" || p.status === "PARTIAL"))
      .map((p) => [p.id, p]),
  );
  return [...new Set(ids)]
    .filter((id) => !frozen.has(id) && available.has(id))
    .map((id) => available.get(id));
}

export function resolveSource(data, source) {
  if (!source) return null;
  const { versionId, parseRev, blockId, start, end, page, quote } = source;
  const exists = data.nodes.some((n) =>
    n.versions.some((v) => v.versionId === versionId && v.parseRev === parseRev),
  );
  if (
    !exists ||
    !blockId ||
    !Number.isInteger(start) ||
    !Number.isInteger(end) ||
    start < 0 ||
    end <= start ||
    !quote?.trim()
  )
    return null;
  const anchor = { versionId, parseRev, blockId, start, end, page, quote };
  if (Number.isInteger(source.codePointStart) && Number.isInteger(source.codePointEnd)) {
    anchor.utf16Start = start;
    anchor.utf16End = end;
    anchor.start = source.codePointStart;
    anchor.end = source.codePointEnd;
  }
  return anchor;
}

export function citationPosition(source) {
  return [
    source.page && "第 " + source.page + " 页",
    Number.isInteger(source.start) && source.end > source.start && source.start + "–" + source.end,
  ]
    .filter(Boolean)
    .join(" · ");
}

// Assign each derivative to its first ranked parent. Reserve distinct grid slots,
// placing each parent near the middle of its block. Isolates sit at the end.
export function graphPositions(data, ratio) {
  const nodes = [...data.nodes].sort(
    (a, b) => a.component - b.component || a.position - b.position || a.id.localeCompare(b.id),
  );
  const hubs = nodes.filter((n) => ["FOUNDATION", "BRIDGE"].includes(n.role));
  const blocks = new Map(hubs.map((h) => [h.id, [h]]));
  const targets = new Map();
  for (const edge of data.edges) {
    if (!targets.has(edge.source)) targets.set(edge.source, new Set());
    targets.get(edge.source).add(edge.target);
  }
  const singles = [];
  for (const node of nodes) {
    if (blocks.has(node.id)) continue;
    const parent = hubs.find((other) => targets.get(node.id)?.has(other.id));
    if (parent) blocks.get(parent.id).push(node);
    else singles.push(node);
  }
  // For one or two compact stars, a half-column keeps the axis between hubs
  // clear of the papers that cite them. Never merge or drop adjacent works.
  const clusters = [...blocks.values()];
  if (
    clusters.length > 0 &&
    clusters.length <= 2 &&
    clusters.every((group) => group.length <= 11) &&
    nodes.length <= 11 * clusters.length &&
    nodes.length >= 5 * clusters.length
  ) {
    const slots = [
      [0, 0],
      [3, 2],
      [3, 0],
      [0, 2],
      [0, 1],
      [3, 1],
      [1, 0],
      [2, 2],
      [2, 0],
      [1, 2],
    ];
    const remaining = [...singles];
    const horizontal = clusters.length === 2 && ratio > 1.12;
    const placed = [];
    clusters.forEach(([hub, ...leaves], index) => {
      const place = (node, [u, v]) => {
        const [x, y] = horizontal ? [v + 3 * index, u] : [u, v + 3 * index];
        placed.push([node.id, { x: x * 116, y: y * 88 }]);
      };
      place(hub, [1.5, 1]);
      leaves.push(...remaining.splice(0, slots.length - leaves.length));
      leaves.forEach((node, i) => place(node, slots[i]));
    });
    return Object.fromEntries(placed);
  }
  const cols = Math.max(1, Math.round(Math.sqrt(nodes.length * ratio * 0.73)));
  const entries = [];
  for (const group of [...blocks.values(), singles]) {
    const start = entries.length;
    if (!group.length) continue;
    if (group !== singles && group.length > 2) {
      // Prefer a slot away from the rim to keep the longest edges short.
      const centerRow = (start + (group.length - 1) / 2) / cols;
      const cost = (i) =>
        Math.hypot(
          ((start + i) % cols) - (cols - 1) / 2,
          Math.floor((start + i) / cols) + 0.5 - centerRow,
        );
      let best = 0;
      for (let i = 1; i < group.length; i++) if (cost(i) < cost(best)) best = i;
      [group[0], group[best]] = [group[best], group[0]];
    }
    group.forEach((node, i) => {
      const slot = start + i;
      entries.push([node.id, { x: (slot % cols) * 116, y: Math.floor(slot / cols) * 88 }]);
    });
  }
  return Object.fromEntries(entries);
}
