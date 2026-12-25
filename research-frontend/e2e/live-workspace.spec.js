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
    await button("＋ 新建项目").click();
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
  await page.getByRole("button", { name: "＋ 新建项目", exact: true }).click();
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
