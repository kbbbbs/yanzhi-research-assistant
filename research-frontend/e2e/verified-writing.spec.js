import { test, expect } from "@playwright/test";
const btn = (p, name) => p.getByRole("button", { name, exact: true });
const line = (p, n) => p.getByLabel("第 " + n + " 句", { exact: true });
const job = {
  id: "r",
  type: "verify_scope",
  status: "SUCCEEDED",
  createdAt: "2026-01-01T00:00:00Z",
};
const result = {
  ...job,
  runId: "r",
  scopeId: "s0",
  artifactRev: 3,
  stage: "COMPLETE",
  scopeValid: true,
  versions: [],
  decisions: [1, 2, 3].map((i) => ({
    claimId: "c" + i,
    claimRev: 1,
    stage: "FINAL",
    decisionRev: 2,
    verdict: i === 2 ? "CONFLICT" : "SUPPORTED",
    adoptable: i !== 2,
    sentenceId: "i" + i,
    sentenceRev: 1,
    sentence: "测得 " + i + " kg",
    reasonCodes: [],
    evidenceIds: ["e" + i],
    checks: [],
    gaps: [],
    checkedCount: 1,
    totalCount: 1,
    laterWorkCount: 1,
  })),
};
async function open(page, options = {}) {
  const calls = [];
  let draft = null,
    history = [],
    fail = options.drop;
  const respond = async (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname.replace("/api/research", "");
    const ok = (json) => route.fulfill({ json });
    if (path === "/auth/login")
      return ok({ token: "mock", user: { id: 1, username: "a" } });
    if (path === "/projects") return ok([{ id: "alpha", title: "实验项目" }]);
    if (path === "/models") return ok({});
    if (path.endsWith("/tasks")) return ok([job]);
    if (path.endsWith("/runs/r")) return ok(result);
    if (!path.includes("/drafts")) return ok([]);
    const method = req.method(),
      body = method === "GET" ? null : req.postDataJSON(),
      key = req.headers()["idempotency-key"];
    calls.push({ path, method, body, key });
    if (path.endsWith("/drafts")) {
      if (method === "GET") return ok(draft ? [draft] : []);
      draft = {
        draftId: "d",
        draftRev: 1,
        title: body.title,
        scopeId: "s0",
        lines: [],
        insertedLineIds: [],
        invalidatedLineIds: [],
        referenceIds: [],
        revisions: [1],
        references: [],
        lastInsertion: [],
      };
      history.push(draft);
      return ok(draft);
    }
    if (path.endsWith("/insert")) {
      if (options.rejected)
        return route.fulfill({
          status: 422,
          json: {
            code: "NOT_ADOPTABLE",
            message: "所选句子已失效，本次未写入。",
            invalidItems: [{ id: "i1", reasonCodes: ["OUT_OF_SCOPE"] }],
          },
        });
      if (draft.draftRev === 1) {
        const lines = body.selected.map(({ claimId }, i) => ({
          lineId: "l" + i,
          lineRev: 1,
          text: "测得 " + claimId.slice(-1) + " kg",
          status: "VERIFIED",
          evidenceIds: ["e" + i],
        }));
        draft = {
          ...draft,
          lines,
          draftRev: 2,
          revisions: [1, 2],
          insertedLineIds: lines.map((l) => l.lineId),
          lastInsertion: lines.map((l) => l.lineId),
          referenceIds: ["w"],
          references: [{ workId: "w", title: "测量笔记" }],
        };
        history.push(draft);
      }
      if (fail) {
        fail = false;
        return route.abort();
      }
      return ok(draft);
    }
    if (path.endsWith("/preflight")) {
      const included = [],
        excluded = [];
      for (const l of draft.lines)
        if (body.mode === "WORK" || l.status === "VERIFIED")
          included.push(l.lineId);
        else excluded.push({ lineId: l.lineId, reason: l.status });
      return ok({
        ...body,
        included,
        excluded,
        referenceIds: draft.referenceIds,
        downloadable: !!included.length,
        ...(included.length ? { ticket: "tk" } : {}),
      });
    }
    if (path.endsWith("/exports/tk") && options.expired)
      return route.fulfill({
        status: 409,
        json: { code: "REV_CONFLICT", message: "稿件或来源变化，请重新预检。" },
      });
    if (path.endsWith("/exports/tk"))
      return route.fulfill({ contentType: "text/markdown", body: "# Report" });
    if (method === "PUT") {
      if (options.conflict)
        return route.fulfill({
          status: 409,
          json: { message: "修订变化", code: "REV_CONFLICT" },
        });
      await options.wait?.();
      const lines = body.lines.map((l) => ({
        ...l,
        status:
          draft.lines.find((o) => o.lineId === l.lineId)?.text === l.text
            ? "VERIFIED"
            : "INVALIDATED",
        lineRev: l.lineRev + 1,
        evidenceIds: [],
      }));
      draft = {
        ...draft,
        draftRev: draft.draftRev + 1,
        lines,
        insertedLineIds: [],
        lastInsertion: [],
        revisions: [...draft.revisions, draft.draftRev + 1],
      };
      history.push(draft);
      return ok(draft);
    }
    return ok(history[Number(url.searchParams.get("rev")) - 1] || draft);
  };
  await page.route("**/api/research/**", respond);
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("a");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await btn(page, "登录").click();
  await btn(page, "科研任务").click();
  await btn(page, "查看核验范围").click();
  await btn(page, "写入与导出").click({ timeout: 5000 });
  await page.getByLabel("草稿标题", { exact: true }).fill("测量记录");
  await btn(page, "创建草稿").click();
  await page.getByLabel("采用命题 1", { exact: true }).check();
  await expect(page.getByLabel("采用命题 2", { exact: true })).toHaveCount(0);
  await page.getByLabel("采用命题 3", { exact: true }).check();
  await btn(page, "预览写入").click();
  return calls;
}
test("preview cancels without mutation, inserts only IDs, history is read-only and edits invalidate preflight", async ({
  page,
}) => {
  const calls = await open(page);
  await btn(page, "取消写入").click();
  expect(calls.filter((c) => c.path.endsWith("/insert"))).toHaveLength(0);
  await btn(page, "预览写入").click();
  await btn(page, "确认写入").click();
  await expect(line(page, 1)).toHaveValue("测得 1 kg");
  const call = calls.find((c) => c.path.endsWith("/insert"));
  expect(call.key).toBeTruthy();
  expect(call.body.artifactRev).toBe(3);
  expect(call.body.selected.map((i) => i.claimId)).toEqual(["c1", "c3"]);
  expect(JSON.stringify(call.body)).not.toContain("测得");
  await btn(page, "预检核验稿").click();
  await expect(btn(page, "下载核验稿")).toBeEnabled();
  await line(page, 1).fill("测得 1 g");
  await expect(btn(page, "下载核验稿")).toHaveCount(0);
  await expect(page.locator(".verified-writing")).toContainText("已失效");
  await btn(page, "保存修改").click();
  await btn(page, "预检核验稿").click();
  await expect(page.locator(".verified-writing")).toContainText("排除 1");
  await expect(page.locator(".exports .preview")).toContainText("测量笔记");
  const file = page.waitForEvent("download");
  await btn(page, "下载核验稿").click();
  expect((await file).suggestedFilename()).toMatch(/核验稿.*\.md$/);
  await page.getByLabel("查看修订", { exact: true }).selectOption("2");
  await expect(line(page, 1)).toHaveValue("测得 1 kg");
  await expect(line(page, 1)).not.toBeEditable();
  await expect(btn(page, "确认写入")).toHaveCount(0);
});
test("lost receipt reuses the same key and rollback removes the whole batch", async ({
  page,
}) => {
  const calls = await open(page, { drop: true });
  await btn(page, "确认写入").click();
  await expect(page.locator(".verified-writing [role=alert]")).toBeVisible();
  await btn(page, "确认写入").click();
  await expect(line(page, 2)).toBeVisible();
  expect(
    new Set(calls.filter((c) => c.path.endsWith("/insert")).map((c) => c.key))
      .size,
  ).toBe(1);
  await btn(page, "撤销本次写入").click();
  await expect(line(page, 1)).toHaveCount(0);
  expect(calls.find((c) => c.method === "PUT").body).toEqual({
    draftRev: 2,
    lines: [],
  });
});
test("late acknowledgement preserves continued typing and empty verified output has no download", async ({
  page,
}) => {
  let release;
  const gate = new Promise((r) => (release = r));
  const calls = await open(page, { wait: () => gate });
  await btn(page, "确认写入").click();
  await line(page, 1).fill("初次手改");
  await btn(page, "保存修改").click();
  await expect.poll(() => calls.some((c) => c.method === "PUT")).toBe(true);
  await line(page, 1).fill("继续输入");
  await line(page, 2).fill("另一个手改");
  release();
  await expect
    .poll(() => calls.filter((c) => c.method === "PUT").length)
    .toBe(2);
  await expect(line(page, 1)).toHaveValue("继续输入");
  await btn(page, "预检核验稿").click();
  await expect(page.locator(".verified-writing")).toContainText("排除 2");
  await expect(btn(page, "下载核验稿")).toHaveCount(0);
  await btn(page, "预检工作稿").click();
  await expect(btn(page, "下载工作稿")).toBeEnabled();
});
test("a stale revision retains local text and offers the server version separately", async ({
  page,
}) => {
  await open(page, { conflict: true });
  await btn(page, "确认写入").click();
  await line(page, 1).fill("不能丢失");
  await btn(page, "保存修改").click();
  await expect(page.locator(".verified-writing")).toContainText("服务器版本");
  await expect(line(page, 1)).toHaveValue("不能丢失");
  await expect(btn(page, "预检核验稿")).toBeDisabled();
});

test("a rejected group reports the failing item without inserting the other one", async ({
  page,
}) => {
  await open(page, { rejected: true });
  await btn(page, "确认写入").click();
  const panel = page.locator(".verified-writing");
  await expect(panel.getByRole("alert")).toContainText("命题 1");
  await expect(panel.getByRole("alert")).toContainText("来源不在当前范围");
  await expect(line(page, 1)).toHaveCount(0);
  await expect(panel).toContainText("版本 1");
});
test("an expired export ticket disappears and the writing editor wraps on mobile", async ({
  page,
}) => {
  await open(page, { expired: true });
  await btn(page, "确认写入").click();
  await btn(page, "预检核验稿").click();
  await btn(page, "下载核验稿").click();
  const panel = page.locator(".verified-writing");
  await expect(panel.getByRole("alert")).toContainText("请重新预检");
  await expect(btn(page, "下载核验稿")).toHaveCount(0);
  await page.setViewportSize({ width: 390, height: 840 });
  await expect(panel).toBeVisible();
  expect(
    await panel.evaluate((el) => el.scrollWidth <= el.clientWidth + 1),
  ).toBe(true);
});
