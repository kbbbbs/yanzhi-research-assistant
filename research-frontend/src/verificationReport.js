const titles = { INITIAL: "初核", FINAL: "终检", SUPPORTED: "支持", REFUTED: "反驳", CONFLICT: "证据冲突", INCOMPARABLE: "不可直接比较", INSUFFICIENT: "证据不足", PENDING: "待核", FOR: "支持", AGAINST: "反证", CONTEXT: "上下文" };

import { evidenceScope } from "./supplementScope.js";

function field(value) {
  if (value == null || value === "") return "未记录";
  return String(value).replace(/[\r\n\t]+/g, " ").replace(/&/g, "&amp;").replace(/</g, "&lt;")
    .replace(/[\\\x60*_[\]()!#>|]/g, "\\$&");
}

function location(anchor) {
  const page = anchor.page > 0 ? "第 " + anchor.page + " 页" : "页码未记录";
  return [field(anchor.versionId), page, "块 " + field(anchor.blockId),
    "解析修订 " + field(anchor.parseRev), "字符范围 [" + field(anchor.start) + ", " + field(anchor.end) + ")"].join(" · ");
}

// Use only the frozen manifest. A current library title or position may have changed.
export function missingBatches(run) {
  const ids = run?.missingVersionIds;
  if (!ids?.length) return [];
  const pending = new Set(ids);
  const versions = new Map(run.versions.map(v => [v.versionId, v]));
  const titles = new Map((run.preparation || []).map(p => [p.versionId, p.title]));
  const batches = [];
  for (const { batch, versionIds } of run.batches || []) {
    const missing = [];
    for (const id of versionIds) {
      if (!versions.has(id) || !pending.delete(id)) continue;
      missing.push({ id, title: titles.get(id) || versions.get(id).title });
    }
    if (missing.length) batches.push({ batch, missing });
  }
  if (pending.size) throw new Error("未加载版本与冻结范围不一致，请刷新快照。");
  return batches;
}

export async function verificationReport(run, loadEvidence, isCurrent) {
  function requireCurrent() {
    if (!isCurrent()) throw new Error("当前查看的执行已变更，请重新下载。");
  }
  requireCurrent();
  if (!run?.runId || !run.scopeId || !Array.isArray(run.versions)) throw new Error("无法读取冻结范围，请刷新快照。");
  const versions = new Map(run.versions.map(v => [v.versionId, v]));
  const lines = ["# 核验结果", "", "执行编号 " + field(run.runId), "", "冻结范围 " + field(run.scopeId),
    "", "执行状态 " + field(run.status) + " · 核验规则 " + field(run.rules)];
  if (run.readOnly || run.scopeValid === false) lines.push("", "历史只读。采用前须重新核验。");
  if (run.initialScopeId) {
    lines.push("", "初核范围 " + field(run.initialScopeId) + " · " + run.initialVersions.length +
      " 份，终检范围 " + field(run.scopeId) + " · " + run.versions.length + " 份。");
    for (const v of run.supplement.added) lines.push("- 补检新增 " + field(v.versionId));
  }
  for (const warning of run.warnings || []) lines.push("", field(warning));
  const failed = missingBatches(run);
  if (failed.length) {
    lines.push("", "## 未加载的文献版本");
    for (const { batch, missing } of failed) {
      lines.push("", "第 " + field(batch) + " 批加载失败，以下 " + missing.length + " 份未计入已核数量。", "");
      for (const { id, title } of missing)
        lines.push("- " + field(id) + (title ? " · " + field(title) : ""));
    }
  }
  lines.push("", "## 所选文献版本", "");
  for (const v of run.versions) lines.push("- " + field(v.versionId) + " · 研究 " + field(v.workId)
    + " · 解析修订 " + field(v.parseRev) + (v.title ? " · " + field(v.title) : ""));
  const origins = run.origins || [], decisions = run.decisions || [];
  const ids = new Set([...(run.claims || []), ...origins, ...decisions].map(item => item.claimId).filter(Boolean));
  const cached = new Map();
  for (const id of ids) {
    const claim = origins.find(item => item.claimId === id);
    lines.push("", "## " + field(claim?.text || id), "", "命题编号 " + field(id), "");
    if (!claim?.origins?.length) lines.push("原句及定位未记录。");
    for (const anchor of claim?.origins || []) {
      if (anchor.versionId && !versions.has(anchor.versionId)) throw new Error("原句不在本次冻结范围。");
      lines.push("> " + field(anchor.quote), "", "出处 " + location(anchor), "");
      if (anchor.translation) lines.push("参考译文（仅供阅读） · " + field(anchor.translation), "");
    }
    for (const stage of ["INITIAL", "FINAL"]) {
      const records = decisions.filter(d => d.claimId === id && d.stage === stage);
      const d = records.sort((a, b) => (b.decisionRev || 0) - (a.decisionRev || 0))[0];
      lines.push("### " + titles[stage], "", d ? field(titles[d.verdict] || d.verdict) : "未记录", "");
      if (!d) continue;
      if (d.sentence) lines.push("核验句：" + field(d.sentence), "");
      if (Number.isInteger(d.checkedCount)) lines.push("已核 " + d.checkedCount + " / " + field(d.totalCount), "");
      if (d.gaps?.length) lines.push("证据缺口：" + d.gaps.map(field).join("；"), "");
      for (const evidenceId of new Set(d.evidenceIds || [])) {
        requireCurrent();
        if (!cached.has(evidenceId)) cached.set(evidenceId, await loadEvidence(evidenceId));
        requireCurrent();
        const e = cached.get(evidenceId), version = versions.get(e?.anchor?.versionId);
        if (!version || e.evidenceId !== evidenceId || e.scopeId !== evidenceScope(run,evidenceId,e.anchor?.versionId)
            || (run.initialScopeId && e.scopeId !== (stage === "INITIAL" ? run.initialScopeId : run.scopeId))
            || e.workId !== version.workId || e.anchor.parseRev !== version.parseRev)
          throw new Error("证据与本次范围或版本不符，请刷新快照。");
        lines.push("- " + field(titles[e.direction] || e.direction) + " · " + location(e.anchor),
          "", "> " + field(e.quote), "");
      }
    }
  }
  if (!ids.size) lines.push("", "命题、原句与判定未记录。");
  requireCurrent();
  return lines.join("\n") + "\n";
}
