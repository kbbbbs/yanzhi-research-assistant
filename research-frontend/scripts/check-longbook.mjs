import fs from "node:fs/promises";
import path from "node:path";
import { chromium } from "playwright";

const api = "http://127.0.0.1:8091/api/research";
const login = await fetch(`${api}/auth/login`, {
  method: "POST",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({
    username: "teacher",
    password: process.env.RESEARCH_TEST_PASSWORD,
  }),
});
if (!login.ok) throw new Error(`Backend login HTTP ${login.status}`);
const identity = await login.json();
const get = async (endpoint) => {
  const response = await fetch(`${api}${endpoint}`, {
    headers: { Authorization: `Bearer ${identity.token}` },
  });
  if (!response.ok) throw new Error(`Backend HTTP ${response.status}`);
  return response.json();
};
const projects = await get("/projects");
const project = projects.find((item) => item.title.includes("10040"));
const papers = await get(`/projects/${project.id}/papers`);
const index = papers.findIndex((item) => item.pageCount === 541);
if (index < 0) throw new Error("Imported 541-page book is unavailable");
const browser = await chromium.launch({ channel: "chrome", headless: true });
const context = await browser.newContext({
  viewport: { width: 1920, height: 1080 },
});
await context.addInitScript(
  ({ token, user, projectId }) => {
    sessionStorage.setItem("research-token", token);
    sessionStorage.setItem("research-user", JSON.stringify(user));
    sessionStorage.setItem("research-project", projectId);
  },
  { token: identity.token, user: identity.user, projectId: project.id },
);
const page = await context.newPage();
const result = {
  checkedAt: new Date().toISOString(),
  page: 500,
  project: project.title,
  crashed: false,
  errors: [],
};
page.on("pageerror", (error) => result.errors.push(error.message));
page.on("crash", () => (result.crashed = true));
try {
  await page.goto("http://127.0.0.1:24681", { waitUntil: "domcontentloaded" });
  await page
    .locator(".paper-row")
    .nth(index)
    .getByRole("button", { name: "阅读", exact: true })
    .click({ timeout: 15000 });
  await page.locator(".textLayer span").first().waitFor({ timeout: 15000 });
  const input = page.locator(".pager input");
  await input.fill("500");
  await input.press("Enter");
  await input.blur();
  await page.waitForTimeout(3500);
  result.inputValue = await input.inputValue();
  result.currentPageBlocks = await page
    .locator(".block-location")
    .first()
    .textContent();
  await page.screenshot({
    path: path.resolve("../.codex_tmp/research-demo/book-500-verification.png"),
    timeout: 5000,
  });
  result.outlineButtons = await page.locator(".reader-outline button").count();
  await page.locator(".main-nav button").nth(4).click({ timeout: 8000 });
  await page
    .getByRole("heading", { name: "引用与前沿分析", exact: true })
    .waitFor({ timeout: 8000 });
  result.success =
    result.inputValue === "500" && result.currentPageBlocks.includes("500");
  result.navigationResponsive = true;
} catch (error) {
  result.success = false;
  result.error = error.message;
  try {
    await page.screenshot({
      path: path.resolve("../.codex_tmp/research-demo/book-500-failure.png"),
      timeout: 3000,
    });
  } catch {}
} finally {
  await fs.writeFile(
    path.resolve(
      "../docs/competition/development/agent-records/2026-11-17-10040-implementation/frontend/book-500-ui.json",
    ),
    JSON.stringify(result, null, 2),
  );
  await browser.close();
}
console.log(JSON.stringify(result));

process.exitCode = result.success ? 0 : 1;
