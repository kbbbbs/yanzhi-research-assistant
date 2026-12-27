import { test, expect } from "@playwright/test";
const btn = (root, name) => root.getByRole("button", { name, exact: true });
const primary = {
  id: "q",
  fileRef: "q.txt",
  filename: "q.txt",
  title: "论文原文件",
  indexVersion: "i",
  sha256: "a".repeat(64),
  status: "READY",
  parseRevision: 2,
  workId: "w",
  preferred: true,
  blocks: [
    { id: "b", text: "🌍这句要核验。", page: 1 },
    { id: "z", text: "另一段。", page: 1 },
  ],
  duplicateCandidates: [
    {
      paperId: "older",
      identityStatus: "IDENTIFIER_CONFLICT",
      identifiers: { doi: "doi-a" },
      otherIdentifiers: { arxivId: "ax-1" },
      excerpt: "标本甲",
      otherExcerpt: "标本乙",
    },
  ],
};
const papers = [
  {
    ...primary,
    id: "older",
    title: "论文初稿",
    preferred: false,
    filename: "older.txt",
  },
  primary,
  {
    ...primary,
    id: "independent",
    title: "另一份",
    workId: "other",
    filename: "i.txt",
  },
];
test.beforeEach(async ({ page }) => {
  page.uploads = [];
  page.assist = [];
  page.saves = 0;
  await page.route("**/api/research/**", async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname;
    const json = (body) => route.fulfill({ json: body });
    if (path.endsWith("/auth/login")) {
      const id = req.postDataJSON().username;
      if (id === "invalid") {
        page.invalidAttempts = (page.invalidAttempts || 0) + 1;
        await new Promise((resolve) => setTimeout(resolve, 200));
        return route.fulfill({ status: 401, json: { message: "无效凭据" } });
      }
      return json({ token: "mock", user: { id, username: id } });
    }
    if (path.endsWith("/projects")) {
      if (req.method() === "POST") {
        const input = req.postDataJSON();
        (page.projectsCreated ||= []).push(input);
        if (!input.confirmDuplicate)
          return route.fulfill({
            status: 409,
            json: { code: "DUPLICATE_PROJECT", message: "同名项目已存在" },
          });
        return json({ id: "created", title: input.title });
      }
      return json([
        { id: "P", title: "学术项目" },
        { id: "B", title: "第二项目" },
      ]);
    }
    if (path.endsWith("/models")) return json({});
    if (path.endsWith("/claims")) {
      page.claim = req.postDataJSON();
      const quote = page.claim.origins[0].blockId === "z" ? "另一段。" : "这句要核验。";
      return json({ quotes: [quote], claimId: "saved", claimRev: 1 });
    }
    if (path.endsWith("/artifacts"))
      return json([
        {
          id: "g",
          type: "GRAPH",
          title: "模拟图谱",
          data: { nodes: [{ id: "q", label: "原文" }], edges: [] },
        },
        {
          id: "t",
          type: "translation",
          title: "translated · zh",
          paperId: "q",
          evidence: [{ paperId: "q", parseRevision: 2 }],
          data: {
            segments: ["b", "z"].map((blockId) => ({
              blockId,
              translation: "same translation",
            })),
          },
        },
      ]);
    if (path.endsWith("/tasks")) return json([job]);
    if (path.endsWith("/runs/r")) return json(result);
    if (path.endsWith("/draft-assist")) {
      if (page.expireAssist)
        return route.fulfill({ status: 401, json: { message: "会话过期" } });
      const input = req.postDataJSON();
      page.assist.push(input);
      return json({
        mode: input.mode,
        status: "UNVERIFIED",
        references: [{ workId: "W", title: "原文书目" }],
        body: input.mode === "OUTLINE" ? "草稿内容" : "English",
        externalCalls: input.allowRemote ? 1 : 0,
      });
    }
    const makeDraft = (draftId) => ({
      draftId,
      title: "草稿" + draftId,
      draftRev: 1,
      scopeId: "s0",
      lines: [
        {
          lineId: "a",
          lineRev: 1,
          text: "原始内容" + draftId,
          status: "UNVERIFIED",
          evidenceIds: [],
        },
      ],
      references: [],
      referenceIds: [],
      revisions: [1],
      lastInsertion: [],
    });
    if (path.endsWith("/drafts"))
      return json(
        page.hasDrafts ? [makeDraft("other"), makeDraft("target")] : [],
      );
    if (path.includes("/drafts/")) {
      if (req.method() === "PUT") {
        page.saves++;
        return route.fulfill({ status: 401, json: { message: "会话失效" } });
      }
      return json(makeDraft(path.split("/").at(-1)));
    }
    if (path.endsWith("/papers") && req.method() === "POST") {
      page.uploads.push(req.postData());
      return json({
        receipts:
          page.uploads.length === 1
            ? [
                {
                  inputIndex: 0,
                  status: "ACCEPTED",
                  paperId: "q",
                  taskId: "task",
                },
                { inputIndex: 1, status: "REJECTED", message: "文件已损坏" },
              ]
            : [{ inputIndex: 0, status: "REJECTED", message: "重试仍失败" }],
      });
    }
    if (path.endsWith("/papers")) return json(papers);
    if (path.endsWith("/papers/q")) return json(primary);
    if (path.endsWith("/papers/q/structure"))
      return json({ blocks: primary.blocks, parseRevision: 2 });
    return json([]);
  });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("reader");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await btn(page, "登录").click();
  await expect(btn(page, "论文原文件")).toBeVisible();
});
test("TXT selection keeps original, excerpt and return location", async ({
  page,
}) => {
  await btn(page, "论文原文件").click();
  const p = page.locator(".source-paragraph").first();
  await expect(p).toContainText("这句要核验");
  await p.evaluate((el) => {
    const node = document.createTreeWalker(el, NodeFilter.SHOW_TEXT).nextNode(),
      range = document.createRange();
    range.setStart(node, 2);
    range.setEnd(node, node.length);
    getSelection().removeAllRanges();
    getSelection().addRange(range);
    el.dispatchEvent(new MouseEvent("mouseup", { bubbles: true }));
  });
  await btn(page, "存摘录").click();
  await btn(page, "核验选段").click();
  await expect(page.locator(".scope .bound blockquote")).toHaveText(
    "这句要核验。",
  );
  await expect(page.getByPlaceholder(/每个问题只核对/)).toHaveValue(
    "这句要核验。",
  );
  await page.getByPlaceholder(/每个问题只核对/).fill("改写的问题");
  await btn(page, "保存当前命题").click();
  await expect(page.locator(".scope")).toContainText("已保存命题");
  expect(page.claim.text).toBe("改写的问题");
  expect(page.claim.origins).toEqual([
    { versionId: "q", parseRev: 2, blockId: "b", page: 1, start: 1, end: 7 },
  ]);
  await btn(page, "回到选段").click();
  await expect(p).toContainText("这句要核验");
  await expect(page.locator(".reader-excerpts")).toContainText("这句要核验");
});
test("same filename rows are correlated by inputIndex, retry only rejected files", async ({
  page,
}) => {
  await page.locator('input[accept=".pdf,.txt,.md"]').setInputFiles(
    ["one", "two"].map((id) => ({
      name: "same.txt",
      mimeType: "text/plain",
      buffer: Buffer.from(id),
    })),
  );
  const report = page.locator(".upload-report");
  await expect(report).toContainText("接收 1");
  await expect(report).toContainText("文件已损坏");
  await btn(report, "重试失败文件").click();
  await expect(report).toContainText("重试仍失败");
  expect(page.uploads[1]).toContain("two");
  expect(page.uploads[1]).not.toContain("one");
  await page
    .locator('input[accept=".pdf,.txt,.md"]')
    .setInputFiles([
      { name: "b.txt", mimeType: "text/plain", buffer: Buffer.from("bad") },
    ]);
  await expect(report).toContainText("接收 0");
  await expect(report).toContainText("拒绝 1");
});
test("preferred editions, hidden selection and confirmation", async ({
  page,
}) => {
  await expect(page.locator(".paper-row")).toHaveCount(2);
  await btn(page, "展开版本（2）").click();
  await expect(page.locator(".paper-row")).toHaveCount(3);
  await page
    .locator(".paper-row")
    .filter({ hasText: "论文初稿" })
    .locator(".el-checkbox")
    .click();
  await page
    .locator(".paper-row")
    .filter({ hasText: "论文原文件" })
    .locator(".el-checkbox")
    .click();
  await page.getByPlaceholder("搜索标题或文件名").fill("q.txt");
  await expect(page.locator(".selection-count")).toContainText("隐藏 1");
  await btn(page, "仅保留可见项").click();
  await btn(page, "取消").click();
  await expect(page.locator(".selection-count")).toContainText("已选 2");
  await btn(page, "仅保留可见项").click();
  await btn(page, "确认移除").click();
  await expect(page.locator(".selection-count")).toContainText("已选 1");
});

const job = {
  id: "r",
  type: "verify_scope",
  status: "PARTIAL",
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
    reasonCodes:
      i === 2
        ? [
            "ROW_NOT_ALIGNED",
            "TABLE_REVIEW_REQUIRED",
            "NO_RESOURCE_MEASUREMENT",
            "UNIT_MISMATCH",
          ]
        : [],
    evidenceIds: ["e" + i],
    checks: [],
    gaps: [],
    checkedCount: 1,
    totalCount: 1,
    laterWorkCount: 1,
  })),
};

async function toEditor(page) {
  await btn(page, "科研任务").click();
  await btn(page, "查看核验范围").click();
  await expect(btn(page, "写入与导出")).toBeVisible();
  await btn(page, "写入与导出").click();
}
test("partial result, draft assist only with explicit consent, preserve existing body", async ({
  page,
}) => {
  await toEditor(page);
  await page.getByText("添加研究想法、摘要或初始正文").click();
  await page.getByLabel("研究想法", { exact: true }).fill("问题甲");
  const body = page.getByLabel("初始正文", { exact: true });
  await body.fill("手动内容");
  const outline = btn(page, "生成草稿预览");
  await expect(outline).toBeVisible();
  await outline.click();
  await expect(page.locator(".assist-preview")).toContainText("原文书目");
  await expect(body).toHaveValue("手动内容");
  expect(page.assist[0]).toEqual({
    idea: "问题甲",
    mode: "OUTLINE",
    confirmed: true,
    allowRemote: false,
    scopeId: "s0",
  });
  await btn(page, "追加待核正文").click();
  await expect(body).toHaveValue("手动内容\n\n草稿内容");
  await btn(page, "英译预览").click();
  expect(page.assist.length).toBe(1);
  await btn(page, "授权本次英译").click();
  await expect(page.locator(".assist-preview")).toContainText("English");
  expect(page.assist[1]).toEqual({
    body: "手动内容\n\n草稿内容",
    mode: "ENGLISH",
    confirmed: true,
    allowRemote: true,
    scopeId: "s0",
  });
  await body.fill("用户新修改");
  await expect(page.locator(".assist-preview")).toHaveCount(0);
});
test("401 in editor returns to the original execution and exact draft after reauth, no auto overwrite", async ({
  page,
}) => {
  page.hasDrafts = true;
  await toEditor(page);
  const selector = page.getByLabel("选择草稿", { exact: true });
  await expect(selector).toHaveValue("other");
  await selector.selectOption("target");
  const line = page.getByLabel("第 1 句", { exact: true });
  await expect(line).toHaveValue("原始内容target");
  await line.fill("过期前的手改");
  await page.getByPlaceholder("请输入密码").fill("mock", { timeout: 7000 });
  await btn(page, "登录").click();
  await expect(selector).toHaveValue("target");
  await expect(page.locator(".verified-writing .warning")).toContainText(
    "过期前的手改",
  );
  await expect(line).toHaveValue("原始内容target");
  await btn(page, "恢复到编辑区").click();
  await expect(line).toHaveValue("过期前的手改");
  expect(page.saves).toBe(1);
});

test("duplicate metadata can be compared without assuming a semantic score", async ({
  page,
}) => {
  await btn(
    page.locator(".paper-row").filter({ hasText: "论文原文件" }),
    "处理版本",
  ).click();
  await page.getByLabel("选择另一篇文献").selectOption("older");
  const card = page.locator(".duplicate-candidate");
  for (const text of [
    "标识冲突",
    "标本甲",
    "标本乙",
    "doi-a",
    "ax-1",
    "语义相似度 未计算",
  ])
    await expect(card).toContainText(text);
});
test("repeated translations must be resolved before verifying the selected quote", async ({
  page,
}) => {
  await btn(page, "论文原文件").click();
  const tr = page.locator(".translated-paragraph").first();
  await expect(tr).toContainText("same translation");
  await tr.evaluate((el) => {
    const node = document.createTreeWalker(el, NodeFilter.SHOW_TEXT).nextNode();
    const range = document.createRange();
    range.selectNodeContents(node);
    getSelection().removeAllRanges();
    getSelection().addRange(range);
    el.dispatchEvent(new MouseEvent("mouseup", { bubbles: true }));
  });
  await expect(btn(page, "核验选段")).toBeDisabled();
  await page.getByLabel("选择对应原文").selectOption("1");
  await expect(page.locator(".selection-card")).toContainText("另一段。");
  await btn(page, "核验选段").click();
  await expect(page.locator(".scope .bound blockquote")).toHaveText("另一段。");
  await expect(page.locator(".scope .bound")).toContainText("same translation");
  await expect(page.getByLabel("核验问题", { exact: true })).toHaveValue("另一段。");
  await page.getByLabel("核验问题", { exact: true }).fill("编辑后的问题");
  await btn(page, "保存当前命题").click();
  await expect(page.locator(".scope")).toContainText("已保存命题");
  await expect.poll(() => page.claim?.origins?.[0]?.translation).toBe("same translation");
  expect(page.claim.text).toBe("编辑后的问题");
  expect(page.claim.origins[0].blockId).toBe("z");
  await page.getByLabel("命题类型", { exact: true }).selectOption("EFFICIENCY");
  await page.getByLabel("效率类型", { exact: true }).selectOption("THEORY");
  await expect(page.locator(".scope")).toContainText("人工复核");
});
test("unverified edits retain a visible route back to evidence", async ({
  page,
}) => {
  page.hasDrafts = true;
  await toEditor(page);
  await expect(btn(page, "回到核验")).toBeVisible();
  await btn(page, "回到核验").click();
  await expect(page.locator(".editor-row")).toBeVisible();
});

test("citation graph opens the chosen paper without inferring a quotation", async ({
  page,
}) => {
  await btn(page, "引用与前沿").click();
  await btn(page, "模拟图谱").click();
  const graph = page.locator(".citation-graph");
  await expect(graph.locator("canvas").first()).toBeVisible();
  const p = await graph.evaluate((el) =>
    el._cyreg.cy.nodes()[0].renderedPosition(),
  );
  const box = await graph.boundingBox();
  await page.mouse.click(box.x + p.x, box.y + p.y);
  await expect(page.locator(".graph-node-title")).toHaveText("原文");
  const action = btn(page, "查看原文并选段");
  await expect(action).toBeVisible();
  await action.click();
  await expect(page.locator(".source-paragraph").first()).toContainText(
    "这句要核验",
  );
  await expect(page.locator(".selection-card")).toHaveCount(0);
});
test("reopen original with a changed block never fabricates a highlight", async ({
  page,
}) => {
  await btn(page, "论文原文件").click();
  await expect(page.locator(".translated-paragraph").first()).toBeVisible();
  const p = page.locator(".source-paragraph").first();
  await p.evaluate((el) => {
    const node = document.createTreeWalker(el, NodeFilter.SHOW_TEXT).nextNode();
    const range = document.createRange();
    range.selectNodeContents(node);
    getSelection().removeAllRanges();
    getSelection().addRange(range);
    el.dispatchEvent(new MouseEvent("mouseup", { bubbles: true }));
  });
  await btn(page, "核验选段").click();
  await page.route("**/papers/q/structure?**", (route) =>
    route.fulfill({
      json: {
        blocks: [{ id: "b", text: "已改变", page: 1 }],
        parseRevision: 2,
      },
    }),
  );
  await btn(page, "回到选段").click();
  await expect(page.locator(".location-message")).toContainText("定位待核");
  await expect(page.locator(".translation-warning")).toContainText("译文待核对");
  await expect(page.locator(".source-highlight")).toHaveCount(0);
  await expect(page.locator(".reading-block.active")).toHaveCount(0);
});

test("table number gates target edition and runtime comparisons require an explicit baseline", async ({
  page,
}) => {
  await page
    .locator(".paper-row")
    .filter({ hasText: "论文原文件" })
    .locator(".el-checkbox")
    .click();
  await btn(page, "引用与前沿").click();
  const type = page.getByLabel("命题类型", { exact: true });
  await type.selectOption("EFFICIENCY");
  await page.getByLabel("效率类型", { exact: true }).selectOption("MEMORY");
  await expect(page.locator(".scope")).toContainText("峰值显存");
  const table = page.getByLabel("表号", { exact: true });
  await expect(table).toBeVisible();
  await table.fill("4");
  await expect(page.locator(".scope fieldset")).toContainText("目标版本");
  await expect(page.locator(".scope")).not.toContainText("对照基线（可选）");
  await type.selectOption("VALUE");
  await expect(table).toBeVisible();
  await type.selectOption("EXISTS");
  await expect(table).toHaveCount(0);
  await toEditor(page);
  for (const reason of [
    "配置不一致",
    "表格需人工复核",
    "无所需资源实测",
    "单位不符",
  ])
    await expect(page.locator(".decisions")).toContainText(reason);
});

test("rapid enter with bad credentials fires exactly one request; valid project deep link lands on workbench", async ({
  page,
}) => {
  await page.getByTitle("退出登录").click();
  await page.goto("/?project=P");
  const name = page.getByPlaceholder("请输入用户名"),
    pass = page.getByPlaceholder("请输入密码");
  await name.fill("invalid");
  await pass.fill("mock");
  await pass.press("Enter");
  await pass.press("Enter");
  await expect(page.getByText("无效凭据")).toBeVisible();
  expect(page.invalidAttempts).toBe(1);
  await expect(name).toHaveValue("invalid");
  await expect(pass).toHaveValue("");
  await name.fill("reader");
  await pass.fill("mock");
  await pass.press("Enter");
  await expect(
    page.getByRole("heading", { name: "学术项目", exact: true }),
  ).toBeVisible();
});
test("project duplicate discovered by server needs explicit confirmation", async ({
  page,
}) => {
  await page.locator(".new-project").click();
  const name = page.getByPlaceholder("例如，视觉语言模型文献研究");
  await name.fill("  同名项目  ");
  await btn(page, "创建项目").click();
  const confirm = btn(page, "仍要创建");
  await expect(confirm).toBeVisible();
  expect(page.projectsCreated).toEqual([{ title: "同名项目" }]);
  await confirm.click();
  await expect
    .poll(() => page.projectsCreated)
    .toEqual([
      { title: "同名项目" },
      { title: "同名项目", confirmDuplicate: true },
    ]);
  await expect(
    page.getByRole("heading", { name: "同名项目", exact: true }),
  ).toBeVisible();
});
async function compose(page) {
  await toEditor(page);
  await page.getByLabel("草稿标题", { exact: true }).fill("我的私有题名");
  await page.getByText("添加研究想法、摘要或初始正文").click();
  await page.getByLabel("研究想法", { exact: true }).fill("我的研究想法");
  await page.getByLabel("初始正文", { exact: true }).fill("我的私有正文");
}
test("composer survives explicit project switch and logout cancellation", async ({
  page,
}) => {
  await compose(page);
  await page.getByTitle("退出登录").click();
  const dialog = page.getByRole("dialog", { name: "草稿尚未保存" });
  await expect(dialog).toBeVisible();
  await btn(dialog, "取消").click();
  await expect(page.getByLabel("草稿标题", { exact: true })).toHaveValue(
    "我的私有题名",
  );
  await page.locator(".project-switcher .el-select").click();
  await page.getByRole("option", { name: "第二项目" }).click();
  await expect(dialog).toBeVisible();
  await btn(dialog, "保存在本机并继续").click();
  await expect(
    page.getByRole("heading", { name: "第二项目", exact: true }),
  ).toBeVisible();
  await toEditor(page);
  await expect(page.getByLabel("草稿标题", { exact: true })).toHaveValue("");
});
test("401 during preview restores composition only for the original user", async ({
  page,
}) => {
  await compose(page);
  page.expireAssist = true;
  await btn(page, "生成草稿预览").click();
  await page.getByPlaceholder("请输入密码").fill("mock");
  await btn(page, "登录").click();
  await expect(page.getByLabel("草稿标题", { exact: true })).toHaveValue(
    "我的私有题名",
  );
  await expect(page.getByLabel("初始正文", { exact: true })).toHaveValue(
    "我的私有正文",
  );
  await btn(page, "生成草稿预览").click();
  await page.getByPlaceholder("请输入用户名").fill("other-user");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await btn(page, "登录").click();
  await toEditor(page);
  await expect(page.getByLabel("草稿标题", { exact: true })).toHaveValue("");
});

async function bindRevisionRoutes(page, configured, run = result) {
  let draft = configured;
  page.writes = [];
  await page.route("**/api/research/**", async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname;
    const ok = (json) => route.fulfill({ json });
    if (path.endsWith("/runs/r")) return ok(run);
    if (path.endsWith("/drafts")) return ok([draft]);
    if (path.endsWith("/drafts/d") && req.method() === "GET") return ok(draft);
    if (path.endsWith("/insert") || path.endsWith("/undo")) {
      page.writes.push({
        path,
        key: req.headers()["idempotency-key"],
        body: req.postDataJSON(),
      });
      const recheck = path.endsWith("/insert");
      draft = {
        ...draft,
        draftRev: 6,
        lastInsertion: [],
        undoPreview: null,
        reviewIssues: [],
        insertedLineIds: recheck ? ["X"] : [],
        lines: recheck
          ? [{ ...draft.lines[0], status: "VERIFIED", lineRev: 4 }]
          : draft.lines.slice(0, 1),
      };
      return ok(draft);
    }
    return route.fallback();
  });
}
const originalLine = {
  lineId: "X",
  lineRev: 3,
  status: "INVALIDATED",
  text: "测得 1 kg",
  evidenceIds: [],
};
const currentDraft = {
  draftId: "d",
  title: "重核试验",
  draftRev: 5,
  scopeId: "s0",
  lines: [originalLine],
  references: [],
  referenceIds: [],
  lastInsertion: [],
  reviewIssues: [
    {
      lineId: "X",
      message: "配置和实测条件须复核",
      reasonCodes: ["ROW_NOT_ALIGNED"],
      originalText: "旧配置 2 kg",
    },
  ],
};
test("an invalidated sentence matching an eligible result needs an explicit recheck preview", async ({
  page,
}) => {
  await bindRevisionRoutes(page, currentDraft);
  await toEditor(page);
  await expect(page.locator(".editor-row")).toContainText(
    "配置和实测条件须复核",
  );
  await expect(page.locator(".editor-row")).toContainText("旧配置 2 kg");
  await btn(page, "预览原位重核").click();
  await expect(page.locator(".preview")).toContainText("第 1 句");
  expect(page.writes).toHaveLength(0);
  await btn(page, "确认原位重核").click();
  await expect(page.locator(".editor-row")).toContainText("已核验");
  expect(page.writes[0].body.selected[0]).toMatchObject({
    replaceLineId: "X",
    replaceLineRev: 3,
    sentenceId: "i1",
  });
  expect(page.writes[0].body.selected[0].text).toBeUndefined();
});
test("undo after later edits previews changes, keeps hand edits and uses the dedicated endpoint", async ({
  page,
}) => {
  const changed = { ...originalLine, text: "我的后续改写" };
  const extra = {
    lineId: "Y",
    lineRev: 1,
    text: "测得 3 kg",
    status: "VERIFIED",
    evidenceIds: ["e3"],
  };
  const undoPreview = {
    changedSinceInsert: true,
    canUndo: true,
    items: [
      {
        lineId: "X",
        text: changed.text,
        action: "KEEP_EDIT",
        originalText: originalLine.text,
      },
      {
        lineId: "Y",
        text: extra.text,
        action: "REMOVE",
        originalText: extra.text,
      },
    ],
  };
  await bindRevisionRoutes(page, {
    ...currentDraft,
    lines: [changed, extra],
    lastInsertion: ["X", "Y"],
    undoPreview,
  });
  await toEditor(page);
  await btn(page, "撤销本次写入").click();
  const preview = page.locator(".undo-preview");
  for (const text of [
    "保留手改",
    "我的后续改写",
    "测得 1 kg",
    "移除",
    "测得 3 kg",
  ])
    await expect(preview).toContainText(text);
  expect(page.writes).toHaveLength(0);
  await btn(page, "确认撤销").click();
  await expect(page.locator(".editor-row")).toHaveCount(1);
  await expect(page.getByLabel("第 1 句", { exact: true })).toHaveValue(
    "我的后续改写",
  );
  expect(page.writes[0].path).toMatch(/\/drafts\/d\/undo$/);
  expect(page.writes[0].key).toBeTruthy();
  expect(page.writes[0].body).toEqual({ draftRev: 5, confirmed: true });
});
test("temporary source validation failure is read-only and can reload the same snapshot", async ({ page }) => {
  const message = "暂时无法复核所选版本，请重新读取快照。";
  await bindRevisionRoutes(page, currentDraft, {
    ...result, readOnly: true, scopeValid: false, scopeValidationMessage: message,
  });
  await btn(page, "科研任务").click();
  await btn(page, "查看核验范围").click();
  await expect(page.locator(".scope")).toContainText(message);
  await expect(page.locator(".scope")).not.toContainText("历史规则");
  await expect(btn(page, "写入与导出")).toHaveCount(0);
  await expect(btn(page, "重新读取快照")).toBeEnabled();
});
test("old rule snapshots stay read-only without an adopt button", async ({
  page,
}) => {
  await bindRevisionRoutes(page, currentDraft, {
    ...result,
    readOnly: true,
    scopeValid: false,
    rules: "V1.1-local-1",
  });
  await btn(page, "科研任务").click();
  await btn(page, "查看核验范围").click();
  await expect(page.locator(".scope")).toContainText("V1.1-local-1");
  await expect(page.locator(".scope")).toContainText("重新核验");
  await expect(btn(page, "写入与导出")).toHaveCount(0);
});
const historicalPin = {
  versionId: "q", workId: "w", workRev: 1, parseRev: 2, indexRev: "i", sha256: primary.sha256,
};
const historicalAnchor = { versionId: "q", blockId: "b", page: 1, parseRev: 2, start: 1, end: 7 };
const historicalQuestion = {
  claimId: "c1", claimRev: 1, text: "历史核验问题", claimType: "EXISTS", quantifier: "NAMED",
  conditions: { object: "图像", method: "局部注意力", workType: "实验", versionIds: ["q"] },
  origins: [{ ...historicalAnchor, quote: "这句要核验。" }],
};
const historicalResult = {
  ...result,
  versions: [historicalPin],
  claims: [{ claimId: "c1", claimRev: 1 }],
  origins: [historicalQuestion],
  decisions: [{ ...result.decisions[0], gaps: ["NO_BASELINE"] }],
};

test("missing batch lists exact versions and retries the same run without resubmitting the scope", async ({ page }) => {
  const versions = Array.from({ length: 100 }, (_, i) => ({ versionId: "B" + String(i + 1).padStart(3, "0") }));
  const batches = [1, 2, 3, 4].map(batch => ({
    batch, versionIds: versions.slice(30 * (batch - 1), 30 * batch).map(v => v.versionId),
  }));
  const failed = {
    ...result, versions, batches, missingVersionIds: batches[2].versionIds,
    preparation: versions.map(({ versionId }) => ({ versionId, title: versionId + ".txt" })),
    decisions: [{
      ...result.decisions[0], checkedCount: 70, totalCount: 100, reasonCodes: ["BATCH_FAILED"],
      checks: versions.map(({ versionId }) => {
        const checked = !batches[2].versionIds.includes(versionId);
        return { versionId, checked, reason: checked ? "NO_MATCH" : "BATCH_FAILED" };
      }),
    }],
  };
  await bindRevisionRoutes(page, currentDraft, failed);
  let retries = 0;
  await page.route("**/api/research/**/tasks/r/retry", (route) => {
    if (route.request().method() === "POST") retries++;
    Object.assign(failed, { status: "SUCCEEDED", attempt: 2, missingVersionIds: [], decisions: [] });
    return route.fulfill({ json: { status: "QUEUED" } });
  });
  await btn(page, "科研任务").click();
  await btn(page, "查看核验范围").click();
  await expect(page.locator(".judgment")).toContainText("已核 70 / 100");
  await expect(page.locator(".claim-result")).toContainText("批次加载失败");
  const missing = page.getByRole("group", { name: "未加载的文献版本" });
  await expect(missing).toContainText("第 3 批");
  await expect(missing.locator("li")).toHaveCount(30);
  await expect(missing.locator("li").first()).toContainText("B061.txt");
  await expect(missing.locator("li").last()).toContainText("B090.txt");
  await btn(page, "重试未加载的批次").click();
  await expect(missing).toHaveCount(0);
  await expect(btn(page, "重试未加载的批次")).toHaveCount(0);
  expect(retries).toBe(1);
  expect(page.claim).toBeUndefined();
});

test("supplement uses only the frozen question, anchors, and versions on a fresh history visit", async ({ page }) => {
  await page.locator(".paper-row").filter({ hasText: "另一份" }).locator(".el-checkbox").click();
  const translation = "Original reference translation";
  await bindRevisionRoutes(page, currentDraft, {
    ...historicalResult,
    origins: [{ ...historicalQuestion, origins: [{ ...historicalQuestion.origins[0], translation }] }],
  });
  let preview;
  await page.route("**/api/research/**/plans?*", async (route) => {
    preview = route.request().postDataJSON();
    await route.fulfill({ json: { ...preview, planId: "recheck", planRev: 1 } });
  });
  await btn(page, "科研任务").click();
  await btn(page, "查看核验范围").click();
  await expect(page.locator(".claim-result")).toContainText(translation);
  await btn(page, "手动补文").click();
  await btn(page, "返回本次核验").click();
  await expect(page.getByPlaceholder("每个问题只核对一个目标", { exact: false })).toHaveValue("历史核验问题");
  await expect(page.getByLabel("量词", { exact: true })).toHaveValue("NAMED");
  await expect(page.locator(".bound blockquote")).toHaveText("这句要核验。");
  await expect(page.locator(".bound")).toContainText(translation);
  await btn(page, "预览核验范围").click();
  await expect.poll(() => preview?.parentRunId).toBe("r");
  expect(preview.versions).toEqual([historicalPin]);
  expect(page.claim).toEqual({
    text: historicalQuestion.text, claimType: "EXISTS", quantifier: "NAMED",
    conditions: historicalQuestion.conditions, origins: [{ ...historicalAnchor, translation }],
  });
  await expect(page.locator(".scope .receipt").filter({ hasText: "待确认" })).toContainText(translation);
});

test("history refuses incomplete or stale snapshots instead of using the visible editor", async ({ page }) => {
  let response = { ...historicalResult, origins: [] };
  await page.route("**/api/research/**/runs/r?*", (route) => route.fulfill({ json: response }));
  await btn(page, "科研任务").click();
  await btn(page, "查看核验范围").click();
  await expect(btn(page, "手动补文")).toBeDisabled();
  await expect(page.locator(".scope")).toContainText("命题快照不完整");
  response = { ...historicalResult, versions: [{ ...historicalPin, parseRev: 1 }] };
  const history = page.locator(".scope select").filter({ has: page.locator('option[value="r"]') });
  await history.selectOption("");
  await history.selectOption("r");
  await expect(btn(page, "手动补文")).toBeDisabled();
  await expect(page.locator(".scope")).toContainText("文献版本已变化");
  await expect(page.locator(".discovery-search")).toHaveCount(0);
});

test("cancelling supplement preserves the current question until replacement is confirmed", async ({ page }) => {
  await page.locator(".paper-row").filter({ hasText: "论文原文件" }).locator(".el-checkbox").click();
  await bindRevisionRoutes(page, currentDraft, historicalResult);
  await btn(page, "科研任务").click();
  await btn(page, "查看核验范围").click();
  const editor = page.getByPlaceholder("每个问题只核对一个目标", { exact: false });
  await editor.fill("保留我的手改");
  await btn(page, "手动补文").click();
  const confirm = page.locator(".el-message-box").filter({ hasText: "恢复历史命题" });
  await btn(confirm, "取消").click();
  await expect(editor).toHaveValue("保留我的手改");
  await expect(page.locator(".discovery-search")).toHaveCount(0);
  await btn(page, "手动补文").click();
  await btn(confirm, "恢复并补文").click();
  await btn(page, "返回本次核验").click();
  await expect(editor).toHaveValue("历史核验问题");
});

test("a cancelled history switch and failed stash both preserve unsaved composition", async ({ page }) => {
  await compose(page);
  const history = page.locator(".scope select").filter({ has: page.locator('option[value="r"]') });
  const dialog = page.getByRole("dialog", { name: "草稿尚未保存" });
  await history.selectOption("");
  await btn(dialog, "取消").click();
  await expect(history).toHaveValue("r");
  await expect(page.getByLabel("草稿标题", { exact: true })).toHaveValue("我的私有题名");
  await page.evaluate(() => {
    const set = Storage.prototype.setItem;
    Storage.prototype.setItem = function (key, value) {
      if (key.startsWith("research-new-writing:")) throw new DOMException("Quota", "QuotaExceededError");
      return set.call(this, key, value);
    };
  });
  await history.selectOption("");
  await btn(dialog, "保存在本机并继续").click();
  await expect(page.getByText("本机暂存失败。请导出副本，或先完成草稿创建。")).toBeVisible();
  await expect(history).toHaveValue("r");
  await expect(page.getByLabel("初始正文", { exact: true })).toHaveValue("我的私有正文");
});

test("reading priority explains top five with a complete list and a way back after searching", async ({
  page,
}) => {
  const reasons = [
    "METHOD_CITATION",
    "CITATION",
    "TOPIC",
    "UNRESOLVED_DATE",
    "EXCLUDED",
    "EXCLUDED",
  ];
  const traces = reasons
    .map((priorityReason, i) => ({
      versionId: "id-" + (i + 1),
      readingOrder: i + 1,
      claimId: "c1",
      priorityReason,
    }))
    .reverse();
  const checks = traces.map((trace) => ({
    versionId: trace.versionId,
    checked: false,
    evidenceIds: [],
  }));
  const decisions = [
    { ...result.decisions[0], checks, totalCount: 6, gaps: ["NO_BASELINE"] },
  ];
  await bindRevisionRoutes(page, currentDraft, {
    ...historicalResult,
    decisions,
    traces,
  });
  await btn(page, "科研任务").click();
  await btn(page, "查看核验范围").click();
  const top = page.locator(".reading-order li");
  await expect(top).toHaveCount(5);
  await expect(top.first()).toContainText("id-1");
  await expect(top.first()).toContainText("方法引用");
  await expect(page.locator(".check-row")).toHaveCount(6);
  await btn(page, "手动补文").click();
  await expect(page.locator(".discovery-search")).toBeVisible();
  await btn(page, "返回本次核验").click();
  await expect(page.locator(".reading-order li")).toHaveCount(5);
});

test("earlier quote dates show precision and limited scope signoff only when returned", async ({
  page,
}) => {
  const location = {
    versionId: "q",
    parseRev: 2,
    blockId: "b",
    page: 1,
    start: 1,
    end: 7,
    quote: "这句要核验。",
    date: "2023-04",
  };
  const originDates = [
    {
      claimId: "c1",
      precision: "MONTH",
      scopeConfirmedBy: "u42",
      locations: [location],
    },
    { claimId: "c2", reportedDate: "2021" },
  ];
  await bindRevisionRoutes(page, currentDraft, { ...result, originDates });
  await btn(page, "科研任务").click();
  await btn(page, "查看核验范围").click();
  const details = page.locator(".origin-dates");
  await expect(details).toHaveCount(1);
  await details.locator("summary").click();
  for (const item of [
    "精度 · 月",
    "u42",
    "仅确认范围",
    "第 1 页",
    "解析修订 2",
    "版本 q",
    "块 b",
    "[1, 7)",
    "2023-04",
    "这句要核验。",
  ]) {
    await expect(details).toContainText(item);
  }
  await btn(details, "查看起点原文").click();
  await expect(page.locator(".reading-block.active")).toContainText(
    "这句要核验。",
  );
});

test("P06 local excerpt reopens the original version, revision and paragraph from P13", async ({ page }) => {
  await btn(page, "论文原文件").click();
  const paragraph = page.locator(".source-paragraph").first();
  await expect(paragraph).toContainText("这句要核验。");
  await paragraph.evaluate(el => {
    const range = document.createRange();
    range.selectNodeContents(el);
    getSelection().removeAllRanges();
    getSelection().addRange(range);
    el.dispatchEvent(new MouseEvent("mouseup", { bubbles: true }));
  });
  await btn(page, "存摘录").click();
  await expect(page.locator(".reader-excerpts")).toContainText("🌍这句要核验。");
  await btn(page, "成果与历史").click();
  const history = page.getByTestId("history-library").locator(".local-excerpts");
  await history.locator("summary").click();
  await expect(history).toContainText("本机摘录");
  await expect(history).toContainText("第 1 页 · 解析修订 2");
  await expect(history.locator("blockquote")).toHaveText("🌍这句要核验。");
  const requested = page.waitForRequest(req => {
    const url = new URL(req.url());
    return url.pathname.endsWith("/papers/q/structure") &&
      url.searchParams.get("parseRevision") === "2";
  });
  await btn(history, "查看原文").click();
  await requested;
  await expect(page.locator(".reading-block.active")).toContainText("🌍这句要核验。");
});
