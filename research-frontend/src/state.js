export function normalizeList(value, key) {
  if (Array.isArray(value)) return value;
  if (Array.isArray(value?.[key])) return value[key];
  if (Array.isArray(value?.items)) return value.items;
  return [];
}

export function anchoredTranslation(source, artifact) {
  const translated =
    artifact?.data?.blocks ||
    artifact?.blocks ||
    artifact?.data?.translations ||
    artifact?.data?.segments ||
    [];
  const byId = new Map(
    translated.map((block) => [
      String(block.sourceBlockId || block.blockId || block.id),
      block.translation ||
        block.translatedText ||
        block.translated ||
        block.text ||
        "",
    ]),
  );
  return (source || []).map((block) => ({
    ...block,
    translation: byId.get(String(block.id)) || "",
  }));
}

export function isTerminalTask(task) {
  return ["SUCCEEDED", "FAILED", "PARTIAL", "CANCELLED", "COMPLETED"].includes(
    task?.status,
  );
}

export function conflictMessage(status) {
  return status === 409
    ? "草稿已有新版本。本地编辑已保留，请重新打开服务端版本后比较保存。"
    : "保存失败，本地编辑已保留，可重试。";
}

export function safeFigureSpec(spec) {
  if (!["table", "line", "bar", "radar", "radar3d"].includes(spec.kind))
    throw new Error("请选择支持的图表类型");
  return { ...spec, title: String(spec.title || "").slice(0, 300) };
}

const labels = {
  METADATA_ONLY: "仅元数据",
  UPLOADED: "已上传",
  PARSING: "解析中",
  PARTIAL: "部分完成",
  READY: "可阅读",
  FAILED: "失败",
  QUEUED: "排队中",
  RUNNING: "运行中",
  WAITING_INPUT: "待处理",
  SUCCEEDED: "已完成",
  COMPLETED: "已完成",
  CANCELLED: "已取消",
};
export function formatStatus(value) {
  return labels[value] || value || "待处理";
}

export function paperTitle(paper) {
  return paper.title || paper.metadata?.title || paper.filename || "未命名论文";
}

export function localKey(user, project, artifact) {
  return `research-draft:${user}:${project}:${artifact}`;
}

export function restoreDraft(local, remote) {
  if (typeof local?.content === "string") {
    return {
      content: local.content,
      revision: local.revision ?? remote.revision,
      recovered: true,
    };
  }
  return {
    content: remote.content || "",
    revision: remote.revision,
    recovered: false,
  };
}
