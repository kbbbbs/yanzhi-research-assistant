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
  { artifacts = [], authenticated = true, initialTasks = [], onTranslate, referenceCount = 4, onReferences } = {},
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
    else if (path === "/projects/p1/tasks/task-a") body = tasks.find(t => t.id === "task-a");
    else if (path.startsWith("/projects/p1/tasks/task-a/"))
      return route.fulfill({ status: 503, body: "stream unavailable" });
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
    } else if (path === "/projects/p1/papers/paper-a/references") {
      expect(method).toBe("GET");
      body = Array.from({ length: referenceCount }, (_, i) => ({
        paperId: paper.id, documentVersion: 1, parseRevision: 2, paperRevision: 7,
        id: "r" + i, title: "Citation " + i, selectable: true,
        category: ["METHOD_DEPENDENCY", "EXPERIMENTAL_COMPARISON", "BACKGROUND", "UNKNOWN"][i] || "METHOD_DEPENDENCY",
        reason: ["沿用方法", "对比实验", "背景介绍", "仅有书目"][i] || "沿用方法",
        contextEvidence: i === 3 ? [] : [{ page: 4, text: "Evidence " + i }],
      }));
    } else if (path === "/projects/p1/import-references") {
      expect(method).toBe("POST");
      const input = request.postDataJSON();
      expect(input).toEqual({
        paperId: "paper-a",
        documentVersion: 1, parseRevision: 2, paperRevision: 7,
        referenceIds: referenceCount === 4 ? ["r1", "r2"] : Array.from({ length: 20 }, (_, i) => "r" + i),
        maxPapers: referenceCount === 4 ? 5 : 20,
        confirmed: true,
      });
      onReferences(input);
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

test("cross-block QA opens each highlighted PDF passage without allowing adoption", async ({ page }) => {
  await setup(page);
  // Use the two lines drawn in pdfBuffer(), with corner coordinates in PDF points.
  const rows = [
    { ...blocks[0], bbox: [38, 38, 275, 54] },
    { ...blocks[1], text: "References", bbox: [38, 88, 113, 104] },
  ];
  const source = {
    paperId: paper.id, sourceVersion: paper.sourceVersion, parseRevision: paper.parseRevision,
    documentVersion: paper.documentVersion, page: 1,
  };
  const anchors = rows.map(row => ({
    ...source, versionId: paper.id, parseRev: paper.parseRevision, blockId: row.id,
    start: 0, end: Array.from(row.text).length, quote: row.text,
  }));
  const text = rows.map(row => row.text).join("\n");
  const start = text.indexOf("queries");
  const quote = text.slice(start);
  const question = "请引用首段中列出的输入和紧接其后的标题。";
  const visits = [];
  await page.route("**/projects/p1/papers/paper-a/structure*", route => {
    visits.push(new URL(route.request().url()).searchParams.get("parseRevision"));
    return route.fulfill({ json: { ...paper, blocks: rows, sections: [], references: [] } });
  });
  await page.route("**/projects/p1/ask", route => {
    const input = route.request().postDataJSON();
    expect(input).toEqual({ paperIds: [paper.id], question });
    return route.fulfill({ json: {
      id: "spanning-qa", type: "ask", status: "SUCCEEDED", revision: 3, input,
      result: {
        status: "ANSWERED", answer: "原文列出了输入，随后进入参考文献。",
        citations: [{
          ...source, title: paper.title, label: 1, text, blockId: rows[0].id,
          sourceBlockIds: rows.map(row => row.id), anchors, anchor: anchors[0],
        }],
        claimChecks: [{
          ...source, attempt: 1, claimIndex: 1, citation: 1, accepted: true,
          code: "ACCEPTED", adoptable: false, text: "原文列出了输入，随后进入参考文献。",
          quote, quoteStart: start, quoteEnd: text.length,
          readingAnchors: [{ ...anchors[0], start, quote: rows[0].text.slice(start) }, anchors[1]],
        }],
      },
    } });
  });

  await page.goto("/");
  await page.getByRole("button", { name: "问答与对比", exact: true }).click();
  await page.locator(".question-card .el-select").click();
  await page.getByRole("option", { name: paper.title }).click();
  await page.keyboard.press("Escape");
  await page.locator("#qa-question").fill(question);
  await page.getByTestId("qa-ask").click();

  const claim = page.getByTestId("qa-final").locator(".qa-claim");
  await expect(claim.locator("blockquote")).toHaveText(quote);
  await expect(claim.getByTestId("qa-check")).toBeDisabled();
  await expect(claim.getByTestId("qa-verify")).toHaveCount(0);
  await expect(page.getByTestId("qa-adopt")).toBeDisabled();
  await claim.getByTestId("qa-source").hover();
  await expect(page.locator(".qa-popover:visible")).toHaveText(quote);

  for (const [index, id] of ["qa-source", "qa-source-part"].entries()) {
    const jump = claim.getByTestId(id);
    await jump.click();
    await expect(page.locator(".reading-block.active")).toHaveAttribute("data-block-id", rows[index].id);
    const highlight = page.locator(".source-highlight");
    await expect(highlight).toBeVisible();
    const line = page.locator(".textLayer span").filter({ hasText: rows[index].text });
    await expect(line).toHaveCount(1);
    const box = await highlight.boundingBox(), glyphs = await line.boundingBox();
    expect(box.y).toBeLessThan(glyphs.y + glyphs.height);
    expect(box.y + box.height).toBeGreaterThan(glyphs.y);
    await page.getByRole("button", { name: "返回问答与对比", exact: true }).click();
    await expect(jump).toBeFocused();
    await expect(page.getByTestId("qa-adopt")).toBeDisabled();
  }
  expect(visits).toEqual([String(paper.parseRevision), String(paper.parseRevision)]);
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

test("P04 tracking keeps successful results, explains feedback and skips rescoring on polls", async ({ page }) => {
  await setup(page);
  const button = name => page.getByRole("button",{name,exact:true});
  let topic, refreshes=0, polls=0, scores=0, preference=0;
  await page.route("**/projects/p1/subscriptions", route => {
    if (route.request().method()==="POST") {
      expect(route.request().postDataJSON()).toEqual({query:"graph learning",enabled:true});
      topic={id:"t",query:"graph learning",source:"arxiv",enabled:true};
      return route.fulfill({json:topic});
    }
    polls++;
    return route.fulfill({json:topic?[topic]:[]});
  });
  await page.route("**/projects/p1/subscriptions/t/refresh", route => {
    topic=++refreshes===1 ? {...topic,lastSuccessAt:"2026-01-01T12:00:00Z"}
      : {...topic,error:"arXiv 更新失败，已保留上次成功结果"};
    return route.fulfill({json:topic});
  });
  await page.route("**/projects/p1/recommendations", route => {
    scores++;
    return route.fulfill({json:{
      actualMode:"KEYWORD",warning:"语义服务暂不可用，本次采用关键词相关性",
      papers:topic?.lastSuccessAt ? [{source:"arxiv",title:"Example",paperKey:"server-key",id:"other",
        reasons:["订阅主题匹配「graph learning」",preference===1?"本项目反馈为感兴趣":preference===-1?"本项目反馈为减少推荐":"本项目暂无反馈"],
        feedback:preference,githubUrl:"https://github.com/sample/model"}] : [],
    }});
  });
  await page.route("**/projects/p1/feedback", route => {
    const body=route.request().postDataJSON();
    expect(body.paperKey).toBe("server-key");
    preference=body.value;
    return route.fulfill({json:body});
  });
  await page.goto("/");
  await button("检索与追踪").click();
  await button("新增追踪主题").click();
  const field=page.getByPlaceholder("例如，retrieval augmented generation");
  await field.fill("文".repeat(301));
  await expect(button("开始追踪")).toBeDisabled();
  await field.fill(" graph learning ");
  await button("开始追踪").click();
  await button("立即更新").click();
  const reasons=page.locator(".recommendation-reason");
  await expect(reasons).toContainText("订阅主题匹配「graph learning」");
  await expect(page.getByText(/语义服务暂不可用/)).toBeVisible();
  await expect(page.getByRole("link",{name:/代码仓库/})).toHaveAttribute("href","https://github.com/sample/model");
  const updated=page.locator(".subscriptions-panel small");
  await expect(updated).toContainText("最近成功");
  const last=await updated.innerText();
  await button("感兴趣").click();
  await expect(reasons).toContainText("本项目反馈为感兴趣");
  await button("减少推荐").click();
  await expect(reasons).toContainText("本项目反馈为减少推荐");
  const before=scores, observed=polls;
  await button("立即更新").click();
  await expect(page.getByText(/arXiv 更新失败/)).toBeVisible();
  await expect.poll(()=>polls,{timeout:10000}).toBeGreaterThan(observed+1);
  expect(scores).toBe(before);
  await expect(updated).toHaveText(last);
  await expect(reasons).toContainText("本项目反馈为减少推荐");
});

test("P03 single-source search, cap, preserved results and metadata without automatic scope changes", async ({ page }) => {
  await setup(page);
  const btn = (name,root=page) => root.getByRole("button",{name,exact:true});
  const observed=[], imports=[];
  await page.route("**/projects/p1/recommendations", route => route.fulfill({json:{
    actualMode:"KEYWORD", papers:[{title:"订阅论文",id:"r",source:"arxiv"}],
  }}));
  await page.route("**/projects/p1/search?**", route => {
    const query=new URL(route.request().url()).searchParams;
    const source=query.get("source");
    observed.push([source,query.get("q")]);
    const papers=source==="semantic_scholar" ? Array.from({length:24},(_,i)=>({
      id:"S"+i,title:"Candidate "+i,source,authors:["Li"],year:2024,doi:"10.1/test"+i,
      url:"javascript:alert(1)",pdfUrl:i===0?"https://arxiv.org/pdf/1706.03762v7":"",
      ...(i===2?{libraryPaperId:paper.id,libraryStatus:"ALREADY_IN_LIBRARY"}:{}),
    })) : [];
    return route.fulfill({json:{papers,source,errors:source==="openalex"?["服务超时"]:[]}});
  });
  await page.route("**/projects/p1/tasks", route => route.fulfill({json:imports}));
  await page.route("**/projects/p1/import",route=>{
    const input=route.request().postDataJSON();
    const job={id:"library-job",type:"import",status:"PARTIAL",input,
      result:{acquisition:"METADATA_ONLY",message:"未命中，已保留题录",bibliography:input}};
    imports.push(job);
    return route.fulfill({json:job});
  });
  await page.goto("/");
  await btn("检索与追踪").click();
  await expect(page.getByText("关键词排序",{exact:true})).toBeVisible();
  const field=page.getByPlaceholder("输入论文标题、关键词或研究问题");
  await field.fill("A+B & C");
  await btn("检索").click();
  await expect(page.getByText("未命中论文，请调整关键词")).toBeVisible();
  const choose = async name => {
    await page.locator(".discovery-search .el-select").click();
    await page.getByRole("option",{name,exact:true}).click();
    await btn("检索").click();
  };
  await choose("OpenAlex");
  await expect(page.getByText("OpenAlex 检索失败")).toBeVisible();
  await expect(page.getByText("未命中论文，请调整关键词")).toHaveCount(0);
  await choose("Semantic Scholar");
  const rows=page.locator(".discovery-paper");
  await expect(rows).toHaveCount(20);
  await expect(rows.locator('a[href^="javascript:"]')).toHaveCount(0);
  await expect(rows.nth(0).getByRole("link",{name:"开放全文 ↗"})).toBeVisible();
  await expect(rows.nth(2)).toContainText("已入库");
  await expect(btn("获取全文并入库",rows.nth(2))).toHaveCount(0);
  await btn("仅有题录，按完整题名查找全文",rows.nth(1)).click();
  await expect(rows.nth(1)).toContainText("已保留题录");
  expect(imports).toHaveLength(1);
  expect(imports[0].input).toMatchObject({title:"Candidate 1",source:"semantic_scholar",authors:["Li"],year:2024,url:""});
  for(const key of ["grants","budget","parentRunId","versions","paperIds"]) expect(imports[0].input).not.toHaveProperty(key);
  await rows.nth(14).scrollIntoViewIfNeeded();
  const scroll=await page.evaluate(()=>window.scrollY);
  await btn("论文库").click();
  await btn("返回检索与追踪").click();
  await expect.poll(()=>page.evaluate(()=>window.scrollY)).toBe(scroll);
  await btn("关闭结果，返回推荐").click();
  await expect(rows).toHaveCount(1);
  await expect(rows.first()).toContainText("订阅论文");
  await expect(field).toHaveValue("A+B & C");
  await btn("查看上次结果").click();
  await expect(rows).toHaveCount(20);
  expect(observed).toEqual(["arxiv","openalex","semantic_scholar"].map(source=>[source,"A+B & C"]));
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
  const imports = [];
  await setup(page, { onReferences: input => imports.push(input) });
  await page.goto("/");
  async function open() {
    await page.getByRole("button", { name: "更多", exact: true }).click();
    const command = page.getByRole("menuitem", { name: "导入参考文献全文", exact: true });
    await expect(command).toBeVisible({ timeout: 3000 });
    await command.click();
  }
  await open();
  const dialog = page.getByRole("dialog", { name: "导入参考文献全文" });
  await expect(dialog).toContainText("沿用方法");
  await expect(dialog).toContainText("对比实验");
  await expect(dialog).toContainText("背景介绍");
  await expect(dialog).toContainText("仅有书目");
  await expect(dialog).toContainText("Evidence 0");
  const checks = dialog.getByRole("checkbox");
  for (const i of [0, 1]) await expect(checks.nth(i)).toBeChecked();
  for (const i of [2, 3]) await expect(checks.nth(i)).not.toBeChecked();
  await dialog.getByRole("button", { name: "取消" }).click();
  await expect(dialog).toHaveCount(0);
  expect(imports).toEqual([]);
  await open();
  await checks.nth(0).uncheck();
  await checks.nth(1).uncheck();
  const confirm = dialog.getByRole("button", { name: "确认导入", exact: true });
  await expect(confirm).toBeDisabled();
  await checks.nth(1).check();
  await checks.nth(2).check();
  await confirm.click();
  await expect(page.locator(".task-card")).toContainText("reference_import");
  expect(imports).toHaveLength(1);
});

test("reference import selects five by default and caps manual checks at twenty", async ({ page }) => {
  const imports = [];
  await setup(page, { referenceCount: 21, onReferences: input => imports.push(input) });
  await page.goto("/");
  await page.getByRole("button", { name: "更多", exact: true }).click();
  await page.getByRole("menuitem", { name: "导入参考文献全文" }).click();
  const dialog = page.getByRole("dialog", { name: "导入参考文献全文" });
  await expect(dialog.locator("input:checked")).toHaveCount(5);
  const checks = dialog.getByRole("checkbox");
  for (let i = 0; i < 20; i++) await checks.nth(i).check();
  await expect(checks.nth(20)).toBeDisabled();
  await checks.nth(0).uncheck();
  await expect(checks.nth(20)).toBeEnabled();
  await checks.nth(0).check();
  await dialog.getByRole("button", { name: "确认导入" }).click();
  await expect(page.locator(".task-card")).toContainText("reference_import");
  expect(imports).toHaveLength(1);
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
