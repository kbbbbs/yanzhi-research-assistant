import { test, expect } from "@playwright/test";
import { readFile, writeFile } from "node:fs/promises";

test("P02 confirms a single-version outline, resumes P12 and replays only later events", async ({ page }, info) => {
  test.skip(!process.env.RESEARCH_LIVE_TEST, "Needs an isolated research backend.");
  test.setTimeout(100000);
  const btn = (name, root = page) => root.getByRole("button", { name, exact: true });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill(process.env.RESEARCH_TEST_USER || "teacher");
  await page.getByPlaceholder("请输入密码").fill(process.env.RESEARCH_TEST_PASSWORD || "");
  await btn("登录").click();
  await page.getByRole("button", { name: /^(?:＋ )?新建项目$/ }).click();
  await page.getByPlaceholder("例如，视觉语言模型文献研究").fill("图像建模文献复核 " + Date.now());
  await btn("创建项目").click();
  await btn("进入论文库").click();
  const names = ["局部注意力实验", "参照组"];
  const uploaded = page.waitForResponse(r => r.url().endsWith("/papers") && r.request().method() === "POST");
  await page.locator('input[type="file"][multiple]').setInputFiles(names.map((name, i) => ({
    name: name + ".txt", mimeType: "text/plain",
    buffer: Buffer.from(i ? "另一份研究在低分辨率图像上评价全局注意力。" : "这项实验考察图像建模中的局部注意力。该方法在固定窗口内计算权重。"),
  })));
  const { receipts } = await (await uploaded).json();
  const selected = names.map((_,i)=>receipts.find(r=>r.inputIndex===i).paperId);
  expect(new Set(selected).size).toBe(2);
  const rows = page.locator(".paper-row");
  await expect(rows.locator(".status-pill").filter({ hasText: /可阅读|部分完成/ })).toHaveCount(2, { timeout: 50000 });
  await btn("科研工作台").click();
  const box = page.getByRole("region", { name: "发起研究任务" });
  const detail = page.getByRole("region", { name: "执行详情" });
  const add = async versionId => {
    const list = box.getByLabel("添加文献版本");
    await expect(list.locator("option").filter({ hasText: /可阅读|部分可读/ }).first()).toBeAttached();
    await list.selectOption(versionId, {timeout:5000});
  };
  await btn("准备综述",box).click();
  const objective = box.getByLabel("研究目标", {exact:true});
  await objective.fill("图像建模中的注意力机制");
  await expect(btn("查看计划",box)).toBeDisabled();
  await add(selected[0]);
  await btn("查看计划",box).click();
  await expect(box).toContainText("冻结 1 份版本");
  await objective.fill("图像建模中的局部注意力");
  await expect(btn("确认执行",box)).toHaveCount(0);
  await btn("查看计划",box).click();
  await expect(box).toContainText("第 2 版计划");
  await expect(box).toContainText("提纲经用户确认后");
  await expect(box).toContainText("复核原句与版本");
  await expect(page.locator(".el-message")).toHaveCount(0,{timeout:8000});
  await box.screenshot({path:info.outputPath("p02-plan.png")});
  const start = async () => {
    const created = page.waitForResponse(r => r.url().endsWith("/runs") && r.request().method()==="POST");
    await btn("确认执行",box).click();
    const res = await created;
    expect(res.status()).toBe(202);
    const ticket = await res.json();
    await btn("查看任务",box).click();
    return { ticket, res };
  };
  let disconnect = 0;
  const events = /\/runs\/[^/]+\/events$/;
  const cutOnce = async route => {
    if (disconnect++ === 0) await route.abort("connectionreset");
    else await route.continue();
  };
  await page.route(events, cutOnce);
  const { ticket, res } = await start();
  await expect(detail.getByRole("heading", {name:"综述提纲"})).toBeVisible({timeout:15000});
  await expect(detail.locator(".output")).toContainText("固定窗口");
  await expect(detail.locator(".output")).not.toContainText("低分辨率");
  const base = res.url() + "/" + ticket.runId;
  const headers = {authorization: await res.request().headerValue("authorization")};
  const snapshot = async () => (await page.request.get(base+"/execution",{headers})).json();
  const pending = await snapshot();
  expect(pending.versions).toHaveLength(1);
  expect(pending.status).toBe("WAITING_INPUT");
  await expect.poll(()=>disconnect,{timeout:12000}).toBeGreaterThanOrEqual(2);
  await expect(detail).toContainText("实时更新");
  await page.unroute(events,cutOnce);
  await detail.locator(".output").screenshot({path:info.outputPath("p02-outline.png")});
  const response = page.waitForResponse(r => r.url() === base+"/resume");
  await btn("确认继续",detail).click();
  expect((await (await response).json()).runId).toBe(ticket.runId);
  await expect(detail.getByRole("heading",{name:"综述候选"})).toBeVisible({timeout:15000});
  await expect(detail).toContainText("第 2 次尝试");
  await expect(detail).toContainText("复用第 1 次");
  const done = await snapshot();
  expect(done.status).toBe("SUCCEEDED");
  expect(done.budget.requests).toBe(0);
  const replay = await page.request.get(base+"/events",{headers:{...headers, "Last-Event-ID":String(pending.lastSeq)}});
  expect(replay.status()).toBe(200);
  const seq = Array.from((await replay.text()).matchAll(/^id:\s*(\d+)/gm), m => +m[1]);
  expect(seq).toEqual(done.events.filter(e=>e.seq>pending.lastSeq).map(e=>e.seq));
  expect(seq.length).toBeGreaterThan(0);
  await expect(page.locator(".el-message")).toHaveCount(0,{timeout:8000});
  await detail.screenshot({path:info.outputPath("p02-execution.png")});
  await btn("修改并新建计划",detail).click();
  await btn("多文对比",box).click();
  await add(selected[1]);
  await objective.fill("比较两份研究的注意力机制");
  await expect(btn("查看计划",box)).toBeDisabled();
  await box.getByLabel("已核对变化", {exact:false}).check();
  await btn("查看计划",box).click();
  const next = await start();
  expect(next.ticket.runId).not.toBe(ticket.runId);
  await expect(detail.getByRole("heading",{name:"对比结果"})).toBeVisible({timeout:15000});
  await expect(detail.locator(".output li")).toHaveCount(2);
  const linked = await (await page.request.get(res.url()+"/"+next.ticket.runId+"/execution",{headers})).json();
  expect(linked.parentRunId).toBe(ticket.runId);
  expect((await snapshot()).result.id).toBe(done.result.id);
  await btn("科研工作台").click();
  await btn("另起研究任务",box).click();
  await expect(box.getByRole("button",{name:"核验进展"})).toHaveAttribute("aria-pressed","true");
  await box.getByRole("button",{name:"移出"}).last().click();
  await objective.fill("后续文献是否实测了图像建模的局部注意力？");
  await expect(box.locator(".scope article")).toContainText("固定窗口");
  await box.getByLabel("待核验原句",{exact:true}).fill("图像建模中的局部注意力");
  await box.getByLabel("研究对象",{exact:true}).fill("图像建模");
  await box.getByLabel("研究方法",{exact:true}).fill("局部注意力");
  await btn("使用研究目标",box).click();
  await expect(box.getByLabel("允许按证据缺口补检")).not.toBeChecked();
  await btn("查看计划",box).click();
  await expect(box.getByRole("region",{name:"待确认计划"})).toContainText("关闭补检");
  const verified = await start();
  await expect(detail.locator(".facts")).toContainText("已完成",{timeout:20000});
  await expect(detail.locator(".facts")).toContainText("证据不足");
  await expect(detail).toContainText("未获外部补检授权");
  const check = await (await page.request.get(res.url()+"/"+verified.ticket.runId+"/execution",{headers})).json();
  expect(check.versions.map(v=>v.versionId)).toEqual([selected[0]]);
  expect(check.budget.requests).toBe(0);
  expect(check.decisions.every(d=>!d.adoptable)).toBe(true);
  await expect(page.locator(".el-message")).toHaveCount(0,{timeout:8000});
  await detail.screenshot({path:info.outputPath("p02-verification.png")});
});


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
  await page.getByRole("button", { name: /^(?:＋ )?新建项目$/ }).click();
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
  await page.getByRole("button", { name: /^(?:＋ )?新建项目$/ }).click();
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
  await page.getByRole("button", { name: /^(?:＋ )?新建项目$/ }).click();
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

test("real PDFs A B C retain the original question and only B exports the image claim", async ({ page }, info) => {
  test.skip(!process.env.RESEARCH_LIVE_TEST || !process.env.RESEARCH_PAPER_DIR, "Needs the offline suite's verified PDF mount");
  test.setTimeout(600000);
  const { createHash } = await import("node:crypto");
  const { join } = await import("node:path");
  const btn = name => page.getByRole("button", { name, exact: true });
  const label = name => page.getByLabel(name, { exact: true });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill(process.env.RESEARCH_TEST_USER || "teacher");
  await page.getByPlaceholder("请输入密码").fill(process.env.RESEARCH_TEST_PASSWORD);
  await btn("登录").click();
  await page.getByRole("button", { name: /^(?:＋ )?新建项目$/ }).click();
  await page.getByPlaceholder("例如，视觉语言模型文献研究").fill("真实文献 " + Date.now());
  await btn("创建项目").click();
  await btn("进入论文库").click();

  const files = ["1706.03762v7.pdf", "1706.03762v1.pdf", "parmar18a.pdf"];
  const ids = [], hashes = [];
  const row = id => page.locator('.paper-row[data-version-id="' + id + '"]');
  for (const name of files) {
    const path = join(process.env.RESEARCH_PAPER_DIR, name);
    hashes.push(createHash("sha256").update(await readFile(path)).digest("hex"));
    const uploaded = page.waitForResponse(r => r.url().endsWith("/papers") && r.request().method() === "POST");
    await page.locator('input[type="file"][multiple]').setInputFiles(path);
    const receipt = (await (await uploaded).json()).receipts[0];
    expect(receipt.status).toBe("ACCEPTED");
    ids.push(receipt.paperId);
    await expect(row(receipt.paperId).locator(".status-pill")).toHaveText(/可阅读|部分完成/, { timeout: 140000 });
  }
  await row(ids[1]).getByText("处理版本").click();
  const dialog = page.getByRole("dialog", { name: "论文版本处理" });
  await dialog.getByLabel("选择另一篇文献").selectOption(ids[0]);
  await btn("保留现有首选版本").click();
  await expect(dialog).toBeHidden();
  await expect(row(ids[0])).toContainText("当前首选版");
  await btn("引用与前沿").click();

  async function toggle(...indices) {
    await page.locator(".analysis-controls .el-select__wrapper").click();
    for (const i of indices) {
      const option = page.locator(".el-select-dropdown:visible").getByRole("option").filter({ hasText: files[i] });
      await expect(option).toHaveCount(1);
      await option.click();
    }
    await page.keyboard.press("Escape");
    await expect(page.locator(".el-select-dropdown:visible")).toHaveCount(0);
  }
  await toggle(0, 1);
  await page.getByLabel("原句所在文献").selectOption(ids[0]);
  const paragraph = page.getByLabel("原文段落");
  const pages = paragraph.locator("option").filter({ hasText: "第 10 页" });
  await expect(pages.first()).toBeAttached();
  let quote;
  for (const option of await pages.all()) {
    await paragraph.selectOption(await option.getAttribute("value"));
    const text = await page.locator(".scope article").textContent();
    const start = text.indexOf("local, restricted attention");
    if (start >= 0) {
      quote = text.slice(start).split(".")[0];
      break;
    }
  }
  expect(quote).toBeTruthy();
  await label("待核验原句").fill(quote);
  await label("核验问题").fill("图像任务是否有局部注意力实验？音频任务是否有局部注意力实验？视频任务是否有局部注意力实验？");
  await label("研究对象").fill("图像");
  await label("研究方法").fill("局部注意力");
  await btn("拆分问题").click();
  for (const [number, object] of [[2,"音频"],[3,"视频"]]) {
    await btn("命题 " + number).click();
    await label("研究对象").fill(object);
    await expect(label("待核验原句")).toHaveValue(quote);
  }

  const panel = page.locator(".decisions");
  const proof = { runs: [] };
  let b;
  for (const tag of "ABC") {
    if (tag !== "A") await toggle(2);
    await btn("预览核验范围").click();
    const created = page.waitForResponse(r => r.url().endsWith("/runs") && r.request().method() === "POST");
    const finished = page.waitForResponse(async r => {
      if (!/\/runs\/[^/?]+\?include=scope$/.test(r.url()) || r.request().method() !== "GET") return false;
      return !["QUEUED","RUNNING"].includes((await r.json()).status);
    }, {timeout: 90000});
    await btn("确认并冻结范围").click();
    const ticket = await (await created).json();
    const run = await (await finished).json();
    expect(run.runId).toBe(ticket.runId);
    expect(run.status).toBe("SUCCEEDED");
    if (proof.runs.length) expect(run.parentRunId).toBe(proof.runs.at(-1).id);
    const count = tag === "B" ? 3 : 2;
    expect(run.versions.map(v => v.sha256).sort()).toEqual(hashes.slice(0,count).sort());
    expect(run.externalCalls).toBe(0);
    expect(run.origins.map(c => c.origins[0].quote)).toEqual([quote,quote,quote]);
    const decisions = run.decisions.filter(d => d.stage === "FINAL");
    const verdicts = decisions.map(d => d.verdict);
    expect(verdicts).toEqual([tag==="B" ? "SUPPORTED" : "INSUFFICIENT","INSUFFICIENT","INSUFFICIENT"]);
    expect(decisions.map(d => d.checkedCount)).toEqual([count,count,count]);
    const adoptable = decisions.map(d => d.adoptable);
    expect(adoptable).toEqual([tag==="B", false, false]);
    await expect(panel).toContainText("终检");
    await expect(panel.locator(".sentence")).toHaveCount(tag==="B" ? 1 : 0);
    proof.runs.push({tag,id:run.runId,scope:run.scopeId,versions:run.versions.map(v=>v.versionId),verdicts,adoptable,calls:run.externalCalls});
    if (tag==="B") {
      b = run;
      const original = run.versions.find(v=>v.versionId===ids[0]);
      const earlier = run.versions.find(v=>v.versionId===ids[1]);
      const ft = run.versions.find(v=>v.versionId===ids[2]);
      expect(original.workId).toBeTruthy();
      expect(earlier.workId).toBe(original.workId);
      expect(ft.workId).not.toBe(original.workId);
      proof.followup = {versionId:ft.versionId,parseRev:ft.parseRev,workId:ft.workId};
      const pages = new Set();
      const evidence = panel.locator(".claim-result").first().locator(".tags").getByRole("button", { name: /^证据 \d+$/ });
      await expect(evidence).toHaveCount(decisions[0].evidenceIds.length);
      const card = panel.locator(".claim-result").first().locator(".readback");
      for (const [i, item] of (await evidence.all()).entries()) {
        const pending = page.waitForResponse(r => r.url().includes("/evidence/") && r.request().method()==="GET");
        await item.click();
        const response = await pending;
        expect(response.status()).toBe(200);
        const value = await response.json();
        expect(value.evidenceId).toBe(decisions[0].evidenceIds[i]);
        expect(value.scopeId).toBe(run.scopeId);
        await expect(card.locator("blockquote")).toHaveText(value.quote);
        await expect(card).toContainText(value.evidenceId);
        if (value.anchor.page) await expect(card).toContainText("第 " + value.anchor.page + " 页");
        if (value.direction === "FOR" && value.anchor.versionId === ids[2]) pages.add(value.anchor.page);
        if (pages.has(5) && pages.has(6)) break;
      }
      expect([...pages]).toEqual(expect.arrayContaining([5,6]));
      proof.pages = [...pages].sort((a,b)=>a-b);
    }
    await panel.locator(".claim-result").first().screenshot({path:info.outputPath("real-"+tag+".png")});
  }
  const history = page.getByLabel("查看已确认的范围");
  await history.selectOption(b.runId);
  await expect(panel.locator(".sentence")).toHaveCount(1);
  proof.historicalRun = await history.inputValue();
  await btn("写入与导出").click();
  await label("草稿标题").fill("图像任务的局部注意力实验");
  await btn("创建草稿").click();
  await label("采用命题 1").check();
  await btn("预览写入").click();
  await btn("确认写入").click();
  const sentence = b.decisions.find(d=>d.stage==="FINAL" && d.adoptable).sentence;
  await expect(label("第 1 句")).toHaveValue(sentence);
  await btn("预检核验稿").click();
  const pending = page.waitForEvent("download");
  await btn("下载核验稿").click();
  const path = info.outputPath("B-draft.md");
  await (await pending).saveAs(path);
  const bytes = await readFile(path);
  expect(bytes.toString()).toContain(sentence);
  proof.markdown = createHash("sha256").update(bytes).digest("hex");
  await writeFile(info.outputPath("real-ui.json"), JSON.stringify(proof));
});

test("P03 manual supplement stages one version, confirms a linked run and archives only that version", async ({page}, info) => {
  test.skip(!process.env.RESEARCH_LIVE_TEST, "Needs an isolated research backend.");
  test.setTimeout(110000);
  const btn = (name, root=page) => root.getByRole("button", { name, exact: true });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill(process.env.RESEARCH_TEST_USER || "teacher");
  await page.getByPlaceholder("请输入密码").fill(process.env.RESEARCH_TEST_PASSWORD || "");
  await btn("登录").click();
  await page.getByRole("button", { name: /^(?:＋ )?新建项目$/ }).click();
  await page.getByPlaceholder("例如，视觉语言模型文献研究").fill("手动补录与归档 " + Date.now());
  await btn("创建项目").click();
  await btn("进入论文库").click();
  const upload = async (name, text) => {
    const received=page.waitForResponse(r=>r.url().endsWith("/papers") && r.request().method()==="POST");
    await page.locator('input[type="file"][multiple]').setInputFiles([{
      name:name+".txt", mimeType:"text/plain", buffer:Buffer.from(text),
    }]);
    const id=(await (await received).json()).receipts[0].paperId;
    const row=page.locator('[data-version-id="'+id+'"]');
    await expect(row.locator(".status-pill")).toHaveText(/可阅读|部分完成/,{timeout:40000});
    return {id,row};
  };
  const a=await upload("original-question","We propose a future ablation experiment on image classification.");
  await a.row.locator(".el-checkbox").click();
  await btn("引用与前沿").click();
  await expect(page.locator(".scope article")).toContainText("ablation");
  await page.getByLabel("待核验原句",{exact:true}).fill("future ablation experiment");
  await page.getByLabel("研究对象",{exact:true}).fill("图像分类");
  await page.getByLabel("研究方法",{exact:true}).fill("消融实验");
  await page.getByLabel("核验问题",{exact:true}).fill("是否已开展消融实验？");
  const starts=[];
  page.on("request",r=>{ if(r.method()==="POST" && r.url().endsWith("/runs")) starts.push(r.url()); });
  const confirm = async () => {
    const submitted=page.waitForResponse(r=>r.url().endsWith("/runs") && r.request().method()==="POST");
    await btn("确认并冻结范围").click();
    const response=await submitted;
    expect(response.status()).toBe(202);
    const ticket=await response.json();
    await expect(page.locator(".decisions")).toContainText("终检",{timeout:25000});
    return {response,id:ticket.runId};
  };
  await btn("预览核验范围").click();
  const original=await confirm();
  const root=original.response.url().replace(/\/runs$/,"");
  const headers={authorization:await original.response.request().headerValue("authorization")};
  const read=async id=>(await page.request.get(root+"/runs/"+id+"?include=scope",{headers})).json();
  await btn("手动补文").click();
  await expect(page.locator(".discovery-search")).toBeVisible();
  await page.getByPlaceholder("输入论文标题、关键词或研究问题").fill("image ablation");
  await btn("论文库").click();
  const b=await upload("additional-study","A separate study measured the cost of convolutional classifiers in 2024.");
  await btn("加入待加清单",b.row).click();
  await btn("返回检索与追踪").click();
  await expect(page.getByPlaceholder("输入论文标题、关键词或研究问题")).toHaveValue("image ablation");
  await expect(page.locator(".upload-report")).toContainText("核验待加清单 · 1 篇");
  await page.locator(".upload-report").screenshot({path:info.outputPath("p03-pending.png")});
  expect(starts).toHaveLength(1);
  const before=await read(original.id);
  expect(before.versions.map(v=>v.versionId)).toEqual([a.id]);
  await btn("确认待加并返回核验").click();
  await expect(page.locator(".scope")).toContainText("已选 2 份版本");
  const preview=page.waitForResponse(r=>r.url().includes("/plans") && r.request().method()==="POST");
  await btn("预览核验范围").click();
  const payload=(await preview).request().postDataJSON();
  expect(payload.parentRunId).toBe(original.id);
  expect(payload.grants.externalSearch).toBe(false);
  expect(payload.versions.map(v=>v.versionId)).toEqual([a.id,b.id]);
  expect(starts).toHaveLength(1);
  const linked=await confirm();
  expect(linked.id).not.toBe(original.id);
  expect((await read(linked.id)).versions).toHaveLength(2);
  expect((await read(original.id)).versions).toEqual(before.versions);
  await btn("论文库").click();
  const archive = async () => {
    await btn("更多",b.row).click();
    await page.getByRole("menuitem",{name:"归档此版本（无法恢复）",exact:true}).click();
    const dialog=page.locator(".el-message-box");
    await expect(dialog).toContainText(/历史引用 [1-9]\d* 项/);
    await expect(dialog).toContainText("当前版本无法恢复");
    return dialog;
  };
  const cancelled=await archive();
  await btn("取消",cancelled).click();
  await expect(cancelled).toBeHidden();
  await expect(b.row).toBeVisible();
  const dialog=await archive();
  await dialog.screenshot({path:info.outputPath("p03-archive.png")});
  await btn("确认归档，无法恢复",dialog).click();
  await expect(b.row).toHaveCount(0);
  await expect(a.row).toBeVisible();
  const archiveRecord=await page.request.get(root+"/papers/"+b.id,{headers});
  expect(archiveRecord.status()).toBe(200);
  expect((await archiveRecord.json()).archived).toBe(true);
  expect((await page.request.post(root+"/papers/"+b.id+"/parse",{headers,data:{}})).status()).toBe(422);
  expect((await read(linked.id)).versions.map(v=>v.versionId)).toEqual([a.id,b.id]);
  expect((await read(original.id)).externalCalls).toBe(0);
  expect(starts).toHaveLength(2);
});

// Only isolated temporary projects. D03 has one citation and a separate direct experiment.
test("P04 discovery keeps independent evidence, preserves both proposal sources and reopens a covered claim", async ({page}, info) => {
  test.skip(!process.env.RESEARCH_LIVE_TEST, "Needs the isolated research backend.");
  test.setTimeout(140000);
  const button=(name,scope=page)=>scope.getByRole("button",{name,exact:true});
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill(process.env.RESEARCH_TEST_USER || "teacher");
  await page.getByPlaceholder("请输入密码").fill(process.env.RESEARCH_TEST_PASSWORD || "");
  await button("登录").click();
  await page.getByRole("button", { name: /^(?:＋ )?新建项目$/ }).click();
  await page.getByPlaceholder("例如，视觉语言模型文献研究").fill("独立证据与设想 " + Date.now());
  await button("创建项目").click();
  await button("进入论文库").click();
  const upload=page.waitForResponse(r=>r.url().endsWith("/papers") && r.request().method()==="POST");
  const sample = [
    ["原作",2019,"未来将检验局部注意力能否用于图像建模。"],
    ["概念梳理",2020,"本文对文献 [1] 的序列窗口定义进行术语梳理。仅讨论概念，不提供实验结果。\n\n参考文献\n[1] 测试组. 局部序列注意力的原作. 2019."],
    ["独立研究",2021,"在 TestImage 的 split-A 上，Global-A 与 Local-A 均为八层，使用同一训练预算和评测协议。测试集 NLL 越低越好，Global-A 为 3.20 bits/dim，采用局部注意力的 Local-A 为 3.00 bits/dim。"],
    ["显存甲",2021,"未来拟验证局部注意力是否降低图像推理显存。"],
    ["显存乙",2022,"后续将考察图像推理中局部注意力能否减少显存使用。"],
  ];
  await page.locator('input[type="file"][multiple]').setInputFiles(sample.map(([label,year,body],n)=>({
    name:"paper-"+n+".txt", mimeType:"text/plain",
    buffer:Buffer.from("题名　局部序列注意力的"+label+"\n作者　测试组\n年份　"+year+"\n\n"+body),
  })));
  const ids=(await (await upload).json()).receipts.map(x=>x.paperId);
  for(const id of ids) {
    const row=page.locator('[data-version-id="'+id+'"]');
    await expect(row.locator(".status-pill")).toHaveText(/可阅读|部分完成/,{timeout:45000});
    await row.locator(".el-checkbox").click();
  }
  await button("引用与前沿").click();
  await button("构建引用网络").click();
  await expect(page.getByTestId("graph-chart")).toHaveAttribute("data-ready","true",{timeout:25000});
  const discover=page.waitForResponse(r=>r.url().endsWith("/ideas")&&r.request().method()==="POST");
  await page.getByTestId("discover-selected").click();
  const snapshot=await (await discover).json();
  expect(snapshot.paperIds.slice().sort()).toEqual(ids.slice().sort());
  const panel=page.getByTestId("idea-review");
  const item=q=>panel.locator("[data-idea-id]").filter({hasText:q}).first();
  await item("显存").click();
  await expect(panel.locator(".idea-origin")).toHaveCount(2);
  await button("确认合并",panel).click();
  await expect(button("送入核验",panel)).toBeEnabled();
  await expect(page.locator(".el-message")).toHaveCount(0,{timeout:12000});
  await panel.screenshot({path:info.outputPath("p04-merged.png")});
  await button("拆回单条",panel).click();
  await expect(panel.locator("[data-idea-id]")).toHaveCount(3);
  await item("图像建模").click();
  await button("确认设想",panel).click();
  await button("送入核验",panel).click();
  await expect(page.locator(".scope")).toContainText("未来将检验");
  await button("预览核验范围").click();
  await button("确认并冻结范围").click();
  await expect(page.locator(".decisions")).toContainText("终检",{timeout:30000});
  await expect(panel).toContainText("已有覆盖 1",{timeout:15000});
  await button("已有覆盖 1",panel).click();
  await expect(panel.locator(".idea-origin")).toContainText("未来将检验");
  await expect(page.locator(".el-message")).toHaveCount(0,{timeout:12000});
  await panel.screenshot({path:info.outputPath("p04-covered.png")});
  await button("回到原句",panel).first().click();
  await expect(page.locator(".reader-page")).toContainText("未来将检验");
  await button("返回设想").click();
  await expect(panel.locator(".idea-origin")).toContainText("未来将检验");
});
