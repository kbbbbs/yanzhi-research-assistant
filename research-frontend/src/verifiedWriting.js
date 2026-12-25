import { eligibility } from "./verificationClaims.js";

export function newDraft(fields, scopeId) {
  const title = fields.title?.trim();
  if (!title) throw new Error("请输入草稿标题。");
  const body = { title, scopeId };
  for (const [field, max, label] of [
    ["idea", 6000, "研究想法"],
    ["abstract", 3000, "摘要"],
    ["body", Infinity, "正文"],
  ]) {
    const text = fields[field] || "";
    if (Array.from(text).length > max)
      throw new Error(label + "不能超过 " + max + " 字。");
    if (text.trim()) body[field] = text;
  }
  return body;
}
function allowed(d, run) {
  return (
    !run.readOnly &&
    ["SUCCEEDED", "PARTIAL"].includes(run.status) &&
    d &&
    eligibility(d, run.scopeValid) &&
    d.claimId &&
    d.claimRev > 0 &&
    d.decisionRev > 0 &&
    d.evidenceIds?.length
  );
}
export function candidateRows(records, run) {
  return records
    .map(({ final }, i) => ({ number: i + 1, decision: final }))
    .filter(({ decision }) => allowed(decision, run));
}
export function insertPayload(run, draft, selected, afterLineId) {
  if (!selected.length || !run.artifactRev || run.scopeId !== draft.scopeId)
    throw new Error("请核对终检版本、范围与所选句子。");
  if (afterLineId && !draft.lines.some((l) => l.lineId === afterLineId))
    throw new Error("插入位置已变化，请刷新草稿。");
  const seen = new Set(draft.lines.map((l) => l.text.trim()));
  const ids = new Set();
  return {
    draftRev: draft.draftRev,
    runId: run.runId,
    scopeId: run.scopeId,
    artifactRev: run.artifactRev,
    ...(afterLineId ? { afterLineId } : {}),
    selected: selected.map((d) => {
      if (!allowed(d, run)) throw new Error("终检结果已失效，请重新核验。");
      if (seen.has(d.sentence.trim()) || ids.has(d.sentenceId))
        throw new Error("所选内容重复，请核对已写入的句子。");
      seen.add(d.sentence.trim());
      ids.add(d.sentenceId);
      const { claimId, claimRev, decisionRev, sentenceId, sentenceRev } = d;
      return { claimId, claimRev, decisionRev, sentenceId, sentenceRev };
    }),
  };
}
// A saved manual line can be rechecked only against exactly one eligible
// decision. Retain the server's line revision and omit the client's text.
export function recheckPayload(run, draft, decision, lineId) {
  const line = draft.lines.find((item) => item.lineId === lineId);
  if (
    !line ||
    !Number.isInteger(line.lineRev) ||
    line.lineRev < 1 ||
    !["INVALIDATED", "UNVERIFIED"].includes(line.status) ||
    line.text !== decision.sentence
  )
    throw new Error("正文或修订已变化，请保存后重新核对。");
  const request = insertPayload(
    run,
    { ...draft, lines: draft.lines.filter((l) => l.lineId !== lineId) },
    [decision],
  );
  Object.assign(request.selected[0], {
    replaceLineId: lineId,
    replaceLineRev: line.lineRev,
  });
  return request;
}
export function actualStatus(line, draft) {
  const original =
    line.lineId && draft?.lines.find((l) => l.lineId === line.lineId);
  if (!original) return "UNVERIFIED";
  if (original.text === line.text) return original.status;
  return original.status === "UNVERIFIED" ? "UNVERIFIED" : "INVALIDATED";
}
export function editPayload(draft, lines) {
  return {
    draftRev: draft.draftRev,
    lines: lines.map(({ lineId, lineRev, text }) => {
      if (!text.trim()) throw new Error("请补充空白句子或删除该行。");
      return lineId ? { lineId, lineRev, text } : { text };
    }),
  };
}
// Correlate transient rows by a UI-only ID. New server IDs follow the submitted
// order, which may already differ from the order in the editor.
export function reconcile(sent, current, ack) {
  if (sent.length !== ack.lines.length)
    throw new Error("保存结果的句数发生变化，请核对服务器版本。");
  const received = new Map(sent.map((l, i) => [l.localId, ack.lines[i]]));
  return current.map((line) => {
    const saved = received.get(line.localId);
    return saved ? { ...saved, localId: line.localId, text: line.text } : line;
  });
}
