import test from "node:test";
import assert from "node:assert/strict";
import { statusCards } from "../src/serviceStatus.js";

const checkedAt = "2026-02-01T08:03:10Z";
const observedAt = "2026-02-01T08:02:50Z";
const configured = { status: "CONFIGURED_UNVERIFIED", checkedAt };

test("all services have distinct fallback paths even on an older backend", () => {
  const cards = statusCards({ generation: configured, ocr: { status: "MODEL_NOT_CONFIGURED" } });
  assert.deepEqual(cards.map(card => card.role), ["generation", "planning", "embedding", "ocr", "chart"]);
  assert.equal(cards[0].state, "已配置，待验证");
  assert.equal(cards[3].state, "未配置");
  assert.equal(cards[4].state, "状态待更新");
  assert.equal(new Set(cards.map(card => card.fallback)).size, 5);
  assert.ok(cards.every(card => card.fallback));
  assert.equal(cards[0].checkedAt, checkedAt);
  assert.equal(cards[3].checkedAt, null);
});

test("untrusted endpoints, raw errors and malformed timestamps never become UI content", () => {
  const raw = "internal-only-marker";
  const cards = statusCards({
    generation: { ...configured, model: raw, fallback: raw, checkedAt: raw, availability: raw, error: raw },
    ocr: { status: "MODEL_DISABLED", observedAt, availability: "RECENT_SUCCESS" },
    chart: { status: raw, observedAt: raw, availability: "RECENT_FAILURE" },
  });
  assert.ok(!JSON.stringify(cards).includes(raw));
  assert.equal(cards[0].checkedAt, null);
  assert.equal(cards[3].state, "已停用");
  assert.equal(cards[4].state, "状态待更新");
});

test("observations require a time and a configured role, and stale service state is explicit", () => {
  const cards = statusCards({
    generation: { ...configured, availability: "RECENT_SUCCESS", observedAt },
    planning: { ...configured, availability: "RECENT_SUCCESS" },
    embedding: { ...configured, availability: "RECENT_FAILURE", observedAt },
    ocr: { ...configured, availability: "STALE", observedAt },
    chart: { status: "CHART_MISSING", checkedAt },
  });
  assert.equal(cards[0].state, "最近调用成功");
  assert.equal(cards[0].observedAt, observedAt);
  assert.equal(cards[1].state, "已配置，待验证");
  assert.equal(cards[2].state, "最近调用失败");
  assert.equal(cards[3].state, "记录已过期");
  assert.equal(cards[4].state, "本地绘图环境缺失");
  assert.ok(cards.every(card => card.checkedAt === checkedAt));
});

test("unavailable vector and OCR services name local alternatives", () => {
  const cards = statusCards({ embedding: { status: "MODEL_DISABLED" }, ocr: { status: "MODEL_NOT_CONFIGURED" } });
  assert.match(cards[2].fallback, /关键词/);
  assert.match(cards[3].fallback, /原页/);
  assert.match(cards[4].fallback, /CSV/);
  assert.equal(cards[2].success, false);
});

test("a failure in an unrelated service or a future timestamp does not mark the local chart available", () => {
  const cards = statusCards({
    chart: { checkedAt, observedAt: "2030-03-01T07:00:00Z", status: "CHART_UNVERIFIED", availability: "RECENT_SUCCESS" },
    generation: { checkedAt, observedAt, status: "CONFIGURED_UNVERIFIED", availability: "RECENT_FAILURE" },
  });
  assert.equal(cards[4].observedAt, null);
  assert.equal(cards[4].state, "本地已安装，待验证");
  assert.equal(cards[0].state, "最近调用失败");
});
