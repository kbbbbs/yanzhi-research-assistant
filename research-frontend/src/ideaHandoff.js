import { row, types, quantifiers } from "./verificationClaims.js";

export function graphVersions(data) {
  return [...new Set((data?.nodes || []).flatMap(n => (n.versions || []).map(v => v.versionId)))];
}

export function confirmedScope(base, additions, papers) {
  const ids = [...new Set([...base, ...additions])];
  if (!ids.length || ids.length > 100) throw new Error("请选择 1 至 100 个版本。");
  const ready = new Set(papers.filter(p => !p.archived && ["READY", "PARTIAL"].includes(p.status)).map(p => p.id));
  if (ids.some(id => !ready.has(id))) throw new Error("选文已变化，请核对归档和解析状态。");
  return ids;
}

// Reader and claim endpoints measure offsets in Unicode code points.
export function reviewedAnchor(citation) {
  const { versionId, parseRev, blockId, page } = citation;
  const start = citation.codePointStart ?? citation.start, end = citation.codePointEnd ?? citation.end;
  if (!versionId || !Number.isInteger(parseRev) || parseRev < 1 || !blockId ||
      !Number.isInteger(start) || !Number.isInteger(end) || start < 0 || end <= start)
    throw new Error("原文位置不完整，请重新定位。");
  return { versionId, parseRev, blockId, ...(page > 0 ? {page} : {}), start, end };
}

export function groupDraft(group, papers, ids) {
  if (group?.state !== "CONFIRMED" || !group.members?.length ||
      !Object.hasOwn(types, group.claimType) || !Object.hasOwn(quantifiers, group.quantifier))
    throw new Error("请先核对并确认这组设想。");
  const selected = confirmedScope(ids, [], papers);
  const sources = group.members.map(({origin, quote}) => {
    const anchor = reviewedAnchor(origin);
    const paper = papers.find(item => item.id === anchor.versionId);
    if (!selected.includes(anchor.versionId) || paper?.parseRevision !== anchor.parseRev ||
        !quote?.trim() || Array.from(quote).length !== anchor.end - anchor.start)
      throw new Error("来源或原文修订已变化，请重新发现设想。");
    return { anchor, quote };
  });
  return { ...row(), text:group.question, claimType:group.claimType, quantifier:group.quantifier,
    conditions:{versionIds:[], ...group.conditions}, sources, sourceId:sources[0].anchor.versionId,
    blockId:sources[0].anchor.blockId };
}

export function visibleIdeas(groups, category) {
  return groups.filter(g => {
    if (g.state === "EXCLUDED") return category === "excluded";
    if (g.category === "COVERED") return category === "covered";
    return category === "pending";
  });
}
