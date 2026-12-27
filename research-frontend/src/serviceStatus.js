const services = [
  ["generation", "回答生成", "转到阅读与翻译，直接查看原文并摘录。"],
  ["planning", "任务规划", "在论文库选择文件，分步执行解析和阅读。"],
  ["embedding", "语义检索", "在论文库用题名或原文件名关键词检索。"],
  ["ocr", "OCR识别", "在阅读与翻译打开原页，人工补录缺失内容。"],
  ["chart", "科研绘图", "在科研绘图查看 CSV 数据预览并保留原表。"],
];

const labels = new Map([
  ["CONFIGURED_UNVERIFIED", "已配置，待验证"],
  ["MODEL_NOT_CONFIGURED", "未配置"],
  ["MODEL_DISABLED", "已停用"],
  ["MODEL_ENDPOINT_INVALID", "服务地址无效"],
  ["MODEL_BLOCKED", "模型不符合配置策略"],
  ["CHART_UNVERIFIED", "本地已安装，待验证"],
  ["CHART_MISSING", "本地绘图环境缺失"],
]);

const recent = new Map([
  ["RECENT_SUCCESS", "最近调用成功"],
  ["RECENT_FAILURE", "最近调用失败"],
  ["STALE", "记录已过期"],
]);

function timestamp(value) {
  if (typeof value !== "string" ||
      !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(value)) return null;
  return Number.isFinite(Date.parse(value)) ? value : null;
}

// Deliberately select displayable fields. Old backends may include free-form provider text.
export function statusCards(reply) {
  return services.map(([role, label, fallback]) => {
    const row = reply?.[role];
    const checkedAt = timestamp(row?.checkedAt);
    const configured = row?.status === (role === "chart" ? "CHART_UNVERIFIED" : "CONFIGURED_UNVERIFIED");
    const observation = configured && checkedAt && recent.has(row?.availability) && timestamp(row?.observedAt);
    const observedAt = observation && Date.parse(observation) <= Date.parse(checkedAt) ? observation : null;
    const state = observedAt ? recent.get(row.availability) : labels.get(row?.status) || "状态待更新";
    return { role, label, fallback, checkedAt, observedAt, state,
      success: !!observedAt && row.availability === "RECENT_SUCCESS" };
  });
}
