export const types = {
  EXISTS: "有无实证",
  VALUE: "特定观测值",
  EFFECT: "效果比较",
  EFFICIENCY: "计算效率",
  RELATION: "学术关系",
};
export const quantifiers = {
  ANY: "至少一个研究",
  NAMED: "指定研究",
  GROUP: "共同趋势",
  ALL: "所列每个版本",
};
export const labels = {
  object: "研究对象",
  method: "研究方法",
  workType: "工作类型",
  dataset: "数据集",
  baseline: "对照基线",
  configuration: "控制条件",
  split: "数据划分",
  metric: "指标",
  tableNumber: "表号",
  unit: "单位",
  direction: "指标方向",
  target: "目标值",
  precision: "显示小数位",
  efficiencyType: "效率类型",
  environment: "测试环境",
  workload: "工作量",
  relationType: "关系类型",
  versionIds: "目标版本",
};
export const choices = {
  direction: { LOWER: "更低", HIGHER: "更高", EQUAL: "相等" },
  efficiencyType: {
    THEORY: "理论复杂度",
    TIME: "运行时间",
    THROUGHPUT: "吞吐",
    MEMORY: "显存",
  },
  relationType: { CITES: "引用", ADOPTS: "采用方法", RESPONDS: "直接回应" },
};
export function row() {
  return {
    text: "",
    claimType: "EXISTS",
    quantifier: "ANY",
    conditions: { workType: "实验", versionIds: [] },
    sources: [],
    sourceId: "",
    blockId: "",
    quote: "",
  };
}
export function splitQuestions(item) {
  const pieces = item.text
    .split(/(?<=[。！？?！；;])|\n+|并且|且(?=是否|有无|能否|更)/u)
    .map((x) => x.trim())
    .filter(Boolean);
  return pieces.map((text) => ({
    ...item,
    text,
    sources: [...item.sources],
    conditions: {
      ...item.conditions,
      versionIds: [...(item.conditions.versionIds || [])],
    },
  }));
}
export function mergeSources(sources) {
  const byAnchor = new Map();
  for (const source of sources) {
    const { versionId, parseRev, blockId, page, start, end } = source.anchor;
    const key = JSON.stringify([versionId, parseRev, blockId, page, start, end]);
    const previous = byAnchor.get(key);
    if (previous && previous.quote !== source.quote)
      throw new Error("同一位置的原文不一致，请重新选取。");
    if (previous?.translation && source.translation && previous.translation !== source.translation)
      throw new Error("同一原文存在不同参考译文，请分别保留或重新选取。");
    if (!previous || !previous.translation) byAnchor.set(key, source);
  }
  return [...byAnchor.values()];
}
export function fields({ claimType, quantifier, conditions }) {
  const required = [
    "object",
    ...{
      EXISTS: ["method", "workType"],
      VALUE: [
        "versionIds",
        "dataset",
        "configuration",
        "metric",
        "unit",
        "target",
        "precision",
      ],
      EFFECT: ["method", "baseline", "metric", "direction", "configuration"],
      EFFICIENCY: [
        "method",
        "efficiencyType",
        ...(conditions.efficiencyType === "THEORY"
          ? []
          : ["environment", "workload", "baseline", "direction"]),
      ],
      RELATION: ["versionIds", "relationType"],
    }[claimType],
  ];
  const hasTable =
    ["VALUE", "EFFICIENCY"].includes(claimType) &&
    String(conditions.tableNumber || "").trim();
  if (
    (hasTable || ["NAMED", "ALL"].includes(quantifier)) &&
    !required.includes("versionIds")
  )
    required.push("versionIds");
  const optional = {
    EXISTS: [],
    VALUE: ["method", "split", "tableNumber"],
    EFFECT: ["dataset", "split", "unit"],
    EFFICIENCY: [
      ...(conditions.efficiencyType === "THEORY"
        ? ["baseline", "direction"]
        : []),
      "metric",
      "tableNumber",
      "unit",
      "dataset",
      "configuration",
    ],
    RELATION: [],
  }[claimType];
  return { required, optional };
}
export function serialize(item, ids, draft = false) {
  const { text, claimType, quantifier, sources } = item;
  if (!text.trim() || Array.from(text.trim()).length > 4000)
    throw new Error("核验问题须为 1 至 4000 个字符。");
  if (
    !sources.length ||
    sources.some((s) => !s.anchor || !ids.includes(s.anchor.versionId))
  )
    throw new Error("原句缺失或超出当前范围，请重新选取。");
  const { required, optional } = fields(item);
  const conditions = {};
  for (const field of [...required, ...optional]) {
    const value = item.conditions[field];
    if (field === "versionIds") {
      const versions = value || [];
      if (
        versions.length !== new Set(versions).size ||
        versions.some((v) => !ids.includes(v))
      )
        throw new Error("请核对目标版本，避免重复或超出范围。");
      if (!draft && claimType === "RELATION" && versions.length !== 2)
        throw new Error("请依次勾选发起方和目标文献。");
      if (versions.length) conditions.versionIds = [...versions];
    } else if (String(value ?? "").trim()) {
      if (
        field === "tableNumber" &&
        !/^[1-9][0-9]*$/.test(String(value).trim())
      )
        throw new Error("表号须为正整数，例如 4。");
      if (field === "precision") {
        if (!/^\d+$/.test(value) || Number(value) > 2147483647)
          throw new Error("显示小数位须为非负整数。");
        conditions.precision = Number(value);
      } else conditions[field] = String(value).trim();
    }
    if (!(field in conditions) && required.includes(field) && !draft)
      throw new Error("请填写" + labels[field] + "。");
  }
  return {
    text: text.trim(),
    claimType,
    quantifier,
    conditions,
    origins: sources.map(({ anchor, translation }) => {
      if (translation === undefined || translation === "") return { ...anchor };
      if (typeof translation !== "string" || !translation.trim() || Array.from(translation).length > 4000)
        throw new Error("每段参考译文须为 1 至 4000 个字符，请重新选取。");
      return { ...anchor, translation };
    }),
  };
}
export function eligibility(d, scopeValid) {
  return Boolean(
    scopeValid === true &&
    d.stage === "FINAL" &&
    d.verdict === "SUPPORTED" &&
    d.adoptable === true &&
    d.sentence?.trim() &&
    d.sentenceId &&
    d.sentenceRev > 0,
  );
}
export function versionDelta(before, after) {
  const sets = (items) =>
    new Map(
      items.map((p) => [
        p.versionId,
        JSON.stringify([p.workId, p.workRev, p.parseRev, p.indexRev, p.sha256]),
      ]),
    );
  const old = sets(before),
    current = sets(after);
  const delta = { kept: [], changed: [], added: [], removed: [] };
  for (const [id, pin] of current)
    delta[
      !old.has(id) ? "added" : old.get(id) === pin ? "kept" : "changed"
    ].push(id);
  for (const id of old.keys()) if (!current.has(id)) delta.removed.push(id);
  return delta;
}
