import { test, expect } from "@playwright/test";

const project = { id: "alpha", title: "今年项目" };
const other = { id: "beta", title: "另一项目" };
const document = {
  id: "D1",
  title: "已保存的草稿",
  revision: 1,
  type: "WRITING",
  content: "原稿",
};
const byButton = (page, name) =>
  page.getByRole("button", { name, exact: true });
const draft = (page) => page.getByRole("textbox", { name: "编辑科研草稿" });
async function setup(page, state) {
  await page.route("**/api/research/**", async (route) => {
    const req = route.request();
    const path = new URL(req.url()).pathname.replace("/api/research", "");
    const json = (body, status = 200) => route.fulfill({ status, json: body });
    if (path === "/auth/login") {
      state.logins++;
      const user = req.postDataJSON().username;
      if (user === "invalid") return json({ message: "示例登录失败" }, 401);
      state.active = user;
      return json({
        token: "mock-" + user,
        user: { id: user, username: user, role: "teacher" },
      });
    }
    if (path === "/projects" && req.method() === "POST") {
      const { title } = req.postDataJSON();
      state.created.push(title);
      return json({ id: "created", title });
    }
    if (path === "/projects")
      return json(state.active === "a" ? [project, other] : [other]);
    if (path === "/models") return json({});
    if (path === "/projects/alpha/artifacts") return json([document]);
    if (path === "/projects/alpha/artifacts/D1" && req.method() === "PUT") {
      state.saves.push(req.postDataJSON());
      return json(
        { ...document, ...req.postDataJSON(), revision: 2 },
        state.saveStatus || 200,
      );
    }
    if (path === "/projects/alpha/search" && state.search) {
      state.started.resolve();
      await state.search.promise;
      return json([{ id: "late", title: "旧项目的私人搜索结果" }]);
    }
    return json([]);
  });
}
async function login(page, user) {
  await page.getByPlaceholder("请输入用户名").fill(user);
  await page.getByPlaceholder("请输入密码").fill("mock");
  await byButton(page, "登录").click();
  await expect(page.locator(".breadcrumb")).toContainText(
    user === "a" ? project.title : other.title,
  );
}
async function openDraft(page) {
  await byButton(page, "学术写作").click();
  await byButton(page, document.title).click();
  await byButton(page, "编辑草稿").click();
}
test.beforeEach(async ({ page }) => {
  page.state = { logins: 0, created: [], saves: [] };
  await setup(page, page.state);
  await page.goto("/");
});
test("same-owner task recovery reads snapshots without even reposting project visits", async ({page}) => {
  const writes = [];
  let recovering = false, expired = false;
  await page.route("**/api/research/**", async route => {
    const request = route.request();
    const path = new URL(request.url()).pathname.replace("/api/research", "");
    if (path === "/projects") return route.fulfill({json:[{...project, paperCount:1}]});
    if (path === "/auth/login") return route.fallback();
    if (request.method() !== "GET") {
      if (recovering) writes.push(path);
      return route.fulfill({json:project});
    }
    if (path.endsWith("/tasks")) {
      if (expired && !recovering) return route.fulfill({status:401,json:{message:"已失效"}});
      return route.fulfill({json:[{id:"job",type:"parse",status:"RUNNING",step:"解析中",progress:31}]});
    }
    return route.fallback();
  });
  await login(page, "a");
  await page.getByText("科研任务", {exact:true}).first().click();
  const original = page.locator('[data-run="job"]');
  await expect(original).toBeVisible();
  expired = true;
  await expect(page.getByPlaceholder("请输入密码")).toBeVisible({timeout:10000});
  recovering = true;
  await login(page, "a");
  await expect(original).toBeVisible();
  expect(writes).toEqual([]);
});

test("invalid login preserves the username and clears only the password", async ({
  page,
}) => {
  await page.getByPlaceholder("请输入用户名").fill("invalid");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await byButton(page, "登录").click();
  await expect(page.getByText("示例登录失败")).toBeVisible();
  await expect(page.getByPlaceholder("请输入密码")).toHaveValue("");
  await expect(page.getByPlaceholder("请输入用户名")).toHaveValue("invalid");
  await expect(byButton(page, "登录")).toBeDisabled();
  expect(page.state.logins).toBe(1);
});
test("new project uses trimmed code points and duplicate creation requires confirmation", async ({
  page,
}) => {
  await login(page, "a");
  await page.locator(".new-project").click();
  const input = page.getByPlaceholder("例如，视觉语言模型文献研究");
  const create = byButton(page, "创建项目");
  await input.fill("𠮷".repeat(201));
  await expect(create).toBeDisabled();
  await input.fill(" " + "𠮷".repeat(200) + " ");
  await expect(create).toBeEnabled();
  await input.fill(" " + project.title + "  ");
  await create.click();
  await expect(page.locator(".el-message-box")).toContainText("同名");
  expect(page.state.created).toEqual([]);
  await page
    .locator(".el-message-box")
    .getByRole("button", { name: "取消" })
    .click();
  await expect(input).toHaveValue(" " + project.title + "  ");
  await create.click();
  await byButton(page, "仍要创建").click();
  await expect.poll(() => page.state.created).toEqual([project.title]);
});
test("expired session restores the same user's unsaved text and never replays a write", async ({
  page,
}) => {
  await login(page, "a");
  await openDraft(page);
  page.state.saveStatus = 401;
  await draft(page).fill("尚未同步的修改");
  await byButton(page, "保存").click();
  await expect(page.getByText("登录已失效，请重新登录。")).toBeVisible();
  await login(page, "a");
  await expect(draft(page)).toHaveValue("尚未同步的修改");
  expect(page.state.saves).toHaveLength(1);
});
test("failed save blocks explicit logout until the user resolves the draft", async ({
  page,
}) => {
  await login(page, "a");
  await openDraft(page);
  page.state.saveStatus = 409;
  await draft(page).fill("冲突时保留");
  await page.getByTitle("退出登录").click();
  const dialog = page.getByRole("dialog", { name: "草稿尚未保存" });
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "取消" }).click();
  await expect(draft(page)).toHaveValue("冲突时保留");
  expect(page.state.saves).toHaveLength(1);
});
test("a different user must not see the previous research inputs after session expiry", async ({
  page,
}) => {
  await login(page, "a");
  await openDraft(page);
  await page.getByPlaceholder(/描述研究问题/).fill("旧账号的设想");
  page.state.saveStatus = 401;
  await draft(page).fill("旧账号的修改");
  await byButton(page, "保存").click();
  await login(page, "b");
  await byButton(page, "学术写作").click();
  await expect(page.getByPlaceholder(/描述研究问题/)).toHaveValue("");
  await expect(page.getByText(document.title)).toHaveCount(0);
});
test("protected deep links check membership and never expose inaccessible objects", async ({
  page,
}) => {
  await page.goto("/?project=alpha&tab=writing&artifact=D1");
  await login(page, "b");
  await expect(page.getByText("该内容不可用")).toBeVisible();
  await expect(page.getByText(document.title)).toHaveCount(0);
  await expect(page.getByText(project.title)).toHaveCount(0);
  await page.getByTitle("退出登录").click();
  await page.goto("/?project=alpha&tab=writing&artifact=D1");
  await login(page, "a");
  await expect(
    page.getByRole("heading", { name: document.title }),
  ).toBeVisible();
});
test("switching projects clears input and drops the previous pending search", async ({
  page,
}) => {
  await login(page, "a");
  await byButton(page, "检索与追踪").click();
  const query = page.getByPlaceholder("输入论文标题、关键词或研究问题");
  await query.fill("私人检索词");
  page.state.search = Promise.withResolvers();
  page.state.started = Promise.withResolvers();
  await query.press("Enter");
  await page.state.started.promise;
  await page.locator(".project-switcher .el-select").click();
  await page.getByRole("option", { name: other.title }).click();
  await expect(page.locator(".breadcrumb")).toContainText(other.title);
  const late = page.waitForResponse((resp) =>
    resp.url().includes("/alpha/search"),
  );
  page.state.search.resolve();
  await late;
  await byButton(page, "检索与追踪").click();
  await expect(query).toHaveValue("");
  await expect(page.getByText("旧项目的私人搜索结果")).toHaveCount(0);
});

test("an explicit project switch opens the project workspace before reading", async ({
  page,
}) => {
  await login(page, "a");
  await page.locator(".project-switcher .el-select").click();
  await page.getByRole("option", { name: other.title }).click();
  await expect(page.locator(".breadcrumb")).toContainText("科研工作台");
  await expect(
    page.getByRole("heading", { name: other.title, exact: true }),
  ).toBeVisible();
  await byButton(page, "进入论文库").click();
  await expect(
    page.getByRole("heading", { name: "论文库", exact: true }),
  ).toBeVisible();
});
test("lost link target offers a route back, preserves no artifact metadata", async ({
  page,
}) => {
  await page.goto("/?project=alpha&tab=writing&artifact=unavailable");
  await login(page, "a");
  await expect(page.getByText("该内容不可用")).toBeVisible();
  await byButton(page, "返回项目").click({ timeout: 3500 });
  await expect(page.locator(".breadcrumb")).toContainText("科研工作台");
  await expect(page.getByText("该内容不可用")).toHaveCount(0);
});
test("reloading an expired login prompt preserves only a scoped return location", async ({
  page,
}) => {
  await login(page, "a");
  await openDraft(page);
  page.state.saveStatus = 401;
  await draft(page).fill("本机恢复");
  await byButton(page, "保存").click();
  await expect(page.getByText("登录已失效，请重新登录。")).toBeVisible();
  await page.reload();
  await login(page, "a");
  await expect(draft(page)).toHaveValue("本机恢复");
  expect(page.state.saves).toHaveLength(1);
});
test("switching with an unsaved draft requires successful save or an explicit copy", async ({
  page,
}) => {
  await login(page, "a");
  await openDraft(page);
  page.state.saveStatus = 409;
  await draft(page).fill("本地副本");
  await page.locator(".project-switcher .el-select").click();
  await page.getByRole("option", { name: other.title }).click();
  await expect(page.locator(".breadcrumb")).toContainText(project.title);
  const pending = page.waitForEvent("download");
  await byButton(page, "导出副本并继续").click();
  const file = await pending;
  expect(file.suggestedFilename()).toBe("科研草稿-本地副本.md");
  await expect(page.locator(".breadcrumb")).toContainText(other.title);
  await page.getByTitle("退出登录").click();
  await expect(page.getByPlaceholder("请输入用户名")).toBeVisible();
  expect(
    await page.evaluate(() => sessionStorage.getItem("research-token")),
  ).toBeNull();
  expect(
    await page.evaluate(() => sessionStorage.getItem("research-project")),
  ).toBeNull();
});
