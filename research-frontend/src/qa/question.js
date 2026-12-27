import { actionLimit } from "../researchHandoff.js";

export const safeSelection = (items) => [
  ...new Set((items || []).map((p) => (typeof p === "string" ? p : p?.id)).filter(Boolean)),
];

export function questionIssue(action, ids, text) {
  const range = actionLimit(action, safeSelection(ids).length);
  if (range) return range;
  const count = Array.from((text || "").trim()).length;
  if (count > 4000) return "问题不能超过 4000 字。";
  return action === "ask" && !count ? "请输入研究问题。" : "";
}

export function newPreview(runId) {
  return {
    runId,
    seq: 0,
    text: "",
    attempt: 1,
    firstMs: null,
    fallback: "",
    done: false,
    link: "connecting",
  };
}

const kinds = new Set(["DELTA", "RESET", "FALLBACK", "DONE"]);

// A preview is never a source. Replaying an existing sequence cannot add text.
export function applyEvent(state, event) {
  if (
    state.done ||
    !event ||
    event.runId !== state.runId ||
    !kinds.has(event.type) ||
    !Number.isSafeInteger(event.seq) ||
    event.seq <= state.seq ||
    (event.seq !== state.seq + 1 && event.type !== "RESET")
  )
    return state;
  const next = { ...state, seq: event.seq, link: "connected" };
  const text = typeof event.text === "string" ? event.text : "";
  if (event.attempt > 0) next.attempt = event.attempt;
  if (event.type === "RESET") {
    next.text = "";
    next.fallback = "";
  } else if (event.type === "DELTA") {
    if (
      text.trim() &&
      !state.text.trim() &&
      state.firstMs == null &&
      Number.isFinite(event.elapsedMs) &&
      event.elapsedMs >= 0
    )
      next.firstMs = event.elapsedMs;
    next.text += text;
  } else if (event.type === "FALLBACK") {
    next.fallback = text || "当前服务未提供流式响应，正在等待完整结果。";
  } else {
    next.done = true;
    next.link = "done";
  }
  return next;
}

// One active subscription and one retry timer per mounted question. Replay starts
// at the last contiguous sequence and cannot consume a late callback after cancel.
export function followPreview({ taskId, subscribe, snapshot, changed, schedule = setTimeout }) {
  let state = newPreview(taskId),
    active = true,
    needSnapshot = false,
    timer,
    stream;
  function publish(next) {
    state = next;
    changed(state);
  }
  async function start() {
    if (!active || state.done) return;
    const current = new AbortController();
    stream = current;
    const mine = () => active && stream === current && !current.signal.aborted;
    publish({ ...state, link: state.seq ? "reconnecting" : "connecting" });
    try {
      if (needSnapshot) {
        const data = await snapshot(taskId, current.signal);
        if (!mine()) return;
        const seq = data?.lastSeq ?? data?.answerSeq;
        if (data?.id !== taskId || !Number.isSafeInteger(seq) || seq < state.seq)
          throw new Error("回答快照与任务不匹配");
        needSnapshot = false;
        const done = ["SUCCEEDED","PARTIAL","FAILED","CANCELLED"].includes(data.status);
        publish({ ...state, seq, done, link: done ? "done" : "reconnecting" });
        if (!done) timer = schedule(start, 3000);
        current.abort();
        return;
      }
      await subscribe(
        taskId,
        state.seq,
        (event) => {
          if (!mine() || state.done) return false;
          if (event?.runId !== taskId || event.seq <= state.seq) return true;
          if (snapshot && event.type !== "RESET" && (event.seq !== state.seq + 1 ||
              (event.type === "DELTA" && event.attempt && state.seq && event.attempt !== state.attempt))) {
            needSnapshot = true;
            return false;
          }
          if (needSnapshot) return false;
          const next = applyEvent(state, event);
          if (next === state) {
            current.abort();
            return false;
          }
          if (state.incomplete && event.type === "DELTA") {
            next.text = "";
            next.firstMs = null;
          }
          if (event.type === "RESET") next.incomplete = false;
          publish(next);
          return !next.done;
        },
        current.signal,
      );
    } catch (err) {
      if (mine() && snapshot && err?.status === 409) needSnapshot = true;
      if (mine() && ([401, 403, 404].includes(err?.status) || err?.code === "STALE_CONTEXT")) {
        current.abort();
        publish({ ...state, link: "unavailable" });
        return;
      }
    }
    current.abort();
    if (!active || state.done) return;
    if (needSnapshot && !state.incomplete) {
      publish({ ...newPreview(taskId), seq:state.seq, incomplete:true, link:"reconnecting" });
      return start();
    }
    publish({ ...state, link: "reconnecting" });
    timer = schedule(start, 3000);
  }
  start();
  return () => {
    active = false;
    clearTimeout(timer);
    stream?.abort();
  };
}

const positive = (n) => Number.isSafeInteger(n) && n > 0;
const unique = (ids) => [...new Set((ids || []).filter(Boolean))];

// These destinations are only for the reader. Never promote a partial quote to
// an anchor accepted by originalChoices or the manuscript preview.
function readingParts(src, check) {
  const { paperId, parseRevision, page, text, anchors, sourceBlockIds } = src;
  const { readingAnchors: parts, quote } = check;
  const changed = (item) =>
    (item.versionId != null && item.versionId !== paperId) ||
    (item.parseRev != null && item.parseRev !== parseRevision) ||
    ["paperId", "parseRevision", "page", "indexVersion", "documentVersion", "sourceVersion", "sha256"]
      .some(key => item[key] != null && item[key] !== src[key]);
  if (
    !Array.isArray(parts) || parts.length < 2 || !Array.isArray(anchors) ||
    !Array.isArray(sourceBlockIds) || sourceBlockIds.length !== anchors.length ||
    new Set(sourceBlockIds).size !== anchors.length || parts.length > anchors.length ||
    !paperId || !positive(parseRevision) || !positive(page) ||
    !positive(check.citation) || (src.label != null && src.label !== check.citation) ||
    typeof text !== "string" || typeof quote !== "string" || !quote.trim() ||
    changed(src) || changed(check) || (check.id != null && check.id !== src.id) ||
    anchors.map(block => block?.quote).join("\n") !== text
  ) return [];

  // Chunk offsets are UTF-16 indices, while offsets inside a block count code points.
  const start = text.indexOf(quote);
  const end = start + quote.length;
  if (
    start < 0 || text.lastIndexOf(quote) !== start ||
    (check.quoteStart != null && check.quoteStart !== start) ||
    (check.quoteEnd != null && check.quoteEnd !== end)
  ) return [];
  const sameSource = (part) =>
    part?.versionId === paperId && part.parseRev === parseRevision && part.page === page && !changed(part);
  const locations = [];
  let offset = 0;
  for (const [i, block] of anchors.entries()) {
    if (
      !sameSource(block) || typeof block.quote !== "string" || !block.quote.trim() ||
      typeof block.blockId !== "string" || !block.blockId.trim() || block.blockId !== sourceBlockIds[i] ||
      block.start !== 0 || block.end !== Array.from(block.quote).length
    ) return [];
    const from = Math.max(0, start - offset);
    const to = Math.min(block.quote.length, end - offset);
    offset += block.quote.length + 1;
    if (from >= to) continue;
    const part = parts[locations.length];
    if (
      !sameSource(part) || part.blockId !== block.blockId || part.quote !== block.quote.slice(from, to) ||
      !part.quote.trim() || part.start !== Array.from(block.quote.slice(0, from)).length ||
      part.end !== part.start + Array.from(part.quote).length
    ) return [];
    locations.push({
      paperId, versionId: paperId, parseRevision, parseRev: parseRevision, page,
      blockId: part.blockId, start: part.start, end: part.end, quote: part.quote,
    });
  }
  return locations.length === parts.length && locations.map(p => p.quote).join("\n") === quote
    ? locations : [];
}

export function sourceView(source, check) {
  const src = source || {};
  const multiple = check && Object.hasOwn(check, "readingAnchors");
  const anchor = multiple ? null : check ? check.anchor : src.anchor;
  const paperId = src.paperId || src.versionId || check?.paperId || anchor?.versionId;
  const parseRevision =
    src.parseRevision || src.parseRev || check?.parseRevision || anchor?.parseRev;
  const quote = check ? check.quote : src.quote || src.text || src.excerpt || src.content;
  const aligned = !!(
    typeof quote === "string" && quote.trim() &&
    anchor?.versionId &&
    anchor.versionId === paperId &&
    (!check?.paperId || check.paperId === paperId) &&
    (!check?.parseRevision || check.parseRevision === parseRevision) &&
    positive(anchor.parseRev) &&
    anchor.parseRev === parseRevision &&
    positive(anchor.page) &&
    anchor.blockId &&
    Number.isSafeInteger(anchor.start) &&
    anchor.start >= 0 &&
    positive(anchor.end) &&
    Array.from(quote).length === anchor.end - anchor.start
  );
  return {
    ...src,
    paperId,
    versionId: paperId,
    parseRevision,
    parseRev: parseRevision,
    page: (aligned && anchor.page) || src.page || src.pageNo || check?.page,
    blockId: (aligned && anchor.blockId) || src.blockId || check?.blockId,
    quote,
    anchor: aligned ? anchor : null,
    ...(check ? { anchors: [] } : {}),
    ...(multiple ? { readingParts: readingParts(src, check) } : {}),
    ...(aligned ? { start: anchor.start, end: anchor.end } : {}),
  };
}

function answerFailure(task) {
  if (String(task?.type).toLowerCase() !== "ask") return null;
  const result = task.result;
  const completed = ["SUCCEEDED", "COMPLETED"].includes(task.status);
  const failed = task.status === "FAILED" || (completed && result?.status === "FAILED");
  // Older snapshots recorded generation failures as successful empty answers.
  if (!failed && !(completed && result?.status === "NO_EVIDENCE")) return null;

  const last = result?.generationAttempts?.at(-1);
  const check = result?.claimChecks?.at(-1);
  // Budget exhaustion can stop the next attempt before it gets an audit row.
  const code = !last || check?.attempt >= last.attempt ? check?.code : null;
  const message = "本次未生成可采用的回答。请在科研任务中重试，或重新提问。";
  // Do not render raw provider errors, generated fragments or stale accepted claims.
  if (last?.status === "TIMED_OUT" || code === "GENERATION_TIMEOUT" || code === "BUDGET_EXHAUSTED")
    return { title: "回答生成超时", message };
  const attempt = last?.attempt ?? check?.attempt;
  const echoed = result?.claimChecks?.some(item =>
    item?.attempt === attempt && item?.submittedQuote === "支持该陈述的完整原句" &&
    ["中文事实", "缺失信息"].includes(item.text));
  if (echoed || last?.status === "INVALID_RESPONSE" || code === "INVALID_JSON" || code === "INVALID_SCHEMA")
    return { title: "回答格式错误", message };
  if (last?.status === "FAILED" || code === "GENERATION_FAILED")
    return { title: "回答生成失败", message };
  if (last?.status === "SOURCE_CHANGED" || code === "SOURCE_CHANGED")
    return { title: "来源已变化", message: "请刷新文献后重试，原有结果不能用于本次写入。" };
  return failed ? { title: "问答任务未完成", message } : null;
}

export function answerView(task) {
  const failure = answerFailure(task);
  const result =
    !failure && ["SUCCEEDED", "PARTIAL", "COMPLETED"].includes(task?.status) ? task.result : null;
  const citations = result?.citations || result?.evidence || [];
  const writable = !!(
    task?.id &&
    positive(task.revision) &&
    String(task.type).toLowerCase() === "ask" &&
    result &&
    ((task.status === "SUCCEEDED" && result.status === "ANSWERED") ||
      (task.status === "PARTIAL" && result.status === "PARTIAL"))
  );
  const claims = [],
    failures = [];
  for (const item of result?.claimChecks || []) {
    if (item.accepted !== true || item.code !== "ACCEPTED") {
      failures.push(item);
      continue;
    }
    const citation = citations[item.citation - 1];
    const source = sourceView(citation, item);
    claims.push({
      key: item.attempt + ":" + item.claimIndex,
      attempt: item.attempt,
      claimIndex: item.claimIndex,
      text: item.text,
      source,
      citation: item.citation,
      writable:
        writable &&
        item.adoptable === true &&
        !!citation &&
        !!source.anchor &&
        (citation.label == null || citation.label === item.citation) &&
        ["id", "documentVersion", "indexVersion"].every(
          (key) => item[key] == null || item[key] === citation[key],
        ) &&
        positive(item.attempt) &&
        positive(item.claimIndex),
    });
  }
  const counts = failure ? task.result : result;
  const coverage = [
    { label: "检索命中", ids: unique(counts?.hitPaperIds ?? citations.map((c) => c.paperId)) },
    {
      label: "实际支持",
      ids: unique(result?.supportedPaperIds ?? claims.map((c) => c.source.paperId)),
    },
    { label: "处理失败", ids: unique(counts?.failedPaperIds) },
  ];
  const comparisonNote =
    claims.length && typeof result?.comparisonNote === "string" ? result.comparisonNote.trim() : "";
  const modeLabel = {
    STREAM: "流式生成",
    NON_STREAM: "非流式响应",
    NONE: result?.generationAttempts?.length === 0 ? "未调用生成模型" : "未显示流式正文",
  }[result?.streamMode] || "";
  return {
    failure, claims, failures, coverage, comparisonNote, modeLabel,
    sources: citations.map((c) => sourceView(c)),
  };
}

export function previewRequest(task, keys, draft, afterLineId) {
  const eligible = answerView(task).claims.filter((c) => c.writable && keys.includes(c.key));
  if (
    !eligible.length ||
    eligible.length !== keys.length ||
    new Set(keys).size !== keys.length ||
    !draft?.draftId ||
    (draft.draftId !== "NEW" && !positive(draft.draftRev))
  )
    throw new Error("请重新检查所选事实句和目标草稿。");
  const body = {
    taskRev: task.revision,
    draftId: draft.draftId,
    draftRev: draft.draftRev,
    selected: eligible.map(({ attempt, claimIndex }) => ({ attempt, claimIndex })),
  };
  if (draft.draftId === "NEW") {
    if (draft.draftRev !== 0 || !draft.title?.trim()) throw new Error("请输入新草稿标题。");
    body.title = draft.title.trim();
  } else if (afterLineId) body.afterLineId = afterLineId;
  return body;
}

export function retryKey(cache, signature) {
  const key = JSON.stringify(signature);
  if (!cache.has(key)) cache.set(key, crypto.randomUUID());
  return cache.get(key);
}

export const comparisonFields = [
  ["task", "任务"],
  ["dataset", "数据集"],
  ["split", "样本划分"],
  ["method", "方法"],
  ["metric", "指标"],
  ["limitations", "局限"],
];

export function comparisonView(result) {
  const rows = (result?.rows || []).map((row) => ({
    ...row,
    cells: comparisonFields.map(([field, name]) => {
      const cell = row.cells?.[field];
      return {
        field,
        name,
        different: !!(cell?.different || result.differences?.includes(field)),
        value: cell?.reported && cell.value ? cell.value : "未报告",
        sources: cell?.reported
          ? (cell.sources || []).map((s) => sourceView({ title: row.title, ...s }))
          : [],
      };
    }),
  }));
  return {
    ...result,
    rows,
    canRank:
      result?.status === "COMPARABLE" &&
      result.canRank === true &&
      result.workCount > 1 &&
      !result.conflicts?.length &&
      !result.differences?.length,
  };
}

// Java source anchors are code-point offsets. Split only the original text;
// a model's summary, a retrieved chunk or a translated line cannot replace it.
export function originalChoices(source) {
  const blocks = source.anchors?.length ? source.anchors : source.anchor ? [source] : [];
  const choices = [];
  for (const block of blocks) {
    const quote = block.quote,
      anchor = block.anchor || block;
    const paperId = source.paperId || source.versionId,
      revision = source.parseRevision || source.parseRev;
    const verified = sourceView({ paperId, parseRevision: revision, anchor, quote });
    if (!verified.anchor || !quote) continue;
    let offset = 0;
    for (const part of quote.split(/(?<=[。！？!?])|(?<=\.)\s+(?=[A-Z])|(?<=\n)/u)) {
      if (!part) continue;
      const token = part.trim();
      const at = quote.indexOf(part, offset);
      if (at < 0) break;
      const start = anchor.start + Array.from(quote.slice(0, at + part.indexOf(token))).length;
      const end = start + Array.from(token).length;
      offset = at + part.length;
      if (!token) continue;
      const refined = {
        versionId: anchor.versionId,
        parseRev: anchor.parseRev,
        blockId: anchor.blockId,
        ...(anchor.page ? { page: anchor.page } : {}),
        start,
        end,
      };
      choices.push({
        ...refined,
        anchor: refined,
        quote: token,
        paperId: refined.versionId,
        parseRevision: anchor.parseRev,
        title: source.title || source.paperTitle,
      });
    }
  }
  return choices;
}

export function samePreview(task, payload, response) {
  if (!task || !payload || !response?.previewId) return false;
  const current = answerView(task).claims;
  return !!(
    response.previewId &&
    response.taskId === task.id &&
    payload.taskRev === task.revision &&
    payload.taskRev === response.taskRev &&
    payload.draftId === response.draftId &&
    payload.draftRev === response.draftRev &&
    payload.selected?.length &&
    response.lines?.length === payload.selected.length &&
    response.lines.every(
      (line) => line.text?.trim() && line.sources?.some((s) => s.quote?.trim()),
    ) &&
    payload.selected.every((item) =>
      current.some(
        (c) => c.writable && c.attempt === item.attempt && c.claimIndex === item.claimIndex,
      ),
    )
  );
}

export function canSave(task) {
  if (answerFailure(task)) return false;
  return !!(
    task?.id &&
    positive(task.revision) &&
    String(task.type).toLowerCase() === "ask" &&
    ((task.status === "SUCCEEDED" &&
      (task.result?.status === "NO_EVIDENCE" ||
        (task.result?.status === "ANSWERED" &&
          task.result.claimChecks?.some((item) =>
            item.accepted === true
              ? !item.anchor || item.adoptable !== true
              : !!item.message?.trim(),
          )))) ||
      (task.status === "PARTIAL" && task.result?.status === "PARTIAL"))
  );
}
