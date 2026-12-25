import { test, expect } from "@playwright/test";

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
