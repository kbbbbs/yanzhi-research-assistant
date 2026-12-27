// A scope expansion assigns new IDs to copied excerpts (SupplementScope.copyEvidence).
// Compare the frozen payload. Neither the ID nor matching words alone imply reuse.
function key(entry) {
  const { scopeId, evidenceId, ...payload } = entry;
  const a = payload.anchor;
  if (!scopeId || !payload.workId || !payload.quote?.trim() || !payload.role ||
      !payload.direction || !a?.versionId || !a.blockId || !Number.isInteger(a.parseRev) ||
      a.parseRev < 1 || !Number.isInteger(a.start) || !Number.isInteger(a.end) ||
      a.start < 0 || a.end <= a.start)
    throw new Error("原文定位或证据信息缺失，无法对照。");
  return JSON.stringify(payload, (_, value) =>
    value && typeof value === "object" && !Array.isArray(value)
      ? Object.fromEntries(Object.keys(value).sort().map(k => [k, value[k]]))
      : value);
}

// Keep version checks separate from reasons frozen for individual excerpts.
function reason(decision, versionId) {
  const checks = decision.checks?.filter(c => c.versionId === versionId);
  return checks?.length === 1 ? checks[0].reason : undefined;
}

function applySnapshot(snapshot, initial, diff, context) {
  const invalid = () => { throw new Error("依据变化与冻结快照不一致，无法确认逐条原因。"); };
  const { added, withdrawn, kept } = diff;
  const items = snapshot?.items;
  if (!Array.isArray(items) || snapshot.fromStage !== initial.stage ||
      snapshot.fromDecisionRev !== initial.decisionRev ||
      !snapshot.fromScopeId || !snapshot.toScopeId ||
      (context.previousRunId && snapshot.fromRunId !== context.previousRunId) ||
      (context.fromScopeId && snapshot.fromScopeId !== context.fromScopeId) ||
      (context.toScopeId && snapshot.toScopeId !== context.toScopeId) ||
      snapshot.kept !== kept.length || items.length !== added.length + withdrawn.length)
    invalid();
  const byId = new Map(items.map(item => [item?.evidenceId, item]));
  if (byId.size !== items.length) invalid();
  for (const row of [...kept, ...added, ...withdrawn]) {
    if ((row.before && row.before.scopeId !== snapshot.fromScopeId) ||
        (row.after && row.after.scopeId !== snapshot.toScopeId)) invalid();
    if (row.before && row.after) continue;
    const item = byId.get(row.entry.evidenceId);
    if (item?.versionId !== row.entry.anchor.versionId ||
        item.type !== (row.after ? "ADDED" : "WITHDRAWN") ||
        typeof item.reason !== "string" || !item.reason.trim()) invalid();
    row.reason = item.reason;
  }
}

export async function compareEvidence(initial, final, loadEvidence, current = () => true, context = {}) {
  const previous = context.previousRunId;
  const snapshot = previous ? final?.previousEvidenceChanges : final?.evidenceChanges;
  if (initial?.stage !== (previous ? "FINAL" : "INITIAL") || final?.stage !== "FINAL" ||
      (previous && !snapshot) || initial.comparisonUnavailable || final.comparisonUnavailable ||
      !initial.claimId || initial.claimId !== final.claimId ||
      initial.claimRev !== final.claimRev ||
      ![initial, final].every(d => Array.isArray(d.evidenceIds) &&
        d.evidenceIds.every(id => typeof id === "string" && id.trim())))
    throw new Error("初核与终检记录缺失或命题修订不一致，无法对照。");

  const entries = new Map();
  const ids = [...new Set([...initial.evidenceIds, ...final.evidenceIds])];
  for (let i = 0; i < ids.length; i += 4) {
    if (!current()) throw new Error("已切换核验记录。");
    const batch = ids.slice(i, i + 4);
    const loaded = await Promise.all(batch.map(id => loadEvidence(id)));
    loaded.forEach((entry, j) => {
      if (entry?.evidenceId !== batch[j]) throw new Error("证据编号不一致，无法对照。");
      entries.set(entry.evidenceId, entry);
    });
  }
  if (!current()) throw new Error("已切换核验记录。");

  const row = (before, after) => {
    const version = (before || after).anchor.versionId;
    return { entry: after || before, before, after,
      initialReason: reason(initial, version), finalReason: reason(final, version) };
  };
  const added = [], withdrawn = [], kept = [];
  const remaining = new Map();
  for (const id of new Set(initial.evidenceIds)) {
    const entry = entries.get(id);
    const identity = key(entry);
    if (!remaining.has(identity)) remaining.set(identity, []);
    remaining.get(identity).push(entry);
  }
  for (const id of new Set(final.evidenceIds)) {
    const after = entries.get(id);
    const before = remaining.get(key(after))?.shift();
    (before ? kept : added).push(row(before, after));
  }
  for (const group of remaining.values())
    for (const before of group) withdrawn.push(row(before));
  const diff = { added, withdrawn, kept };
  // Earlier reviews have no transition record. Their checks are not a
  // substitute for an excerpt-specific cause.
  if (snapshot) applySnapshot(snapshot, initial, diff, context);
  return diff;
}
