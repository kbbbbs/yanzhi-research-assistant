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
  await button("＋ 新建项目").click();
  await page
    .getByPlaceholder("例如，视觉语言模型文献研究")
    .fill("D06 " + Date.now());
  await button("创建项目").click();
  await page.getByRole("button", { name: "进入论文库", exact: true }).click();
  await expect(
    page.getByRole("heading", { name: "把论文放在这里" }),
  ).toBeVisible();
  const files = ["D0", "D1", "D2"].map((name) =>
    resolve(
      "../ai-learning-backend/src/test/resources/verification/D06",
      name + ".txt",
    ),
  );
  await page.locator('input[type="file"][multiple]').setInputFiles(files);
  const rows = page.locator(".paper-row");
  await expect(
    rows.locator(".status-pill").filter({ hasText: /可阅读|部分完成/ }),
  ).toHaveCount(3, { timeout: 50000 });
  await button("引用与前沿").click();
  await page.locator(".analysis-controls .el-select__wrapper").click();
  for (const name of [/D0|研究设想/, /D1|两种注意力/, /D2|跨模态/]) {
    const option = page.getByRole("option", { name });
    await expect(option).toBeVisible();
    await option.click();
  }
  await page.keyboard.press("Escape");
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
  await button("预览核验范围").click();
  await button("确认并冻结范围").click();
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
