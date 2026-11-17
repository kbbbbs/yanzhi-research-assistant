import { test, expect } from "@playwright/test";

const project = { id: "p1", title: "Attention literature" };
const paper = {
  id: "paper-a",
  title: "Attention Is All You Need",
  filename: "attention.pdf",
  fileRef: "file-a",
  status: "READY",
  pageCount: 1,
  sourceVersion: "v7",
  documentVersion: 1,
  parseRevision: 2,
  metadata: { authors: ["A. Researcher"], year: 2017 },
};
const blocks = [
  {
    id: "paragraph-a",
    page: 1,
    type: "paragraph",
    text: "Attention uses queries, keys and values.",
    bbox: [40, 50, 220, 20],
  },
  {
    id: "reference-a",
    page: 1,
    type: "reference",
    text: "A related paper.",
    bbox: [40, 100, 220, 20],
  },
];

function pdfBuffer() {
  const pieces = ["%PDF-1.4\n"],
    offsets = [0];
  const objects = [
    "<< /Type /Catalog /Pages 2 0 R >>",
    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 400 500] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
    "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    "<< /Length 91 >>\nstream\nBT /F1 12 Tf 40 450 Td (Attention uses queries, keys and values.) Tj 0 -50 Td (References) Tj ET\nendstream",
  ];
  for (let i = 0; i < objects.length; i++) {
    offsets.push(Buffer.byteLength(pieces.join("")));
    pieces.push(`${i + 1} 0 obj\n${objects[i]}\nendobj\n`);
  }
  const xref = Buffer.byteLength(pieces.join(""));
  pieces.push(
    `xref\n0 6\n0000000000 65535 f \n${offsets
      .slice(1)
      .map((offset) => `${String(offset).padStart(10, "0")} 00000 n \n`)
      .join("")}trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF`,
  );
  return Buffer.from(pieces.join(""));
}

async function setup(
  page,
  { artifacts = [], authenticated = true, initialTasks = [], onTranslate } = {},
) {
  let tasks = initialTasks;
  if (authenticated)
    await page.addInitScript(() => {
      sessionStorage.setItem("research-token", "test-token");
      sessionStorage.setItem(
        "research-user",
        JSON.stringify({ id: 1, username: "teacher", role: "teacher" }),
      );
      sessionStorage.setItem("research-project", "p1");
    });
  await page.route("**/api/research/**", async (route) => {
    const request = route.request(),
      path = new URL(request.url()).pathname.replace("/api/research", ""),
      method = request.method();
    let body = {};
    if (path === "/auth/login")
      body = {
        token: "test-token",
        user: { id: 1, username: "teacher", role: "teacher" },
      };
    else if (path === "/models")
      body = {
        generation: {
          model: "research-model",
          status: "CONFIGURED_UNVERIFIED",
        },
        planning: { model: "research-model", status: "CONFIGURED_UNVERIFIED" },
        embedding: {
          model: "Qwen/Qwen3-VL-Embedding-8B",
          status: "MODEL_NOT_CONFIGURED",
        },
        ocr: {
          model: "deepseek-ai/DeepSeek-OCR",
          status: "MODEL_NOT_CONFIGURED",
        },
      };
    else if (path === "/projects") body = [project];
    else if (path === "/projects/p1/papers") body = [paper];
    else if (path === "/projects/p1/tasks") body = tasks;
    else if (path === "/projects/p1/artifacts") body = artifacts;
    else if (
      path === "/projects/p1/subscriptions" ||
      path === "/projects/p1/recommendations"
    )
      body = [];
    else if (path === "/projects/p1/papers/paper-a/structure")
      body = {
        blocks,
        sections: [
          {
            id: "section-a",
            title: "Introduction",
            blockId: "paragraph-a",
            level: 1,
            page: 1,
          },
        ],
        references: [
          {
            id: "ref-a",
            title: "Related work",
            label: "1",
            blockId: "reference-a",
            page: 1,
          },
        ],
      };
    else if (path === "/projects/p1/papers/paper-a/file") {
      expect(request.headers().authorization).toBe("Bearer test-token");
      await route.fulfill({
        contentType: "application/pdf",
        body: pdfBuffer(),
      });
      return;
    } else if (path === "/projects/p1/ask") {
      const input = request.postDataJSON();
      expect(input.paperIds).toEqual(["paper-a"]);
      body = {
        id: "task-a",
        type: "ASK",
        status: "QUEUED",
        input,
        progress: 0,
      };
      tasks = [
        {
          ...body,
          status: "SUCCEEDED",
          progress: 100,
          result: {
            answer: "The paper uses attention [1].",
            status: "ANSWERED",
            citations: [
              {
                paperId: "paper-a",
                blockId: "paragraph-a",
                parseRevision: 1,
                page: 1,
                quote: blocks[0].text,
                title: paper.title,
              },
            ],
          },
        },
      ];
    } else if (path === "/projects/p1/tasks/waiting-a/resume") {
      const input = request.postDataJSON();
      expect(input.confirmed).toBe(true);
      expect(input.input.paperIds).toEqual(["paper-a"]);
      body = { ...tasks[0], status: "QUEUED" };
      tasks = [body];
    } else if (path === "/projects/p1/import-references") {
      const input = request.postDataJSON();
      expect(input).toEqual({
        paperId: "paper-a",
        maxPapers: 5,
        confirmed: true,
      });
      body = {
        id: "reference-a",
        type: "reference_import",
        status: "QUEUED",
        input,
        progress: 0,
      };
      tasks = [body];
    } else if (path === "/projects/p1/runs") {
      const input = request.postDataJSON();
      expect(input.autoPlan).toBe(true);
      expect(input.confirmed).toBe(true);
      body = { id: "run-a", type: "run", status: "QUEUED", input, progress: 0 };
      tasks = [body];
    } else if (path === "/projects/p1/search") {
      await route.fulfill({
        status: 503,
        contentType: "application/json",
        body: JSON.stringify({ message: "arXiv暂时不可达", code: "UPSTREAM" }),
      });
      return;
    } else if (path.startsWith("/projects/p1/artifacts/") && method === "PUT") {
      await route.fulfill({
        status: 409,
        contentType: "application/json",
        body: JSON.stringify({ message: "Version conflict", code: "CONFLICT" }),
      });
      return;
    } else if (
      method === "POST" &&
      path.endsWith("/translate") &&
      onTranslate
    ) {
      const input = request.postDataJSON();
      const result = onTranslate(input);
      artifacts.push(result);
      body = {
        id: "translate-task",
        type: "translate",
        status: "QUEUED",
        input,
      };
      tasks = [{ ...body, status: "SUCCEEDED", result, progress: 100 }];
    } else if (path.endsWith("/translate-selection"))
      body = { translation: "注意力使用查询、键和值。" };
    else body = [];
    await route.fulfill({
      contentType: "application/json",
      body: JSON.stringify(body),
    });
  });
}

test("full Chinese translation uses the service language and displays only the current version and language", async ({
  page,
}) => {
  const translation = (id, language, revision, text) => ({
    id,
    type: "translation",
    title: `Attention · ${language}`,
    paperId: paper.id,
    evidence: [{ paperId: paper.id, parseRevision: revision }],
    data: { segments: [{ blockId: "paragraph-a", translation: text }] },
  });
  await setup(page, {
    artifacts: [
      translation("old", "zh", 1, "旧版译文不应出现"),
      translation("english", "en", 2, "English translation"),
    ],
    onTranslate: () => translation("new", "zh", 2, "注意力使用查询、键和值。"),
  });
  await page.goto("/");
  await page.getByRole("button", { name: "阅读", exact: true }).click();
  const translate = page.getByRole("button", { name: "翻译全文" });
  await expect(translate).toBeEnabled();
  const request = page.waitForRequest(
    (item) => item.method() === "POST" && item.url().endsWith("/translate"),
  );
  await translate.click();
  expect((await request).postDataJSON()).toEqual({ targetLanguage: "zh" });
  await expect(page.locator(".translated-paragraph")).toHaveText(
    "注意力使用查询、键和值。",
  );
  const download = page.waitForEvent("download");
  await page.getByRole("button", { name: "导出译文" }).click();
  expect((await download).suggestedFilename()).toMatch(/\.md$/);
  await page.locator(".reader-toolbar .el-select").click();
  await page.getByRole("option", { name: "学术英文" }).click();
  await expect(page.locator(".translated-paragraph")).toHaveText(
    "English translation",
  );
});

test("a saved translation task opens the translated source in the reader", async ({
  page,
}) => {
  const translated = {
    id: "saved-english",
    type: "translation",
    title: "Attention · en",
    paperId: paper.id,
    evidence: [{ paperId: paper.id, parseRevision: 2 }],
    data: {
      segments: [
        { blockId: "paragraph-a", translation: "Saved English translation" },
      ],
    },
  };
  await setup(page, {
    artifacts: [translated],
    initialTasks: [
      {
        id: "saved-task",
        type: "translate",
        status: "SUCCEEDED",
        input: { paperId: paper.id, targetLanguage: "en" },
        result: translated,
      },
    ],
  });
  await page.goto("/");
  await page.getByRole("button", { name: "科研任务", exact: true }).click();
  const structure = page.waitForRequest((request) =>
    request.url().endsWith("/structure?parseRevision=2"),
  );
  await page.getByRole("button", { name: "查看结果", exact: true }).click();
  await structure;
  await expect(page.locator(".translated-paragraph")).toHaveText(
    "Saved English translation",
  );
});

test("login, library and a scoped answer link back to authenticated PDF", async ({
  page,
}) => {
  await setup(page, { authenticated: false });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("teacher");
  await page.getByPlaceholder("请输入密码").fill("test-password");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: paper.title, exact: true }),
  ).toBeVisible();
  await page.getByRole("button", { name: "问答与对比", exact: true }).click();
  await page.locator(".question-card .el-select").click();
  await page.getByRole("option", { name: paper.title }).click();
  await page.keyboard.press("Escape");
  await page
    .getByPlaceholder("例如，对比所选论文的模型结构、训练设置和实验结果。")
    .fill("What method does it use?");
  await page.getByRole("button", { name: "基于所选论文提问" }).click();
  await expect(page.getByText("The paper uses attention [1].")).toBeVisible({
    timeout: 10000,
  });
  const historicalStructure = page.waitForRequest(
    (request) =>
      request.url().includes("/papers/paper-a/structure?parseRevision=1"),
    { timeout: 3000 },
  );
  await page.locator(".source-card").click();
  await historicalStructure;
  await expect(page.locator(".pdf-frame canvas")).toBeVisible();
  await expect(page.locator(".textLayer")).toContainText(
    "Attention uses queries",
  );
  await expect(page.locator(".reading-block.active")).toHaveAttribute(
    "data-block-id",
    "paragraph-a",
    { timeout: 3000 },
  );
  await page.screenshot({
    path: "test-results/reader-desktop.png",
    fullPage: true,
  });
});

test("external search errors remain visible and never become successful empty results", async ({
  page,
}) => {
  await setup(page);
  await page.goto("/");
  await page.getByRole("button", { name: "检索与追踪", exact: true }).click();
  await page
    .getByPlaceholder("输入论文标题、关键词或研究问题")
    .fill("transformer");
  await page.getByRole("button", { name: "检索", exact: true }).click();
  await expect(page.getByText("arXiv暂时不可达")).toBeVisible();
});

test("draft conflict keeps user text and recovers it after navigation", async ({
  page,
}) => {
  const artifact = {
    id: "writing-a",
    type: "WRITING",
    title: "A research draft",
    content: "# Original draft",
    revision: 1,
  };
  await setup(page, { artifacts: [artifact] });
  await page.goto("/");
  await page.getByRole("button", { name: "学术写作", exact: true }).click();
  await page.getByRole("button", { name: "A research draft" }).click();
  await page.getByRole("button", { name: "编辑草稿" }).click();
  await page
    .getByRole("textbox", { name: "编辑科研草稿" })
    .fill("# User edited draft");
  await expect(
    page.getByText(
      "草稿已有新版本。本地编辑已保留，请重新打开服务端版本后比较保存。",
    ),
  ).toBeVisible({ timeout: 5000 });
  await page.reload();
  await page.getByRole("button", { name: "学术写作", exact: true }).click();
  await page.getByRole("button", { name: "A research draft" }).click();
  await expect(page.getByRole("textbox", { name: "编辑科研草稿" })).toHaveValue(
    "# User edited draft",
  );
});

test("continuous research task sends the confirmed automatic planning choice", async ({
  page,
}) => {
  await setup(page);
  await page.goto("/");
  await page.getByRole("button", { name: "科研任务", exact: true }).click();
  await page.getByRole("button", { name: "发起连续任务", exact: true }).click();
  await page
    .getByPlaceholder("说明希望理解的问题和需要的成果")
    .fill("Compare transformer methods");
  await page.getByText("根据研究目标自动规划步骤", { exact: true }).click();
  await expect(
    page.getByRole("checkbox", { name: "根据研究目标自动规划步骤" }),
  ).toBeChecked();
  await expect(
    page.getByRole("checkbox", { name: "多篇比较", exact: true }),
  ).toHaveCount(0);
  await page
    .getByRole("button", { name: "确认范围并执行", exact: true })
    .click();
  await expect(page.locator(".task-card")).toContainText(
    "Compare transformer methods",
  );
});

test("reference import confirms the bounded download scope before submission", async ({
  page,
}) => {
  await setup(page);
  await page.goto("/");
  await page.getByRole("button", { name: "更多", exact: true }).click();
  await expect(
    page.getByRole("menuitem", { name: "导入参考文献全文", exact: true }),
  ).toBeVisible({ timeout: 3000 });
  await page
    .getByRole("menuitem", { name: "导入参考文献全文", exact: true })
    .click();
  await page.getByRole("button", { name: "确认导入", exact: true }).click();
  await expect(page.locator(".task-card")).toContainText("reference_import");
});

test("chart download links use authorized file refs and ignore filename-only arrays", async ({
  page,
}) => {
  const artifact = {
    id: "chart-a",
    type: "chart",
    title: "A real-data chart",
    content: "Three rows.",
    revision: 1,
    data: { files: ["figure.png", "spec.json"], script: "print('reproduce')" },
    files: [
      { name: "spec.json", fileRef: "spec-file" },
      { name: "figure.png", fileRef: "figure-file" },
    ],
  };
  await setup(page, { artifacts: [artifact] });
  await page.goto("/");
  await page.getByRole("button", { name: "科研绘图", exact: true }).click();
  await page.getByRole("button", { name: "A real-data chart" }).click();
  await expect(
    page.getByRole("button", { name: "下载 figure.png", exact: true }),
  ).toBeVisible();
  await expect(
    page.getByRole("button", { name: "下载 spec.json", exact: true }),
  ).toBeVisible();
  await expect(
    page.getByRole("button", { name: "下载 0", exact: true }),
  ).toHaveCount(0);
  await expect(
    page.getByRole("button", { name: "下载 1", exact: true }),
  ).toHaveCount(0);
});

test("task view exposes credential-free model configuration status", async ({
  page,
}) => {
  await setup(page);
  await page.goto("/");
  await page.getByRole("button", { name: "科研任务", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: "模型配置状态", exact: true }),
  ).toBeVisible({ timeout: 3000 });
  await expect(
    page.locator(".model-status-card").filter({ hasText: "OCR识别" }),
  ).toContainText("未配置");
  await expect(
    page.locator(".model-status-card").filter({ hasText: "回答生成" }),
  ).toContainText("已配置，待验证");
});

test("waiting task resumes after explicit range confirmation", async ({
  page,
}) => {
  await setup(page, {
    initialTasks: [
      {
        id: "waiting-a",
        type: "run",
        status: "WAITING_INPUT",
        input: { topic: "Missing input follow-up", paperIds: ["paper-a"] },
        progress: 0,
      },
    ],
  });
  await page.goto("/");
  await page.getByRole("button", { name: "科研任务", exact: true }).click();
  await expect(
    page.getByRole("button", { name: "补充后继续", exact: true }),
  ).toBeVisible({ timeout: 3000 });
  await page.getByRole("button", { name: "补充后继续", exact: true }).click();
  await page.getByRole("button", { name: "确认继续", exact: true }).click();
  await expect(page.locator(".task-card .status-pill")).toHaveText("排队中");
});

test("reader disables page changes and translation until the first PDF text layer is initialized", async ({
  page,
}) => {
  await setup(page);
  let release;
  const pendingPdf = new Promise((resolve) => {
    release = resolve;
  });
  await page.route(
    "**/api/research/projects/p1/papers/paper-a/file",
    async (route) => {
      await pendingPdf;
      await route.fulfill({
        contentType: "application/pdf",
        body: pdfBuffer(),
      });
    },
  );
  await page.goto("/");
  await page.getByRole("button", { name: "阅读", exact: true }).click();
  try {
    await expect(
      page.getByText("正在加载原文…", { exact: true }),
    ).toBeVisible();
    await expect(page.locator(".pager input")).toBeDisabled({ timeout: 3000 });
    await expect(
      page.getByRole("button", { name: "上一页", exact: true }),
    ).toBeDisabled();
    await expect(
      page.getByRole("button", { name: "下一页", exact: true }),
    ).toBeDisabled();
    await expect(
      page.getByRole("button", { name: "翻译全文", exact: true }),
    ).toBeDisabled();
  } finally {
    release();
  }
  await expect(page.locator(".textLayer")).toContainText(
    "Attention uses queries",
  );
  await expect(page.locator(".pager input")).toBeEnabled();
  await expect(
    page.getByRole("button", { name: "翻译全文", exact: true }),
  ).toBeEnabled();
});

test("small-screen library retains upload and task controls", async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await setup(page);
  await page.goto("/");
  await expect(
    page.getByRole("button", { name: "上传论文", exact: true }),
  ).toBeVisible();
  await expect(
    page.getByRole("button", { name: "阅读", exact: true }),
  ).toBeVisible();
  const overflow = await page.evaluate(
    () => document.documentElement.scrollWidth > window.innerWidth + 2,
  );
  expect(overflow).toBeFalsy();
  await page.screenshot({
    path: "test-results/library-mobile.png",
    fullPage: true,
  });
});

test("dense citation graph keeps labels apart and exposes complete titles without changing data", async ({
  page,
}) => {
  const title =
    "Exploring the Limits of Transfer Learning with a Unified Text-to-Text Transformer";
  const nodes = Array.from({ length: 20 }, (_, index) => ({
    id: `citation-${index}`,
    label: `${title} ${index + 1}`,
    rank: (index + 1) / 197,
  }));
  const edges = Array.from({ length: 61 }, (_, index) => ({
    source: nodes[index % 20].id,
    target: nodes[(index + 1) % 20].id,
  }));
  await setup(page, {
    artifacts: [
      {
        id: "dense-graph",
        type: "GRAPH",
        title: "Dense citation fixture",
        data: { nodes, edges },
      },
    ],
  });
  await page.goto("/");
  await page
    .locator(".main-nav button")
    .filter({ hasText: "引用与前沿" })
    .click();
  await page
    .getByRole("button", { name: "Dense citation fixture", exact: true })
    .click();
  await expect(page.locator(".citation-graph canvas").first()).toBeVisible();
  const geometry = await page.locator(".citation-graph").evaluate((element) => {
    const graph = element._cyreg.cy;
    return {
      nodes: graph.nodes().map((node) => ({
        data: node.data(),
        box: node.renderedBoundingBox({ includeLabels: true }),
      })),
      edges: graph
        .edges()
        .map((edge) => [edge.data("source"), edge.data("target")]),
    };
  });
  expect(geometry.nodes).toHaveLength(20);
  expect(geometry.edges).toEqual(
    edges.map((edge) => [edge.source, edge.target]),
  );
  for (const [index, node] of geometry.nodes.entries()) {
    for (const other of geometry.nodes.slice(index + 1)) {
      const a = node.box,
        b = other.box;
      expect(
        a.x2 <= b.x1 || b.x2 <= a.x1 || a.y2 <= b.y1 || b.y2 <= a.y1,
      ).toBeTruthy();
    }
    expect(node.data.fullTitle).toBe(nodes[index].label);
    expect(node.data.rank).toBe(nodes[index].rank);
    expect(node.data.displayLabel.split("\n").length).toBeLessThanOrEqual(3);
  }
  const position = await page
    .locator(".citation-graph")
    .evaluate((element) => element._cyreg.cy.nodes()[0].renderedPosition());
  const canvas = await page.locator(".citation-graph").boundingBox();
  await page.mouse.move(canvas.x + position.x, canvas.y + position.y);
  await expect(page.locator(".graph-tooltip")).toHaveText(nodes[0].label);
  await page.mouse.click(canvas.x + position.x, canvas.y + position.y);
  await expect(page.locator(".graph-node-title")).toHaveText(nodes[0].label);
  await expect(page.locator(".graph-details")).toContainText("PageRank 0.0051");
  const focus = await page
    .locator(".citation-graph")
    .evaluate((element) => element._cyreg.cy.elements(".graph-muted").length);
  expect(focus).toBeGreaterThan(0);
  await page.getByRole("button", { name: "显示全部关系", exact: true }).click();
  await expect(page.locator(".graph-node-title")).toHaveCount(0);
  await page.screenshot({
    path: "test-results/citation-graph-dense.png",
    fullPage: true,
  });
});
