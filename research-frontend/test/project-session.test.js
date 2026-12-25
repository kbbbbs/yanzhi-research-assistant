import test from "node:test";
import assert from "node:assert/strict";
import * as state from "../src/state.js";

const storage = new Map();
globalThis.sessionStorage = {
  getItem: (key) => storage.get(key),
  setItem: (key, value) => storage.set(key, value),
  removeItem: (key) => storage.delete(key),
};
globalThis.window = new EventTarget();
const api = await import("../src/api.js");
let expired = 0;
window.addEventListener("research-unauthorized", () => ++expired);

test("project names count Unicode code points after trimming; duplicates need confirmation", () => {
  const title = "𠮷".repeat(200);
  assert.deepEqual(state.projectName(" " + title + " ", [{ title }]), {
    title,
    valid: true,
    duplicate: true,
  });
  assert.equal(state.projectName(title + "a", []).valid, false);
  assert.equal(state.projectName(" \t ", []).valid, false);
});

test("a failed login does not broadcast an expired session", async () => {
  api.setToken("");
  const before = expired;
  globalThis.fetch = async () => new Response("", { status: 401 });
  await assert.rejects(api.request("/auth/login", { method: "POST" }), {
    status: 401,
  });
  assert.equal(expired, before);
});

test("download 401 and login expiry invalidate writes without replay", async () => {
  api.setToken("mock-session");
  const before = expired;
  let calls = 0;
  globalThis.fetch = async () => {
    ++calls;
    return new Response("", { status: 401 });
  };
  await assert.rejects(api.authorizedBlob("/projects/A/files/doc"), {
    status: 401,
  });
  await assert.rejects(api.request("/projects/A/runs", { method: "POST" }));
  assert.equal(expired, before + 1);
  assert.equal(calls, 1);
  assert.equal(api.getToken(), "");
});

test("late unauthorized response from an earlier session cannot expire even a reissued equal token", async () => {
  api.setToken("mock-reissued");
  const before = expired;
  const deferred = Promise.withResolvers();
  globalThis.fetch = () => deferred.promise;
  const pending = api.request("/projects");
  api.setToken("mock-reissued");
  deferred.resolve(new Response("", { status: 401 }));
  await assert.rejects(pending, { code: "STALE_CONTEXT" });
  assert.equal(expired, before);
  assert.equal(api.getToken(), "mock-reissued");
});

test("late JSON and file payloads cannot escape a project change", async () => {
  api.setToken("mock-session");
  const deferred = Promise.withResolvers();
  globalThis.fetch = () =>
    deferred.promise.then(() => new Response("old project"));
  const first = api.request("/projects/A/papers");
  const second = api.authorizedBlob("/projects/A/files/doc");
  api.invalidateRequests();
  deferred.resolve();
  await assert.rejects(first, { code: "STALE_CONTEXT" });
  await assert.rejects(second, { code: "STALE_CONTEXT" });
  assert.equal(api.getToken(), "mock-session");
});
