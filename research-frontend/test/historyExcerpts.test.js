import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createSSRApp, h } from "vue";
import { parse, compileScript } from "vue/compiler-sfc";
import { renderToString } from "vue/server-renderer";

// Render the actual history component without a browser, network or persisted data.
const url = new URL("../src/HistoryLibrary.vue", import.meta.url);
const { descriptor } = parse(readFileSync(url, "utf8"));
const { content } = compileScript(descriptor, { id: "history", inlineTemplate: true });
const code = content.replace(/from "([^"]+)"/g, (_, path) =>
  'from "' + (path.startsWith(".") ? new URL(path, url) : import.meta.resolve(path)) + '"');
globalThis.sessionStorage = { getItem: () => null };
const { default: History } = await import("data:text/javascript;base64," + Buffer.from(code).toString("base64"));
delete globalThis.sessionStorage;

const entry = {
  title: "选中的研究", quote: "🌍原句", translation: "original", zoom: 1.5,
  anchor: { versionId: "v1", parseRev: 2, page: 10, blockId: "b", start: 1, end: 4 },
};
async function render(excerpts, papers = [{ id: "v1", parseRevision: 3 }]) {
  const opened = [], buttons = [];
  const app = createSSRApp(History, {
    userId: 1, projectId: "p", artifacts: [], tasks: [], drafts: [], papers, excerpts,
    onExcerpt: item => opened.push(item),
  });
  app.component("el-button", {
    setup(_, { attrs, slots }) {
      return () => {
        const children = slots.default();
        if (children.some(child => child.children?.trim?.() === "查看原文")) buttons.push(attrs);
        return h("button", attrs, children);
      };
    },
  });
  return { html: await renderToString(app), opened, buttons };
}

test("local excerpts remain visible without any server history and open the saved revision", async () => {
  const { html, buttons, opened } = await render([entry]);
  assert.match(html, /本机摘录/);
  assert.match(html, /🌍原句/);
  assert.match(html, /第 10 页/);
  assert.equal(buttons.length, 1);
  buttons[0].onClick();
  assert.deepEqual(opened, [entry]);
});

test("foreign versions or incomplete locations retain the quote but cannot open a replacement", async () => {
  for (const change of [{versionId:"v2"}, {parseRev:0}, {parseRev:4}, {blockId:""}, {end:5}]) {
    const { html, buttons } = await render([{ ...entry, anchor:{...entry.anchor,...change} }]);
    assert.match(html, /🌍原句/);
    assert.match(html, /原文位置不可用/);
    assert.equal(buttons.length, 0);
  }
});

test("projects without local excerpts do not show another project's content", async () => {
  const { html, buttons } = await render([]);
  assert.doesNotMatch(html, /本机摘录|🌍原句/);
  assert.equal(buttons.length, 0);
});
