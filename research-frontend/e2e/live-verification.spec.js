import { test, expect } from "@playwright/test";
import { readFile, writeFile } from "node:fs/promises";

test("local papers keep separate versions and a confirmed scope excludes an unselected study", async ({
  page,
}, testInfo) => {
  test.skip(
    !process.env.RESEARCH_LIVE_TEST,
    "Needs an isolated research backend.",
  );
  test.setTimeout(100000);
  const button = (name) => page.getByRole("button", { name, exact: true });
  await page.goto("/");
  await page
    .getByPlaceholder("请输入用户名")
    .fill(process.env.RESEARCH_TEST_USER || "teacher");
  await page
    .getByPlaceholder("请输入密码")
    .fill(process.env.RESEARCH_TEST_PASSWORD || "");
  await button("登录").click();
  await button("＋ 新建项目").click();
  await page
    .getByPlaceholder("例如，视觉语言模型文献研究")
    .fill("Freeze " + Date.now());
  await button("创建项目").click();
  await page.getByRole("button", { name: "进入论文库", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: "把论文放在这里" }),
  ).toBeVisible();
  const files = ["version-one", "version-seven", "unselected-study"].map(
    (name, i) => ({
      name: name + ".txt",
      mimeType: "text/plain",
      buffer: Buffer.from(
        i === 2
          ? "A separate study reports the requested measurement."
          : "Version " +
              name +
              " proposes a future ablation experiment on image classification.",
      ),
    }),
  );
  await page.locator('input[type="file"][multiple]').setInputFiles(files);
  const rows = page.locator(".paper-row");
  await expect(rows).toHaveCount(3);
  await expect(
    rows.locator(".status-pill").filter({ hasText: /可阅读|部分完成/ }),
  ).toHaveCount(3, { timeout: 50000 });
  const first = rows.filter({ hasText: "version-one" }),
    seventh = rows.filter({ hasText: "version-seven" });
  await first.getByText("处理版本").click();
  const dialog = page.getByRole("dialog", { name: "论文版本处理" });
  const chooser = dialog.getByLabel("选择另一篇文献");
  const target = await chooser
    .locator("option")
    .filter({ hasText: "version-seven" })
    .getAttribute("value");
  await chooser.selectOption(target);
  await button("保留现有首选版本").click();
  await expect(dialog).toBeHidden();
  await expect(seventh).toContainText("当前首选版");
  await button("引用与前沿").click();
  const selector = page.locator(".analysis-controls .el-select__wrapper");
  await selector.click();
  for (const name of ["version-one", "version-seven"]) {
    const option = page.getByRole("option", { name: new RegExp(name) });
    // Element Plus opens the multiple-select menu asynchronously. A second
    // toggle during its transition can close the menu before the first choice.
    await expect(option).toBeVisible();
    await option.click();
  }
  await page.keyboard.press("Escape");
  await expect(page.locator(".scope article")).toContainText("ablation");
  await page
    .getByLabel("待核验原句", { exact: true })
    .fill("future ablation experiment");
  await page.getByLabel("研究对象", { exact: true }).fill("图像分类");
  await page.getByLabel("研究方法", { exact: true }).fill("消融实验");
  await page
    .getByLabel("核验问题", { exact: true })
    .fill("是否已开展消融实验？");
  await button("预览核验范围").click();
  const snapshot = page.waitForResponse(
    (r) => /\/runs\/[^/]+$/.test(r.url()) && r.request().method() === "GET",
  );
  const accepted = page.waitForResponse(
    (r) => r.url().endsWith("/runs") && r.request().method() === "POST",
  );
  await button("确认并冻结范围").click();
  const response = await accepted;
  expect(response.status()).toBe(202);
  const run = await (await snapshot).json();
  expect(run.versions).toHaveLength(2);
  expect(new Set(run.versions.map((v) => v.versionId)).size).toBe(2);
  expect(new Set(run.versions.map((v) => v.workId))).toEqual(new Set([target]));
  expect(run.origins[0].origins[0].quote).toBe("future ablation experiment");
  expect(run.externalCalls).toBe(0);
  const final = page.locator(".decisions");
  await expect(final).toContainText("终检", { timeout: 25000 });
  await expect(final).toContainText("不可采用");
  await final.getByText("逐文核查", { exact: false }).click();
  await expect(final.locator(".check-row")).toHaveCount(2);
  await expect(final).not.toContainText("unselected-study");
  await expect(final).toContainText("后续研究 0");
  const received = page.waitForEvent("download");
  await button("下载核验结果 Markdown").click();
  const download = await received;
  expect(download.suggestedFilename()).toBe(`核验结果-${run.runId || run.id}.md`);
  const exported = testInfo.outputPath("核验结果.md");
  await download.saveAs(exported);
  const body = await readFile(exported, "utf8");
  for (const edition of run.versions) expect(body).toContain(edition.versionId);
  expect(body).toContain("future ablation experiment");
  expect(body).toMatch(/第\s*1\s*页/);
  expect(body).not.toContain("unselected-study");
});

function twoPagePdf(quote, drawingOnlyFirstPage = false) {
  const pages = ["First page for the offline research reader.", quote];
  const objects = [
    "<< /Type /Catalog /Pages 2 0 R >>",
    "<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 >>",
  ];
  for (const [i, text] of pages.entries()) {
    const contents = drawingOnlyFirstPage && i === 0 ? "0 0 0 rg 100 100 320 400 re f\n" : `BT /F1 14 Tf 72 670 Td (${text}) Tj ET\n`;
    objects.push(
      `<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 7 0 R >> >> /Contents ${4 + 2 * i} 0 R >>`,
      `<< /Length ${contents.length} >>\nstream\n${contents}endstream`,
    );
  }
  objects.push("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
  let document = "%PDF-1.4\n";
  const offsets = [0];
  for (const [index, object] of objects.entries()) {
    offsets.push(document.length);
    document += `${index + 1} 0 obj\n${object}\nendobj\n`;
  }
  const xref = document.length;
  document += `xref\n0 ${offsets.length}\n0000000000 65535 f \n`;
  for (const offset of offsets.slice(1)) {
    document += String(offset).padStart(10, "0") + " 00000 n \n";
  }
  document += `trailer\n<< /Size ${offsets.length} /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF\n`;
  return Buffer.from(document, "ascii");
}

test("P06 reopens a real second PDF page and preserves a text-only location", async ({ page }, testInfo) => {
  test.skip(!process.env.RESEARCH_LIVE_TEST, "Needs an isolated research backend.");
  test.setTimeout(150000);
  const button = (name) => page.getByRole("button", { name, exact: true });
  const quote = "A grounded paragraph reports a repeated image measurement.";
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill(process.env.RESEARCH_TEST_USER || "teacher");
  await page.getByPlaceholder("请输入密码").fill(process.env.RESEARCH_TEST_PASSWORD);
  await button("登录").click();
  await button("＋ 新建项目").click();
  await page.getByPlaceholder("例如，视觉语言模型文献研究").fill("Reader " + Date.now());
  await button("创建项目").click();
  await button("进入论文库").click();
  await page.locator('input[type="file"][multiple]').setInputFiles([
    { name: "OriginalPages.pdf", mimeType: "application/pdf", buffer: twoPagePdf(quote) },
    { name: "TextOnly.txt", mimeType: "text/plain", buffer: Buffer.from(quote) },
  ]);
  const rows = page.locator(".paper-row");
  await expect(rows.locator(".status-pill").filter({ hasText: /可阅读|部分完成/ })).toHaveCount(2, { timeout: 50000 });
  const proof = {};
  for (const [kind, name, number] of [["pdf", "OriginalPages", 2], ["text", "TextOnly", 1]]) {
    await rows.filter({ hasText: name }).getByRole("button", { name: "阅读", exact: true }).click();
    if (kind === "pdf") {
      await expect(page.locator(".reader-shell canvas")).toBeVisible();
      await button("下一页").click();
      await expect(page.locator(".pager input")).toHaveValue("2");
    }
    const selector = kind === "pdf" ? ".textLayer span" : ".source-paragraph";
    const text = page.locator(selector).filter({ hasText: quote }).first();
    await expect(text).toBeAttached();
    await text.evaluate((el, selected) => {
      const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
      let node;
      while ((node = walker.nextNode())) {
        const start = node.textContent.indexOf(selected);
        if (start < 0) continue;
        const range = document.createRange();
        range.setStart(node, start);
        range.setEnd(node, start + selected.length);
        getSelection().removeAllRanges();
        getSelection().addRange(range);
        el.dispatchEvent(new MouseEvent("mouseup", { bubbles: true }));
        return;
      }
      throw new Error("Source quote missing");
    }, quote);
    await expect(page.locator(".selection-card small")).toHaveText(quote);
    await button("核验选段").click();
    await expect(page.locator(".scope .bound blockquote")).toHaveText(quote);
    await button("回到选段").click();
    await expect(page.locator(".reading-block.active")).toContainText(quote);
    await expect(page.locator(".pager input")).toHaveValue(String(number));
    const box = page.locator(".source-highlight");
    if (kind === "pdf" && await box.count()) {
      const highlight = await box.boundingBox();
      const line = await page.locator(".textLayer span").filter({ hasText: quote }).first().boundingBox();
      expect(highlight.width).toBeGreaterThan(0);
      expect(highlight.height).toBeGreaterThan(0);
      expect(highlight.x).toBeLessThan(line.x + line.width);
      expect(highlight.x + highlight.width).toBeGreaterThan(line.x);
      expect(highlight.y).toBeLessThan(line.y + line.height);
      expect(highlight.y + highlight.height).toBeGreaterThan(line.y);
      proof.pdf = { page: number, quote, mode: "overlapping-box", highlight, line };
    } else {
      await expect(box).toHaveCount(0);
      await expect(page.locator(".location-message")).toContainText("暂无可靠坐标");
      await expect(page.locator(".location-message")).toContainText(quote);
      proof[kind] = { page: number, quote, mode: "page-and-quote" };
    }
    if (kind === "pdf") {
      await page.locator(".reader-shell").screenshot({ path: testInfo.outputPath("pdf-page-two.png") });
      await button("← 论文库").click();
    }
  }
  await writeFile(testInfo.outputPath("reader-location.json"), JSON.stringify(proof));
});

test("P06 shows parsed text on an unavailable PDF and reopens its archived revision after reparse", async ({page}, testInfo) => {
  test.skip(!process.env.RESEARCH_LIVE_TEST, "Needs the isolated research service.");
  test.setTimeout(180000);
  const button = name => page.getByRole("button", {name, exact: true});
  const quote = "A preserved quotation identifies the historical edition.";
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill(process.env.RESEARCH_TEST_USER || "teacher");
  await page.getByPlaceholder("请输入密码").fill(process.env.RESEARCH_TEST_PASSWORD);
  await button("登录").click();
  await button("＋ 新建项目").click();
  await page.getByPlaceholder("例如，视觉语言模型文献研究").fill("Reader fallback " + Date.now());
  await button("创建项目").click();
  await button("进入论文库").click();
  await page.locator('input[type="file"][multiple]').setInputFiles({
    name:"ArchivedReader.pdf", mimeType:"application/pdf", buffer:twoPagePdf(quote, true)
  });
  const row = page.locator(".paper-row").filter({hasText:"ArchivedReader"});
  await expect(row.locator(".status-pill")).toContainText("部分完成", {timeout:60000});
  // Only interrupt the browser's file transport. Structure, parsing and revisions use the real service.
  let interrupted = 0;
  await page.route("**/papers/*/file", route => { interrupted++; return route.abort("failed"); });
  const opened = page.waitForResponse(r => /\/papers\/[^/]+\/structure$/.test(r.url()) && r.status() === 200);
  await row.getByRole("button",{name:"阅读",exact:true}).click();
  const response = await opened;
  const old = await response.json();
  const source = old.blocks.find(b => b.text.includes(quote));
  expect(source.page).toBe(2);
  const paperUrl = new URL(response.url()).pathname.replace(/\/structure$/, "");
  await expect(page.locator(".reader-shell .error-message").filter({hasText:"原件暂不可预览，已降级为解析文本"})).toBeVisible();
  await button("下一页").click();
  await expect(page.locator(".pager input")).toHaveValue("2");
  const para = page.locator(".source-paragraph").filter({hasText:quote}).first();
  await expect(para).toBeVisible();
  await expect(page.locator(".reader-shell canvas")).toBeHidden();
  await page.locator(".reader-shell").screenshot({path:testInfo.outputPath("reader-pdf-unavailable.png")});
  await para.evaluate((el, q) => {
    const walker = window.document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
    let node;
    while (node = walker.nextNode()) {
      const begin = node.textContent.indexOf(q);
      if (begin < 0) continue;
      const range = window.document.createRange();
      range.setStart(node,begin); range.setEnd(node,begin+q.length);
      const selection = window.getSelection(); selection.removeAllRanges(); selection.addRange(range);
      el.dispatchEvent(new MouseEvent("mouseup",{bubbles:true})); return;
    }
    throw new Error("Parsed fallback lost the source quote");
  }, quote);
  await button("核验选段").click();
  await expect(page.locator(".scope .bound blockquote")).toHaveText(quote);
  const replay = await page.evaluate(async url => {
    const response = await fetch(url+"/parse",{method:"POST",headers:{Authorization:"Bearer "+sessionStorage.getItem("research-token")}});
    return response.status;
  },paperUrl);
  expect(replay).toBeGreaterThanOrEqual(200); expect(replay).toBeLessThan(300);
  async function readLatest() {
    return page.evaluate(async url => {
      const response=await fetch(url+"/structure",{headers:{Authorization:"Bearer "+sessionStorage.getItem("research-token")}});
      if (!response.ok) throw new Error("Structure did not load");
      return response.json();
    },paperUrl);
  }
  await expect.poll(async () => {
    const latest = await readLatest();
    return ["PARTIAL", "READY"].includes(latest.status) ? latest.parseRevision : 0;
  },{timeout:65000}).toBeGreaterThan(old.parseRevision);
  const latest = await readLatest();
  const nextBlock = latest.blocks.find(b=>b.text.includes(quote));
  expect(nextBlock.page).toBe(source.page);
  const requestedRevisions = [];
  page.on("request", req => {
    const url = new URL(req.url());
    if (url.pathname === paperUrl + "/structure") requestedRevisions.push(url.searchParams.get("parseRevision"));
  });
  const archivedRequest=page.waitForResponse(r => new URL(r.url()).pathname===paperUrl+"/structure"
    && new URL(r.url()).searchParams.get("parseRevision")===String(old.parseRevision) && r.status()===200);
  await button("回到选段").click();
  const archived=await (await archivedRequest).json();
  expect(archived.parseRevision).toBe(old.parseRevision);
  const archivedBlock = archived.blocks.find(b => b.id === source.id);
  expect(archivedBlock.text).toBe(source.text);
  expect(archivedBlock.page).toBe(source.page);
  await expect(page.locator(".reading-block.active")).toHaveAttribute("data-block-id", source.id);
  await expect(page.locator(".reading-block.active")).toContainText(quote);
  await expect(page.locator(".pager input")).toHaveValue("2");
  await expect(page.locator(".pdf-pane canvas")).toBeHidden();
  expect(interrupted).toBeGreaterThan(0);
  expect(requestedRevisions.length).toBeGreaterThan(0);
  expect(new Set(requestedRevisions)).toEqual(new Set([String(old.parseRevision)]));
  await page.locator(".reader-shell").screenshot({path:testInfo.outputPath("reader-archived-page.png")});
  await writeFile(testInfo.outputPath("reader-revision.json"),JSON.stringify({
    interrupted, before:old.parseRevision, current:latest.parseRevision, reopened:archived.parseRevision,
    original:source.id, currentBlock:nextBlock.id, reopenedBlock:archivedBlock.id, requestedRevisions,
    quote, page:source.page
  }));
});
