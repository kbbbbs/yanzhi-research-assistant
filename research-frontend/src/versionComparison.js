// Display-only defaults are separate from the explicit selection used to merge works.
export function comparisonCandidate(paper, others, candidateId = "") {
  const available = others.filter(
    (p) => !p.archived && p.id && p.id !== paper.id,
  );
  if (candidateId) return available.find((p) => p.id === candidateId) ?? null;
  const work = (p) => p.workId || p.id;
  const same = available.filter((p) => work(p) === work(paper));
  const ids = new Set(
    (paper.duplicateCandidates || []).map((c) => c.paperId || c.id),
  );
  const matches = same.length ? same : available.filter((p) => ids.has(p.id));
  const works = new Set(matches.map(work));
  if (works.size !== 1) return null;
  const preferred = available.filter((p) => p.preferred && works.has(work(p)));
  if (preferred.length === 1) return preferred[0];
  return matches.length === 1 && matches[0].preferred !== false
    ? matches[0]
    : null;
}

export function versionDate(paper) {
  const stamp = paper.metadata?.arxivStamp;
  const date = stamp?.date;
  if (
    stamp?.version &&
    stamp.version === paper.sourceVersion &&
    /^\d{4}-\d{2}-\d{2}$/.test(date)
  ) {
    const day = new Date(date);
    if (
      Number.isFinite(day.getTime()) &&
      day.toISOString().slice(0, 10) === date
    )
      return date;
  }
  return "日期待核";
}

const sentenceLimit = 320;
const rowLimit = 12;
const segmenter = new Intl.Segmenter("en", { granularity: "sentence" });

function collect(paper) {
  const sentences = [];
  let skipped = 0,
    truncated = false,
    scanned = 0;
  const all = Array.isArray(paper.blocks) ? paper.blocks : [];
  const heading = all
    .slice(0, 80)
    .findIndex(
      (b) =>
        b?.type === "heading" &&
        b.page === 1 &&
        /^(abstract|摘\s*要)$/iu.test(b.text?.trim()),
    );
  const blocks = heading < 0 ? all : all.slice(heading + 1);
  let open = null;
  const failedPages = Array.isArray(paper.failedPages) ? paper.failedPages : [];
  // Bound both the work of sentence segmentation and the alignment matrix.
  for (const block of blocks) {
    if (sentences.length >= sentenceLimit || ++scanned > 1500) {
      truncated = true;
      break;
    }
    const { text, page, id } = block || {};
    if (
      typeof text !== "string" ||
      !text.trim() ||
      !id ||
      !Number.isInteger(page) ||
      page < 1 ||
      text.length > 16000 ||
      failedPages.includes(page) ||
      ["header", "footer", "reference", "bibliography"].includes(block.type)
    ) {
      skipped++;
      open = null;
      continue;
    }
    // Intl returns UTF-16 boundaries. P06 uses code points, including for astral characters.
    let offset = 0;
    for (const { segment } of segmenter.segment(text)) {
      if (sentences.length >= sentenceLimit) {
        truncated = true;
        break;
      }
      const quote = segment.trim();
      const start = offset + segment.length - segment.trimStart().length;
      offset += Array.from(segment).length;
      if (!quote || quote.length > 1200) {
        skipped++;
        open = null;
        continue;
      }
      const part = {
        paperId: paper.id,
        parseRevision: paper.parseRevision,
        blockId: id,
        page,
        quote,
        start,
        end: start + Array.from(quote).length,
      };
      const continuation =
        open &&
        open.parts[0].page === page &&
        block.type === "paragraph" &&
        open.parts.at(-1).blockId !== id &&
        open.parts.length < 8 &&
        open.key.length + quote.length < 1200;
      const sentence = continuation
        ? open
        : { key: "", display: "", parts: [] };
      if (!continuation) sentences.push(sentence);
      const separator =
        /[\u3400-\u9fff]$/u.test(sentence.key) &&
        /^[\u3400-\u9fff]/u.test(quote)
          ? ""
          : " ";
      sentence.display = sentence.display
        ? sentence.display + separator + quote
        : quote;
      sentence.key = sentence.display.replace(/\s+/gu, " ");
      sentence.parts.push(part);
      open =
        block.type === "paragraph" && !/[.!?。！？]["’”）)]*$/u.test(quote)
          ? sentence
          : null;
    }
  }
  const pages = sentences.map((s) => s.parts[0].page);
  return {
    sentences,
    coverage: {
      count: sentences.length,
      first: pages.length ? Math.min(...pages) : null,
      last: pages.length ? Math.max(...pages) : null,
      failedPages,
      truncated,
      skipped,
      fromAbstract: heading >= 0,
    },
  };
}

// Line-oriented PDF parsers can split one sentence across blocks. Preserve the
// exact offsets of each fragment and send one changed fragment to the reader.
function sourceFragment(sentence, peer) {
  if (!sentence) return null;
  if (sentence.parts.length === 1) return sentence.parts[0];
  const target = sentence.parts.find(
    (part) => !peer?.key.includes(part.quote.replace(/\s+/gu, " ")),
  );
  return { ...(target || sentence.parts[0]), sentence: sentence.display };
}

// Align unchanged sentences in order. Within each changed run, juxtapose only
// observed text; a missing side is not proof that a claim was added or removed.
function align(a, b) {
  const lengths = Array.from(
    { length: a.length + 1 },
    () => new Uint16Array(b.length + 1),
  );
  for (let i = a.length - 1; i >= 0; i--) {
    for (let j = b.length - 1; j >= 0; j--) {
      lengths[i][j] =
        a[i].key === b[j].key
          ? lengths[i + 1][j + 1] + 1
          : Math.max(lengths[i + 1][j], lengths[i][j + 1]);
    }
  }
  const rows = [];
  let i = 0,
    j = 0;
  while (i < a.length || j < b.length) {
    if (i < a.length && j < b.length && a[i].key === b[j].key) {
      i++;
      j++;
      continue;
    }
    let x = i,
      y = j;
    while (i < a.length || j < b.length) {
      if (i < a.length && j < b.length && a[i].key === b[j].key) break;
      if (
        j === b.length ||
        (i < a.length && lengths[i + 1][j] >= lengths[i][j + 1])
      )
        i++;
      else j++;
    }
    while (x < i || y < j) {
      const current = x < i ? a[x++] : null,
        other = y < j ? b[y++] : null;
      rows.push({
        current: sourceFragment(current, other),
        other: sourceFragment(other, current),
      });
    }
  }
  return rows;
}

// Keep the sample useful when a lengthy addition precedes a changed result.
// Prefer paired passages sharing text, then restore their source order. This
// ranking only chooses excerpts, never establishes semantic equivalence.
function sample(rows) {
  if (rows.length <= rowLimit) return rows;
  function words(hit) {
    const raw = hit.sentence || hit.quote;
    return new Set(
      raw.toLowerCase().match(/\p{Script=Han}|[\p{L}\p{N}]+/gu) || [],
    );
  }
  const ranked = rows.map((row, index) => {
    if (!row.current || !row.other) return { index, score: -1 };
    const a = words(row.current),
      b = words(row.other);
    const common = [...a].filter((word) => b.has(word)).length;
    const sameWords = common === a.size && common === b.size;
    return {
      index,
      score: ((sameWords ? 0.1 : 1) * common) / Math.max(6, a.size + b.size),
    };
  });
  return ranked
    .sort((a, b) => b.score - a.score)
    .slice(0, rowLimit)
    .sort((a, b) => a.index - b.index)
    .map((item) => rows[item.index]);
}

function compareCollected(a, b) {
  const unavailable = !a.sentences.length || !b.sentences.length;
  const rows = unavailable ? [] : align(a.sentences, b.sentences);
  return {
    current: a.coverage,
    other: b.coverage,
    unavailable,
    rows: sample(rows),
    omitted: Math.max(0, rows.length - rowLimit),
  };
}

export function compareVersions(current, other) {
  return compareCollected(collect(current), collect(other));
}

export async function loadComparison(
  request,
  projectId,
  current,
  other,
  signal,
) {
  async function passages(paper) {
    if (!Number.isInteger(paper.parseRevision) || paper.parseRevision < 1)
      throw new Error("缺少解析修订，请先解析这两份原件。");
    const doc = await request(
      "/projects/" +
        encodeURIComponent(projectId) +
        "/papers/" +
        encodeURIComponent(paper.id),
      { signal },
    );
    if (
      !doc ||
      doc.id !== paper.id ||
      doc.archived ||
      (doc.projectId && doc.projectId !== projectId) ||
      doc.parseRevision !== paper.parseRevision ||
      (paper.sha256 && doc.sha256 !== paper.sha256)
    )
      throw new Error("版本或解析修订已变化，请刷新论文库后重新比较。");
    return collect(doc);
  }
  // Fetch sequentially so that two complete document structures need not be retained.
  const a = await passages(current);
  if (signal?.aborted) return null;
  return compareCollected(a, await passages(other));
}
