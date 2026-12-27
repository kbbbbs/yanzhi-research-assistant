import { test, expect } from "@playwright/test";

const button = (page, name) => page.getByRole("button", { name, exact: true });

test("workbench library choice requires confirmation, retains the question and never starts a run", async ({ page }) => {
  const submitted = [];
  const project = { id: "pick", title: "论文选择", paperCount: 3 };
  const papers = ["甲文", "乙文", "丙文"].map((title, i) => ({
    id: "v" + i, title, filename: title + ".pdf", status: "READY", projectId: project.id,
    parseRevision: 1, pageCount: 1, indexVersion: "i1", sha256: "a".repeat(64),
  }));
  await page.route("**/api/research/**", route => {
    const req = route.request();
    const path = new URL(req.url()).pathname.replace("/api/research", "");
    const ok = json => route.fulfill({ json });
    if (path === "/auth/login") return ok({ token: "mock", user: { id: 12, username: "test" } });
    if (path === "/projects") return ok([project]);
    if (path.endsWith("/visit")) return ok(project);
    if (req.method() !== "GET") submitted.push(path);
    if (path.endsWith("/papers")) return ok(papers);
    return ok([]);
  });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("test");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await button(page, "登录").click();
  await button(page, "科研工作台").click();
  await button(page, "多文对比").click();
  const target = page.locator("#research-objective");
  await target.fill("比较两类实验的测量条件");
  await page.getByLabel("添加文献版本").selectOption("v0");
  const open = button(page, "从论文库选文");
  const confirm = button(page, "确认选择并返回");
  const toggle = id => page.locator('[data-version-id="' + id + '"] .el-checkbox').click();
  await open.click();
  await expect(confirm).toBeDisabled();
  await expect(button(page, "发起科研任务")).toHaveCount(0);
  await toggle("v1");
  await expect(confirm).toBeEnabled();
  await button(page, "取消选择").click();
  await expect(target).toHaveValue("比较两类实验的测量条件");
  await expect(page.locator(".work-plan .picked li")).toHaveCount(1);
  await open.click();
  await expect(confirm).toBeDisabled();
  await toggle("v2");
  await page.getByPlaceholder("搜索标题或文件名").fill("丙文");
  await expect(page.locator(".selection-count")).toContainText("隐藏 1 篇");
  await confirm.click();
  await expect(target).toHaveValue("比较两类实验的测量条件");
  await expect(page.locator(".work-plan .picked li")).toHaveCount(2);
  await expect(page.locator(".work-plan .picked")).toContainText("甲文");
  await expect(page.locator(".work-plan .picked")).toContainText("丙文");
  await expect(page.locator(".work-plan .picked")).not.toContainText("乙文");
  expect(submitted).toEqual([]);
});
