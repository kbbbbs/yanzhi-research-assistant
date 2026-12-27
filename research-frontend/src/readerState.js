import { translationForReading } from "./state.js";

export const zoomLevels = [0.75, 1, 1.25, 1.5, 2];

export function blockedTranslationNotice(task) {
  const data = task?.result?.data;
  if (
    task?.type?.toLowerCase() !== "translate" ||
    task.status !== "PARTIAL" ||
    task.result?.type !== "translation" ||
    task.result.id ||
    data?.alignmentVersion !== 2 ||
    !Array.isArray(data.blockedSegments) ||
    !data.blockedSegments.length
  ) return "";
  return `全文翻译已完成 ${data.completedSegments} / ${data.totalSegments} 组，未发布译稿。可在科研任务中查看原因并重试。`;
}

// Different artifact formats carry the source revision in different places.
// An explicit mismatch always wins over a coincidentally reused block id.
export function readingTranslation(
  artifacts,
  paperId,
  revision,
  language,
  sourceBlocks,
) {
  const source = new Set(sourceBlocks.map((block) => String(block.id)));
  const compatible = [];
  for (const item of artifacts) {
    if (String(item.type).toLowerCase() !== "translation") continue;
    const ids = [item.paperId, item.data?.paperId, item.input?.paperId].filter(
      Boolean,
    );
    if (!ids.length || ids.some((id) => id !== paperId)) continue;
    const evidence = (item.evidence || []).filter(
      (e) => !e.paperId || e.paperId === paperId,
    );
    const revisions = [
      item.parseRevision,
      item.data?.parseRevision,
      item.input?.parseRevision,
      ...evidence.map((e) => e.parseRevision),
    ].filter((v) => v != null);
    if (revisions.some((v) => Number(v) !== Number(revision))) continue;
    const segments =
      item.data?.segments ||
      item.data?.blocks ||
      item.blocks ||
      item.data?.translations ||
      [];
    const grouped = segments.some((s) => {
      const group = s?.sourceBlockIds || s?.blockIds;
      return (
        Array.isArray(group) &&
        group.length &&
        group.every((id) => source.has(String(id)))
      );
    });
    compatible.push({
      ...item,
      targetLanguage:
        item.targetLanguage || item.data?.targetLanguage || item.data?.language,
      evidence:
        revisions.length || grouped
          ? [{ paperId, parseRevision: revision }]
          : evidence,
    });
  }
  return translationForReading(
    compatible,
    paperId,
    revision,
    language,
    sourceBlocks,
  );
}

export function selectionError(value) {
  const count = Array.from(value.trim()).length;
  if (!count) return "请选择需要翻译的文字。";
  return count > 1000
    ? "已选 " + count + " 个字符，最多 1000 个字符，请缩短选段。"
    : "";
}

export function readOnlyEdition(paper, structure) {
  return Boolean(
    !paper ||
    !structure ||
    paper.archived ||
    structure.archived ||
    structure.requestedRevision ||
    structure.snapshotId ||
    (structure.id && structure.id !== paper.id) ||
    (structure.parseRevision != null &&
      Number(structure.parseRevision) !== Number(paper.parseRevision)),
  );
}

export function readingKey(account, project, version, revision) {
  if (
    account == null ||
    account === "" ||
    !project ||
    !version ||
    !Number.isInteger(revision) ||
    revision < 1
  )
    return "";
  return JSON.stringify([
    "research-reader",
    account,
    project,
    version,
    revision,
  ]);
}

export function restorePosition(saved, blocks, pageCount) {
  if (
    !saved ||
    !Number.isInteger(saved.page) ||
    saved.page < 1 ||
    saved.page > pageCount ||
    !zoomLevels.includes(saved.zoom)
  )
    return null;
  if (
    saved.blockId &&
    !blocks.some(
      (b) => b.id === saved.blockId && Number(b.page || 1) === saved.page,
    )
  )
    return null;
  for (const key of ["sourceTop", "sourceLeft", "sideTop", "sideLeft"]) {
    if (!Number.isFinite(saved[key]) || saved[key] < 0) return null;
  }
  return saved;
}

// Only v2 promises one ordered pass over physical lines. Older drafts may
// legitimately split a block across translations or share one across pages.
function alignedSegment(row, source, positions, next) {
  if (typeof row?.translated !== "string" || !row.translated.trim()) return null;
  const single = row.blockId != null;
  const ids = single ? [row.blockId] : row.sourceBlockIds;
  if (single ? row.sourceBlockIds != null : !Array.isArray(ids) || ids.length < 2)
    return null;
  const start = positions.get(ids[0]);
  if (start == null || start < next) return null;
  const lines = source.slice(start, start + ids.length);
  if (
    lines.length !== ids.length ||
    lines.some((b, i) => b.id !== ids[i] || b.page !== row.page) ||
    lines.map((b) => b.text).join("\n") !== row.source ||
    (row.preservedReason && row.source !== row.translated)
  ) return null;
  return { ids, text: row.translated, preservedReason: row.preservedReason };
}

function legacySegment(row, byId) {
  const ids = row.sourceBlockIds ||
    row.blockIds || [row.sourceBlockId || row.blockId || row.id];
  const text = row.translation || row.translatedText || row.translated || row.text;
  if (!text?.trim()) return;
  if (!Array.isArray(ids) || !ids.length || ids.some((id) => !byId.has(String(id))))
    return null;
  return {
    ids: [...new Set(ids.map((id) => byId.get(String(id)).id))],
    text,
    preservedReason: row.preservedReason,
  };
}

export function readingGroups(source, artifact) {
  const v2 = artifact?.data?.alignmentVersion === 2;
  const raw = v2 ? artifact.data.segments || [] :
    artifact?.data?.blocks ||
    artifact?.blocks ||
    artifact?.data?.translations ||
    artifact?.data?.segments ||
    [];
  const byId = new Map(source.map((b) => [String(b.id), b]));
  const positions = v2 && new Map(source.map((b, i) => [b.id, i]));
  const links = new Map();
  const segments = [];
  let unmatched = 0;
  let next = 0;
  for (const row of raw) {
    const segment = v2 ? alignedSegment(row, source, positions, next) : legacySegment(row, byId);
    if (segment === undefined) continue;
    if (!segment) {
      unmatched++;
      continue;
    }
    if (v2) next = positions.get(segment.ids.at(-1)) + 1;
    segments.push(segment);
    for (const id of segment.ids) {
      if (!links.has(id)) links.set(id, []);
      links.get(id).push(segment);
    }
  }
  const blocks = source.map((block) => {
    const matches = links.get(block.id) || [];
    const groupIds = matches.length
      ? [...new Set(matches.flatMap((m) => m.ids))]
      : [block.id];
    // Each page displays the shared translation at its first source block.
    const pageStart = (m) => m.ids.find((id) => byId.get(String(id)).page === block.page);
    const displayed = matches.filter((m) => pageStart(m) === block.id);
    return {
      ...block,
      groupIds,
      translation: matches.map((m) => m.text).join("\n\n"),
      displayBlockId: displayed.length || !matches.length ? block.id : pageStart(matches[0]),
      displayText: displayed.map((m) => m.text).join("\n\n"),
      // A legacy paragraph may combine a translated fragment and a fragment
      // needing review. Keep the stricter flag on the entire displayed text.
      preservedReason:
        displayed.find((segment) => translationReview(segment.preservedReason))
          ?.preservedReason ?? displayed[0]?.preservedReason,
    };
  });
  const failedPages = artifact?.data?.failedPages;
  return {
    blocks, segments, unmatched,
    partial: artifact?.status === "PARTIAL",
    failedPages: Number.isSafeInteger(failedPages) && failedPages > 0 ? failedPages : 0,
  };
}

const checks = [
  ["代码", /```[\s\S]*?```|`[^`\n]+`/g],
  ["公式", /\$\$[\s\S]*?\$\$|\\\[[\s\S]*?\\\]|\\\([\s\S]*?\\\)|\$[^$\n]+\$/g],
  ["引文", /\[\d+(?:[,;–—\-\s]+\d+)*]/g],
  ["数字", /[-+−]?\d+(?:[.,]\d+)*(?:[Ee][-+]?\d+)?/g],
  [
    "单位",
    /(?<=\d)\s*(?:[%‰℃°]|(?:[pnumμµkMG]?Hz|[pnumμµk]?s|[kcmnμµ]?m|[kmμµ]?g|[kMGT]?B|[mμµ]?V|[mkM]?W|[mkM]?Pa|[mμµ]?L|h|min|dB|K|eV|fps|FLOPs)(?:\/[a-zA-Z]+)?(?![a-zA-Z]))/g,
  ],
];

export function translationReview(reason) {
  if (reason === "REVIEW_LAYOUT") return "版面顺序存疑，请核对原件";
  if (reason === "REVIEW_QUANTITY") return "数字、单位或型号存疑，请核对原件";
  if (reason === "REVIEW_SCOPE") return "实验条件或语义存疑，请核对原件";
  return "";
}

export function exportCheck({ blocks, segments, unmatched, partial, failedPages }) {
  const problems = [];
  const review = blocks.filter((b) => translationReview(b.preservedReason));
  if (review.length) {
    const pages = [...new Set(review.map((b) => b.page))];
    problems.push(`${review.length} 段保留原文，请核对第 ${pages.slice(0, 8).join("、")} 页${pages.length > 8 ? "等位置" : ""}`);
  }
  if ((partial && !review.length) || failedPages)
    problems.push(
      "部分译文 · " + (failedPages ? `原文有 ${failedPages} 页未能解析，` : "") + "仅包含已解析的段落",
    );
  const missing = blocks.filter((b) => b.text?.trim() && !b.translation);
  if (missing.length) problems.push("漏译 " + missing.length + " 段");
  if (unmatched) problems.push("无法对齐 " + unmatched + " 个译段");
  // Compare repeated literals with multiplicity, not just membership. Combining
  // connected segments allows many-to-many pairs without duplicating literals.
  const adjacent = new Map();
  for (const segment of segments)
    for (const id of segment.ids) {
      if (!adjacent.has(id)) adjacent.set(id, []);
      adjacent.get(id).push(segment);
    }
  const visited = new Set();
  const source = new Map(blocks.map((b) => [b.id, b.text]));
  const affected = new Set();
  for (const id of adjacent.keys()) {
    if (visited.has(id)) continue;
    const ids = new Set([id]),
      linked = new Set();
    for (const next of ids) {
      visited.add(next);
      for (const segment of adjacent.get(next)) {
        if (linked.has(segment)) continue;
        linked.add(segment);
        for (const other of segment.ids) ids.add(other);
      }
    }
    const original = [...ids].map((key) => source.get(key)).join("\n");
    const translation = [...linked].map((s) => s.text).join("\n");
    for (const [label, pattern] of checks) {
      const tokens = (text) =>
        (text.match(pattern) || [])
          .map((s) => s.trim())
          .sort()
          .join("\n");
      if (tokens(original) !== tokens(translation)) affected.add(label);
    }
  }
  if (affected.size)
    problems.push([...affected].join("、") + "与原文不一致，请对照原文核查");
  return problems;
}

export function translationMarkdown(groups, warnings) {
  const entries = new Map();
  for (const segment of groups.segments) {
    const id = segment.ids[0];
    if (!entries.has(id)) entries.set(id, []);
    entries.get(id).push(segment);
  }
  const lines = warnings.length
    ? ["> 译文待核对 · " + warnings.join("。") + "\n"]
    : [];
  // Match ProtectedTranslation.BlockLiterals on source lines. Keep all location
  // and review notes outside the literal, including when a translation is missing.
  let close = "";
  const literal = [];
  for (const block of groups.blocks) {
    const text = (block.text || "").trim();
    const inside = !!close;
    if (!inside) {
      const fence = text.match(/^`{3,}|^~{3,}/)?.[0];
      if (fence && !text.includes(fence, fence.length)) close = fence;
      else if (text.startsWith("$$") && !text.includes("$$", 2)) close = "$$";
      else if (text.startsWith("\\[") && !text.includes("\\]")) close = "\\]";
    }
    const content = close ? literal : lines;
    const part = entries.get(block.id) || [];
    const note = "<!-- " + block.id + " / page " + (block.page || 1) + " -->";
    if (!block.translation) {
      lines.push(note, "（该段漏译，以下为原文）");
      content.push(block.text || "");
    } else if (part.length) {
      lines.push(note);
      for (const row of part) {
        if (row.ids.length > 1)
          lines.push("<!-- 对应原文段组 " + row.ids.join(", ") + " -->");
        const review = translationReview(row.preservedReason);
        if (review) lines.push("> 原样保留 · " + review);
        content.push(row.text);
      }
    }
    if (warnings.length && block.translation)
      lines.push(
        "> 核对原文 · " + String(block.text || "").replaceAll("\n", "\n> "),
      );
    if (inside && (close === "$$" || close === "\\]"
      ? text.endsWith(close)
      : text.startsWith(close) && /^`+$|^~+$/.test(text))) {
      lines.push(literal.join("\n"));
      literal.length = 0;
      close = "";
    }
  }
  if (literal.length) lines.push(literal.join("\n"));
  return lines.join("\n\n");
}

export function citationMatches(marker, references) {
  const target =
    marker.targetReferenceId || marker.referenceId || marker.target;
  if (target)
    return references.filter(
      (ref) => String(ref.id) === String(target).replace(/^#/, ""),
    );
  const labels = String(marker.label || marker.text || "")
    .replace(/[\[\]()]/g, "")
    .split(/[,，]/)
    .map((s) => s.trim())
    .filter(Boolean);
  return references.filter((ref) =>
    labels.some((value) => {
      if (value === String(ref.label)) return true;
      const range = value.match(/^(\d+)\s*[-–—]\s*(\d+)$/);
      if (!range || !/^\d+$/.test(String(ref.label))) return false;
      const low = Number(range[1]),
        high = Number(range[2]);
      return (
        high - low <= 100 &&
        Number(ref.label) >= low &&
        Number(ref.label) <= high
      );
    }),
  );
}

const canonical = (value) =>
  String(value || "")
    .trim()
    .replace(/\s+/g, " ")
    .toLowerCase();
const doi = (value) =>
  canonical(value).replace(/^https?:\/\/(?:dx\.)?doi.org\/|^doi:\s*/, "");
const arxiv = (value) =>
  canonical(value)
    .replace(/^arxiv:\s*/, "")
    .replace(/v\d+$/, "");
export function libraryMatches(reference, library, current) {
  const id =
    reference.libraryPaperId ||
    reference.targetVersionId ||
    reference.targetPaperId;
  return library.filter((item) => {
    if (item.id === current || item.archived || !item.fileRef) return false;
    if (id) return item.id === id;
    const targetDoi = doi(reference.doi),
      targetArxiv = arxiv(reference.arxivId);
    const candidateDoi = doi(item.doi || item.metadata?.doi);
    const candidateArxiv = arxiv(item.arxivId || item.metadata?.arxivId);
    if (targetDoi && candidateDoi && targetDoi !== candidateDoi) return false;
    if (targetArxiv && candidateArxiv && targetArxiv !== candidateArxiv)
      return false;
    if (targetDoi || targetArxiv)
      return Boolean(
        (targetDoi && targetDoi === candidateDoi) ||
        (targetArxiv && targetArxiv === candidateArxiv),
      );
    const title = canonical(reference.title || reference.titleCandidate);
    return Boolean(
      title && title === canonical(item.title || item.metadata?.title),
    );
  });
}

export function scrollCandidates(rows, y) {
  let nearest = Infinity;
  const distances = [];
  for (const { id, top, bottom } of rows) {
    if (!Number.isFinite(top) || !Number.isFinite(bottom) || bottom <= top)
      continue;
    const distance = Math.max(top - y, y - bottom, 0);
    nearest = Math.min(nearest, distance);
    distances.push({ id, distance });
  }
  return distances
    .filter((row) => row.distance <= nearest + 2)
    .map((row) => row.id);
}
