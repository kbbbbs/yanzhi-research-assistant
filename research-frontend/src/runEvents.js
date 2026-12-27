import { isTerminalTask } from "./state.js";

// Only selected public fields are rendered. Do not stringify provider data,
// URLs, credentials, filesystem paths or exception objects in the timeline.
export function safeLabel(value) {
  if (typeof value !== "string" || /(?:https?|file):\/\/|(?:[a-z]:[\\/]|\\\\|\/(?:home|Users|tmp|var|etc)\/)|\b(?:bearer\s+|authorization\s*:|(?:token|password|api[_-]?key|secret)\s*[:=]|sk-[\w-]{8,})/i.test(value))
    return "";
  return value.trim();
}

export function latestDecisions(decisions = []) {
  const byClaim = new Map();
  for (const d of decisions) {
    if (d.stage === "FINAL" || !byClaim.has(d.claimId)) byClaim.set(d.claimId, d);
  }
  return [...byClaim.values()];
}

export function pageGaps(preparation = []) {
  const reasons = { PAGE_FAILED: "识别失败", BLANK: "空白", NEEDS_REVIEW: "待复核" };
  return preparation.filter(p => p.missingPages?.length).map(p => ({
    versionId: safeLabel(p.versionId), title: safeLabel(p.title),
    message: p.missingPages.map(({ page, reason }) => "第 " + page + " 页" +
      (Object.hasOwn(reasons, reason) ? reasons[reason] : "状态未知")).join("、"),
  }));
}

export function runAction(action, run, keys, now = Date.now()) {
  const { status, attempt, runId, pendingId } = run;
  // Verification is ineligible for adoption while an external result is
  // unresolved. The only continuation allowed here closes the lookup.
  if (action !== "cancel" && (run.readOnly || (action !== "abandon" && run.scopeValid === false)))
    throw new Error("当前范围仅可查看，请重新核对来源。");
  const body = { attempt };
  if (action === "resume" && status === "WAITING_INPUT" && pendingId && Array.isArray(run.actions) &&
      run.actions.includes("CONFIRM") && Date.parse(run.deadline) > now) {
    Object.assign(body, { pendingId, confirmed: true });
  } else if (action === "abandon" && run.goal === "VERIFY" && status === "WAITING_INPUT" &&
      pendingId && Number.isInteger(run.planRev) && run.planRev > 0 && Number.isInteger(attempt) && attempt > 0 &&
      run.actions?.includes("ABANDON_SUPPLEMENT") && Date.parse(run.deadline) > now) {
    Object.assign(body, { pendingId, confirmed: true, planRev: run.planRev, decision: "ABANDON_SUPPLEMENT" });
  } else if (!(action === "retry" && run.retryable !== false && ["FAILED", "PARTIAL", "CANCELLED"].includes(status)) &&
             !(action === "cancel" && (["QUEUED", "RUNNING"].includes(status) ||
               status === "WAITING_INPUT" && run.actions?.includes("CANCEL")))) {
    throw new Error("任务状态已变化，请刷新后重试。");
  }
  const signature = JSON.stringify([runId, action, body]);
  if (!keys.has(signature)) keys.set(signature, crypto.randomUUID());
  return { method: "POST", headers: { "Idempotency-Key": keys.get(signature) }, body };
}

// Treat a truncated SSE frame as undelivered. Its sequence will be included
// in replay or in the next authoritative snapshot.
export async function readRunEvents(body, emit) {
  const reader = body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) return;
      buffer += decoder.decode(value, { stream: true });
      const frames = buffer.split(/\r?\n\r?\n/);
      buffer = frames.pop();
      for (const frame of frames) {
        const lines = frame.split(/\r?\n/);
        const data = lines.filter(s => s.startsWith("data:")).map(s => s.slice(5).trimStart());
        if (!data.length) continue;
        const event = JSON.parse(data.join("\n"));
        const id = lines.find(s => s.startsWith("id:"))?.slice(3).trim();
        if (!Number.isSafeInteger(event.seq) || id !== String(event.seq))
          throw new Error("事件序号不匹配");
        if (emit(event) === false) return;
      }
    }
  } finally {
    await reader.cancel().catch(() => {});
    reader.releaseLock();
  }
}

// Exactly one read or subscription and one pending retry per selected run.
// Never advance past a missing event. On END read the persisted result,
// instead of treating a progress message as the academic outcome.
export function followRun({
  runId, load, connect, changed, link = () => {}, schedule = setTimeout,
}) {
  const controller = new AbortController();
  const { signal } = controller;
  let timer, current;
  async function sync() {
    if (signal.aborted) return;
    try {
      const snapshot = await load(signal);
      if (signal.aborted) return;
      if (snapshot.runId !== runId) throw new Error("执行编号不匹配");
      if (current && (snapshot.attempt < current.attempt || snapshot.lastSeq < current.lastSeq))
        throw new Error("快照尚未同步");
      current = snapshot;
      changed(current);
      if (isTerminalTask(current)) {
        link("done");
        return;
      }
      link("ready");
      let refresh = false;
      await connect(current.lastSeq || 0, signal, event => {
        if (signal.aborted || refresh) return false;
        if (event.runId !== runId || event.seq <= current.lastSeq) return true;
        if (event.seq !== current.lastSeq + 1 || event.attempt !== current.attempt ||
            ["END", "RESULT", "INPUT_REQUIRED"].includes(event.type)) {
          refresh = true;
          return false;
        }
        // DELTA belongs to the separate generation preview. It must never
        // become a task result, a judgment or a citation in this view.
        const events = event.type === "DELTA" ? current.events : [...(current.events || []), event];
        current = { ...current, events, lastSeq: event.seq };
        if (event.payload?.status === "RUNNING") current.status = "RUNNING";
        changed(current);
        return true;
      }, () => { if (!signal.aborted) link("live"); });
      if (signal.aborted) return;
      if (refresh) return sync();
    } catch (error) {
      if (signal.aborted) return;
      if ([401, 403, 404].includes(error.status) || error.code === "STALE_CONTEXT") {
        link("unavailable");
        return;
      }
    }
    link("poll");
    timer = schedule(sync, 3000);
  }
  sync();
  return () => {
    clearTimeout(timer);
    controller.abort();
  };
}
