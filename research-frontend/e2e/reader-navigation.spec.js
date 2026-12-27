import { test, expect } from "@playwright/test";

const button = (page, name) => page.getByRole("button", { name, exact: true });
const a = {
  id: "a",
  fileRef: "a.txt",
  filename: "a.txt",
  title: "研究原文",
  parseRevision: 3,
  documentVersion: 1,
  status: "READY",
};
const b = {
  ...a,
  id: "b",
  fileRef: "b.txt",
  filename: "b.txt",
  title: "参考研究",
  doi: "10.1/b",
};
const firstPage = Array.from({ length: 18 }, (_, i) => ({
  id: "s" + i,
  page: 1,
  text: i === 0 ? "本文使用方法 [1]。" : ("第" + i + "段。").repeat(10),
}));
const blocks = [
  ...firstPage,
  { id: "ref1", page: 2, text: "[1] 参考研究", type: "reference" },
  { id: "long", page: 2, text: "🌍".repeat(1000) + "超" },
];
const structure = {
  ...a,
  blocks,
  references: [
    {
      id: "r1",
      label: "1",
      title: b.title,
      doi: b.doi,
      blockId: "ref1",
      page: 2,
    },
  ],
  citationMarkers: [{ blockId: "s0", targetReferenceId: "#r1", label: "1" }],
};
const pdfLines = [
  { id: "l1", text: "We used", page: 1, bbox: [38, 38, 95, 54] },
  { id: "l2", text: "8 GPUs.", page: 1, bbox: [38, 60, 95, 76] },
  { id: "l3", text: "https://example.org", page: 1, bbox: [38, 82, 160, 98] },
];
function wrappedPdf() {
  const commands = pdfLines.map((line) => `(${line.text}) Tj T*`).join("\n");
  const body = `BT /F1 12 Tf 22 TL 40 450 Td\n${commands}\nET\n`;
  const objects = [
    "<< /Type /Catalog /Pages 2 0 R >>",
    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 500] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
    "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    `<< /Length ${body.length} >>\nstream\n${body}endstream`,
  ];
  let pdf = "%PDF-1.4\n", xref = "xref\n0 6\n0000000000 65535 f \n";
  objects.forEach((obj, i) => {
    xref += `${String(pdf.length).padStart(10, "0")} 00000 n \n`;
    pdf += `${i + 1} 0 obj\n${obj}\nendobj\n`;
  });
  return Buffer.from(`${pdf}${xref}trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n${pdf.length}\n%%EOF`);
}
async function setup(page, { translated = false, pdf = false, tasks = [], review = false, wrappedCitation = false, sameTitle = false } = {}) {
  const requests = [];
  const paper = pdf ? { ...a, fileRef: "a.pdf", filename: "a.pdf" } : a;
  await page.addInitScript(() => {
    sessionStorage.setItem(
      "research-user",
      JSON.stringify({ id: 1, username: "reader" }),
    );
    sessionStorage.setItem("research-token", "mock");
    sessionStorage.setItem("research-project", "p1");
  });
  await page.route("**/api/research/**", (route) => {
    const url = new URL(route.request().url());
    const path = url.pathname;
    const json = (body) => route.fulfill({ json: body });
    if (path.endsWith("/projects"))
      return json([{ id: "p1", title: "研究项目" }]);
    if (path.endsWith("/models")) return json({});
    if (path.endsWith("/papers")) return json(sameTitle
      ? [{ ...paper, sourceVersion: "1706.03762v1" }, { ...b, title: a.title, sourceVersion: "1706.03762v7" }]
      : [paper, b]);
    if (path.endsWith("/tasks")) return json(tasks);
    if (pdf && path.endsWith("/a/file"))
      return route.fulfill({ contentType: "application/pdf", body: wrappedPdf() });
    if (pdf && path.endsWith("/a/structure"))
      return json({ ...paper, blocks: pdfLines });
    if (pdf && path.endsWith("/artifacts"))
      return json([{
        id: "t", paperId: "a", type: "translation", evidence: [{ paperId: "a", parseRevision: 3 }],
        status: review ? "PARTIAL" : undefined,
        data: { alignmentVersion: 2, language: "zh", segments: [
          { sourceBlockIds: ["l1", "l2"], source: "We used\n8 GPUs.", page: 1, translated: "我们使用了 8 个 GPU。" },
          { blockId: "l3", source: pdfLines[2].text, page: 1, translated: pdfLines[2].text, preservedReason: review ? "REVIEW_LAYOUT" : "IDENTIFIER" },
        ] },
      }]);
    if (path.endsWith("/artifacts") && translated)
      return json([
        {
          id: "t",
          paperId: "a",
          type: "translation",
          title: "研究原文 · zh",
          evidence: [{ paperId: "a", parseRevision: 3 }],
          data: {
            segments: [
              { blockId: "s0", translated: "方法 [1]。" },
              { sourceBlockIds: ["s1", "s2"], translated: wrappedCitation ? "共同译文 [1]。" : "共同译文。" },
              ...firstPage.slice(3).map((block) => ({
                blockId: block.id,
                translated: block.text,
              })),
            ],
          },
        },
      ]);
    if (path.endsWith("/a/structure") && wrappedCitation)
      return json({
        ...structure,
        blocks: blocks.map((b) => b.id === "s2" ? { ...b, text: "第2段的来源 [1]。" } : b),
        citationMarkers: [...structure.citationMarkers, { blockId: "s2", label: "1" }],
      });
    if (path.endsWith("/a/structure"))
      return json(
        url.searchParams.get("parseRevision") === "2"
          ? { ...structure, parseRevision: 2, snapshotId: "past" }
          : structure,
      );
    if (path.endsWith("/b/structure"))
      return json({
        ...b,
        blocks: [{ id: "body", page: 1, text: "参考研究的原文 [2]。" }],
        references: [{ id: "r2", label: "2", title: "待补论文" }],
        citationMarkers: [{ blockId: "body", label: "2" }],
      });
    if (path.endsWith("/translate-selection")) {
      requests.push(route.request().postDataJSON());
      return json({ translation: "译文已返回" });
    }
    return json([]);
  });
  await page.goto("/");
  await button(page, a.title).first().click();
  await expect(page.locator(".source-paragraph").first()).toContainText(
    pdf ? "We used" : "本文使用方法",
  );
  return requests;
}
async function selectLong(page, size) {
  await page
    .locator('[data-block-id="long"] .source-paragraph')
    .evaluate((el, n) => {
      const node = document
        .createTreeWalker(el, NodeFilter.SHOW_TEXT)
        .nextNode();
      const range = document.createRange();
      range.setStart(node, 0);
      range.setEnd(node, n);
      getSelection().removeAllRanges();
      getSelection().addRange(range);
      el.dispatchEvent(new MouseEvent("mouseup", { bubbles: true }));
    }, size);
}
test("reader checks Unicode selections and never submits a shortened text", async ({
  page,
}) => {
  const requests = await setup(page);
  await button(page, "下一页").click();
  await selectLong(page, 2001);
  await expect(page.locator(".selection-card")).toContainText(
    /1001.*1000.*缩短/,
  );
  await expect(button(page, "翻译选段")).toBeDisabled();
  expect(requests).toHaveLength(0);
  await selectLong(page, 2000);
  await button(page, "翻译选段").click();
  await expect(page.locator(".selection-card")).toContainText("译文已返回");
  expect(requests).toEqual([
    {
      text: "🌍".repeat(1000),
      targetLanguage: "zh",
      parseRevision: 3,
      blockId: "long",
    },
  ]);
});
test("reader restores the paper, reference context and earlier paragraph after nested jumps", async ({
  page,
}) => {
  await setup(page);
  await page
    .locator(".source-paragraph")
    .getByRole("button", { name: "查看参考文献 [1]" })
    .click();
  await expect(page.locator(".reading-block.active")).toContainText("参考研究");
  await expect(page.locator(".reference-detail")).toContainText("本文使用方法");
  await page
    .locator(".reference-detail")
    .getByRole("button", { name: /阅读库内版本/ })
    .click();
  await expect(page.locator(".source-paragraph").first()).toContainText(
    "参考研究的原文",
  );
  await page.locator(".citation-markers button").first().click();
  await button(page, "去检索").click();
  await expect(
    page.getByPlaceholder("输入论文标题、关键词或研究问题"),
  ).toHaveValue("待补论文");
  await button(page, "返回引文").click();
  await expect(page.locator(".reference-detail")).toContainText("待补论文");
  await button(page, "返回引用位置").click();
  await expect(page.locator(".reference-detail")).toHaveCount(0);
  await button(page, "返回引用位置").click();
  await expect(page.locator(".reference-detail")).toContainText("本文使用方法");
  await expect(page.locator(".pager input")).toHaveValue("2");
  await button(page, "返回引用位置").click();
  await expect(page.locator(".pager input")).toHaveValue("1");
  await expect(page.locator(".reading-block.active")).toContainText(
    "本文使用方法",
  );
});
test("reader resumes the saved paragraph after a read-only external evidence visit", async ({
  page,
}) => {
  await page.addInitScript(() => {
    localStorage.setItem(
      JSON.stringify(["research-excerpts", 1, "p1"]),
      JSON.stringify(
        [3, 2].map((parseRev) => ({
          anchor: { versionId: "a", parseRev, blockId: "ref1", page: 2 },
          quote: "参考研究",
          title: "研究原文",
        })),
      ),
    );
  });
  await setup(page);
  await page.locator('[data-block-id="s8"]').click();
  const top = await page
    .locator(".translation-pane")
    .evaluate((p) => p.scrollTop);
  expect(top).toBeGreaterThan(0);
  await page.locator(".reader-excerpts summary").click();
  await button(page, "查看原文").first().click();
  await expect(page.locator(".reading-block.active")).toContainText("参考研究");
  await button(page, "查看原文").last().click();
  await expect(page.locator(".reader-toolbar")).toContainText("只读");
  await expect(button(page, "翻译全文")).toBeDisabled();
  await selectLong(page, 2);
  await expect(button(page, "翻译选段")).toBeDisabled();
  await page.locator(".reader-header .back-link").first().click();
  await button(page, "阅读与翻译").click();
  await expect(page.locator(".reading-block.active")).toContainText("第8段");
  await page.locator(".reader-header .back-link").first().click();
  await button(page, a.title).click();
  await expect(page.locator(".reading-block.active")).toContainText("第8段");
  await expect
    .poll(() => page.locator(".translation-pane").evaluate((p) => p.scrollTop))
    .toBe(top);
});
test("reader pauses automatic scrolling and requires confirmation for a translation group", async ({
  page,
}) => {
  await setup(page, { translated: true });
  await page
    .locator(".translated-paragraph")
    .filter({ hasText: "共同译文" })
    .first()
    .click();
  await expect(page.getByLabel("确认对应段落")).toBeVisible();
  await page.getByLabel("确认对应段落").selectOption("s2");
  await expect(page.locator(".reading-block.active")).toContainText("第2段");
  await expect(page.locator(".translated-paragraph").filter({ hasText: "共同译文" })).toBeInViewport();
  await page.locator(".reader-toolbar .el-switch").click();
  const side = page.locator(".translation-pane");
  const source = page.locator(".original-pane");
  const top = await source.evaluate((p) => p.scrollTop);
  await side.evaluate((p) => {
    p.scrollTop = p.scrollHeight;
  });
  await expect
    .poll(() => side.evaluate((p) => p.scrollTop))
    .toBeGreaterThan(400);
  expect(await source.evaluate((p) => p.scrollTop)).toBe(top);
  await page.locator(".reader-toolbar .el-switch").click();
  await side.evaluate((p) => {
    p.scrollTop = 0;
  });
  await expect.poll(() => source.evaluate((p) => p.scrollTop)).toBeLessThan(80);
  await source.evaluate((p) => {
    p.scrollTop = p.scrollHeight;
  });
  await expect
    .poll(() => side.evaluate((p) => p.scrollTop))
    .toBeGreaterThan(200);
});
test("same-title editions display their source version at switch and excerpt", async ({ page }) => {
  await setup(page, { sameTitle: true });
  await expect(page.locator(".reader-toolbar .edition")).toContainText("1706.03762v1");
  await page.locator('[data-block-id="s0"] .source-paragraph').evaluate((el) => {
    const sel = getSelection(), range = document.createRange();
    range.selectNodeContents(el.firstChild.firstChild);
    sel.removeAllRanges();
    sel.addRange(range);
    el.dispatchEvent(new MouseEvent("mouseup", { bubbles: true }));
  });
  await button(page, "存摘录").click();
  await page.locator(".reader-excerpts summary").click();
  await expect(page.locator(".reader-excerpts li")).toContainText("1706.03762v1");
  await page.locator(".reader-header .el-select").click();
  await page.getByRole("option", { name: /1706\.03762v7/ }).click();
  await expect(page.locator(".reader-toolbar .edition")).toContainText("1706.03762v7");
  await page.locator(".reader-excerpts li").getByRole("button", { name: "查看原文" }).click();
  await expect(page.locator(".reader-toolbar .edition")).toContainText("1706.03762v1");
  await expect(page.locator(".reading-block.active")).toHaveAttribute("data-block-id", "s0");
});

test("a pending scroll cannot replace the group the reader explicitly selected", async ({ page }) => {
  await setup(page, { translated: true });
  const pane = page.locator(".translation-pane");
  const y = await pane.evaluate(async (el) => {
    // Mouse click and queued scroll event arrive in the same frame.
    el.scrollTop = Math.max(1, el.querySelector('[data-block-id="s0"]').offsetTop - 24);
    el.querySelector('[data-block-id="s1"] .translated-paragraph').click();
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    return el.scrollTop;
  });
  expect(y).toBeGreaterThan(0);
  await expect(page.getByLabel("确认对应段落")).toBeVisible({ timeout: 1800 });
  await page.getByLabel("确认对应段落").selectOption("s2");
  await expect(page.locator(".original-pane .active")).toHaveAttribute("data-block-id", "s2");
  await pane.evaluate((el) => { el.scrollTop = el.scrollHeight; });
  await expect(page.locator(".original-pane .active")).not.toHaveAttribute("data-block-id", "s2");
});

test("a translated citation on the continuation line returns to its source in the group", async ({ page }) => {
  await setup(page, { translated: true, wrappedCitation: true });
  const translated = page.locator('[data-block-id="s1"] .translated-paragraph');
  await translated.getByRole("button", { name: "查看参考文献 [1]" }).click({ timeout: 3500 });
  await expect(page.locator(".reference-detail")).toContainText("第2段的来源");
  await expect(page.locator(".pager input")).toHaveValue("2");
  await button(page, "返回引用位置").click();
  await expect(page.locator(".pager input")).toHaveValue("1");
  await expect(page.locator(".original-pane .active")).toHaveAttribute("data-block-id", "s2");
  await expect(translated).toBeInViewport();
});

test("releasing outside the translated text cannot pass a reviewed quote as original", async ({ page }) => {
  await setup(page, { pdf: true, review: true });
  await expect(button(page, "翻译全文")).toBeEnabled();
  await page.locator('[data-block-id="l3"] .translated-paragraph').evaluate((el) => {
    const selection = getSelection(), range = document.createRange();
    range.selectNodeContents(el);
    selection.removeAllRanges();
    selection.addRange(range);
    el.closest("article").dispatchEvent(new MouseEvent("mouseup", { bubbles: true }));
  });
  await expect(page.locator(".selection-card")).toContainText("请核对原件", { timeout: 2000 });
  for (const action of ["提问", "核验选段", "存摘录"])
    await expect(button(page, action)).toBeDisabled();
});

test("source review labels a single uncertain PDF block and prevents translation adoption", async ({ page }) => {
  await setup(page, { pdf: true, review: true });
  await expect(button(page, "翻译全文")).toBeEnabled();
  const block = page.locator('[data-block-id="l3"]');
  await expect(block).toContainText("版面");
  await expect(page.locator(".translation-warning")).toContainText("第 1 页");
  await block.locator(".translated-paragraph").evaluate((el) => {
    const selection = getSelection(), range = document.createRange();
    range.selectNodeContents(el);
    selection.removeAllRanges();
    selection.addRange(range);
    el.dispatchEvent(new MouseEvent("mouseup", { bubbles: true }));
  });
  await expect(page.locator(".selection-card")).toContainText("请核对原件");
  await expect(button(page, "核验选段")).toBeDisabled();
  await expect(button(page, "存摘录")).toBeDisabled();
});

test("a wrapped PDF sentence highlights both lines, stays read-only and downloads once", async ({ page }) => {
  await setup(page, { pdf: true });
  await expect(button(page, "翻译全文")).toBeEnabled();
  const sentence = page.locator(".translated-paragraph").filter({ hasText: "我们使用了" });
  await expect(sentence).toHaveCount(1);
  await expect(page.locator(".translation-warning")).toHaveCount(0);
  await expect(page.locator('[data-block-id="l3"]')).toContainText("原样保留");
  await sentence.click();
  await page.getByLabel("确认对应段落").selectOption("l2");
  await expect(page.locator(".reading-block.active")).toHaveAttribute("data-block-id", "l2");
  await expect(page.locator(".reading-block.aligned")).toHaveCount(2);
  const boxes = page.locator(".source-highlight");
  await expect(boxes).toHaveCount(2);
  for (const [i, row] of [pdfLines[1], pdfLines[0]].entries()) {
    const box = await boxes.nth(i).boundingBox();
    const line = await page.locator(".textLayer span").filter({ hasText: row.text }).boundingBox();
    expect(box.y).toBeLessThan(line.y + line.height);
    expect(box.y + box.height).toBeGreaterThan(line.y);
  }
  await sentence.evaluate((el) => {
    const range = document.createRange();
    range.selectNodeContents(el);
    getSelection().removeAllRanges();
    getSelection().addRange(range);
    el.dispatchEvent(new MouseEvent("mouseup", { bubbles: true }));
  });
  await expect(page.locator(".selection-card")).toContainText("译文对应多段原文");
  await expect(button(page, "核验选段")).toBeDisabled();
  await expect(button(page, "存摘录")).toBeDisabled();
  await button(page, "取消选段").click();
  const file = page.waitForEvent("download");
  await button(page, "导出译文").click();
  const stream = await (await file).createReadStream();
  const chunks = [];
  for await (const chunk of stream) chunks.push(chunk);
  const md = Buffer.concat(chunks).toString("utf8");
  expect(md).toContain("对应原文段组 l1, l2");
  expect(md.split("我们使用了 8 个 GPU。")).toHaveLength(2);
  expect(md.split(pdfLines[2].text)).toHaveLength(2);
});
test("an unpublished partial translation identifies blocked pages and offers task retry", async ({ page }) => {
  await setup(page, { tasks: [{
    id: "partial", type: "translate", status: "PARTIAL",
    input: { paperId: "a", targetLanguage: "zh", parseRevision: 3 },
    result: { paperId: "a", type: "translation", status: "PARTIAL",
      data: { language: "zh", alignmentVersion: 2, completedSegments: 3, totalSegments: 4,
        blockedSegments: [{ page: 2, blockId: "ref1", reason: "引文与原文不一致" }] } },
  }] });
  await expect(page.locator(".reader-toolbar")).toContainText("3 / 4 组，未发布译稿");
  await expect(button(page, "导出译文")).toHaveCount(0);
  await button(page, "科研任务").click();
  const task = page.locator('[data-run="partial"]');
  await expect(task).toContainText("第 2 页 · 引文与原文不一致");
  await expect(button(task, "重试未完成步骤")).toBeEnabled();
  await expect(button(task, "查看结果")).toHaveCount(0);
});
