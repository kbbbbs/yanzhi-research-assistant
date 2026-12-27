import { selection } from "./verificationScope.js";

export const goalTypes = {
  VERIFY: { name: "核验进展", example: "后续研究是否报告过图像建模中的局部注意力实验？" },
  COMPARE: { name: "多文对比", example: "比较各篇论文的实验方法、数据划分与评价指标。" },
  REVIEW: { name: "准备综述", example: "拟定相关工作提纲，关注局部注意力在图像建模中的实证和局限。" },
};

export const searchSources = { arxiv: "arXiv", openalex: "OpenAlex" };

export function explicitGrants(goal, options = {}) {
  const local = { externalSearch: false, generation: [], embedding: [], ocr: [] };
  if (goal !== "VERIFY" || options.externalSearch !== true) return local;
  const queries = (options.queries || []).map((q) => q.trim());
  const sources = [...(options.sources || [])];
  const unsafe = /:\/\/|[\\@\x00-\x1f\x7f]|(?:^|\s)(?:[a-z]:\/|\/|~\/|\.{1,2}\/)|\b(?:bearer\s+|sk-|(?:token|api[_-]?key|password|secret)\s*[:=])/i;
  if (!queries.length || queries.length > 2 || queries.some(q => !q || q.length > 240 || unsafe.test(q)) ||
      new Set(queries.map(q => q.replace(/\s+/g," ").toLowerCase())).size !== queries.length)
    throw new Error("请填写 1 至 2 条不重复的公开检索词，每条最多 240 字符。请勿填写私有路径、网址或凭证。");
  if (!sources.length || sources.some((s) => !Object.hasOwn(searchSources, s)) ||
      new Set(sources).size !== sources.length)
    throw new Error("请选择允许查询的文献来源。");
  return { ...local, externalSearch: true, queries, sources };
}

export function researchInput({ projectId, goal, objective, papers, selectedIds, options }) {
  if (!Object.hasOwn(goalTypes, goal)) throw new Error("请重新选择研究任务。");
  const trimmed = objective.trim();
  if (!trimmed || Array.from(trimmed).length > 4000)
    throw new Error("研究目标须为 1 至 4000 个字符。");
  if (goal === "COMPARE" && (selectedIds.length < 2 || selectedIds.length > 30))
    throw new Error("多文对比需要选择 2 至 30 份版本。");
  const current = papers.filter((p) => !p.projectId || p.projectId === projectId);
  const versions = selection(current, selectedIds);
  return { goal, objective: trimmed, versions, grants: explicitGrants(goal, options) };
}

export function planRequest(input, claims, parentRunId, previous, targets = []) {
  const body = { ...input };
  if (input.goal === "VERIFY") {
    if (!claims?.length || claims.some((c) => !c.claimId || !Number.isInteger(c.claimRev) || c.claimRev < 1))
      throw new Error("请确认每条命题及其原文位置。");
    body.claims = claims.map(({claimId, claimRev}) => ({claimId, claimRev}));
    if (input.grants.externalSearch) {
      if (targets.length !== input.grants.queries.length || targets.some(i => !Number.isInteger(i) || !claims[i]))
        throw new Error("请选择每条补检词对应的命题。");
      body.supplementClaims = targets.map(i => claims[i].claimId);
    }
  }
  if (parentRunId) body.parentRunId = parentRunId;
  if (previous) {
    body.replacePlanId = previous.planId;
    body.expectedPlanRev = previous.planRev;
  }
  return body;
}

export function operationKeys(create = () => crypto.randomUUID()) {
  const pending = new Map();
  let running = false, revision = 0;
  return {
    for(path, body) {
      const fingerprint = JSON.stringify([path, body]);
      if (!pending.has(fingerprint)) pending.set(fingerprint, create());
      return pending.get(fingerprint);
    },
    clear() {
      ++revision;
      pending.clear();
    },
    // Keep the key for a network retry, but only one submit chain may be in flight.
    async run(project, action) {
      if (running) return;
      const version = revision, owner = project();
      running = true;
      try {
        return await action(() => version === revision && owner === project());
      } finally {
        running = false;
      }
    },
  };
}

const sameList = (a, b) => Array.isArray(a) && Array.isArray(b) &&
  a.length === b.length && a.every((v, i) => v === b[i]);

// Confirm only the response to the user's explicit selection and grants.
export function validatePreview(input, plan) {
  if (!plan?.planId || !Number.isInteger(plan.planRev) || plan.planRev < 1 ||
      !plan.scopeId || !Array.isArray(plan.steps) || !plan.steps.length ||
      plan.steps.some((step) => !step.stepId || !step.tool))
    throw new Error("计划信息不完整，请重新预览。");
  const mismatchedClaims = (input.claims || []).length !== (plan.claims || []).length ||
    (input.claims || []).some((item,i) => item.claimId !== plan.claims[i].claimId || item.claimRev !== plan.claims[i].claimRev);
  const ceiling = input.supplementClaims?.length && input.versions.length < 100
    ? 2 * (input.supplementClaims.length * input.grants.sources.length + 5) : 0;
  if (input.goal !== plan.goal || input.objective !== plan.objective || mismatchedClaims ||
      input.parentRunId !== plan.parentRunId || (plan.maxExternalCalls ?? 0) !== ceiling ||
      !sameList(input.supplementClaims ?? [], plan.supplementClaims ?? []) ||
      (input.replacePlanId && (input.replacePlanId !== plan.planId || input.expectedPlanRev + 1 !== plan.planRev)))
    throw new Error("计划目标、命题或关联执行已变化，请重新核对。");
  const changed = input.versions.length !== plan.versions?.length ||
    input.versions.some((v, i) => Object.keys(v).some((k) => plan.versions[i]?.[k] !== v[k]));
  const granted = plan.grants;
  if (changed || input.grants.externalSearch !== granted?.externalSearch ||
      !["generation", "embedding", "ocr"].every((k) => sameList(input.grants[k],granted[k])) ||
      !["sources", "queries"].every((k) => sameList(input.grants[k] ?? [],granted[k] ?? [])))
    throw new Error("计划范围或授权与当前选择不一致，请重新预览。");
}
