import { readFile, writeFile } from "node:fs/promises";
import { randomUUID } from "node:crypto";
import { resolve } from "node:path";
import { test, expect } from "@playwright/test";

// Pause only the first submit. Every application response comes from the local
// service. Lose the success response after commit and exercise the actual UI retry.
async function verifyInsert(page, confirm) {
  const insert = "**/drafts/*/insert";
  let hold;
  const captured = new Promise((done) => { hold = done; });
  await page.route(insert, (route) => hold(route), { times: 1 });
  await confirm.click();
  const route = await captured;
  const request = route.request();
  const uri = new URL(request.url());
  expect(uri.origin).toBe("http://127.0.0.1:24740");
  expect(uri.pathname).toMatch(/^\/api\/research\/projects\/[^/]+\/drafts\/[^/]+\/insert$/);
  const draft = request.url().slice(0, -"/insert".length);
  const auth = { Authorization: await request.headerValue("authorization") };
  const key = await request.headerValue("idempotency-key");
  expect(Boolean(key)).toBe(true);
  async function read() {
    const res = await page.request.get(draft, { headers: auth, maxRedirects: 0 });
    expect(res.status()).toBe(200);
    return res.json();
  }
  async function rejected(data, id) {
    const response = await page.request.post(request.url(), {
      data, headers: { ...auth, "Idempotency-Key": id }, maxRedirects: 0,
    });
    return [response.status(), (await response.json()).code];
  }
  const before = await read();
  expect(before.lines).toHaveLength(0);
  const body = request.postDataJSON();
  expect(body.selected).toHaveLength(2);
  const mixed = await rejected({
    ...body, selected: [body.selected[0], { ...body.selected[1], sentenceId: "forged" }],
  }, randomUUID());
  expect(mixed).toEqual([422, "NOT_ADOPTABLE"]);
  const afterMixed = await read();
  expect(afterMixed).toEqual(before);

  const committed = await route.fetch({ maxRedirects: 0 });
  expect(committed.status()).toBe(200);
  const first = await committed.json();
  expect(first.insertedLineIds).toHaveLength(2);
  await route.abort("failed");
  const warning = page.locator(".verified-writing [role=alert]").filter({ hasText: "服务暂时无法连接" });
  await expect(warning).toBeVisible();
  const retried = page.waitForResponse((r) => r.url() === request.url() && r.request().method() === "POST");
  await confirm.click();
  const response = await retried;
  const sameKey = key === await response.request().headerValue("idempotency-key");
  expect(sameKey).toBe(true);
  expect(response.request().postDataJSON()).toEqual(body);
  expect(response.status()).toBe(200);
  expect(await response.json()).toEqual(first);
  const keyConflict = await rejected({ ...body, afterLineId: first.insertedLineIds[0] }, key);
  expect(keyConflict).toEqual([409, "KEY_CONFLICT"]);
  const current = await read();
  expect(current.draftRev).toBe(before.draftRev + 1);
  expect(current.lines).toHaveLength(2);
  expect(current.referenceIds).toEqual(first.referenceIds);
  return { draft, auth, proof: {
    mixed, unchanged: true, lostResponse: true, sameKey, sameReceipt: true,
    replay: [committed.status(), response.status()], keyConflict,
    inserted: first.insertedLineIds.length, afterReplay: current.lines.length,
  } };
}

test("D06 and T08 real adoption, evidence conflict, editing and both Markdown downloads", async ({
  page,
}, testInfo) => {
  test.skip(
    !process.env.RESEARCH_LIVE_TEST,
    "Needs an isolated research backend.",
  );
  test.setTimeout(150000);
  const button = (name) => page.getByRole("button", { name, exact: true });
  await page.goto("/");
  await page
    .getByPlaceholder("请输入用户名")
    .fill(process.env.RESEARCH_TEST_USER || "teacher");
  await page
    .getByPlaceholder("请输入密码")
    .fill(process.env.RESEARCH_TEST_PASSWORD || "");
  await button("登录").click();
  await page.getByRole("button", { name: /^(?:＋ )?新建项目$/ }).click();
  await page
    .getByPlaceholder("例如，视觉语言模型文献研究")
    .fill("D06 " + Date.now());
  await button("创建项目").click();
  await page.getByRole("button", { name: "进入论文库", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: "把论文放在这里" }),
  ).toBeVisible();
  const controlled = process.env.RESEARCH_D06_PROVIDER === "loopback";
  const files = (controlled ? ["D0","D1"] : ["D0", "D1", "D2"]).map((name) =>
    resolve(
      "../ai-learning-backend/src/test/resources/verification/D06",
      name + ".txt",
    ),
  );
  await page.locator('input[type="file"][multiple]').setInputFiles(files);
  const rows = page.locator(".paper-row");
  await expect(
    rows.locator(".status-pill").filter({ hasText: /可阅读|部分完成/ }),
  ).toHaveCount(files.length, { timeout: 50000 });
  const workbench = page.getByRole("region", {name:"发起研究任务"});
  if (controlled) {
    await button("科研工作台").click();
    await workbench.getByLabel("研究目标",{exact:true}).fill("只补查音频实验，再核对图像结论");
    const select = workbench.getByLabel("添加文献版本");
    for (const title of [/D0|研究设想/, /D1|两种注意力/]) {
      const option = select.locator("option").filter({hasText:title});
      await select.selectOption(await option.getAttribute("value"));
    }
  } else {
    await button("引用与前沿").click();
    await page.locator(".analysis-controls .el-select__wrapper").click();
    for (const name of [/D0|研究设想/, /D1|两种注意力/, /D2|跨模态/]) {
      const option = page.getByRole("option", { name });
      await expect(option).toBeVisible();
      await option.click();
    }
    await page.keyboard.press("Escape");
  }
  const label = (name) => page.getByLabel(name, { exact: true });
  const source = page.getByLabel("原句所在文献");
  const selected = await source
    .locator("option")
    .filter({ hasText: /研究设想|D0/ })
    .getAttribute("value");
  await source.selectOption(selected);
  const paragraph = page.getByLabel("原文段落");
  const target = paragraph
    .locator("option")
    .filter({ hasText: /后续拟验证|图像任务是否/ });
  await expect(target).toHaveCount(1);
  await paragraph.selectOption(await target.getAttribute("value"));
  await expect(page.locator(".scope article")).toContainText("音频任务是否");
  const questions = [
    "图像任务是否有局部注意力实验？",
    "Local-A 相对 Global-A 能否降低图像测试集 NLL？",
    "音频任务是否有局部注意力实验？",
  ];
  await label("待核验原句").fill(questions[0]);
  await label("核验问题").fill(questions.join(""));
  await label("研究对象").fill("图像建模");
  await label("研究方法").fill("局部注意力");
  await button("拆分问题").click();
  await button("命题 2").click();
  await label("待核验原句").fill(questions[1]);
  await label("命题类型").selectOption("EFFECT");
  await label("量词").selectOption("GROUP");
  for (const [field, value] of Object.entries({
    研究对象: "图像建模",
    研究方法: "Local-A",
    对照基线: "Global-A",
    指标: "NLL",
    控制条件: "八层",
    数据集: "TestImage",
    数据划分: "split-A",
    单位: "bits/dim",
  }))
    await label(field).fill(value);
  await label("指标方向").selectOption("LOWER");
  await button("命题 3").click();
  await label("待核验原句").fill(questions[2]);
  await label("研究对象").fill("音频建模");
  await label("研究方法").fill("局部注意力");
  if (controlled) {
    await label("允许按证据缺口补检").check();
    await label("补检词 1").fill("audio local attention");
    await label("补检命题 1").selectOption({index:3});
    await workbench.getByLabel("arXiv").check();
    await button("查看计划").click();
    await expect(workbench.getByRole("region",{name:"待确认计划"})).toContainText("最多 12 次请求");
    const created=page.waitForResponse(r=>r.url().endsWith("/runs") && r.request().method()==="POST");
    await button("确认执行").click();
    const res=await created;
    const receipt=await res.json();
    await button("查看任务").click();
    const detail=page.getByRole("region",{name:"执行详情"});
    const audit=detail.getByRole("region",{name:"补检记录"});
    await expect(audit).toContainText("初核 2 份 → 终检 3 份",{timeout:30000});
    await expect(audit).toContainText(/Q2\s+支持\s+→\s+(证据)?冲突/);
    await expect(audit).toContainText("查询 1 次 · 下载 1 次");
    const snap=await page.request.get(res.url()+"/"+receipt.runId+"/execution",{
      headers:{Authorization:await res.request().headerValue("authorization")},maxRedirects:0
    });
    expect(snap.status()).toBe(200);
    const {runId,initialScopeId,scopeId,initialVersions,versions,decisions,events,budget,supplement,
      screenedClaimIds,recheckedClaimIds,status}=await snap.json();
    expect(runId).toBe(receipt.runId);
    expect(initialScopeId).toBe(receipt.scopeId);
    expect(scopeId).not.toBe(initialScopeId);
    expect(initialVersions).toHaveLength(2);
    expect(versions).toHaveLength(3);
    expect(status).toBe("SUCCEEDED");
    expect(decisions.map(d=>d.verdict)).toEqual(["SUPPORTED","SUPPORTED","INSUFFICIENT","SUPPORTED","CONFLICT","SUPPORTED"]);
    expect(decisions.map(d=>d.adoptable)).toEqual([false,false,false,true,false,true]);
    expect(supplement.records.some(r=>r.status==="DUPLICATE")).toBe(true);
    await writeFile(testInfo.outputPath("p03-run.json"), JSON.stringify({
      runId,initialScopeId,scopeId,initialVersions,versions,decisions,events,budget,supplement,
      screenedClaimIds,recheckedClaimIds,status
    },null,2));
    await audit.screenshot({path:testInfo.outputPath("p03-supplement.png")});
    await button("查看核验结果").click();
  } else {
    await button("预览核验范围").click();
    await button("确认并冻结范围").click();
  }
  const panel = page.locator(".decisions");
  await expect(panel).toContainText("终检", { timeout: 30000 });
  await expect(panel).toContainText(/部分支持\s*·\s*支持\s*2\s*\/\s*3/);
  const records = panel.locator(".claim-result");
  await expect(records).toHaveCount(3);
  await expect(records.first().locator(".sentence")).toHaveCount(1);
  await expect(records.last().locator(".sentence")).toHaveCount(1);
  const conflict = records.nth(1);
  await expect(conflict).toContainText("证据冲突");
  await expect(conflict).toContainText("不可采用");
  await conflict.getByRole("button", { name: "对照正反证据" }).click();
  await expect(conflict.locator(".opposite")).toContainText("3.00 bits/dim");
  await expect(conflict.locator(".opposite")).toContainText("3.40 bits/dim");
  if (controlled) {
    await conflict.screenshot({path:testInfo.outputPath("p03-conflict.png")});
    const wait = page.waitForEvent("download",{timeout:10000});
    await button("下载核验结果 Markdown").click();
    const report = await readFile(await (await wait).path(),"utf-8");
    expect(report).toContain("初核范围");
    expect(report).toContain("3.40");
    expect(report).toContain("2.80");
  }
  // Verify the downloaded bytes after the server has rechecked the saved revision.
  await button("写入与导出").click({ timeout: 6500 });
  await label("草稿标题").fill("双向证据记录");
  await button("创建草稿").click();
  await label("采用命题 1").check();
  await label("采用命题 3").check();
  await button("预览写入").click();
  const { draft, auth, proof } = await verifyInsert(page, button("确认写入"));
  await expect(label("第 1 句")).toHaveValue(/图像|TestImage/);
  await expect(label("第 2 句")).toHaveValue(/音频|TestAudio/);
  async function preflightVerified() {
    const pending = page.waitForResponse((r) => r.url() === draft + "/preflight");
    await button("预检核验稿").click();
    const response = await pending;
    expect(response.status()).toBe(200);
    return response.json();
  }
  async function edit(name, text) {
    const pending = page.waitForResponse((r) => r.url() === draft && r.request().method() === "PUT");
    await label(name).fill(text);
    await button("保存修改").click();
    expect((await pending).status()).toBe(200);
    await expect(button("预检核验稿")).toBeEnabled();
  }
  const old = await preflightVerified();
  expect(old.downloadable).toBe(true);
  expect(Boolean(old.ticket)).toBe(true);
  await expect(button("下载核验稿")).toBeVisible();
  await edit("第 1 句", "编辑后未核实的数字 9.99");
  await expect(button("下载核验稿")).toHaveCount(0);
  const expired = await page.request.get(draft + "/exports/" + encodeURIComponent(old.ticket), {
    headers: auth, maxRedirects: 0,
  });
  proof.oldTicket = [expired.status(), (await expired.json()).code];
  expect(proof.oldTicket).toEqual([409, "REV_CONFLICT"]);
  async function exported(mode) {
    await button("预检" + mode).click();
    const ready = page.waitForEvent("download");
    await button("下载" + mode).click();
    const file = await ready;
    const text = await readFile(await file.path(), "utf8");
    await file.saveAs(testInfo.outputPath(mode + ".md"));
    await page.locator(".verified-writing .exports").screenshot({
      path: testInfo.outputPath(mode + ".png"),
    });
    return text;
  }
  const verified = await exported("核验稿");
  expect(verified).toContain("2.80");
  expect(verified).not.toContain("9.99");
  expect(verified).not.toContain("3.00");
  const working = await exported("工作稿");
  expect(working).toContain("待核");
  expect(working).toContain("9.99");
  expect(verified).toContain("测试组乙");
  expect(verified).toContain("测试组乙. 跨模态注意力比较与音频实验.");
  expect(verified).toContain("2022");
  expect(verified).toContain("D2.txt");
  expect(verified).not.toContain("D1.txt");
  await edit("第 2 句", "第二句也已手工改写，等待再次核验");
  const empty = await preflightVerified();
  expect(empty.included).toEqual([]);
  expect(empty.referenceIds).toEqual([]);
  expect(empty.downloadable).toBe(false);
  expect(empty).not.toHaveProperty("ticket");
  await expect(button("下载核验稿")).toHaveCount(0);
  await expect(page.locator(".verified-writing .exports")).toContainText("没有符合条件的正文");
  proof.emptyVerified = empty.downloadable;
  proof.noTicket = !Object.hasOwn(empty, "ticket");
  await writeFile(testInfo.outputPath("writing-safety.json"), JSON.stringify(proof));
  if (process.env.RESEARCH_TEST_EXPIRED_SESSION) {
    const saved = await (await page.request.get(draft, {headers:auth})).json();
    const privateText = "只在本标签页的未同步修改 " + randomUUID();
    const login = async (name) => {
      await page.getByPlaceholder("请输入用户名").fill(name);
      await page.getByPlaceholder("请输入密码").fill(process.env.RESEARCH_TEST_PASSWORD);
      await button("登录").click();
    };
    const expireSave = async (text) => {
      await page.route(draft, async (route) => {
        if (route.request().method() !== "PUT") return route.fallback();
        await route.continue({headers:{...await route.request().allHeaders(),
          authorization:"Bearer " + process.env.RESEARCH_TEST_EXPIRED_SESSION}});
      });
      const reply = page.waitForResponse(r => r.url() === draft && r.request().method() === "PUT");
      await label("第 1 句").fill(text);
      await button("保存修改").click();
      expect((await reply).status()).toBe(401);
      await page.unroute(draft);
      await expect(page.getByText("登录已失效，请重新登录。")).toBeVisible();
    };
    await expireSave(privateText);
    await login("teacher");
    await expect(button("恢复到编辑区")).toBeVisible();
    expect(await (await page.request.get(draft, {headers:auth})).json()).toEqual(saved);
    await button("恢复到编辑区").click();
    await expect(label("第 1 句")).toHaveValue(privateText);
    expect(await (await page.request.get(draft, {headers:auth})).json()).toEqual(saved);
    await expireSave(privateText + " 第二次");
    await login("admin");
    await expect(page.locator(".sidebar")).toBeVisible();
    await expect(button("恢复到编辑区")).toHaveCount(0);
    await expect(page.locator("body")).not.toContainText(privateText);
    const foreign = await page.evaluate(async (path) => {
      const response = await fetch(path, {headers:{Authorization:"Bearer " + sessionStorage.getItem("research-token")}});
      return [response.status, (await response.json()).code];
    }, new URL(draft).pathname);
    expect(foreign).toEqual([404, "NOT_FOUND"]);
    await writeFile(testInfo.outputPath("session-recovery.json"), JSON.stringify({
      rejectedSaves:[401,401], serverRevision:saved.draftRev, unchanged:true, restoredByOwner:true,
      otherAccountRecovery:false, otherAccountDraft:foreign,
    }));
  }
});


// The backend creates all runs, excerpts and drafts. Drive history and the
// editor in the browser. Direct API setup keeps this independent of plan forms.
test("P13.03 and P10.05 linked evidence and regeneration preserve the frozen record", async ({page}, info) => {
  test.skip(!process.env.RESEARCH_LIVE_TEST, "Needs an isolated research backend.");
  test.setTimeout(130000);
  const button = name => page.getByRole("button", { name, exact: true });
  const label = name => page.getByLabel(name, { exact: true });
  const controlled = process.env.RESEARCH_D06_PROVIDER === "loopback";
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill(process.env.RESEARCH_TEST_USER || "teacher");
  await page.getByPlaceholder("请输入密码").fill(process.env.RESEARCH_TEST_PASSWORD || "");
  const login = page.waitForResponse(r => r.url().endsWith("/auth/login"));
  await button("登录").click();
  const headers = { Authorization: "Bearer " + (await (await login).json()).token };
  const request = async (path, options = {}) => {
    const res = await page.request.fetch("/api/research" + path, {
      headers: { ...headers, "Idempotency-Key": randomUUID() },
      maxRedirects: 0, ...options,
    });
    expect(res.status(), path).toBeLessThan(300);
    return res.json();
  };
  const project = await request("/projects", { method: "POST", data: { title: "证据档案 " + Date.now() } });
  const root = "/projects/" + project.id;
  const post = (path, data) => request(root + path, { method: "POST", data });
  const get = path => request(root + path);
  await post("/visit", {});
  const papers = [];
  for (const file of ["D0.txt", "D1.txt"]) {
    const buffer = await readFile(resolve("../ai-learning-backend/src/test/resources/verification/D06", file));
    const result = await request(root + "/papers", { method: "POST",
      multipart: { files: { name: file, mimeType: "text/plain", buffer } } });
    const path = "/papers/" + result.receipts[0].paperId;
    await expect.poll(async () => (await get(path)).status, { timeout: 30000 }).toBe("READY");
    papers.push(await get(path));
  }
  const claims = [];
  for (const object of ["图像", "音频"]) {
    const text = object + "任务是否有局部注意力实验";
    const source = papers[0];
    const block = source.blocks.find(b => b.text.includes(text));
    const start = Array.from(block.text.slice(0, block.text.indexOf(text))).length;
    const { claimId, claimRev } = await post("/claims", {
      text, claimType: "EXISTS", quantifier: "ANY",
      origins: [{ versionId: source.id, parseRev: source.parseRevision, blockId: block.id,
        start, end: start + Array.from(text).length }],
      conditions: { object: object + "建模", method: "局部注意力", workType: "实验" },
    });
    claims.push({ claimId, claimRev });
  }
  const snapshot = id => get("/runs/" + id + "?include=scope");
  async function run(count, parent, expand = false) {
    const versions = papers.slice(0, count).map(p => ({
      versionId: p.id, parseRev: p.parseRevision, indexRev: p.indexVersion, sha256: p.sha256,
      workId: p.workId || p.id, workRev: p.workRev || 1,
    }));
    const preview = await post("/plans?include=scope", {
      goal: "VERIFY", claims, versions, ...(parent ? { parentRunId: parent.runId } : {}),
      ...(expand ? { objective: "仅补查音频缺口，核对图像材料", supplementClaims: [claims[1].claimId] } : {}),
      grants: { generation: [], embedding: [], ocr: [], externalSearch: expand,
        ...(expand ? { sources: ["arxiv"], queries: ["audio local attention"] } : {}) },
    });
    const { runId } = await post("/runs", { planId: preview.planId, planRev: preview.planRev, confirmed: true });
    await expect.poll(async () => (await snapshot(runId)).status, { timeout: 30000 }).toBe("SUCCEEDED");
    return snapshot(runId);
  }
  const a = await run(1);
  const b = await run(2, a, controlled);
  const c = await run(1, b);
  expect([a, b, c].map(s => s.decisions[2].verdict)).toEqual(["INSUFFICIENT", "SUPPORTED", "INSUFFICIENT"]);
  const show = async run => {
    await page.goto("/");
    await button("成果与历史").click();
    await page.locator('[data-entry="run/' + run.runId + '"]').click();
    await button("查看核验快照").click();
    await expect(page.locator(".claim-result")).toHaveCount(2);
  };
  const first = page.locator(".claim-result").first();
  const changes = page.getByTestId("evidence-changes");
  await show(c);
  await first.getByRole("button", { name: "与上次终检对照" }).click();
  await expect(changes).toContainText("本次未纳入该文献版本");
  await expect(changes).toContainText("3.00");
  await changes.screenshot({ path: info.outputPath("withdrawn.png") });
  await changes.getByRole("button", { name: "回查上次终检依据" }).first().click();
  await expect(first.locator(".readback")).toContainText("上次终检的冻结摘录");
  await expect(first.locator(".readback")).toContainText("3.00");
  await show(b);
  await first.getByRole("button", { name: "与上次终检对照" }).click();
  await expect(changes).toContainText("本次纳入该文献版本");
  await changes.screenshot({ path: info.outputPath("added.png") });
  if (controlled) {
    await page.locator(".claim-result").last().getByRole("button", { name: "对照依据变化" }).click();
    await expect(changes).toContainText("本次纳入该文献版本");
    await expect(changes).toContainText("2.80");
    await changes.screenshot({ path: info.outputPath("supplement.png") });
  }
  await button("收起证据").click();
  await button("写入与导出").click();
  await label("草稿标题").fill("重生成保护");
  async function generate() {
    await page.getByTestId("review-plan").click();
    await page.getByTestId("review-confirm-plan").click();
    await expect(page.getByTestId("review-body")).toBeVisible();
  }
  await generate();
  const original = await page.getByTestId("review-body").textContent();
  await page.getByTestId("review-insert").click();
  const created = page.waitForResponse(r => r.request().method() === "POST" && r.url().endsWith("/drafts"));
  await button("创建草稿").click();
  const draft = await (await created).json();
  const draftPath = "/drafts/" + draft.draftId;
  await expect(label("第 1 句")).toHaveValue(original);
  const lines = original.split("\n");
  const n = lines.findIndex(text => text.includes("《"));
  expect(n).toBeGreaterThan(0);
  lines[n] += "（人工校订 2.90）";
  lines[0] = "保留我的导语。";
  const manual = lines.join("\n");
  const saved = () => page.waitForResponse(r => r.request().method() === "PUT" && r.url().endsWith(draftPath));
  const edited = saved();
  await label("第 1 句").fill(manual);
  await button("保存修改").click();
  const before = await (await edited).json();
  await generate();
  const diff = page.getByTestId("review-diff");
  await expect(diff).toContainText("保留我的导语。");
  const modified = diff.locator('[data-change="CHANGED"]').filter({ hasText: "人工校订 2.90" });
  await expect(modified).toHaveCount(1);
  await expect(modified.getByRole("checkbox")).not.toBeChecked();
  await expect(diff.locator('[data-change="SAME"]').first()).toBeVisible();
  await button("清空选择").click();
  await expect(page.getByTestId("review-insert")).toBeDisabled();
  await page.getByTestId("review-cancel").click();
  expect((await get(draftPath)).draftRev).toBe(before.draftRev);
  await generate();
  await button("清空选择").click();
  await diff.getByRole("checkbox", { name: "追加新稿第 1 行", exact: true }).check();
  await diff.screenshot({ path: info.outputPath("regeneration.png") });
  const appended = saved();
  await page.getByTestId("review-insert").click();
  await button("保存修改").click();
  const after = await (await appended).json();
  expect(after.lines).toHaveLength(before.lines.length + 1);
  expect(after.lines[0]).toEqual(before.lines[0]);
  expect(after.lines[0].text).toBe(manual);
  expect(after.lines.at(-1).status).toBe("UNVERIFIED");
  expect(after.lines.at(-1).text).toBe(original.split("\n")[0]);
  await generate();
  await expect(page.getByTestId("review-insert")).toBeDisabled();
  await page.getByTestId("review-cancel").click();
  const frozen = await snapshot(b.runId);
  expect(frozen.decisions).toEqual(b.decisions);
  await writeFile(info.outputPath("review-history.json"), JSON.stringify({
    provider: controlled ? "loopback" : "local", phases: [a, b, c].map(s => ({
      runId: s.runId, scopeId: s.scopeId, initialScopeId: s.initialScopeId, externalCalls: s.externalCalls,
      verdict: s.decisions[2].verdict, linked: s.decisions[2].previousEvidenceChanges,
      audioTransition: s.decisions[3].evidenceChanges,
    })), preservedSnapshot: true, cancellationPreserved: true, repeatedAppendDisabled: true,
    manualRowPreserved: after.lines[0].lineId === before.lines[0].lineId && after.lines[0].text === manual,
    manualRevision: before.draftRev, appendedRevision: after.draftRev,
    newStatus: after.lines.at(-1).status, selectedCount: after.lines.length - before.lines.length,
  }, null, 2));
});
