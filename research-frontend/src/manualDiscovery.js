export const sourceNames = {
  arxiv: "arXiv",
  openalex: "OpenAlex",
  semantic_scholar: "Semantic Scholar",
};

export function discoveryState(searched, loading, results, errors) {
  if (loading) return "loading";
  if (!searched) return "initial";
  if (errors.length) return "failed";
  return results.length ? "results" : "empty";
}

export function discoveryLink(value) {
  try {
    const url = new URL(value);
    if (
      url.protocol !== "https:" || url.username || url.password || url.port ||
      !url.hostname.includes(".") || /^[\d.]+$/.test(url.hostname) ||
      /\.(localhost|local)\.?$/.test(url.hostname)
    ) return "";
    return url.href;
  } catch {
    return "";
  }
}

// Pure projection. Import completion never modifies a frozen or selected scope.
export function pendingAdditions(original, incoming, papers) {
  const available = new Set(
    papers.filter(p => !p.archived && ["READY", "PARTIAL"].includes(p.status)).map(p => p.id),
  );
  return [...new Set(incoming)].filter(id => !original.includes(id) && available.has(id));
}

export function importLabel(task) {
  if (!task) return "";
  const result = task.result;
  if (result?.message) return result.message;
  if (result?.status === "FAILED") return "原件已入库，解析失败，请到文献库重试";
  if (result?.acquisition === "DUPLICATE_REVIEW") return "疑似同文异版，请核对版本";
  if (result?.status === "PARTIAL") {
    const action = result.acquisition === "ALREADY_IN_LIBRARY" ? "复用现有原件" : "原件已入库";
    return action + "，仅完成部分解析，请核对原页";
  }
  if (result?.acquisition === "ALREADY_IN_LIBRARY") return "已入库，复用现有原件";
  if (result?.acquisition === "IMPORTED") return "开放全文已入库";
  if (task.status === "FAILED") return "获取失败，可重试或补传原件";
  return task.step || task.status;
}
