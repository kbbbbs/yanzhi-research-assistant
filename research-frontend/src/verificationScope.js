export function splitBatches(count) {
  if (!Number.isInteger(count) || count < 1 || count > 100)
    throw new Error("请选择 1 至 100 份文献版本。");
  return Array.from({ length: Math.ceil(count / 30) }, (_, i) =>
    Math.min(30, count - 30 * i),
  );
}

export function selection(papers, ids) {
  splitBatches(ids.length);
  if (new Set(ids).size !== ids.length)
    throw new Error("同一版本不能重复选择。");
  const byId = new Map(papers.map((p) => [p.id, p]));
  return ids.map((versionId) => {
    const p = byId.get(versionId);
    if (
      !p ||
      p.archived ||
      !["READY", "PARTIAL"].includes(p.status) ||
      !p.indexVersion?.trim() ||
      !Number.isInteger(p.parseRevision) ||
      p.parseRevision < 1 ||
      !/^[a-f0-9]{64}$/.test(p.sha256)
    )
      throw new Error("所选文献未就绪或已归档，请在文献库核对解析状态。");
    return {
      versionId,
      workId: p.workId ?? p.id,
      workRev: p.workRev ?? 1,
      parseRev: p.parseRevision,
      indexRev: p.indexVersion,
      sha256: p.sha256,
    };
  });
}

export function scopeKey(projectId, pins) {
  return JSON.stringify([projectId, pins]);
}

export function originFromQuote(paper, block, quote) {
  const text = block?.text;
  const index = text?.indexOf(quote) ?? -1;
  if (!quote?.trim() || !block?.id || index < 0)
    throw new Error("请从上方原文中复制一段完整、连续的文字。");
  if (text.indexOf(quote, index + 1) !== -1)
    throw new Error("该句在本段出现多次，请增加上下文以定位原句。");
  const start = Array.from(text.slice(0, index)).length;
  const anchor = {
    versionId: paper.id,
    parseRev: paper.parseRevision,
    blockId: block.id,
    start,
    end: start + Array.from(quote).length,
  };
  if (Number.isInteger(block.page) && block.page > 0) anchor.page = block.page;
  return anchor;
}

export function confirmBody({ planId, planRev }) {
  return { confirmed: true, planId, planRev };
}
