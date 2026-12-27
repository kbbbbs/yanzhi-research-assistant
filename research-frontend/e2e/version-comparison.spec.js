import { test, expect } from "@playwright/test";

const button = (root, name) => root.getByRole("button", { name, exact: true });
const edition = (id, version, parseRevision, date, page, text, extras) => ({
  id,
  projectId: "library",
  revision: 6,
  parseRevision,
  sourceVersion: version,
  title: "研究记录 " + version,
  status: "READY",
  pageCount: 5,
  documentVersion: 1,
  fileRef: id + ".txt",
  filename: id + ".txt",
  metadata: { arxivStamp: { version, date } },
  blocks: [{ id: "block-" + id, page, type: "paragraph", text }],
  ...extras,
});

test("P05 version comparison opens both exact editions and returns to the selected difference without a merge", async ({
  page,
}) => {
  const incoming = edition(
    "incoming",
    "v1",
    2,
    "2017-06-12",
    2,
    "同一条件。结果为 2.99。",
    {
      workId: "incoming",
      duplicateCandidates: [{ paperId: "older" }],
    },
  );
  const old = edition(
    "older",
    "v2",
    1,
    "2017-06-13",
    3,
    "同一条件。结果为 2.91。",
    {
      workId: "work",
      preferred: false,
    },
  );
  const selected = edition(
    "preferred",
    "v7",
    4,
    "2023-08-02",
    5,
    "同一条件。结果为 2.90。",
    {
      workId: "work",
      preferred: true,
    },
  );
  const list = [incoming, old, selected];
  const visits = [],
    merges = [];
  await page.route("**/api/research/**", (route) => {
    const url = new URL(route.request().url()),
      path = url.pathname;
    const ok = (json) => route.fulfill({ json });
    if (path.endsWith("/auth/login"))
      return ok({ token: "test", user: { id: 1, username: "reader" } });
    if (path.endsWith("/projects"))
      return ok([{ id: "library", title: "版本核验" }]);
    if (path.endsWith("/models")) return ok({});
    if (path.endsWith("/papers")) return ok(list.map(({ blocks, ...p }) => p));
    if (path.endsWith("/duplicate")) merges.push(path);
    for (const doc of list) {
      if (path.endsWith("/papers/" + doc.id)) return ok(doc);
      if (path.endsWith("/papers/" + doc.id + "/structure")) {
        visits.push([doc.id, url.searchParams.get("parseRevision")]);
        return ok(doc);
      }
    }
    return ok([]);
  });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("reader");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await button(page, "登录").click();
  const library = page
    .getByRole("button", { name: /^(论文库|文献中心)$/ })
    .first();
  await expect(page.locator(".breadcrumb")).toContainText("版本核验");
  if (
    !(await page.locator('[data-version-id="incoming"]').isVisible()) &&
    (await library.isVisible())
  )
    await library.click();
  await button(
    page.locator('[data-version-id="incoming"]'),
    "处理版本",
  ).click();
  const panel = page.getByTestId("version-comparison");
  const chooser = page.getByLabel("选择另一篇文献");
  await expect(chooser).toHaveValue("");
  await expect(panel).toContainText("2017-06-12");
  await expect(panel).toContainText("2023-08-02");
  await expect(panel).toContainText("第 5 页");
  await expect(panel).toContainText("结果为 2.90。");
  await expect(button(panel, "查看首选版原件")).toBeVisible();
  await expect(button(page, "保留现有首选版本")).toBeDisabled();
  await chooser.selectOption("older");
  await expect(panel).toContainText("第 3 页");
  await expect(panel).toContainText("结果为 2.91。");
  for (const [side, text] of [
    ["current", "结果为 2.99。"],
    ["other", "结果为 2.91。"],
  ]) {
    await page.getByTestId("version-hit-" + side + "-0").click();
    await expect(page.locator(".source-paragraph").first()).toContainText(text);
    await button(page, "返回版本比较").click();
    await expect(chooser).toHaveValue("older");
    await expect(page.getByTestId("version-diff-row-0")).toContainText(
      "上次查看",
    );
  }
  expect(visits).toEqual([
    ["incoming", "2"],
    ["older", "1"],
  ]);
  expect(merges).toEqual([]);
});
