// This is an append-only preview. Only complete, equal text can be called
// unchanged. Pair nearby alternatives for inspection, never to replace a line.
function lines(text) {
  return (text || "").split(/\r?\n/).map(s => s.trim()).filter(Boolean);
}

function similar(a, b) {
  const title = text => text.match(/《(.+?)》/)?.[1];
  if (title(a) && title(a) === title(b)) return true;
  const prefix = Math.min(8, Math.floor(Math.min(a.length, b.length) / 2));
  return prefix >= 3 && a.slice(0, prefix) === b.slice(0, prefix);
}

export function reviewChanges(draft, fields, body) {
  const originals = draft ? draft.lines : [{ text: fields?.body }];
  const before = originals.filter(line => !line.figure && line.kind !== "CAPTION")
    .flatMap(line => lines(line.text))
    .map((text, index) => ({ before: text, oldNumber: index + 1 }));
  const after = body.split(/\r?\n\s*\r?\n/).flatMap((paragraph, group) =>
    lines(paragraph).map(text => ({ after: text, group })));
  const byText = new Map();
  for (const item of before) {
    if (!byText.has(item.before)) byText.set(item.before, []);
    byText.get(item.before).push(item);
  }
  const used = new Set();
  function pair(row, old, kind) {
    Object.assign(row, old, { kind, checked: false });
    used.add(old);
  }
  // Reserve exact matches first, including reordered paragraphs.
  after.forEach((row, index) => {
    row.newNumber = index + 1;
    const match = byText.get(row.after)?.shift();
    if (match) pair(row, match, "SAME");
  });
  for (let i = 0; i < after.length; i++) {
    const row = after[i];
    if (row.kind) continue;
    const left = after[i - 1]?.oldNumber;
    const right = after[i + 1]?.oldNumber;
    const adjacent = left && right === left + 2 ? before[left] : undefined;
    const prior = adjacent && !used.has(adjacent) ? adjacent :
      before.find(old => !used.has(old) && similar(old.before, row.after));
    if (prior) pair(row, prior, "CHANGED");
    else Object.assign(row, { kind: "ADDED", checked: !byText.has(row.after) });
  }
  return [...after, ...before.filter(item => !used.has(item))
    .map(item => ({ ...item, kind: "PRESERVED" }))];
}

export function selectedReview(rows) {
  const paragraphs = new Map();
  for (const row of rows) {
    if (!row.checked || !["ADDED", "CHANGED"].includes(row.kind)) continue;
    if (!paragraphs.has(row.group)) paragraphs.set(row.group, []);
    paragraphs.get(row.group).push(row.after);
  }
  return [...paragraphs.values()].map(lines => lines.join("\n")).join("\n\n");
}
