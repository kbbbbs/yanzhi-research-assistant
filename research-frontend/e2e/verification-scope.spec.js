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
async function prepare(page, custom = false) {
  const posts = [];
  let plan;
  await page.route("**/api/research/**", async (route) => {
    const req = route.request();
    const path = new URL(req.url()).pathname.replace("/api/research", "");
    const ok = (json) => route.fulfill({ json });
    if (path.endsWith("/evidence/e2"))
      return ok({
        evidenceId: "e2",
        scopeId: "s",
        workId: "p1",
        anchor: {
          versionId: "p1",
          parseRev: 2,
          page: 3,
          blockId: "section",
          start: 5,
          end: 10,
          ...(custom === "table" && {
            cell: { table: "4", row: "9", column: "NLL", configuration: "1D local", unit: "bits/dim" },
          }),
        },
        ...(custom === "table" && {
          conditions: { dataset: "CIFAR-10", split: "test", model: "Image Transformer" },
        }),
        quote: "反例对应原句",
        direction: "AGAINST",
        role: "COUNTER",
        reportedDate: "2022",
        dateBasis: "题录",
      });
    if (custom && path.endsWith("/runs/r")) {
      const decision = {
        claimId: "c",
        claimRev: 1,
        stage: "FINAL",
        decisionRev: 2,
        verdict: "CONFLICT",
        coverage: "FULL",
        checkedCount: 1,
        totalCount: 1,
        laterWorkCount: 1,
        checks: [
          {
            versionId: "p1",
            checked: true,
            reason: "COUNTER",
            evidenceIds: ["e2"],
          },
        ],
        adoptable: false,
        reasonCodes: ["COUNTER"],
        evidenceIds: ["e2"],
        gaps: ["需复核条件"],
      };
      return ok({
        ...plan,
        runId: "r",
        stage: "COMPLETE",
        status: "SUCCEEDED",
        scopeValid: true,
        origins: [
          {
            claimId: "c",
            text: "是否已开展消融实验？",
            origins: [{ quote: "后续需要开展消融实验" }],
          },
        ],
        decisions: [
          {
            ...decision,
            stage: "INITIAL",
            decisionRev: 1,
            verdict: "SUPPORTED",
            adoptable: false,
          },
          decision,
        ],
        traces: [
          {
            claimId: "c",
            versionId: "p1",
            reason: "COUNTER",
            dateRelation: "LATER",
            reportedDate: "2022",
          },
        ],
      });
    }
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
          claimId: posts.length === 1 ? "c" : "c" + posts.length,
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
  if (custom) return posts;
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
test("split questions keep separate ids, anchor and edits in one ordered plan", async ({
  page,
}) => {
  const posts = await prepare(page, true);
  const question = page.getByLabel("核验问题", { exact: true });
  await question.fill("图像有实验吗？音频有实验吗？");
  await button(page, "拆分问题").click({ timeout: 5500 });
  await expect(question).toHaveValue("图像有实验吗？");
  await button(page, "命题 2").click();
  await expect(question).toHaveValue("音频有实验吗？");
  await page.getByLabel("研究对象", { exact: true }).fill("音频");
  await button(page, "预览核验范围").click();
  await expect(button(page, "确认并冻结范围")).toBeEnabled();
  expect(posts.map((p) => p.path.split("/").at(-1))).toEqual([
    "claims",
    "claims",
    "plans",
  ]);
  expect(posts[0].body.conditions.object).toBe("地震反演");
  expect(posts[1].body.conditions.object).toBe("音频");
  expect(posts[0].body.origins).toEqual(posts[1].body.origins);
  expect(posts[0].key).not.toBe(posts[1].key);
  expect(posts[2].body.claims.map((c) => c.claimId)).toEqual(["c", "c2"]);
  await button(page, "与上一条合并").click();
  await expect(button(page, "命题 2")).toHaveCount(0);
  await expect(button(page, "确认并冻结范围")).toHaveCount(0);
  await button(page, "新增命题").click();
  await button(page, "删除命题").click();
  await expect(button(page, "命题 2")).toHaveCount(0);
});
test("changing type loses confirmation and missing baseline stops the plan", async ({
  page,
}) => {
  await prepare(page);
  await page
    .getByLabel("命题类型", { exact: true })
    .selectOption("EFFECT", { timeout: 5500 });
  await expect(button(page, "确认并冻结范围")).toHaveCount(0);
  await expect(button(page, "预览核验范围")).toBeDisabled();
  await expect(page.getByLabel("对照基线", { exact: true })).toBeVisible();
});
test("a conflicting final shows both stages and fetches the anchored counterexample", async ({
  page,
}) => {
  const posts = await prepare(page, true);
  await button(page, "预览核验范围").click();
  await button(page, "确认并冻结范围").click();
  const panel = page.locator(".decisions");
  await expect(panel).toContainText("证据冲突");
  await expect(panel).toContainText("初核");
  await expect(panel).toContainText("终检");
  await expect(panel).toContainText("需复核条件");
  await expect(panel).toContainText("不可采用");
  await panel.getByText("逐文核查", { exact: false }).click();
  await expect(panel).toContainText("后续研究");
  await button(panel, "证据 1").first().click();
  await expect(panel).toContainText("反例对应原句");
  await expect(panel).toContainText("第 3 页");
  await expect(panel).toContainText("反证");
  expect(posts).toHaveLength(3);
});

test("P11 table evidence opens the correct source without approving the transcription", async ({ page }) => {
  const posts = await prepare(page, "table");
  await button(page, "预览核验范围").click();
  await button(page, "确认并冻结范围").click();
  const panel = page.locator(".decisions");
  await panel.getByText("逐文核查", { exact: false }).click();
  await button(panel, "证据 1").first().click();
  await button(panel, "用该表绘图").click();
  await expect(page.getByTestId("chart-paper")).toHaveValue("p1");
  const origin = page.locator(".chart-layout .origin");
  for (const [field, value] of [
    ["页码", "3"], ["表号", "4"], ["数据集", "CIFAR-10"], ["数据划分", "test"],
    ["模型", "Image Transformer"], ["原表行与筛选条件", "1D local"],
  ]) {
    await expect(origin.getByLabel(field, { exact: true })).toHaveValue(value);
  }
  await expect(page.getByTestId("chart-confirm-points")).not.toBeChecked();
  await expect(button(page, "生成图表与图注")).toBeDisabled();
  expect(posts).toHaveLength(3);
});

test("D06 manual new scope shows two accepted questions and side-by-side opposite evidence for the conflict", async ({
  page,
}) => {
  const job = {
    id: "d06",
    type: "verify_scope",
    status: "SUCCEEDED",
    createdAt: "2026-01-01T00:00:00Z",
  };
  const versions = ["d0", "d1", "d2"].map((versionId) => ({
    versionId,
    workId: versionId,
    parseRev: 1,
  }));
  const claims = ["q1", "q2", "q3"].map((claimId) => ({
    claimId,
    claimRev: 1,
  }));
  const decisions = claims.flatMap((ref, i) =>
    ["INITIAL", "FINAL"].map((stage, j) => {
      const conflict = i === 1;
      const checks = versions.map(({ versionId }) => ({
        versionId,
        reason: "CHECKED",
        checked: true,
        evidenceIds: [],
      }));
      return {
        ...ref,
        stage,
        decisionRev: j + 1,
        verdict: conflict ? "CONFLICT" : "SUPPORTED",
        reasonCodes: [conflict ? "BOTH_DIRECTIONS" : "DIRECT_SUPPORT"],
        evidenceIds: conflict ? ["e1", "e2"] : ["e1"],
        coverage: "FULL",
        checkedCount: 3,
        totalCount: 3,
        laterWorkCount: 2,
        checks,
        adoptable: !conflict && j === 1,
        ...(!conflict && j === 1
          ? {
              sentenceId: "s" + i,
              sentenceRev: 1,
              sentence: i === 0 ? "有图像实验。" : "有音频实验。",
            }
          : {}),
        gaps: [],
      };
    }),
  );
  await page.route("**/api/research/**", (route) => {
    const path = new URL(route.request().url()).pathname.replace(
      "/api/research",
      "",
    );
    const ok = (json) => route.fulfill({ json });
    if (path === "/auth/login")
      return ok({ token: "mock", user: { id: 1, username: "a" } });
    if (path === "/projects") return ok([{ id: "alpha", title: "实验项目" }]);
    if (path === "/models") return ok({});
    if (path.endsWith("/tasks")) return ok([job]);
    if (path.endsWith("/runs/d06"))
      return ok({
        ...job,
        runId: "d06",
        scopeId: "s0",
        stage: "COMPLETE",
        scopeValid: true,
        versions,
        claims,
        decisions,
        summary: { verdict: "PARTIAL", supported: 2, total: 3 },
        origins: claims.map(({ claimId }, i) => ({
          claimId,
          text: ["图像实验", "降低 NLL", "音频实验"][i],
          origins: [],
        })),
      });
    if (path.includes("/evidence/")) {
      const positive = path.endsWith("e1");
      const versionId = positive ? "d1" : "d2";
      return ok({
        scopeId: "s0",
        workId: versionId,
        evidenceId: positive ? "e1" : "e2",
        anchor: {
          versionId,
          parseRev: 1,
          page: 1,
          blockId: "b",
          start: 0,
          end: 9,
        },
        role: positive ? "RESULT" : "COUNTER",
        direction: positive ? "FOR" : "AGAINST",
        quote: positive
          ? "Local-A 为 3.00 bits/dim"
          : "Local-A 为 3.40 bits/dim",
      });
    }
    return ok([]);
  });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("a");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await button(page, "登录").click();
  await button(page, "科研任务").click();
  await button(page, "查看核验范围").click();
  const records = page.locator(".claim-result");
  await expect(records).toHaveCount(3);
  await expect(page.locator(".decisions")).toContainText("部分支持");
  await expect(page.locator(".sentence")).toHaveCount(2);
  await expect(records.nth(1)).toContainText("不可采用");
  await button(records.nth(1), "对照正反证据").click({ timeout: 5500 });
  await expect(records.nth(1)).toContainText("3.00 bits/dim");
  await expect(records.nth(1)).toContainText("3.40 bits/dim");
});
