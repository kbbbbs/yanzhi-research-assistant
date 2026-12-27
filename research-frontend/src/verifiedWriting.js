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
  if (line?.figure)
    throw new Error("图注须连同插图和原表一起核对，不能替换为普通核验句。");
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
  const captions = new Set(
    draft.lines?.filter((line) => line.figure).map((line) => line.lineId),
  );
  return {
    draftRev: draft.draftRev,
    lines: lines.map(({ lineId, lineRev, text, kind }) => {
      if (!text.trim()) throw new Error("请补充空白句子或删除该行。");
      if (kind != null && !["BODY", "CAPTION"].includes(kind))
        throw new Error("请选择正文或图注。");
      if (captions.has(lineId) && kind === "BODY")
        throw new Error("带图的图注不可改为正文。");
      return {
        ...(lineId ? { lineId, lineRev } : {}),
        text,
        ...(kind ? { kind } : {}),
      };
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
    return saved
      ? {
          ...saved,
          localId: line.localId,
          text: line.text,
          ...(!saved.figure && line.kind ? { kind: line.kind } : {}),
        }
      : line;
  });
}

// Restore only local edits. Figure identity and evidence come from the
// matching server revision, including for older caches that contain images.
export function restoreWritingRows(draft, rows) {
  const saved = new Map(draft.lines.map((line) => [line.lineId, line]));
  return rows.map(({ figure, ...edit }) => {
    const original = saved.get(edit.lineId);
    if (!original?.figure) return edit;
    return { ...original, localId: edit.localId, text: edit.text };
  });
}

// Each watcher owns its URL. Cleanup invalidates even an unresolved fetch.
export function mountDraftImage(projectId, fileRef, load, show) {
  let active = true;
  let url = "";
  async function fetchImage() {
    try {
      if (!projectId || !fileRef) return show("");
      const blob = await load(
        "/projects/" +
          encodeURIComponent(projectId) +
          "/files/" +
          encodeURIComponent(fileRef),
      );
      if (!active) return;
      if (!blob.size || blob.type !== "image/png") return show("");
      url = URL.createObjectURL(blob);
      show(url);
    } catch {
      if (active) show("");
    }
  }
  fetchImage();
  return () => {
    active = false;
    if (url) URL.revokeObjectURL(url);
  };
}

export function canEditHistory(run, historical) {
  return !historical && !run?.readOnly && run?.scopeValid === true;
}

// Never use the server's latest revision to interpret edits made against an older snapshot.
export function copyRequest(draft, name, local, targetScopeId) {
  const title = name?.trim();
  if (!title || Array.from(title).length > 200)
    throw new Error("请输入 1–200 字的副本标题。");
  const draftRev = local ? local.draftRev : draft.draftRev;
  if (
    !draft.draftId ||
    !Number.isSafeInteger(draftRev) ||
    draftRev < 1 ||
    draftRev > draft.draftRev ||
    (local && !Array.isArray(local.rows))
  )
    throw new Error("无法确认本地稿的原始修订。");
  return {
    title,
    draftRev,
    ...(local
      ? editPayload(
          draftRev === draft.draftRev ? draft : { draftRev },
          local.rows,
        )
      : {}),
    ...(targetScopeId && targetScopeId !== draft.scopeId
      ? { scopeId: targetScopeId }
      : {}),
  };
}

// The original saved line carries the authoritative evidence list. A local edit
// can hide a citation but can never add new evidence or grant verified status.
export function localReferences(draft, rows) {
  if (!draft?.references?.length) return [];
  const byLine = new Map(draft.lines.map((l) => [l.lineId, l]));
  const byEvidence = new Map();
  for (const ref of draft.references) {
    for (const location of ref.locations || []) {
      if (!location.evidenceId) continue;
      const list = byEvidence.get(location.evidenceId) || [];
      list.push({ ref, location });
      byEvidence.set(location.evidenceId, list);
    }
  }
  const used = new Map();
  for (const line of rows) {
    const original = byLine.get(line.lineId);
    if (
      !original ||
      original.text !== line.text ||
      original.status !== "VERIFIED"
    )
      continue;
    for (const id of original.evidenceIds || []) {
      for (const { ref, location } of byEvidence.get(id) || []) {
        if (!used.has(ref.workId))
          used.set(ref.workId, { ...ref, locations: [] });
        const locations = used.get(ref.workId).locations;
        if (!locations.includes(location)) locations.push(location);
      }
    }
  }
  return [...used.values()];
}

export function reviewRequest(run, fields, outline) {
  if (!run?.scopeId || !canEditHistory(run, false))
    throw new Error("核验范围已变化，请刷新后再起草。");
  if (
    outline &&
    (outline.mode !== "REVIEW_PLAN" ||
      !outline.outlineId ||
      outline.scopeId !== run.scopeId)
  )
    throw new Error("请确认当前范围的综述提纲。");
  const { idea, abstract } = newDraft(
    { ...fields, title: "综述" },
    run.scopeId,
  );
  return {
    mode: outline ? "REVIEW" : "REVIEW_PLAN",
    scopeId: run.scopeId,
    confirmed: true,
    ...(idea ? { idea } : {}),
    ...(abstract ? { abstract } : {}),
    ...(outline ? { outlineId: outline.outlineId } : {}),
  };
}

export function reviewProposal(reply, input) {
  const plan = input.mode === "REVIEW_PLAN";
  if (
    !reply ||
    reply.mode !== input.mode ||
    reply.scopeId !== input.scopeId ||
    reply.status !== "UNVERIFIED" ||
    reply.externalCalls !== 0 ||
    !reply.outlineId?.trim() ||
    (plan
      ? !!reply.body
      : reply.outlineId !== input.outlineId || !reply.body?.trim()) ||
    !Array.isArray(reply.components) ||
    !reply.components.length ||
    reply.components.some((c) => !Array.isArray(c?.papers) || !c.papers.length)
  )
    throw new Error("综述与当前确认的提纲或范围不符，已保留原稿。");
  return reply;
}
