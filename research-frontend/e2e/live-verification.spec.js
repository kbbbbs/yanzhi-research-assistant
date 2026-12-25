import { test, expect } from "@playwright/test";

test("local papers keep separate versions and a confirmed scope excludes an unselected study", async ({
  page,
}) => {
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
});
