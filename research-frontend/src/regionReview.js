export function selectionBox(frame, start, end) {
  if (!frame?.width || !frame.height || !start || !end) return null;
  const scaled = (v, origin, size) =>
    Math.max(0, Math.min(999, Math.round(((v - origin) / size) * 999)));
  const [x, y] = start,
    [a, b] = end;
  const box = [
    scaled(Math.min(x, a), frame.left, frame.width),
    scaled(Math.min(y, b), frame.top, frame.height),
    scaled(Math.max(x, a), frame.left, frame.width),
    scaled(Math.max(y, b), frame.top, frame.height),
  ];
  return box[2] > box[0] && box[3] > box[1] ? box : null;
}

export function rangeForBox(ranges, box) {
  if (!box || !ranges?.length) return null;
  const [x, y, u, v] = box.map((n) => n / 999);
  const matches = ranges.filter(
    ({ bbox: [l, t, r, b] }) =>
      (t + b) / 2 >= y && (t + b) / 2 <= v && l < u && r > x,
  );
  if (!matches.length) return null;
  const first = matches[0],
    last = matches.at(-1);
  // Do not auto-replace intervening rows from another column.
  if (
    last.end - first.start + 1 !==
    matches.reduce((n, r) => n + r.end - r.start + 1, 0)
  )
    return null;
  return { start: first.start, end: last.end };
}

export function canConfirmRegion(preview, state) {
  return Boolean(
    preview?.previewId &&
    preview.newText?.trim() &&
    state?.bbox?.length === 4 &&
    state.bbox.every((n, i) => n === preview.bbox?.[i]) &&
    ["paperId", "page", "parseRevision", "start", "end"].every(
      (k) => preview[k] === state[k],
    ),
  );
}

export function changedFragment(oldText, newText) {
  const a = Array.from(oldText),
    b = Array.from(newText);
  let start = 0,
    end = 0,
    count = Math.min(a.length, b.length);
  while (start < count && a[start] === b[start]) ++start;
  while (end < count - start && a.at(-1 - end) === b.at(-1 - end)) ++end;
  return {
    prefix: a.slice(0, start).join(""),
    removed: a.slice(start, a.length - end).join(""),
    added: b.slice(start, b.length - end).join(""),
    suffix: a.slice(a.length - end).join(""),
  };
}

export function reviewGroups(structure, page) {
  const here = (row) => Number(row.page) === page;
  const blocks = (structure?.blocks || []).filter(here);
  const sections = (structure?.sections || []).filter(here);
  const metadata = page === 1 ? structure?.metadata || {} : {};
  const authors = Array.isArray(metadata.authors)
    ? metadata.authors
    : [metadata.authors].filter(Boolean);
  const texts = (type) =>
    blocks.filter((b) => b.type === type).map((b) => b.text);
  const group = (label, items) => ({
    label,
    items: [...new Set(items.filter((s) => typeof s === "string" && s.trim()))],
  });
  const sectionText = (pattern) => {
    const ids = sections.filter((s) => pattern.test(s.title)).map((s) => s.id);
    return blocks
      .filter(
        (b) => b.type !== "heading" && b.sectionId && ids.includes(b.sectionId),
      )
      .map((b) => b.text);
  };
  return [
    group("题名", [
      ...texts("title"),
      metadata.title,
      metadata.pdfTitle,
      page === 1 && structure?.title !== structure?.filename
        ? structure?.title
        : null,
    ]),
    group("作者与机构候选", [
      metadata.pdfAuthor,
      ...authors.map((a) => a.name || a),
      ...authors.map((a) => a.affiliation || a.affiliationCandidate),
      ...(metadata.institutionCandidates || []).map((i) => i.text),
    ]),
    group("摘要", [
      metadata.abstract,
      ...texts("abstract"),
      ...sectionText(/^(?:摘要|abstract\b)/i),
    ]),
    ...[1, 2, 3].map((n) =>
      group(
        ["一级标题", "二级标题", "三级标题"][n - 1],
        sections
          .filter((s) => Number(s.level || 1) === n)
          .map((s) => s.title || s.text),
      ),
    ),
    group("图片与图注", [...texts("figure"), ...texts("caption")]),
    group("表格与表注", [
      ...texts("table_caption"),
      ...texts("table"),
      ...(structure?.tables || [])
        .filter(here)
        .map((t) => t.text || t.caption || JSON.stringify(t.rows || t.cells)),
    ]),
    group(
      "LaTeX 公式",
      blocks
        .filter((b) => b.type === "formula" || b.formulas?.length)
        .map((b) => b.text),
    ),
    group(
      "附录",
      sections
        .filter((s) => /^(?:附录|appendix|appendices)/i.test(s.title))
        .map((s) => s.title)
        .concat(sectionText(/^(?:附录|appendix|appendices)/i)),
    ),
    group(
      "参考文献",
      (structure?.references || [])
        .filter((r) => here(r) || r.sourceSpans?.some(here))
        .map((r) => r.raw || r.title),
    ),
  ];
}
