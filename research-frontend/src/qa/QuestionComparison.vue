<template>
  <section class="answer-card qa-compare" data-testid="qa-comparison">
    <div class="qa-line">
      <h2>实验条件对照</h2>
      <span class="qa-note">{{ view.rows.length }} 份文件 · {{ view.workCount }} 项研究</span>
    </div>
    <p v-if="view.topic" class="qa-note">{{ view.topic }}</p>
    <div :class="view.canRank ? 'qa-notice' : 'qa-warning'" role="status">
      <strong>{{ status }}</strong>
      <p v-for="(reason, i) in view.reasons" :key="i">{{ reason }}</p>
      <p v-if="view.differences?.length">差异列　{{ fields }}</p>
    </div>
    <article v-for="(conflict, i) of view.conflicts" :key="i" class="qa-conflict">
      <h3>结果冲突 {{ i + 1 }}</h3>
      <p>{{ conflict.reason }}</p>
      <button
        v-for="(source, j) in conflict.sources"
        :key="j"
        type="button"
        class="qa-inline"
        :title="source.quote"
        @click="emit('locate', sourceView(source), 'conflict-' + i + '-' + j)"
        :data-qa-key="'conflict-' + i + '-' + j"
      >
        {{ paperName(source.versionId || source.paperId) }} · 第 {{ source.page || "?" }} 页
      </button>
    </article>
    <p class="qa-swipe qa-note">左右滑动查看其余条件和原文。</p>
    <div class="qa-scroll" tabindex="0" aria-label="论文比较，可横向滚动">
      <table>
        <thead>
          <tr>
            <th scope="col">论文版本</th>
            <th
              v-for="[key, label] of comparisonFields"
              :key="key"
              scope="col"
              :class="{ different: view.differences?.includes(key) }"
            >
              {{ label }}
              <small v-if="view.differences?.includes(key)">差异</small>
            </th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(row, i) of view.rows" :key="row.versionId" :data-version-id="row.versionId">
            <th scope="row">
              {{ paperName(row.versionId) }}<small>文件 {{ i + 1 }} · 解析 {{ row.parseRev }}</small>
              <template v-for="(cond, k) in row.conditions" :key="k">
                <button
                  v-if="cond.source"
                  type="button"
                  class="qa-inline"
                  :title="cond.source.quote"
                  :data-qa-key="'condition-' + i + '-' + k"
                  @click="emit('locate', sourceView(cond.source), 'condition-' + i + '-' + k)"
                >
                  {{ cond.value }}
                </button>
              </template>
            </th>
            <td
              v-for="cell of row.cells"
              :key="cell.field"
              :data-field="cell.field"
              :class="{ different: cell.different }"
            >
              <span :class="{ 'qa-note': !cell.sources.length }">{{ cell.value }}</span>
              <button
                v-for="(src, j) of cell.sources"
                :key="j"
                type="button"
                class="qa-inline"
                data-testid="qa-cell-source"
                :title="src.quote"
                :data-qa-key="'cell-' + i + '-' + cell.field + '-' + j"
                @click="emit('locate', src, 'cell-' + i + '-' + cell.field + '-' + j)"
              >
                第 {{ src.page || "?" }} 页{{ cell.sources.length > 1 ? " · " + (j + 1) : "" }}
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>

<script setup>
import { computed } from "vue";
import { comparisonView, comparisonFields, sourceView } from "./question.js";
const props = defineProps({ result: { type: Object, required: true }, fileTitle: Function });
const emit = defineEmits(["locate"]);
const view = computed(() => comparisonView(props.result));
const status = computed(() => {
  if (view.value.status === "CONFLICT") return "同条件结果冲突，不能判优";
  if (view.value.status === "SAME_WORK") return "同一研究的不同版本，不重复计数";
  if (view.value.status === "INCOMPARABLE") return "实验条件不可比，不能判优";
  return view.value.canRank ? "条件可比" : "仅作方法对照，不能判优";
});
const fields = computed(() =>
  comparisonFields
    .filter(([key]) => view.value.differences?.includes(key))
    .map(([, label]) => label)
    .join("、"),
);
const paperName = (id) =>
  props.fileTitle?.(id) || view.value.rows.find((row) => row.versionId === id)?.title || id;
</script>

<style scoped>
.qa-swipe {
  display: none;
}
@media (max-width: 1300px) {
  .qa-swipe {
    display: block;
  }
}
.qa-scroll {
  max-width: 100%;
  overflow: auto;
  border: 1px solid var(--border);
  border-radius: 8px;
  margin-top: 17px;
}
table {
  width: 100%;
  table-layout: fixed;
  min-width: 1060px;
  font-size: 13px;
  border-spacing: 0;
}
th,
td {
  padding: 13px 12px;
  border-right: 1px solid var(--border);
  border-bottom: 1px solid var(--border);
  line-height: 1.7;
  text-align: left;
  vertical-align: top;
  overflow-wrap: anywhere;
}
th {
  font-weight: 600;
  background: #f3f7f4;
}
th:first-child {
  width: 180px;
  position: sticky;
  left: 0;
  z-index: 1;
}
td:last-child,
th:last-child {
  border-right: none;
}
tbody tr:last-child > * {
  border-bottom: none;
}
.different {
  background: #fff3e3;
  color: #7a4918;
}
small {
  display: block;
  font-weight: 400;
  margin-top: 4px;
  font-size: 12px;
  color: inherit;
}
td button {
  display: block;
  margin-top: 7px;
}
.qa-conflict {
  margin: 10px 0;
  border-left: 3px solid #ba792e;
  padding-left: 14px;
  font-size: 14px;
  line-height: 1.7;
}
@media (max-width: 650px) {
  th:first-child {
    width: 118px;
  }
  th,
  td {
    padding: 8px;
  }
  table {
    min-width: 930px;
  }
}
</style>
