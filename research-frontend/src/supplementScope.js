// Old executions reused one evidence ID across both stages. Expanded scopes must never do so.
export function evidenceScope(run, id, version) {
  if (!run.initialScopeId) return run.scopeId;
  const stages = new Set(run.decisions.filter(d => d.evidenceIds?.includes(id)).map(d => d.stage));
  if (stages.size === 1) {
    if (stages.has("INITIAL") && run.initialVersions?.some(v => v.versionId === version)) return run.initialScopeId;
    if (stages.has("FINAL") && run.versions?.some(v => v.versionId === version)) return run.scopeId;
  }
  throw new Error("证据与所属核验阶段不符，请刷新快照。");
}
