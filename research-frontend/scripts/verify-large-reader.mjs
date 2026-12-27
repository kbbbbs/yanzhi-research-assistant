import { chromium } from "playwright";
import fs from "node:fs/promises";

const api = "http://127.0.0.1:8091/api/research";
const response = await fetch(`${api}/auth/login`, {
  method: "POST",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({
    username: "teacher",
    password: process.env.RESEARCH_TEST_PASSWORD,
  }),
});
if (!response.ok) throw new Error("Local test login unavailable");
const identity = await response.json();
const authorized = async (path) =>
  (
    await fetch(api + path, {
      headers: { Authorization: `Bearer ${identity.token}` },
    })
  ).json();
const projects = await authorized("/projects");
const project = projects.find((item) => item.title.includes("10040"));
const papers = await authorized(`/projects/${project.id}/papers`);
const bookIndex = papers.findIndex((paper) => paper.pageCount === 541);
const browser = await chromium.launch({ channel: "chrome", headless: true });
const context = await browser.newContext({
  viewport: { width: 1440, height: 1000 },
});
await context.addInitScript(
  ({ token, user, project }) => {
    sessionStorage.setItem("research-token", token);
    sessionStorage.setItem("research-user", JSON.stringify(user));
    sessionStorage.setItem("research-project", project);
  },
  { token: identity.token, user: identity.user, project: project.id },
);
const page = await context.newPage();
const errors = [];
page.on("pageerror", (error) => errors.push(error.message));
const report = {
  input: "real author-release 541-page book",
  page: 500,
  browserErrors: errors,
};
const evidence =
  "../docs/competition/development/agent-records/2026-11-17-10040-implementation/live";
try {
  await page.goto("http://127.0.0.1:24681", { waitUntil: "domcontentloaded" });
  const row = page.locator(".paper-row").nth(bookIndex);
  await row
    .locator("button")
    .filter({ hasText: /^阅读$/ })
    .click({ timeout: 20000 });
  await page.locator(".textLayer span").first().waitFor({ timeout: 45000 });
  const input = page.locator(".pager input");
  await page.waitForFunction(
    () => document.querySelector(".pager input")?.disabled === false,
  );
  await input.fill("500");
  await input.press("Enter");
  await input.blur();
  await page
    .locator(".textLayer")
    .filter({ hasText: "Bibliography" })
    .waitFor({ timeout: 45000 });
  report.page500Rendered = true;
  await page.screenshot({ path: `${evidence}/book-500-idle.png` });
  const started = Date.now();
  await page
    .locator(".main-nav button")
    .filter({ hasText: "引用与前沿" })
    .click({ timeout: 15000 });
  await page
    .locator(".page-heading h1")
    .filter({ hasText: "引用与前沿" })
    .waitFor({ timeout: 15000 });
  report.navigationMilliseconds = Date.now() - started;
  report.navigationSucceeded = true;
} catch (error) {
  report.failure = error.message;
  await page
    .screenshot({ path: `${evidence}/book-reader-failure.png` })
    .catch(() => {});
} finally {
  await fs.writeFile(
    `${evidence}/large-reader-idle-check.json`,
    JSON.stringify(report, null, 2),
  );
  console.log(JSON.stringify(report));
  await browser.close();
}
