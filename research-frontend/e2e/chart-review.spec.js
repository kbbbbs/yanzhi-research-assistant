import { readFile } from "node:fs/promises";
import { test, expect } from "@playwright/test";

// These controlled API responses exercise the UI. They do not certify PDF extraction.
const plots = (page) => page.getByRole("button", { name: "科研绘图", exact: true });
const submit = (page) =>
  page.getByRole("button", { name: "生成图表与图注", exact: true });
const upload = (page, name, data = "bsize,NLL\n8,4.06\n256,2.99\n") =>
  page.locator('input[type="file"][accept=".csv"]').setInputFiles({
    name,
    mimeType: "text/csv",
    buffer: Buffer.from(data),
  });

function deferred() {
  let resolve;
  const promise = new Promise((ready) => (resolve = ready));
  return { promise, resolve };
}

async function open(page, artifacts = [], firstSubmission) {
  const uploads = [], submissions = [];
  await page.route("**/api/research/**", async (route) => {
    const req = route.request();
    const path = new URL(req.url()).pathname.replace("/api/research", "");
    const send = (json, status = 200) => route.fulfill({ status, json });
    if (path === "/auth/login")
      return send({
        token: "fixture",
        user: { id: 1, username: "fixture", role: "teacher" },
      });
    if (path === "/models") return send({});
    if (path === "/projects")
      return send([{ id: "study", title: "取数检验" }, { id: "other", title: "新项目" }]);
    if (path === "/projects/study/artifacts") return send(artifacts);
    if (path.endsWith("/datasets")) {
      const gate = deferred();
      uploads.push(gate);
      const { receipt, status } = await gate.promise;
      return send(receipt, status);
    }
    if (path.endsWith("/charts")) {
      submissions.push({ path, body: req.postDataJSON() });
      if (firstSubmission && submissions.length === 1) {
        await firstSubmission.promise;
        return send({ message: "本次绘图提交失败" }, 422);
      }
      return send({ id: "chart-task", status: "QUEUED" }, 202);
    }
    return send([]);
  });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("fixture");
  await page.getByPlaceholder("请输入密码").fill("fixture");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page.locator(".breadcrumb")).toContainText("取数检验");
  await plots(page).click();
  return {
    submissions,
    wait: (n) => expect.poll(() => uploads.length).toBe(n),
    async finish(index, receipt, status = 200) {
      const complete = page.waitForResponse((r) => r.url().endsWith("/datasets"));
      uploads[index].resolve({ receipt, status });
      await (await complete).finished();
      // Wait past the next Vue render before testing a negative assertion.
      await page.evaluate(() => new Promise((resolve) =>
        requestAnimationFrame(() => requestAnimationFrame(() => resolve(true))),
      ));
    },
  };
}

const a = { filename: "first.csv", fileRef: "source-a" };
const b = { filename: "second.csv", fileRef: "source-b" };

for (const failed of [false, true]) {
  test("D02 newer file survives a late " + (failed ? "failure" : "success"), async ({ page }) => {
    const mock = await open(page);
    await upload(page, a.filename, "oldX,oldY\n1,2\n");
    await mock.wait(1);
    await upload(page, b.filename);
    await mock.wait(2);
    await mock.finish(1, b);
    await expect(submit(page)).toBeEnabled();
    await mock.finish(0, failed ? { message: "已过期的错误" } : a, failed ? 422 : 200);
    await expect(page.locator(".dataset-upload")).toContainText(b.filename);
    await expect(page.getByText("已过期的错误")).toHaveCount(0);
    await submit(page).click();
    await expect.poll(() => mock.submissions.length).toBe(1);
    expect(mock.submissions[0]).toMatchObject({
      path: "/projects/study/charts",
      body: { csvFileRef: b.fileRef, spec: { x: "bsize", y: ["NLL"] } },
    });
  });
}

test("D02 replacement in progress, rejected, invalid or incomplete never submits the previous file", async ({ page }) => {
  const mock = await open(page);
  await upload(page, a.filename);
  await mock.wait(1);
  await mock.finish(0, a);
  await expect(submit(page)).toBeEnabled();
  await upload(page, b.filename);
  await mock.wait(2);
  await expect(submit(page)).toBeDisabled();
  await expect(page.locator(".dataset-upload")).not.toContainText(a.filename);
  await mock.finish(1, { message: "文件未接收" }, 422);
  await expect(page.getByText("文件未接收")).toBeVisible();
  await expect(submit(page)).toBeDisabled();
  await upload(page, b.filename);
  await mock.wait(3);
  await mock.finish(2, { filename: b.filename });
  await expect(page.getByText(/缺少文件标识/)).toBeVisible();
  await expect(submit(page)).toBeDisabled();
  await upload(page, a.filename);
  await mock.wait(4);
  await mock.finish(3, a);
  await expect(submit(page)).toBeEnabled();
  await upload(page, b.filename, "x,x\n1,2\n");
  await expect(page.getByText(/CSV包含重复列名/)).toBeVisible();
  await expect(submit(page)).toBeDisabled();
  await mock.wait(4);
  expect(mock.submissions).toHaveLength(0);
});

test("D02 double activation submits once and a rejected chart can be retried", async ({ page }) => {
  const gate = deferred();
  const mock = await open(page, [], gate);
  await upload(page, a.filename);
  await mock.wait(1);
  await mock.finish(0, a);
  await expect(submit(page)).toBeEnabled();
  // Two events in the same turn also exercise the handler before Vue repaints.
  await submit(page).evaluate((button) => {
    button.click();
    button.click();
  });
  await expect.poll(() => mock.submissions.length).toBe(1);
  await expect(submit(page)).toBeDisabled();
  const choose = page.locator(".dataset-upload button");
  await expect(choose).toBeDisabled();
  gate.resolve();
  await expect(page.getByText("本次绘图提交失败")).toBeVisible();
  await expect(choose).toBeEnabled();
  await submit(page).click();
  await expect.poll(() => mock.submissions.length).toBe(2);
  expect(mock.submissions[1]).toEqual(mock.submissions[0]);
});

test("switching projects cancels a pending dataset selection", async ({ page }) => {
  const mock = await open(page);
  await upload(page, a.filename);
  await mock.wait(1);
  await page.locator(".project-switcher .el-select").click();
  await page.getByRole("option", { name: "新项目", exact: true }).click();
  await expect(page.locator(".breadcrumb")).toContainText("新项目");
  await plots(page).click();
  await expect(submit(page)).toBeDisabled();
  await upload(page, b.filename);
  await mock.wait(2);
  await mock.finish(0, a);
  await expect(submit(page)).toBeDisabled();
  await expect(page.locator(".dataset-upload")).not.toContainText(a.filename);
  await mock.finish(1, b);
  await submit(page).click();
  await expect.poll(() => mock.submissions.length).toBe(1);
  expect(mock.submissions[0]).toMatchObject({
    path: "/projects/other/charts",
    body: { csvFileRef: b.fileRef },
  });
});

test("D02 chart captions and downloaded Markdown retain the review warning, including historical charts", async ({ page }) => {
  const note = "第 6 页表 4 的八层模型配置仍需逐行核实。";
  await open(page, [
    { id: "csv", type: "chart", title: "错行样本", content: "末点 2.90",
      verificationStatus: "REVIEW_REQUIRED", verificationNote: note },
    { id: "nested", type: "chart", title: "原表样本", content: "末点 2.99",
      data: { verificationStatus: "REVIEW_REQUIRED", verificationNote: note } },
    { id: "past", type: "CHART", title: "历史图表", content: "末点 2.99" },
    { id: "other", type: "ARCHITECTURE", title: "结构图", content: "结构说明" },
  ]);
  const notice = page.locator(".chart-review");
  for (const [name, message, value] of [
    ["错行样本", note, "末点 2.90"],
    ["原表样本", note, "末点 2.99"],
    ["历史图表", "请人工核实", "末点 2.99"],
  ]) {
    await page.locator(".artifact-list button").filter({ hasText: name }).click();
    await expect(notice).toContainText("图注待核");
    await expect(notice).toContainText(message);
    const downloaded = page.waitForEvent("download");
    await page.getByRole("button", { name: "导出 Markdown", exact: true }).click();
    const text = await readFile(await (await downloaded).path(), "utf8");
    expect(text).toContain("图注待核");
    expect(text).toContain(message);
    expect(text).toContain(value);
  }
  await page.locator(".artifact-list button").filter({ hasText: "结构图" }).click();
  await expect(page.locator(".artifact-view h2")).toHaveText("结构图");
  await expect(notice).toHaveCount(0);
});


test("P11 changing kind rechecks gaps and prevents invalid radar submission", async ({page}) => {
  const mock=await open(page);
  await upload(page,a.filename,"x,y\n1,5\n2,\n3,7\n");
  await mock.wait(1);await mock.finish(0,a);
  const preview=page.getByTestId("chart-data-preview");
  const series=page.getByTestId("chart-series-preview");
  await expect(preview).toContainText("折线在缺失处断开");
  await expect(series.locator("circle")).toHaveCount(2);
  await expect(series.locator("line")).toHaveCount(0);
  async function kind(label){
    await page.locator(".plot-fields .el-select").first().click();
    await page.getByRole("option",{name:label,exact:true}).click();
  }
  await kind("柱状图");
  await expect(preview).toContainText("柱状图跳过缺失值");
  await expect(series.locator("rect")).toHaveCount(2);
  await kind("三维雷达图");
  await expect(submit(page)).toBeDisabled();
  await expect(preview).toContainText("第 3 行");
  await kind("表格");
  await expect(preview).toContainText("表格标出缺失值");
  await expect(submit(page)).toBeEnabled();
  expect(mock.submissions).toHaveLength(0);
});

test("P11 standalone method diagram preserves input across a rejected generation", async ({page})=>{
  await open(page);
  let attempts=0;
  const text="输入数据，编码，再输出预测。";
  await page.route("**/analysis/architecture",async route=>{
    expect(route.request().postDataJSON().idea).toBe(text);
    attempts++;
    if(attempts===1)return route.fulfill({status:422,json:{message:"方法图未通过格式校验，请重试。"}});
    return route.fulfill({json:{id:"arch-task",status:"SUCCEEDED",result:{
      id:"test-diagram",revision:1,type:"architecture",title:"架构图草稿",
      content:"flowchart LR\nA[Input] --> B[Encoder] --> C[Result]",data:{language:"mermaid"}
    }}});
  });
  const input=page.getByPlaceholder("描述模块、数据流和模块之间的关系。");
  const generate=page.getByRole("button",{name:"生成架构图"});
  await input.fill("🌐".repeat(6001));
  await expect(generate).toBeDisabled();
  await input.fill(text);await generate.click();
  await expect(page.getByText("方法图未通过格式校验，请重试。")).toBeVisible();
  await expect(input).toHaveValue(text);
  await generate.click();
  await expect(page.locator(".architecture-preview svg")).toBeVisible({timeout:16000});
  const diagram=page.locator(".architecture-preview svg");
  for (const label of ["Input","Encoder","Result"]) {
    await expect(diagram.getByText(label,{exact:true})).toBeVisible({timeout:3000});
  }
  expect(attempts).toBe(2);
});
