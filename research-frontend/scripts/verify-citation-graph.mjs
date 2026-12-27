import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import fs from "node:fs/promises";
import { chromium } from "playwright";

const api = "http://127.0.0.1:8091/api/research";
const output =
  "../docs/competition/development/agent-records/2026-11-17-10040-implementation/frontend";
const login = await fetch(`${api}/auth/login`, {
  method: "POST",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({
    username: "teacher",
    password: process.env.RESEARCH_TEST_PASSWORD,
  }),
});
assert.ok(login.ok, "Local teacher test login must succeed");
const identity = await login.json();
async function authorized(path) {
  const response = await fetch(api + path, {
    headers: { Authorization: `Bearer ${identity.token}` },
  });
  assert.ok(response.ok, "Actual research API must return success");
  return response.json();
}
const projects = await authorized("/projects");
const project = projects.find(
  (item) => item.title === "10040补充公开来源20篇引用网络与连续流程核验",
);
assert.ok(project, "Actual public 20-paper project must exist");
const artifacts = await authorized(`/projects/${project.id}/artifacts`);
const graphData = (artifact) =>
  artifact.data?.nodes ? artifact.data : artifact.data?.graph;
const artifact = artifacts.find(
  (item) =>
    graphData(item)?.nodes.length === 20 &&
    graphData(item)?.edges.length === 61,
);
assert.ok(artifact, "Existing actual 20-node 61-edge graph must exist");
const original = graphData(artifact);
const hash = (value) =>
  createHash("sha256").update(JSON.stringify(value)).digest("hex");
const analysis = artifacts.filter((item) =>
  ["GRAPH", "REVIEW", "FUTURE", "FUTURE_WORK"].includes(
    String(item.type).toUpperCase(),
  ),
);
const browser = await chromium.launch({ channel: "chrome", headless: true });
const context = await browser.newContext({
  viewport: { width: 1600, height: 1100 },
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
const errors = [];
page.on("pageerror", (error) => errors.push(error.message));
const report = {
  timestamp: new Date().toISOString(),
  source: "actual existing public 20-paper project, no response mocks",
  projectId: project.id,
  artifactId: artifact.id,
  sourceGraphSha256: hash(original),
  browserErrors: errors,
};
try {
  await page.goto("http://127.0.0.1:24681", { waitUntil: "domcontentloaded" });
  await page
    .locator(".main-nav button")
    .filter({ hasText: "引用与前沿" })
    .click();
  await page
    .locator(".artifact-list button")
    .nth(analysis.findIndex((item) => item.id === artifact.id))
    .click();
  await page.locator(".citation-graph canvas").first().waitFor();
  const actual = await page.locator(".citation-graph").evaluate((element) => {
    const graph = element._cyreg.cy;
    return {
      nodes: graph
        .nodes()
        .map((node) => ({
          data: node.data(),
          box: node.renderedBoundingBox({ includeLabels: true }),
        })),
      edges: graph
        .edges()
        .map((edge) => ({
          source: edge.data("source"),
          target: edge.data("target"),
          evidence: edge.data("evidence"),
        })),
      zoom: graph.zoom(),
    };
  });
  assert.deepEqual(
    actual.nodes.map((node) => [node.data.id, node.data.rank, node.data.label]),
    original.nodes.map((node) => [String(node.id), node.rank, node.label]),
  );
  assert.deepEqual(
    actual.edges,
    original.edges.map((edge) => ({
      source: String(edge.source),
      target: String(edge.target),
      evidence: edge.evidence,
    })),
  );
  let overlaps = 0;
  for (const [index, node] of actual.nodes.entries()) {
    assert.equal(
      node.data.fullTitle,
      String(
        original.nodes[index].label ||
          original.nodes[index].title ||
          original.nodes[index].id,
      ),
    );
    const lines = node.data.displayLabel.split("\n");
    assert.ok(
      lines.length <= 3 && lines.every((line) => Array.from(line).length <= 22),
    );
    for (const other of actual.nodes.slice(index + 1)) {
      const a = node.box,
        b = other.box;
      if (a.x1 < b.x2 && a.x2 > b.x1 && a.y1 < b.y2 && a.y2 > b.y1) overlaps++;
    }
  }
  assert.equal(overlaps, 0, "Rendered node and label boxes must not intersect");
  report.nodes = actual.nodes.length;
  report.edges = actual.edges.length;
  report.labelBoxOverlaps = overlaps;
  report.exactRanksAndRelationshipsPreserved = true;
  await page.locator(".graph-toolbar").scrollIntoViewIfNeeded();
  await page.mouse.move(220, 120);
  await page.screenshot({
    path: `${output}/graph-live-workspace.png`,
    fullPage: true,
  });
  await page
    .locator(".graph-stage")
    .screenshot({ path: `${output}/graph-live-readable.png` });
  const index = original.nodes.findIndex(
    (node) => String(node.label || node.title).length > 65,
  );
  const selectedIndex = Math.max(0, index);
  const position = await page
    .locator(".citation-graph")
    .evaluate(
      (element, selectedIndex) =>
        element._cyreg.cy.nodes()[selectedIndex].renderedPosition(),
      selectedIndex,
    );
  const canvas = await page.locator(".citation-graph").boundingBox();
  await page.mouse.move(canvas.x + position.x, canvas.y + position.y);
  await page.locator(".graph-tooltip").waitFor();
  assert.equal(
    await page.locator(".graph-tooltip").textContent(),
    actual.nodes[selectedIndex].data.fullTitle,
  );
  report.fullTitleHoverVerified = true;
  await page.mouse.click(canvas.x + position.x, canvas.y + position.y);
  await page.locator(".graph-node-title").waitFor();
  assert.equal(
    await page.locator(".graph-node-title").textContent(),
    actual.nodes[selectedIndex].data.fullTitle,
  );
  report.fullTitleDetailsVerified = true;
  await page.mouse.move(220, 120);
  await page.screenshot({
    path: `${output}/graph-live-selected.png`,
    fullPage: true,
  });
  await page.getByRole("button", { name: "显示全部关系", exact: true }).click();
  const zoomBefore = await page
    .locator(".citation-graph")
    .evaluate((element) => element._cyreg.cy.zoom());
  await page.getByRole("button", { name: "放大引用图", exact: true }).click();
  const zoomAfter = await page
    .locator(".citation-graph")
    .evaluate((element) => element._cyreg.cy.zoom());
  assert.ok(zoomAfter > zoomBefore);
  await page.getByRole("button", { name: "适应画布", exact: true }).click();
  report.zoomAndResetVerified = true;
  const after = (await authorized(`/projects/${project.id}/artifacts`)).find(
    (item) => item.id === artifact.id,
  );
  assert.equal(hash(graphData(after)), hash(original));
  report.sourceGraphUnchanged = true;
  assert.deepEqual(errors, []);
  report.passed = true;
} catch (error) {
  report.passed = false;
  report.failure = error.message;
  await page
    .screenshot({ path: `${output}/graph-live-failure.png`, fullPage: true })
    .catch(() => {});
  process.exitCode = 1;
} finally {
  await fs.writeFile(
    `${output}/graph-live-verification.json`,
    JSON.stringify(report, null, 2),
  );
  console.log(JSON.stringify(report));
  await browser.close();
}
