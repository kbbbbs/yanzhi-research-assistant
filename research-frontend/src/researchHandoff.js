const MiB = 1024 * 1024;
export function uploadLimit(files) {
  if (!files.length || files.length > 50) return "每批请选择 1–50 份文件。";
  // The browser adds multipart headers and boundaries. The server measures the complete body.
  return files.reduce((sum, f) => sum + f.size, 0) >= 500_000_000
    ? "整批请求上限为 500 MB，含文件头和分隔符。请减少文件或分批上传。"
    : "";
}
export function uploadEntries(files) {
  return files.map((file, inputIndex) => {
    const pdf = /\.pdf$/i.test(file.name);
    const max = pdf ? 200 : 20;
    let message = "";
    if (!pdf && !/\.(txt|md)$/i.test(file.name))
      message = "只支持 PDF、TXT、MD。";
    else if (!file.size) message = "文件为空，请重新选择。";
    else if (file.size > max * MiB)
      message = "单份文件不能超过 " + max + " MiB。";
    return {
      file,
      inputIndex,
      status: message ? "REJECTED" : "PENDING",
      message,
      canRetry: !message,
    };
  });
}

export function paperGroups(rows) {
  const grouped = new Map();
  for (const row of rows) {
    if (row.archived) continue;
    const key = row.workId || row.id;
    if (!grouped.has(key)) grouped.set(key, []);
    const versions = grouped.get(key);
    if (row.preferred) versions.unshift(row);
    else versions.push(row);
  }
  return grouped;
}

export function groupedPapers(rows, expanded) {
  return [...paperGroups(rows)].flatMap(([key, versions]) =>
    expanded.includes(key) ? versions : versions.slice(0, 1),
  );
}

export function actionLimit(action, count) {
  const [min, max] = { read: [1, 1], compare: [2, 30], ask: [1, 30] }[
    action
  ] || [1, 100];
  return count >= min && count <= max
    ? ""
    : "此操作需要选择 " +
        (min === max ? min : min + "–" + max) +
        " 份文献，当前已选 " +
        count +
        " 份。";
}

// UTF-16 indices are not the Unicode code point ranges stored by the verifier.
export function passages(
  paper,
  blocks,
  selected,
  { page, blockId, translated } = {},
) {
  const results = [];
  if (!selected?.trim()) return results;
  for (const block of blocks) {
    if (
      !block.id ||
      !block.text ||
      (page && block.page !== page) ||
      (blockId && block.id !== blockId)
    )
      continue;
    const raw = block.text;
    // A shared translation cannot substantiate a quote anchored to one line.
    if (translated && (block.groupIds?.length > 1 || !block.translation?.includes(selected)))
      continue;
    const quote = translated ? raw : selected;
    for (let i = raw.indexOf(quote); i >= 0; i = raw.indexOf(quote, i + 1)) {
      const start = Array.from(raw.slice(0, i)).length;
      results.push({
        quote,
        translation: translated ? selected : "",
        anchor: {
          versionId: paper.id,
          parseRev: paper.parseRevision,
          blockId: block.id,
          page: block.page,
          start,
          end: start + Array.from(quote).length,
        },
      });
    }
  }
  return results;
}

export function resolveLocation(paper, blocks, anchor) {
  const error = { error: "定位待核。请手动核对原文版本、解析修订和原句。" };
  const rev = anchor.parseRev ?? anchor.parseRevision;
  const id = anchor.blockId || anchor.sourceBlockIds?.[0];
  if (
    (anchor.versionId && anchor.versionId !== paper.id) ||
    (anchor.paperId && anchor.paperId !== paper.id) ||
    (rev != null && rev !== paper.parseRevision)
  )
    return error;
  const block = blocks.find((row) => row.id === id);
  if (!block || (anchor.page && block.page !== anchor.page)) return error;
  const { quote, start, end } = anchor;
  if (quote) {
    const text = block.text || "";
    if (start != null || end != null) {
      const chars = Array.from(text);
      if (
        !Number.isInteger(start) ||
        !Number.isInteger(end) ||
        start < 0 ||
        end > chars.length ||
        chars.slice(start, end).join("") !== quote
      )
        return error;
    } else if (
      !text.includes(quote) ||
      text.indexOf(quote) !== text.lastIndexOf(quote)
    )
      return error;
  }
  return { block };
}

export function boxCorners(box) {
  if (!box) return null;
  const coords = Array.isArray(box)
    ? box
    : [box.x, box.y, box.x + box.width, box.y + box.height];
  if (coords.length !== 4 || !coords.every(Number.isFinite)) return null;
  const [x, y, x2, y2] = coords;
  return x >= 0 && y >= 0 && x2 > x && y2 > y ? coords : null;
}
