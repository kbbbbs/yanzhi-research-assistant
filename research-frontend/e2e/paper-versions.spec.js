import { test, expect } from "@playwright/test";

const button = (root, name) => root.getByRole("button", { name, exact: true });
const papers = [
  {
    id: "new", revision: 10, title: "正文修改稿", status: "READY",
    duplicateCandidates: [
      { paperId: "first", title: "初稿", contentOverlap: 0.89 },
      { paperId: "second", title: "会议稿", recommendation: "核对数据集" },
    ],
  },
  { id: "first", revision: 2, title: "初稿", status: "READY" },
  { id: "second", revision: 7, title: "会议稿", status: "READY" },
  { id: "short", revision: 4, title: "短文", status: "READY", pageCount: 1 },
];
test.beforeEach(async ({ page }) => {
  page.submitted = [];
  await page.route("**/api/research/**", async (route) => {
    const req = route.request();
    const path = new URL(req.url()).pathname;
    const json = (body, status = 200) => route.fulfill({ status, json: body });
    if (path.endsWith("/auth/login"))
      return json({ token: "mock", user: { id: "reader", username: "reader" } });
    if (path.endsWith("/projects")) return json([{ id: "P", title: "学术项目" }]);
    if (path.endsWith("/models")) return json({});
    if (path.endsWith("/papers")) return json(papers);
    if (path.endsWith("/duplicate") && req.method() === "POST") {
      page.submitted.push({ path, body: req.postDataJSON() });
      if (page.conflict) return json({ message: "版本已有变化，请刷新" }, 409);
      return json({});
    }
    return json([]);
  });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("reader");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await button(page, "登录").click();
  await expect(page.locator(".paper-row")).toHaveCount(4);
});
async function open(page, title) {
  const row = page.locator(".paper-row").filter({ hasText: title });
  const trigger = button(row, "处理版本");
  await expect(trigger).toBeVisible();
  await trigger.click();
  const dialog = page.getByRole("dialog", { name: "论文版本处理" });
  await expect(dialog).toBeVisible();
  return dialog;
}
const chooser = (dialog) => dialog.getByLabel("选择另一篇文献");
test("no candidate is preselected; second candidate revision and preference are explicit", async ({ page }) => {
  const dialog = await open(page, "正文修改稿");
  await expect(button(dialog, "保留现有首选版本")).toBeDisabled();
  await expect(chooser(dialog)).toHaveValue("");
  await chooser(dialog).selectOption("second");
  await expect(dialog).toContainText("核对数据集");
  await button(dialog, "保留现有首选版本").click();
  await expect(dialog).toBeHidden();
  expect(page.submitted).toEqual([{
    path: "/api/research/projects/P/papers/new/duplicate",
    body: {
      candidateId: "second", expectedRevision: 10, expectedCandidateRevision: 7,
      decision: "PREFER_EXISTING", preferredVersionId: "second",
    },
  }]);
});
for (const [label, decision, preferred] of [
  ["保留两个版本", "KEEP_BOTH", "second"],
  ["将新版本设为首选", "PREFER_NEW", "short"],
  ["判定为独立文献", "INDEPENDENT", null],
]) {
  test("manual short-paper pairing: " + decision, async ({ page }) => {
    const dialog = await open(page, "短文");
    await expect(chooser(dialog).locator('option[value="short"]')).toHaveCount(0);
    await chooser(dialog).selectOption("second");
    if (decision === "KEEP_BOTH") {
      await expect(button(dialog, label)).toBeDisabled();
      await dialog.getByLabel("保留两个版本时的首选文献").selectOption("second");
    }
    await button(dialog, label).click();
    await expect(dialog).toBeHidden();
    expect(page.submitted).toEqual([{
      path: "/api/research/projects/P/papers/short/duplicate",
      body: {
        candidateId: "second", expectedRevision: 4, expectedCandidateRevision: 7,
        decision, ...(preferred ? { preferredVersionId: preferred } : {}),
      },
    }]);
  });
}
test("reselecting a candidate invalidates preference and conflict never silently retries", async ({ page }) => {
  page.conflict = true;
  const dialog = await open(page, "正文修改稿");
  await expect(chooser(dialog)).toBeVisible();
  await chooser(dialog).selectOption("first");
  await dialog.getByLabel("保留两个版本时的首选文献").selectOption("first");
  await chooser(dialog).selectOption("second");
  await expect(button(dialog, "保留两个版本")).toBeDisabled();
  await button(dialog, "将新版本设为首选").click();
  await expect(dialog).toContainText("版本已有变化");
  await expect(button(dialog, "将新版本设为首选")).toBeDisabled();
  expect(page.submitted).toHaveLength(1);
});
