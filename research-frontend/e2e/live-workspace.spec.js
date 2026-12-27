import { test, expect } from "@playwright/test";
import { createHash } from "node:crypto";
import { readFile } from "node:fs/promises";

// The two payloads must be byte-for-byte identical to the supplied D02 CSV entries.
for (const [name, last, sha] of [
  ["ImageTransformer_Table4_CIFAR10.csv", "2.99", "b603c7c547653ae683ca0560bea77b8a9f0df7af9c9ff3b4b5e31564b8496cf3"],
  ["WrongRow.csv", "2.90", "b510025b9fde6718e8d2c24cbffd4f7ccdec8a897d2e0b55f6511de91ec36842"],
]) {
  test("D02 live chart and both exports retain human review for " + name, async ({page}, testInfo) => {
    test.skip(!process.env.RESEARCH_LIVE_TEST, "Needs an isolated research backend");
    test.setTimeout(150000);
    const button = (name) => page.getByRole("button", {name, exact:true});
    const payload = Buffer.from(["bsize,NLL_bits_per_dim","8,4.06","16,3.47","64,3.13","256,"+last,""].join("\r\n"));
    expect(createHash("sha256").update(payload).digest("hex")).toBe(sha);
    await page.goto("/");
    await page.getByPlaceholder("请输入用户名").fill(process.env.RESEARCH_TEST_USER || "teacher");
    await page.getByPlaceholder("请输入密码").fill(process.env.RESEARCH_TEST_PASSWORD || "");
    await button("登录").click();
    await page.getByRole("button", { name: /^(?:＋ )?新建项目$/ }).click();
    await page.getByPlaceholder("例如，视觉语言模型文献研究").fill("D02 " + Date.now());
    await button("创建项目").click();
    await button("进入论文库").click();
    await button("科研绘图").click();
    await page.locator('input[type="file"][accept=".csv"]').setInputFiles({
      name, mimeType:"text/csv", buffer:payload,
    });
    await expect(page.getByText(name, {exact:true})).toBeVisible();
    await page.getByPlaceholder("输入标题", {exact:true}).fill("原表重绘 · 表 4 · 八层 1D · CIFAR-10 测试集");
    await page.locator(".plot-fields label").filter({hasText:"纵轴单位"}).locator("input").fill("bits/dim");
    await button("生成图表与图注").click();
    await expect(page.locator(".figure-preview img")).toBeVisible({timeout:100000});
    await expect(page.locator(".chart-review")).toContainText("图注待核");
    await expect(page.locator(".chart-review")).toContainText("人工核实");
    async function get(label, suffix) {
      const download = page.waitForEvent("download");
      await button(label).click();
      const file = await download;
      await file.saveAs(testInfo.outputPath(name+suffix));
      return readFile(await file.path(),"utf8");
    }
    const data = JSON.parse(await get("下载 summary.json", ".json"));
    expect(data).toMatchObject({
      verificationStatus:"REVIEW_REQUIRED", adoptable:false, sourceSha256:sha, rows:4,
      columns:["bsize","NLL_bits_per_dim"],
    });
    expect(data.statistics.NLL_bits_per_dim.lastMinusFirst).toBeCloseTo(Number(last)-4.06, 6);
    expect(await get("导出 Markdown", ".md")).toContain("图注待核");
  });
}

test("real backend creates a project, parses a PDF and renders a CSV figure", async ({
  page,
}) => {
  test.skip(
    !process.env.RESEARCH_LIVE_TEST,
    "Requires an explicitly configured local research backend.",
  );
  test.setTimeout(120000);
  await page.goto("/");
  await page
    .getByPlaceholder("请输入用户名")
    .fill(process.env.RESEARCH_TEST_USER || "teacher");
  await page
    .getByPlaceholder("请输入密码")
    .fill(process.env.RESEARCH_TEST_PASSWORD || "");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page.locator(".sidebar")).toBeVisible();
  await page.getByRole("button", { name: /^(?:＋ )?新建项目$/ }).click();
  await page
    .getByPlaceholder("例如，视觉语言模型文献研究")
    .fill(`UI integration ${Date.now()}`);
  await page.getByRole("button", { name: "创建项目", exact: true }).click();
  await page.getByRole("button", { name: "进入论文库", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: "把论文放在这里" }),
  ).toBeVisible();

  const pieces = ["%PDF-1.4\n"],
    offsets = [0];
  const stream =
    "BT /F1 12 Tf 40 450 Td (Attention uses queries keys and values.) Tj 0 -50 Td (1 Introduction) Tj ET";
  const objects = [
    "<< /Type /Catalog /Pages 2 0 R >>",
    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 500] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
    "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    `<< /Length ${Buffer.byteLength(stream)} >>\nstream\n${stream}\nendstream`,
  ];
  objects.forEach((object, index) => {
    offsets.push(Buffer.byteLength(pieces.join("")));
    pieces.push(`${index + 1} 0 obj\n${object}\nendobj\n`);
  });
  const xref = Buffer.byteLength(pieces.join(""));
  pieces.push(
    `xref\n0 6\n0000000000 65535 f \n${offsets
      .slice(1)
      .map((offset) => `${String(offset).padStart(10, "0")} 00000 n \n`)
      .join("")}trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF`,
  );
  await page
    .locator('input[type="file"][multiple]')
    .setInputFiles({
      name: "ui-source.pdf",
      mimeType: "application/pdf",
      buffer: Buffer.from(pieces.join("")),
    });
  await expect(page.locator(".paper-row")).toHaveCount(1);
  await expect(page.locator(".paper-row .status-pill")).toHaveText(
    /可阅读|部分完成/,
    { timeout: 60000 },
  );
  await page.getByRole("button", { name: "阅读", exact: true }).click();
  await expect(page.locator(".textLayer")).toContainText(
    "Attention uses queries",
    { timeout: 15000 },
  );

  await page.getByRole("button", { name: "科研绘图", exact: true }).click();
  await page
    .locator('input[type="file"][accept=".csv"]')
    .setInputFiles({
      name: "training.csv",
      mimeType: "text/csv",
      buffer: Buffer.from("epoch,loss\n1,0.9\n2,0.4\n3,0.2\n"),
    });
  await expect(page.getByText("training.csv", { exact: true })).toBeVisible();
  await page
    .getByRole("button", { name: "生成图表与图注", exact: true })
    .click();
  await expect(page.locator(".figure-preview img")).toBeVisible({
    timeout: 60000,
  });
  await expect(
    page.getByRole("button", { name: "下载绘图脚本", exact: true }),
  ).toBeVisible();
  await page.screenshot({
    path: "test-results/live-research-chart.png",
    fullPage: true,
  });
});

test("P03 FI manual review cancels then publishes the last reference with a source region",async ({page},info)=>{
  test.skip(!process.env.RESEARCH_LIVE_TEST || !process.env.RESEARCH_PAPER_DIR,"Requires isolated backend and FI scan");
  test.setTimeout(210000);
  const {join}=await import("node:path");
  const path=join(process.env.RESEARCH_PAPER_DIR,"1706.03762v1_img.pdf");
  expect(createHash("sha256").update(await readFile(path)).digest("hex"))
    .toBe("cf208251e77da525e8417fac8171a6accb1e0eeacd89777197fc4420cc5e3e79");
  const btn=(name,root=page)=>root.getByRole("button",{name,exact:true});
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill(process.env.RESEARCH_TEST_USER || "teacher");
  await page.getByPlaceholder("请输入密码").fill(process.env.RESEARCH_TEST_PASSWORD);
  await btn("登录").click();
  await page.getByRole("button", { name: /^(?:＋ )?新建项目$/ }).click();
  await page.getByPlaceholder("例如，视觉语言模型文献研究").fill("P03 真实扫描页核对 "+Date.now());
  await btn("创建项目").click();
  await btn("进入论文库").click();
  await page.locator('input[type="file"][multiple]').setInputFiles(path);
  await expect(page.locator(".paper-row .status-pill")).toHaveText(/部分完成/,{timeout:120000});
  await btn("阅读").click();
  const reader=page.locator(".reader-toolbar");
  const number=reader.getByRole("spinbutton");
  await expect(number).toBeEnabled({timeout:20000});
  await number.fill("12");await number.press("Enter");
  const dialog=page.getByRole("dialog",{name:"核对解析"});
  const image=dialog.getByRole("img",{name:"第 12 页原图"});
  const trigger=()=>page.waitForResponse(r=>r.url().endsWith("/review/preview"));
  async function drag(y1,y2) {
    await expect(image).toBeVisible({timeout:15000});
    await image.evaluate((el,fraction)=>{
      const pane=el.closest(".scroll-frame");
      pane.scrollTop=el.clientHeight*fraction-pane.clientHeight/2;
    },y1);
    const {x,y,width,height}=await image.boundingBox();
    await page.mouse.move(x+width*.165,y+height*y1);
    await page.mouse.down();
    await page.mouse.move(x+width*.84,y+height*y2,{steps:6});
    await page.mouse.up();
    await expect(dialog.locator(".region")).toBeVisible();
  }
  // Transcribed from the FI original, not an OCR result.
  const earlier="[35] Jie Zhou, Ying Cao, Xuguang Wang, Peng Li, and Wei Xu. Deep recurrent models with fast-forward connections for neural machine translation. CoRR, abs/1606.04199, 2016.";
  const last="[36] Muhua Zhu, Yue Zhang, Wenliang Chen, Min Zhang, and Jingbo Zhu. Fast and accurate shift-reduce constituent parsing. In Proceedings of the 51st Annual Meeting of the ACL (Volume 1: Long Papers), pages 434–443. ACL, August 2013.";
  async function open(text) {
    await btn("核对解析",reader).click();
    await expect(image).toBeVisible({timeout:15000});
    if(text===earlier)await drag(.487,.527);
    else await drag(.862,.916);
    await dialog.getByLabel("处理方式").selectOption("MANUAL");
    await dialog.getByLabel("人工补录内容").fill(text);
    await dialog.getByRole("checkbox",{name:/带编号参考文献/}).check();
    const waiting=trigger();
    await btn("预览补录",dialog).click();
    const res=await waiting;
    expect(res.status()).toBe(200);
    const p=await res.json();
    expect(p.mode).toBe("MANUAL");
    expect(p.oldText).toBe("");
    expect(p.newText.trim()).toBe(text);
    await expect(btn("确认修订",dialog)).toBeEnabled();
    return res;
  }
  async function publish(revision) {
    const commit=page.waitForResponse(r=>r.url().endsWith("/review/confirm"));
    await btn("确认修订",dialog).click();
    const res=await commit;
    expect(res.status()).toBe(200);
    expect(await res.json()).toMatchObject({parseRevision:revision,actualMode:"KEYWORD",status:"PARTIAL"});
    await expect(page.locator(".location-message")).toContainText("仍为修订 "+(revision-1));
    await btn("切换至修订 "+revision,reader).click();
    await expect(page.locator(".location-message")).toContainText("已切换至修订 "+revision+" · 第 12 页",{timeout:20000});
  }
  if(process.env.RESEARCH_P03_OCR==="local") {
    await btn("核对解析",reader).click();
    await drag(.862,.916);
    await dialog.getByLabel("处理方式").selectOption("LOCAL");
    const waiting=trigger();
    await btn("预览识别",dialog).click();
    const preview=await waiting;
    expect(preview.status()).toBe(200);
    const {mode,oldText,newText}=await preview.json();
    expect(mode).toBe("LOCAL");
    expect(oldText).toBe("");
    expect(newText).toMatch(/Zhang/i);
    expect(newText).toMatch(/constituent\s+parsing/i);
    expect(newText).not.toMatch(/Figure\s+3/);
    await expect(btn("确认修订",dialog)).toBeEnabled();
    await dialog.screenshot({path:info.outputPath("p03-ocr-preview.png")});
    const aborted=page.waitForResponse(r=>r.url().endsWith("/review/cancel"));
    await btn("取消",dialog).click();
    expect((await aborted).status()).toBe(200);
    const {writeFile}=await import("node:fs/promises");
    await writeFile(info.outputPath("p03-ocr.json"),JSON.stringify({mode,newText,page:12,cancelled:true}));
  }
  await open(earlier);
  await publish(2);
  const res=await open(last);
  const url=res.url().split("/pages/12/")[0]+"/structure";
  const headers={Authorization:await res.request().headerValue("authorization")};
  const edition=async rev=>(await page.request.get(url+(rev?"?parseRevision="+rev:""),{headers})).json();
  const before=await edition();
  expect(before.references.map(r=>r.label)).toEqual(["35"]);
  const aborted=page.waitForResponse(r=>r.url().endsWith("/review/cancel"));
  await btn("取消",dialog).click();
  expect((await aborted).status()).toBe(200);
  expect((await edition()).indexVersion).toBe(before.indexVersion);
  await open(last);
  await dialog.screenshot({path:info.outputPath("p03-fi-manual-preview.png")});
  await drag(.865,.914);
  await expect(btn("确认修订",dialog)).toBeDisabled();
  await btn("预览补录",dialog).click();
  await expect(dialog.locator(".comparison")).toContainText("434–443");
  await publish(3);
  const current=await edition();
  expect(current.indexVersion).not.toBe(before.indexVersion);
  expect((await edition(2)).references.map(r=>r.label)).toEqual(["35"]);
  expect(current.references.map(r=>r.label)).toEqual(["35","36"]);
  const entry=current.references.at(-1);
  expect(entry).toMatchObject({page:12,coordinateCoverage:"REGION_ONLY"});
  expect(entry.raw).toContain("434–443. ACL, August 2013.");
  expect(entry.raw).not.toContain("Figure 3");
  await page.locator(".reader-outline button").filter({hasText:"Muhua Zhu"}).click();
  await expect(page.locator(".source-highlight")).toBeVisible();
  await btn("核对解析",reader).click();
  await btn("下一页",dialog).click();
  await expect(dialog.getByRole("img",{name:"第 13 页原图"})).toBeVisible({timeout:15000});
  await dialog.screenshot({path:info.outputPath("p03-fi-caption-next-page.png")});
  await btn("取消",dialog).click();
});
