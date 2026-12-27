// The task channel owns status. Only the answer channel can supply unverified text.
const terminal = task => ["SUCCEEDED", "COMPLETED", "PARTIAL", "FAILED", "CANCELLED"].includes(task?.status);

export async function readQuestionEvents(body, taskId, answer, emit) {
  const reader = body.getReader(), decoder = new TextDecoder();
  let pending = "";
  try {
    for (;;) {
      const { value, done } = await reader.read();
      if (done) return;
      pending += decoder.decode(value, { stream: true });
      const frames = pending.split(/\r?\n\r?\n/);
      pending = frames.pop();
      if (pending.length > 8 * 1024 * 1024) throw new Error("事件内容过长");
      for (const frame of frames) {
        const lines = frame.split(/\r?\n/);
        const data = lines.filter(s => s.startsWith("data:")).map(s => s.slice(5).trimStart());
        if (!data.length) continue;
        const name = lines.find(s => s.startsWith("event:"))?.slice(6).trim();
        const row = JSON.parse(data.join("\n"));
        if (answer) {
          const id = lines.find(s => s.startsWith("id:"))?.slice(3).trim();
          if (name !== "answer" || row.runId !== taskId || !Number.isSafeInteger(row.seq) || row.seq < 1 || id !== String(row.seq))
            throw new Error("回答增量标识不匹配");
        } else if (!["task", "done"].includes(name) || row.id !== taskId) {
          throw new Error("任务事件标识不匹配");
        }
        if (emit(row) === false) return;
      }
    }
  } finally {
    await reader.cancel().catch(() => {});
    reader.releaseLock();
  }
}

export function followQuestion(taskId, {connect, load, update, schedule = setTimeout}) {
  const controller = new AbortController(), { signal } = controller;
  let timer, revision = -1;
  function stop() {
    controller.abort();
    clearTimeout(timer);
  }
  function receive(row) {
    if (signal.aborted || row?.id !== taskId) return false;
    if (Number.isInteger(row.revision) && row.revision <= revision) return true;
    revision = row.revision ?? revision;
    update(row);
    if (terminal(row)) stop();
    return !signal.aborted;
  }
  const retry = () => {
    if (signal.aborted) return;
    timer = schedule(async () => {
      if (signal.aborted) return;
      try { receive(await load(signal)); }
      catch { retry(); return; }
      if (!signal.aborted) await listen();
    }, 3000);
  };
  async function listen() {
    try { await connect(receive, signal); }
    catch { /* Recover from one committed snapshot before reopening the stream. */ }
    retry();
  }
  listen();
  return stop;
}
