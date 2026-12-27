export function subscriptionTopic(input) {
  const query = input.trim();
  const count = Array.from(query).length;
  return { query, count, valid: count >= 1 && count <= 300 };
}

export function recommendationReasons(paper) {
  const reasons = Array.isArray(paper.reasons) ? paper.reasons.filter(Boolean) : [];
  return reasons.length ? reasons : [paper.reason || paper.recommendationReason].filter(Boolean);
}

// A failed refresh advances revision and updatedAt, but leaves the last successful input unchanged.
export function recommendationInputs(subscriptions, papers) {
  return JSON.stringify([
    subscriptions.filter(item => item.lastSuccessAt).map(item => [item.id, item.lastSuccessAt]),
    papers.filter(item => !item.archived).map(item => [item.id, item.revision]),
  ]);
}

// Only the newest request may publish. Repeated polls, including after a network
// failure, wait for changed inputs or an explicit retry rather than reranking.
export function createRecommendationLoader(load, render, report) {
  let previous, sequence = 0, pending;
  return {
    update(key, force = false) {
      if (!force && previous === key) return pending;
      previous = key;
      const current = ++sequence;
      pending = load().then(
        result => { if (current === sequence) render(result); },
        error => { if (current === sequence) report(error); },
      );
      return pending;
    },
    reset() {
      previous = pending = undefined;
      sequence++;
    },
  };
}
