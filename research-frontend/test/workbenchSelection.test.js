import test from "node:test";
import assert from "node:assert/strict";
import { ref } from "vue";
import { useWorkbenchSelection } from "../src/workbenchSelection.js";

function fixture() {
  const project = ref("A"), tab = ref("workbench"), selected = ref(["v1"]);
  const papers = ref(Array.from({ length: 101 }, (_, index) => ({
    id: "v" + (index + 1), status: index ? "READY" : "PARTIAL",
    projectId: "A", parseRevision: 1, indexVersion: "i1", sha256: "b".repeat(64),
  })));
  return { project, tab, selected, papers, ...useWorkbenchSelection(tab, project, papers, selected) };
}

test("the workbench selection is isolated until confirmed, and cancel leaves the original intact", () => {
  const x = fixture();
  x.pickPapers("COMPARE");
  assert.equal(x.tab.value, "library");
  assert.deepEqual(x.libraryIds.value, ["v1"]);
  x.libraryIds.value = ["v3", "v2"];
  assert.deepEqual(x.selected.value, ["v1"]);
  x.finishPicking(false);
  assert.equal(x.tab.value, "workbench");
  assert.deepEqual(x.selected.value, ["v1"]);
  x.pickPapers("COMPARE");
  x.libraryIds.value = ["v1", "v2"];
  x.finishPicking(true);
  assert.deepEqual(x.selected.value, ["v1", "v2"]);
  assert.equal(x.tab.value, "workbench");
});

test("goals enforce their own limits, and invalid confirmation keeps editing", () => {
  for (const [goal, min, max] of [["COMPARE", 2, 30], ["VERIFY", 1, 100], ["REVIEW", 1, 100]]) {
    const x = fixture();
    x.pickPapers(goal);
    for (const count of [min - 1, min, max, max + 1]) {
      x.libraryIds.value = x.papers.value.slice(0, count).map(p => p.id);
      const valid = count >= min && count <= max;
      assert.equal(!x.pickError.value, valid);
      if (!valid) {
        x.finishPicking(true);
        assert.equal(x.tab.value, "library");
        assert.deepEqual(x.selected.value, ["v1"]);
      }
    }
  }
});

test("revalidate the current project, archive and parsing status before confirming", () => {
  for (const change of [{ projectId: "B" }, { archived: true }, { status: "FAILED" }, { parseRevision: 0 }]) {
    const x = fixture();
    x.pickPapers("VERIFY");
    x.libraryIds.value = ["v2"];
    assert.equal(x.pickError.value, "");
    Object.assign(x.papers.value[1], change);
    x.finishPicking(true);
    assert.ok(x.pickError.value);
    assert.deepEqual(x.selected.value, ["v1"]);
  }
});

test("leaving or changing projects discards provisional picks without changing ordinary library selection", () => {
  const x = fixture();
  x.pickPapers("REVIEW");
  x.libraryIds.value = ["v2"];
  x.tab.value = "workbench";
  assert.deepEqual(x.selected.value, ["v1"]);
  x.tab.value = "library";
  assert.equal(x.pickGoal.value, "");
  x.libraryIds.value = ["v3"];
  assert.deepEqual(x.selected.value, ["v3"]);
  x.tab.value = "workbench";
  x.pickPapers("VERIFY");
  x.libraryIds.value = ["v4"];
  x.project.value = "B";
  x.finishPicking(true);
  assert.equal(x.pickGoal.value, "");
  assert.deepEqual(x.selected.value, ["v3"]);
});
