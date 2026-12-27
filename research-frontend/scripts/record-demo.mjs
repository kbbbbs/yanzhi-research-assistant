import fs from "node:fs/promises";
import path from "node:path";
import { chromium } from "playwright";

const root = path.resolve("..");
const output = path.join(root, ".codex_tmp/research-demo");
const segments = JSON.parse(
  await fs.readFile(
    path.join(root, "docs/competition/submission-10040/demo-narration.json"),
    "utf8",
  ),
);
const api = "http://127.0.0.1:8091/api/research";
const login = await fetch(`${api}/auth/login`, {
  method: "POST",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({
    username: process.env.RESEARCH_TEST_USER || "teacher",
    password: process.env.RESEARCH_TEST_PASSWORD,
  }),
});
if (!login.ok)
  throw new Error(`Local research login failed HTTP ${login.status}`);
const identity = await login.json();
async function data(endpoint) {
  const response = await fetch(`${api}${endpoint}`, {
    headers: { Authorization: `Bearer ${identity.token}` },
  });
  if (!response.ok)
    throw new Error(`Research data unavailable HTTP ${response.status}`);
  return response.json();
}
const projects = await data("/projects");
const primary = projects.find((project) => project.title.includes("10040"));
const figureProject = projects.find((project) =>
  project.title.startsWith("UI integration"),
);
if (!primary || !figureProject)
  throw new Error("Required real demonstration projects are unavailable");
const papers = await data(`/projects/${primary.id}/papers`);
const v7Index = papers.findIndex((paper) =>
  paper.filename?.includes("1706.03762v7"),
);
const bookIndex = papers.findIndex((paper) => paper.pageCount === 541);
if (v7Index < 0 || bookIndex < 0)
  throw new Error("Required imported original PDFs are unavailable");

await fs.mkdir(output, { recursive: true });
const browser = await chromium.launch({ channel: "chrome", headless: true });
const context = await browser.newContext({
  viewport: { width: 1920, height: 1080 },
  deviceScaleFactor: 1,
  recordVideo: { dir: output, size: { width: 1920, height: 1080 } },
});
await context.addInitScript(
  ({ token, user, projectId }) => {
    sessionStorage.setItem("research-token", token);
    sessionStorage.setItem("research-user", JSON.stringify(user));
    sessionStorage.setItem("research-project", projectId);
  },
  { token: identity.token, user: identity.user, projectId: primary.id },
);
const startIndex = Number(process.env.RECORD_START_INDEX || 0);
const endIndex = Number(process.env.RECORD_END_INDEX || 8);
const clipTag = process.env.RECORD_CLIP_TAG || "part2";
const recordingStart = Date.now();
const page = await context.newPage();
const notes = [];
page.on("pageerror", (error) =>
  notes.push({ type: "browser-error", message: error.message }),
);
await page.goto("http://127.0.0.1:24681", { waitUntil: "domcontentloaded" });
await page.getByRole("button", { name: "论文库", exact: true }).waitFor();

const pause = (milliseconds) => page.waitForTimeout(milliseconds);
const nav = async (name) => {
  await page.getByRole("button", { name, exact: true }).first().click();
  await page.evaluate(() => window.scrollTo({ top: 0 }));
  await pause(1000);
};
async function pageNumber(number) {
  const input = page.locator(".pager input");
  await input.fill(String(number));
  await input.press("Enter");
  await input.blur();
  await pause(1800);
}
async function switchProject(project) {
  await page.locator(".project-switcher .el-select").click();
  await page.getByRole("option", { name: project.title, exact: true }).click();
  await pause(2000);
}
async function stage(index, action) {
  const start = (Date.now() - recordingStart) / 1000;
  console.log(`RECORDING_SEGMENT ${index + 1} ${segments[index].title}`);
  try {
    await action();
  } catch (error) {
    notes.push({
      segment: index,
      title: segments[index].title,
      message: error.message,
    });
    throw error;
  }
  const elapsed = (Date.now() - recordingStart) / 1000 - start;
  const remaining = segments[index].duration - elapsed;
  if (remaining > 0) await pause(remaining * 1000);
  const end = (Date.now() - recordingStart) / 1000;
  segments[index].startSeconds = start;
  segments[index].endSeconds = end;
}

try {
  if (startIndex <= 0 && endIndex >= 0)
    await stage(0, async () => {
      await nav("论文库");
    });
  if (startIndex <= 1 && endIndex >= 1)
    await stage(1, async () => {
      const details = page.locator(".paper-warnings");
      for (let index = 0; index < Math.min(3, await details.count()); index++)
        await details.nth(index).locator("summary").click();
      await pause(15000);
      await page.locator(".paper-row").nth(bookIndex).scrollIntoViewIfNeeded();
    });
  if (startIndex <= 2 && endIndex >= 2)
    await stage(2, async () => {
      await nav("论文库");
      await page
        .locator(".paper-row")
        .nth(v7Index)
        .getByRole("button", { name: "阅读", exact: true })
        .click();
      await page.locator(".textLayer").waitFor();
      await pause(12000);
      await pageNumber(6);
      await pause(11000);
      await pageNumber(1);
    });
  if (startIndex <= 3 && endIndex >= 3)
    await stage(3, async () => {
      await nav("科研任务");
      const beta = page.locator(".task-card").filter({
        hasText: "What Adam optimizer beta_1 and beta_2 values are used?",
      });
      await beta.getByRole("button", { name: "查看结果", exact: true }).click();
      await pause(16000);
      await page.locator(".source-card").first().click();
      await pause(12000);
      await nav("科研任务");
      const refused = page.locator(".task-card").filter({ hasText: "2035" });
      await refused
        .getByRole("button", { name: "查看结果", exact: true })
        .click();
    });
  if (startIndex <= 4 && endIndex >= 4)
    await stage(4, async () => {
      await nav("论文库");
      await page
        .locator(".paper-row")
        .nth(bookIndex)
        .getByRole("button", { name: "阅读", exact: true })
        .click();
      await pause(7000);
      await pageNumber(270);
      await pause(12000);
      await pageNumber(500);
    });
  if (startIndex <= 5 && endIndex >= 5)
    await stage(5, async () => {
      await nav("引用与前沿");
      await page
        .locator(".artifact-list button")
        .filter({ hasText: "论文引用网络" })
        .first()
        .click();
      await page.locator(".citation-graph canvas").first().waitFor();
      await pause(17000);
      await page.locator(".markdown-content").scrollIntoViewIfNeeded();
    });
  if (startIndex <= 6 && endIndex >= 6)
    await stage(6, async () => {
      await nav("学术写作");
      await page
        .locator(".writing-prompt textarea")
        .fill(
          "围绕注意力机制的模型结构、训练设置与研究局限组织文献综述。仅使用所选文献中能够核验的证据。",
        );
      await pause(18000);
      await nav("科研任务");
      await page
        .getByRole("button", { name: "发起连续任务", exact: true })
        .click();
      await page
        .getByPlaceholder("说明希望理解的问题和需要的成果")
        .fill("比较选定论文的模型与训练设置，生成带出处的对比和综述草稿。");
      await page.getByText("根据研究目标自动规划步骤", { exact: true }).click();
      await pause(12000);
      await page
        .getByRole("dialog")
        .getByRole("button", { name: "取消", exact: true })
        .click();
    });
  if (startIndex <= 7 && endIndex >= 7)
    await stage(7, async () => {
      await switchProject(figureProject);
      await nav("科研绘图");
      await page.locator(".artifact-list button").first().click();
      await page.locator(".figure-preview img").waitFor();
      await page.locator(".figure-preview").scrollIntoViewIfNeeded();
      await pause(19000);
      await page.locator(".script-output summary").click();
      await page.locator(".script-output").scrollIntoViewIfNeeded();
      await pause(13000);
      const download = page.waitForEvent("download");
      await page
        .getByRole("button", { name: "下载绘图脚本", exact: true })
        .click();
      await (await download).saveAs(path.join(output, "downloaded-figure.py"));
    });
  if (startIndex <= 8 && endIndex >= 8)
    await stage(8, async () => {
      await switchProject(primary);
      await nav("科研任务");
      await page.getByRole("button", { name: "更新状态", exact: true }).click();
      await pause(22000);
      await page.locator(".task-card").first().scrollIntoViewIfNeeded();
    });
  await page.screenshot({ path: path.join(output, "last-frame.png") });
  const video = page.video();
  await page.close();
  await context.close();
  await video.saveAs(
    path.join(
      output,
      startIndex ? `actual-ui-${clipTag}.webm` : "actual-ui.webm",
    ),
  );
  const metadata = {
    recordingStartedAt: new Date(recordingStart).toISOString(),
    endedAt: new Date().toISOString(),
    width: 1920,
    height: 1080,
    primaryProject: primary.title,
    figureProject: figureProject.title,
    segments,
    notes,
    source:
      "Live local frontend and backend, no route mocks. Existing synthetic CSV marked as workflow example in narration.",
  };
  await fs.writeFile(
    path.join(
      output,
      startIndex ? `recording-${clipTag}.json` : "recording.json",
    ),
    JSON.stringify(metadata, null, 2),
  );
  console.log("RECORDING_COMPLETE");
} finally {
  await browser.close();
}
