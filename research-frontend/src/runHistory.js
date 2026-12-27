const finalStates = new Set(["SUCCEEDED","PARTIAL"]);

export function rerunApproval(id, preview, checked) {
  if (!checked || !id || preview?.runId !== id || preview.externalSearch !== false ||
      preview.canRun !== true || !preview.previewHash || !Array.isArray(preview.blockers) ||
      preview.blockers.length || ![preview.kept,preview.changed,preview.unavailable].every(Array.isArray) ||
      !(preview.kept.length + preview.changed.length)) return null;
  return {confirmed:true, previewHash:preview.previewHash};
}

export function scopeForDraft(draft, run) {
  const valid = !!draft.scopeId && !!draft.runId && run?.runId === draft.runId &&
    run.scopeId === draft.scopeId && finalStates.has(run.status) &&
    run.scopeValid === true && !run.readOnly;
  return {scopeId:draft.scopeId,runId:draft.runId,status:run?.status || "UNKNOWN",
    scopeValid:valid,readOnly:!valid};
}

export function destinations(tasks, excludedScope) {
  const scopes = new Map();
  for(const task of tasks || []) {
    if(task.type!=="verify_scope" || !finalStates.has(task.status) || task.result?.readOnly ||
       task.result?.scopeValid === false) continue;
    const scopeId = task.result?.scopeId || task.input?.scopeId;
    if (scopeId && scopeId !== excludedScope) scopes.set(scopeId,{scopeId,runId:task.id,date:task.createdAt});
  }
  return [...scopes.values()];
}
