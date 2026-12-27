import { test } from "node:test";
import assert from "node:assert/strict";
import {
  blockedTranslationNotice,
  selectionError,
  readOnlyEdition,
  readingKey,
  restorePosition,
  readingTranslation,
  translationMarkdown,
  readingGroups,
  exportCheck,
  citationMatches,
  libraryMatches,
  scrollCandidates,
} from "../src/readerState.js";

const paper = { id: "v", parseRevision: 3 };
const blocks = [
  { id: "b", text: "We used 3.5 ms [1].", page: 1 },
  { id: "c", text: "Run `fit(2)` then $x^2$.", page: 2 },
];
test("reject oversized selections without splitting a Unicode scalar", () => {
  assert.equal(selectionError("  " + "🌍".repeat(1000) + " "), "");
  assert.match(selectionError("🌍".repeat(1000) + "。"), /1001.*1000.*缩短/);
  assert.ok(selectionError("   "));
});
test("revision mismatches, unverified snapshots and archived papers are read only", () => {
  assert.equal(readOnlyEdition(paper, { parseRevision: 3 }), false);
  for (const structure of [
    null,
    { parseRevision: 1 },
    { requestedRevision: 3 },
    { snapshotId: "rev" },
  ])
    assert.equal(readOnlyEdition(paper, structure), true);
  assert.equal(
    readOnlyEdition({ ...paper, archived: true }, { parseRevision: 3 }),
    true,
  );
});
test("position keys separate user, project, paper and revision and reject stale coordinates", () => {
  const key = readingKey(1, "p", "v", 3);
  for (const k of [
    readingKey(2, "p", "v", 3),
    readingKey(1, "q", "v", 3),
    readingKey(1, "p", "w", 3),
    readingKey(1, "p", "v", 4),
  ])
    assert.notEqual(key, k);
  assert.equal(readingKey(null, "p", "v", 3), "");
  const position = {
    page: 2,
    zoom: 1.5,
    blockId: "c",
    sourceTop: 99,
    sourceLeft: 8,
    sideTop: 67,
    sideLeft: 4,
  };
  assert.deepEqual(restorePosition(position, blocks, 2), position);
  for (const invalid of [
    null,
    { page: 3 },
    { zoom: 9 },
    { blockId: "b" },
    { sourceTop: -4 },
    { sideTop: NaN },
  ]) {
    assert.equal(
      restorePosition(invalid && { ...position, ...invalid }, blocks, 2),
      null,
    );
  }
});
test("translation revision is checked at all known levels before fallback by block id", () => {
  const matching = {
    type: "translation",
    paperId: "v",
    parseRevision: 3,
    data: {
      language: "zh",
      segments: [{ sourceBlockIds: ["b", "c"], translated: "译文" }],
    },
  };
  const stale = {
    ...matching,
    parseRevision: 2,
    data: { ...matching.data, segments: [{ blockId: "b", translation: "旧" }] },
  };
  const conflict = {
    ...matching,
    evidence: [{ paperId: "v", parseRevision: 2 }],
  };
  for (const entry of [
    stale,
    conflict,
    { ...matching, data: { ...matching.data, parseRevision: 2 } },
  ])
    assert.equal(readingTranslation([entry], "v", 3, "zh", blocks), undefined);
  assert.equal(
    readingTranslation([stale, matching], "v", 3, "zh", blocks).data.segments[0]
      .translated,
    "译文",
  );
  assert.equal(
    readingTranslation(
      [{ ...matching, parseRevision: undefined }],
      "v",
      3,
      "zh",
      blocks,
    ).data.segments[0].translated,
    "译文",
  );
});
test("grouped Markdown emits each translation once and retains source for omissions", () => {
  const group = readingGroups(blocks, {
    data: {
      segments: [{ sourceBlockIds: ["b", "c"], translated: "共同译文" }],
    },
  });
  assert.equal(
    translationMarkdown(group, exportCheck(group)).split("共同译文").length,
    2,
  );
  const gap = readingGroups(blocks, {
    data: { segments: [{ blockId: "b", translated: "3.5 ms [1]" }] },
  });
  const markdown = translationMarkdown(gap, exportCheck(gap));
  assert.match(markdown, /漏译/);
  assert.ok(markdown.includes(blocks[1].text));
});
const lines = [
  { id: "a", page: 1, text: "We used 8" },
  { id: "b", page: 1, text: "GPUs [1]." },
  { id: "c", page: 1, text: "Step time was 0.4 s." },
  { id: "d", page: 2, text: "Results" },
];
const sentence = {
  sourceBlockIds: ["a", "b"], page: 1,
  source: "We used 8\nGPUs [1].", translated: "使用了 8 个 GPU [1]。",
};
const single = {
  blockId: "c", page: 1, source: lines[2].text, translated: "每步耗时 0.4 s。",
};
const heading = {
  blockId: "d", page: 2, source: "Results", translated: "结果",
};
const groupedDraft = (segments) => ({
  type: "translation", paperId: "v", evidence: [{ paperId: "v", parseRevision: 3 }],
  data: { alignmentVersion: 2, language: "zh", segments },
});
test("wrapped PDF lines point to one visible translation and export all IDs and quantities once", () => {
  const draft = groupedDraft([sentence, single, heading]);
  const selected = readingTranslation([draft], "v", 3, "zh", lines);
  const group = readingGroups(lines, selected);
  assert.deepEqual(exportCheck(group), []);
  assert.deepEqual(group.blocks.map((b) => b.displayText),
    [sentence.translated, "", single.translated, heading.translated]);
  assert.deepEqual(group.blocks.map((b) => b.displayBlockId), ["a", "a", "c", "d"]);
  assert.deepEqual(group.blocks.slice(0, 2).map((b) => b.groupIds), [["a", "b"], ["a", "b"]]);
  const md = translationMarkdown(group, []);
  assert.match(md, /<!-- 对应原文段组 a, b -->/);
  for (const row of draft.data.segments) assert.equal(md.split(row.translated).length, 2);
  assert.doesNotMatch(md, /漏译|核对原文/);
});
test("drafts needing source review name the affected pages without inventing failed pages", () => {
  const kept = { ...sentence, translated: sentence.source, preservedReason: "REVIEW_LAYOUT" };
  const uncertain = { ...heading, translated: heading.source, preservedReason: "REVIEW_SCOPE" };
  const grouped = readingGroups(lines, { ...groupedDraft([kept, single, uncertain]), status: "PARTIAL" });
  const warnings = exportCheck(grouped);
  assert.match(warnings.join("。"), /2 段.*第 1、2 页/);
  assert.doesNotMatch(warnings.join("。"), /仅包含已解析|漏译/);
  const text = translationMarkdown(grouped, warnings);
  assert.match(text, /版面.*原件/);
  assert.match(text, /条件.*原件/);
  assert.match(exportCheck({ ...grouped, failedPages: 3 }).join("。"), /3 页未能解析/);
});

test("a rejected numeric translation displays only the flagged source", () => {
  const kept = { ...sentence, translated: sentence.source, preservedReason: "REVIEW_QUANTITY" };
  const group = readingGroups(lines, { ...groupedDraft([kept, single, heading]), status: "PARTIAL" });
  const alerts = exportCheck(group);
  assert.match(alerts.join("。"), /1 段.*第 1 页/);
  const text = translationMarkdown(group, alerts);
  assert.match(text, /数字.*单位.*原件/);
  assert.equal(text.split(sentence.source).length, 2);
});

test("a preserved group is labelled once and downloaded verbatim", () => {
  const kept = { ...sentence, translated: sentence.source, preservedReason: "REFERENCE" };
  const group = readingGroups(lines, groupedDraft([kept, single, heading]));
  assert.deepEqual(group.blocks.filter((b) => b.preservedReason).map((b) => b.id), ["a"]);
  assert.deepEqual(exportCheck(group), []);
  assert.equal(translationMarkdown(group, []).split(sentence.source).length, 2);
});
test("v2 alignment rejects ambiguous IDs, reordering, gaps, wrong pages and mismatched source without inventing links", () => {
  for (const change of [
    { blockId: "a" },
    { sourceBlockIds: ["a"], source: lines[0].text },
    { sourceBlockIds: ["a", "a"], source: "We used 8\nWe used 8" },
    { sourceBlockIds: ["b", "a"], source: "GPUs [1].\nWe used 8" },
    { sourceBlockIds: ["a", "c"], source: "We used 8\nStep time was 0.4 s." },
    { sourceBlockIds: ["c", "d"], source: "Step time was 0.4 s.\nResults" },
    { sourceBlockIds: ["a", "unknown"] },
    { page: 2 },
    { source: "We used 8 GPUs [1]." },
  ]) {
    const group = readingGroups(lines, groupedDraft([{ ...sentence, ...change }, single, heading]));
    assert.equal(group.unmatched, 1, JSON.stringify(change));
    assert.equal(group.blocks[0].translation, "");
    assert.equal(group.blocks[1].translation, "");
    const md = translationMarkdown(group, exportCheck(group));
    assert.match(md, /无法对齐 1 个译段/);
    assert.match(md, /We used 8/);
    assert.ok(!md.includes(sentence.translated));
  }
});
test("v2 alignment refuses overlapping or reordered segments while keeping valid later rows", () => {
  const duplicate = { blockId: "b", page: 1, source: lines[1].text, translated: "重复。" };
  for (const segments of [
    [sentence, duplicate, single, heading],
    [single, sentence, heading],
    [sentence, { ...single, source: "wrong source" }, heading],
  ]) {
    const group = readingGroups(lines, groupedDraft(segments));
    assert.equal(group.unmatched, 1);
    const md = translationMarkdown(group, exportCheck(group));
    assert.ok(!md.includes(duplicate.translated));
    assert.equal(md.split(heading.translated).length, 2);
  }
});
test("Markdown preserves multiline literal blocks while keeping page notes outside", () => {
  for (const literal of [
    ["```python", "  print('keep me')", "```"],
    ["~~~~js", "~~~", "const a = 2;", "~~~~~"],
    ["$$", "a = b", "$$"],
    ["\\[y =", "x^2\\]"],
  ]) {
    const rows = ["Result", ...literal, "Conclusion"].map((text, i) => ({
      id: "src" + i, text, page: i + 1,
    }));
    const segments = rows.map(({ id, text }) => ({
      blockId: id, translated: text === "Conclusion" ? "结论" : text,
    }));
    const group = readingGroups(rows, { data: { segments } });
    for (const warnings of [[], ["核查"]]) {
      const md = translationMarkdown(group, warnings);
      assert.ok(md.includes(literal.join("\n")), md);
      for (const row of rows)
        assert.equal(md.split(`<!-- ${row.id} / page ${row.page} -->`).length, 2);
      assert.ok(md.includes(`<!-- ${rows.at(-1).id} / page ${rows.length} -->\n\n结论`));
      if (warnings.length) assert.equal(md.match(/> 核对原文/g).length, rows.length);
    }
  }
});
test("missing literal lines keep the source and flag omissions outside the fence", () => {
  const rows = ["```", "  code", "```"].map((text, id) => ({ id: String(id), text }));
  const group = readingGroups(rows, { data: { segments: [
    { blockId: "0", translated: "```" }, { blockId: "2", translated: "```" },
  ] } });
  const md = translationMarkdown(group, exportCheck(group));
  assert.ok(md.includes("```\n  code\n```"));
  assert.match(md, /漏译 1 段/);
  assert.match(md, /该段漏译/);
});
test("partial translations report unparsed pages even when every available block aligns", () => {
  const segments = blocks.map(({ id, text }) => ({ blockId: id, translated: text }));
  for (const failedPages of [2, undefined]) {
    const group = readingGroups(blocks, { status: "PARTIAL", data: { segments, failedPages } });
    const md = translationMarkdown(group, exportCheck(group));
    assert.match(md, /部分译文.*仅包含已解析的段落/);
    if (failedPages) assert.match(md, /原文有 2 页未能解析/);
    assert.doesNotMatch(md, /漏译|undefined/);
  }
});
test("a blocked translation task offers a retry without mislabelling a published partial draft", () => {
  const task = {
    type: "translate", status: "PARTIAL",
    result: {
      type: "translation", status: "PARTIAL",
      data: { alignmentVersion: 2, completedSegments: 4, totalSegments: 6,
        blockedSegments: [{ page: 3, sourceBlockIds: ["a", "b"], reason: "数字不一致" }] },
    },
  };
  assert.match(blockedTranslationNotice(task), /4.*6.*未发布.*重试/);
  for (const change of [
    { type: "ask" }, { status: "RUNNING" }, { result: null },
    { result: { ...task.result, id: "published", data: { failedPages: 2 } } },
    { result: { ...task.result, data: { ...task.result.data, blockedSegments: [] } } },
  ]) assert.equal(blockedTranslationNotice({ ...task, ...change }), "");
});
test("multi-source and split translations preserve all segments and group ids even across pages", () => {
  const group = readingGroups(blocks, {
    data: {
      segments: [
        { sourceBlockIds: ["b", "c"], translated: "联合译文" },
        { sourceBlockId: "c", translation: "补充说明" },
        { blockId: "c", translatedText: "后半句" },
        { blockId: "unknown", text: "不应关联" },
      ],
    },
  });
  assert.deepEqual(
    group.blocks.map((b) => b.groupIds),
    [
      ["b", "c"],
      ["b", "c"],
    ],
  );
  assert.equal(group.blocks[1].translation, "联合译文\n\n补充说明\n\n后半句");
  assert.equal(group.unmatched, 1);
  assert.equal(group.segments.length, 3);
});
test("export identifies missing paragraphs, numeric, unit, code, formula and citation changes", () => {
  const inspect = (segments) =>
    exportCheck(readingGroups(blocks, { data: { segments } }));
  const exact = blocks.map((b) => ({ blockId: b.id, translated: b.text }));
  assert.deepEqual(inspect(exact), []);
  assert.match(inspect(exact.slice(0, 1)).join(" "), /漏译/);
  const errors = inspect([
    { blockId: "b", translated: "使用了 35 s [2]。" },
    { blockId: "c", translated: "运行 `fit(2)` 后返回 $x$。" },
  ]).join(" ");
  assert.match(errors, /数字/);
  assert.match(errors, /单位/);
  assert.match(errors, /公式/);
  assert.match(errors, /引文/);
  assert.match(
    inspect([
      exact[0],
      { blockId: "c", translated: "执行 `fit(1)` 后 $x^2$。" },
    ]).join(" "),
    /代码/,
  );
  assert.deepEqual(
    inspect([
      {
        sourceBlockIds: ["b", "c"],
        translated: "用时 3.5 ms [1]。\n运行 `fit(2)`，随后 $x^2$。",
      },
    ]),
    [],
  );
});
test("a split legacy translation keeps the review gate on its combined paragraph", () => {
  const draft = { data: { segments: [
    { blockId: "b", translated: "第一部分" },
    { blockId: "b", translated: "3.5 ms", preservedReason: "REVIEW_QUANTITY" },
    { blockId: "c", translated: "第二段" },
  ] } };
  const group = readingGroups(blocks, draft);
  assert.equal(group.blocks[0].preservedReason, "REVIEW_QUANTITY");
  assert.equal(group.blocks[1].preservedReason, undefined);
  assert.match(exportCheck(group).join("。"), /1 段保留原文/);
  assert.match(translationMarkdown(group, []), /数字、单位或型号/);
});

test("explicit citation IDs win, grouped and ranged references offer a choice", () => {
  const refs = ["1", "2", "3", "4", "5"].map((label) => ({
    id: "ref-" + label,
    label,
  }));
  assert.deepEqual(
    citationMatches({ targetReferenceId: "#ref-2", label: "1" }, refs),
    [refs[1]],
  );
  assert.deepEqual(
    citationMatches({ targetReferenceId: "#stale", label: "1" }, refs),
    [],
  );
  assert.deepEqual(citationMatches({ label: "1, 3–5" }, refs), [
    refs[0],
    ...refs.slice(2),
  ]);
  assert.deepEqual(citationMatches({ label: "1-1000" }, refs), []);
});
test("linked papers are active versions in this project with matching identifiers", () => {
  const library = [
    { id: "v1", title: "Prior work", doi: "10.1/X", fileRef: "file" },
    { id: "v2", title: "Prior work", doi: "10.1/y", fileRef: "file" },
    {
      id: "old",
      title: "Prior work",
      doi: "10.1/x",
      archived: true,
      fileRef: "file",
    },
    { id: "author", title: "Current paper", fileRef: "file" },
  ];
  assert.deepEqual(
    libraryMatches(
      { title: "Prior work", doi: "https://doi.org/10.1/x" },
      library,
      "author",
    ),
    [library[0]],
  );
  assert.deepEqual(
    libraryMatches({ title: "Prior work", doi: "10.1/z" }, library, "author"),
    [],
  );
  assert.deepEqual(
    libraryMatches({ title: " prior  WORK " }, library, "author"),
    library.slice(0, 2),
  );
  assert.deepEqual(
    libraryMatches({ title: "Current paper" }, library, "author"),
    [],
  );
});
test("scroll alignment respects overlap, treats column ties as ambiguous and skips invalid boxes", () => {
  const rows = [
    { id: "a", top: 5, bottom: 100 },
    { id: "b", top: 110, bottom: 180 },
    { id: "c", top: 111, bottom: 182 },
  ];
  assert.deepEqual(scrollCandidates(rows, 50), ["a"]);
  assert.deepEqual(scrollCandidates(rows, 132), ["b", "c"]);
  assert.deepEqual(scrollCandidates(rows, 200), ["b", "c"]);
  assert.deepEqual(
    scrollCandidates([{ id: "bad", top: 100, bottom: 0 }], 50),
    [],
  );
});
