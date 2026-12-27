import { computed, ref, watch } from "vue";
import { goalTypes } from "./planWorkbench.js";
import { actionLimit } from "./researchHandoff.js";
import { selection } from "./verificationScope.js";

// Only the workbench picker edits a local copy. Ordinary library actions keep
// sharing the confirmed selection with reading, verification and writing.
export function useWorkbenchSelection(tab, project, papers, selected) {
  const draft = ref(null);
  const pickGoal = computed(() => draft.value?.goal || "");
  const libraryIds = computed({
    get: () => draft.value?.ids ?? selected.value,
    set(ids) {
      if (draft.value) draft.value.ids = ids;
      else selected.value = ids;
    },
  });

  function pickPapers(goal) {
    if (!project.value || !Object.hasOwn(goalTypes, goal)) return;
    draft.value = { goal, ids: [...selected.value] };
    tab.value = "library";
  }

  const pickError = computed(() => {
    if (!draft.value) return "";
    const { goal, ids } = draft.value;
    const message = actionLimit(goal.toLowerCase(), ids.length);
    if (message) return message;
    try {
      selection(papers.value.filter(p => !p.projectId || p.projectId === project.value), ids);
      return "";
    } catch (error) {
      return error.message;
    }
  });

  function finishPicking(confirm) {
    if (!draft.value || tab.value !== "library" || (confirm && pickError.value)) return;
    if (confirm) selected.value = [...draft.value.ids];
    draft.value = null;
    tab.value = "workbench";
  }

  watch(project, () => { draft.value = null; }, { flush: "sync" });
  watch(tab, next => {
    if (next !== "library" && next !== "reader") draft.value = null;
  }, { flush: "sync" });

  return { libraryIds, pickGoal, pickError, pickPapers, finishPicking };
}
