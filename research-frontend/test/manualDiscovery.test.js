import test from "node:test";
import assert from "node:assert/strict";
import { discoveryState, discoveryLink, pendingAdditions, importLabel } from "../src/manualDiscovery.js";

test("imported and reused partial PDFs stay visibly incomplete", () => {
  for (const acquisition of ["IMPORTED", "ALREADY_IN_LIBRARY"]) {
    const label = importLabel({result: {status: "PARTIAL", acquisition}});
    assert.match(label, /部分解析/);
    assert.match(label, acquisition === "IMPORTED" ? /已入库/ : /复用/);
  }
});

test("explicit empty, previous recommendations, failure and loading remain distinct", () => {
  assert.equal(discoveryState(false, false, [], []), "initial");
  assert.equal(discoveryState(true, true, [], []), "loading");
  assert.equal(discoveryState(true, false, [], []), "empty");
  assert.equal(discoveryState(true, false, [], ["服务超时"]), "failed");
  assert.equal(discoveryState(true, false, [{}], []), "results");
});
test("only public HTTPS links and usable new versions can be added manually", () => {
  for (const value of ["javascript:alert(1)", "http://example.com", "https://user@example.org", "https://127.0.0.1/x"])
    assert.equal(discoveryLink(value), "");
  assert.equal(discoveryLink("https://arxiv.org/abs/1"), "https://arxiv.org/abs/1");
  const base = ["A"];
  const papers = ["A", "B", "C", "D"].map(id => ({ id, status:id==="C"?"UPLOADED":"READY", archived:id==="D" }));
  assert.deepEqual(pendingAdditions(base, ["A", "B", "B", "C", "D", "E"], papers), ["B"]);
  assert.deepEqual(base, ["A"]);
});
