import { test, expect } from "@playwright/test";

test("P13.03 history compares both scopes by excerpt and refuses incomplete evidence", async ({ page }) => {
  const project = { id: "A", title: "核验项目" };
  const task = { id: "history", type: "verify_scope", status: "SUCCEEDED", input: { topic: "图像实验" } };
  const common = { workId: "work", role: "RESULT", direction: "FOR", quote: "原始依据",
    anchor: { versionId: "v", parseRev: 1, blockId: "block", page: 2, start: 0, end: 4 } };
  const evidence = {
    old: { ...common, scopeId: "S0", evidenceId: "old" },
    copy: { ...common, scopeId: "S1", evidenceId: "copy" },
    lost: { ...common, scopeId: "S0", evidenceId: "lost", quote: "初核摘录",
      anchor: { ...common.anchor, blockId: "second" } },
    added: { ...common, scopeId: "S1", evidenceId: "added", quote: "反例摘录", direction: "AGAINST",
      anchor: { ...common.anchor, versionId: "v2" } },
  };
  const version = { versionId: "v", workId: "work", parseRev: 1 };
  const extra = { ...version, versionId: "v2" };
  const claim = { claimId: "c", claimRev: 1, gaps: [], checkedCount: 1, totalCount: 1 };
  const run = {
    runId: task.id, status: task.status, scopeId: "S1", initialScopeId: "S0", stage: "COMPLETE",
    versions: [version, extra], initialVersions: [version], supplement: { added: [extra] },
    screenedClaimIds: ["c"], recheckedClaimIds: ["c"], readOnly: true, planRev: 3,
    origins: [], decisions: [
      { ...claim, stage: "INITIAL", decisionRev: 1, verdict: "SUPPORTED",
        evidenceIds: ["old", "lost"], reasonCodes: ["DIRECT_SUPPORT"], checks: [] },
      { ...claim, stage: "FINAL", decisionRev: 2, verdict: "CONFLICT", evidenceIds: ["copy", "added"],
        reasonCodes: ["BOTH_DIRECTIONS"], checks: [{ versionId: "v2", reason: "DIRECT_COUNTER",
          checked: true, evidenceIds: ["added"] }] },
    ],
  };
  const writes = [], reads = [];
  await page.route("**/api/research/**", route => {
    const request = route.request(), path = new URL(request.url()).pathname.replace("/api/research", "");
    const ok = json => route.fulfill({ json });
    if (path === "/auth/login") return ok({ token: "mock", user: { id: 1, username: "test" } });
    if (path === "/projects") return ok([project]);
    if (path.endsWith("/visit")) return ok(project);
    if (request.method() !== "GET") writes.push(path);
    if (path.endsWith("/tasks")) return ok([task]);
    if (path.endsWith("/runs/history")) return ok(run);
    if (path.includes("/evidence/")) {
      const id = path.split("/").at(-1);
      reads.push(id);
      return ok(evidence[id]);
    }
    return ok([]);
  });
  const button = name => page.getByRole("button", { name, exact: true });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("test");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await button("登录").click();
  await button("成果与历史").click();
  await page.locator('[data-entry="run/history"]').click();
  await button("查看核验快照").click();
  await expect(button("对照依据变化")).toBeVisible();
  expect(reads).toEqual([]);
  await button("对照依据变化").click();
  const panel = page.getByTestId("evidence-changes");
  await expect(panel).toContainText("新增 1");
  await expect(panel).toContainText("撤回 1");
  await expect(panel).toContainText("未变化 1");
  await expect(panel).toContainText("直接反证");
  await expect(panel).toContainText("未记录单条依据的撤回原因");
  await expect(panel).toContainText("初核摘录");
  expect(reads.sort()).toEqual(["added", "copy", "lost", "old"]);
  evidence.lost.scopeId = "wrong";
  await button("对照依据变化").click();
  await expect(page.locator(".readback")).toContainText("证据与本次版本不符");
  await expect(panel).toHaveCount(0);
  expect(writes).toEqual([]);
});
