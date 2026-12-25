import { test, expect } from "@playwright/test";

const paper = {
  id: "p1",
  title: "实验记录",
  status: "READY",
  parseRevision: 2,
  sha256: "a".repeat(64),
  indexVersion: "idx-1",
};
const button = (page, name) => page.getByRole("button", { name, exact: true });
async function prepare(page) {
  const posts = [];
  let plan;
  await page.route("**/api/research/**", async (route) => {
    const req = route.request();
    const path = new URL(req.url()).pathname.replace("/api/research", "");
    const ok = (json) => route.fulfill({ json });
    if (path === "/auth/login")
      return ok({ token: "mock-a", user: { id: 1, username: "a" } });
    if (path === "/projects") return ok([{ id: "alpha", title: "今年项目" }]);
    if (path === "/models") return ok({});
    if (path === "/projects/alpha/papers")
      return ok([paper, { ...paper, id: "p2", title: "范围外论文" }]);
    if (path === "/projects/alpha/papers/p1")
      return ok({
        ...paper,
        blocks: [{ id: "b", page: 1, text: "🌊后续需要开展消融实验。" }],
      });
    if (req.method() === "POST") {
      posts.push({
        path,
        body: req.postDataJSON(),
        key: req.headers()["idempotency-key"],
      });
      if (path.endsWith("/claims"))
        return ok({
          claimId: "c",
          claimRev: 1,
          quotes: ["后续需要开展消融实验"],
        });
      if (path.endsWith("/plans")) {
        plan = {
          ...posts.at(-1).body,
          planId: "plan",
          planRev: 1,
          scopeId: "s",
          maxExternalCalls: 0,
        };
        return ok(plan);
      }
      if (path.endsWith("/runs"))
        return ok({ runId: "r", scopeId: "s", status: "QUEUED" });
    }
    if (path.endsWith("/runs/r"))
      return ok({
        ...plan,
        runId: "r",
        stage: "SCOPE_READY",
        status: "SUCCEEDED",
        origins: [
          {
            text: "是否已开展消融实验？",
            origins: [{ quote: "后续需要开展消融实验" }],
          },
        ],
      });
    return ok([]);
  });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("a");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await button(page, "登录").click();
  await button(page, "引用与前沿").click();
  await expect(button(page, "预览核验范围")).toBeDisabled();
  await page.locator(".analysis-controls .el-select__wrapper").click();
  await page.getByRole("option", { name: "实验记录", exact: true }).click();
  await page.keyboard.press("Escape");
  await page
    .getByLabel("待核验原句", { exact: true })
    .fill("后续需要开展消融实验");
  await page.getByLabel("研究对象", { exact: true }).fill("地震反演");
  await page.getByLabel("研究方法", { exact: true }).fill("消融实验");
  await page
    .getByLabel("核验问题", { exact: true })
    .fill("是否已开展消融实验？");
  await button(page, "预览核验范围").click();
  await expect(button(page, "确认并冻结范围")).toBeEnabled();
  return posts;
}
test("only the selected version and exact quote enter a separately confirmed run", async ({
  page,
}) => {
  const posts = await prepare(page);
  expect(posts.map((p) => p.path)).toEqual([
    "/projects/alpha/claims",
    "/projects/alpha/plans",
  ]);
  expect(posts[0].body.origins).toEqual([
    { versionId: "p1", parseRev: 2, blockId: "b", page: 1, start: 1, end: 11 },
  ]);
  expect(posts[1].body.versions.map((p) => p.versionId)).toEqual(["p1"]);
  expect(posts[1].body.grants).toEqual({
    externalSearch: false,
    generation: [],
    embedding: [],
    ocr: [],
  });
  await button(page, "确认并冻结范围").click();
  await expect(
    page.getByText("范围已就绪，尚未核验科研结论。", { exact: true }),
  ).toBeVisible();
  expect(posts.length).toBe(3);
  expect(posts[2].body).toEqual({
    planId: "plan",
    planRev: 1,
    confirmed: true,
  });
  expect(posts.every((p) => p.key)).toBeTruthy();
  expect(new Set(posts.map((p) => p.key)).size).toBe(3);
});
test("editing the question discards the confirmation, without a run", async ({
  page,
}) => {
  const posts = await prepare(page);
  await page.getByLabel("核验问题", { exact: true }).fill("是否比较过基线？");
  await expect(button(page, "确认并冻结范围")).toHaveCount(0);
  expect(posts.length).toBe(2);
});

test("a waiting scope opens its original snapshot and explains missing pages without resuming", async ({
  page,
}) => {
  const sends = [];
  const job = {
    id: "run-older",
    status: "WAITING_INPUT",
    type: "verify_scope",
    step: "版本变化",
    createdAt: "2026-01-01T00:00:00Z",
  };
  await page.route("**/api/research/**", async (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname.replace("/api/research", "");
    const ok = (json) => route.fulfill({ json });
    if (path === "/auth/login")
      return ok({ token: "mock-a", user: { id: 1, username: "a" } });
    if (request.method() === "POST") sends.push(path);
    if (path === "/projects") return ok([{ id: "alpha", title: "今年项目" }]);
    if (path === "/models") return ok({});
    if (path.endsWith("/tasks")) return ok([job]);
    if (path.endsWith("/runs/run-older"))
      return ok({
        ...job,
        runId: job.id,
        origins: [
          {
            claimId: "c",
            text: "原问题",
            origins: [{ quote: "早期版本的原句" }],
          },
        ],
        versions: [
          {
            versionId: "a",
            parseRev: 2,
            indexRev: "idx-x",
            workId: "a",
            workRev: 1,
            sha256: paper.sha256,
          },
        ],
        preparation: [
          {
            versionId: "a",
            title: "早期版本",
            status: "PARTIAL",
            missingPages: [{ page: 2, reason: "PAGE_FAILED" }],
          },
        ],
      });
    return ok([]);
  });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("a");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await button(page, "登录").click();
  await button(page, "科研任务").click();
  await button(page, "查看核验范围").click();
  await expect(page.locator(".scope")).toContainText("早期版本的原句");
  await expect(page.locator(".scope")).toContainText("第 2 页");
  expect(sends).toEqual([]);
});
