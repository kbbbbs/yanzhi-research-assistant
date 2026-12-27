const defaultLimit = 5;
export const referenceLimit = 20;
const priority = new Set(["METHOD_DEPENDENCY", "EXPERIMENTAL_COMPARISON"]);

// Retain the version displayed by the preview, even as the library polls for changes.
export function referencePlan(paperId, rows) {
  if (!Array.isArray(rows)) throw new Error("无法读取参考文献，请刷新后重试。");
  if (!rows.length) return { items: [], selected: [] };
  const pin = { paperId };
  for (const field of ["documentVersion", "parseRevision", "paperRevision"]) {
    const value = rows[0]?.[field];
    if (!Number.isSafeInteger(value) || value < 1)
      throw new Error("缺少原件版本或解析修订，请刷新后重试。");
    pin[field] = value;
  }
  const counts = new Map();
  for (const row of rows) {
    if (Object.keys(pin).some(key => row?.[key] !== pin[key]))
      throw new Error("参考文献版本不一致，请重新核对。");
    counts.set(row.id, (counts.get(row.id) || 0) + 1);
  }
  const items = rows.map(row => ({
    ...row,
    selectable: row.selectable === true && typeof row.id === "string" &&
      !!row.id.trim() && counts.get(row.id) === 1,
  }));
  const selected = items.filter(row => row.selectable && priority.has(row.category))
    .slice(0, defaultLimit).map(row => row.id);
  return { pin, items, selected };
}

export function referenceRequest(plan, ids) {
  if (!ids.length || ids.length > referenceLimit) return null;
  const available = new Set(plan.items.filter(row => row.selectable).map(row => row.id));
  if (!ids.every(id => available.delete(id))) return null;
  return { ...plan.pin, referenceIds: [...ids], maxPapers: Math.max(defaultLimit, ids.length), confirmed: true };
}

export function referenceAdditions(tasks, jobs) {
  return tasks.filter(task => task.type === "reference_import" && jobs.includes(task.id) &&
    ["SUCCEEDED", "PARTIAL"].includes(task.status))
    .flatMap(task => (task.result?.papers || []).map(paper => paper.id));
}
