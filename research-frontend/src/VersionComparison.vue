<template>
  <section
    v-if="other"
    class="version-diff"
    data-testid="version-comparison"
    aria-label="版本差异摘要"
    :aria-busy="loading"
  >
    <h3>版本差异摘要</h3>
    <p v-if="!candidateId" class="explain">
      {{
        other.preferred ? "默认对照首选版" : "默认对照唯一匹配的版本"
      }}。决定归属前，请在上方选择另一篇文献。
    </p>
    <div class="pair">
      <div v-for="s in sides" :key="s.key" class="edition">
        <small>{{ s.name }} · {{ versionDate(s.paper) }}</small>
        <strong>{{ s.paper.title || s.paper.filename || "未命名文献" }}</strong>
        <span
          >{{ s.paper.sourceVersion || "版本号待核" }} · 解析修订
          {{ s.paper.parseRevision || "待核" }}</span
        >
        <button
          type="button"
          @click="emit('original', s.paper)"
          :aria-label="'查看' + s.name + '原件'"
        >
          查看原件
        </button>
      </div>
    </div>
    <p v-if="loading" role="status">正在逐句对照两份文献…</p>
    <div v-else-if="error" role="alert">
      {{ error }}
      <button type="button" @click="retry++">重试比较</button>
    </div>
    <template v-else-if="result">
      <p v-if="result.unavailable" role="status">
        至少一侧缺少可定位的原句，请先核对原件和解析状态。
      </p>
      <template v-else>
        <p class="explain">
          仅比较下列可定位片段，忽略排版空白。按相邻未改句对齐，同行片段需人工核对。跨行原句定位到变化片段。
          <template v-if="result.omitted"
            >优先展示两侧文字相近的 {{ result.rows.length }} 处，另有
            {{ result.omitted }} 处未展示。</template
          >
        </p>
        <div class="pair ranges">
          <small v-for="s in sides" :key="s.key"
            >{{ s.name }} · {{ coverage(result[s.key]) }}</small
          >
        </div>
        <p v-if="!result.rows.length" role="status">
          所列范围内未发现文字差异。其他内容请查看原件。
        </p>
        <ol v-else ref="changes" class="changes">
          <li
            v-for="(row, i) in result.rows"
            :key="i"
            :class="{ selected: i === activeRow }"
            :data-testid="'version-diff-row-' + i"
          >
            <div class="row-no">
              差异 {{ i + 1 }}{{ i === activeRow ? " · 上次查看" : "" }}
            </div>
            <div class="pair">
              <template v-for="s in sides" :key="s.key">
                <button
                  v-if="row[s.key]"
                  type="button"
                  class="passage"
                  :data-testid="'version-hit-' + s.key + '-' + i"
                  @click="locate(i, row[s.key])"
                >
                  <small
                    >{{ s.name }} · 第 {{ row[s.key].page }} 页 · 定位原文
                    ↗</small
                  >
                  <span>{{ row[s.key].sentence || row[s.key].quote }}</span>
                </button>
                <span v-else class="unpaired"
                  >{{ s.name }}在此处无可对照片段</span
                >
              </template>
            </div>
          </li>
        </ol>
      </template>
    </template>
  </section>
  <p v-else-if="others.length" class="pick-hint">
    请选择另一篇文献后查看版本差异。
  </p>
</template>

<script setup>
import { computed, nextTick, ref, shallowRef, watch } from "vue";
import { request } from "./api.js";
import {
  comparisonCandidate,
  loadComparison,
  versionDate,
} from "./versionComparison.js";

const props = defineProps({
  projectId: String,
  paper: Object,
  others: Array,
  candidateId: String,
  activeRow: Number,
});
const emit = defineEmits(["open", "original", "update:activeRow"]);
const other = computed(() =>
  comparisonCandidate(props.paper, props.others, props.candidateId),
);
const sides = computed(() => [
  { key: "current", name: "新文件", paper: props.paper },
  {
    key: "other",
    name: other.value?.preferred ? "首选版" : "对照版",
    paper: other.value,
  },
]);
const loading = ref(false);
const result = shallowRef(null);
const error = ref("");
const retry = ref(0);
const changes = ref(null);

function coverage(stats) {
  return [
    stats.first === stats.last
      ? "第 " + stats.first + " 页"
      : "第 " + stats.first + "–" + stats.last + " 页内",
    stats.fromAbstract && "从摘要起",
    stats.count + " 个句段",
    stats.truncated && "仅取前段",
    stats.skipped && "跳过 " + stats.skipped + " 个片段",
    stats.failedPages.length && "缺第 " + stats.failedPages.join("、") + " 页",
  ]
    .filter(Boolean)
    .join(" · ");
}
function locate(index, anchor) {
  emit("update:activeRow", index);
  emit("open", anchor);
}

watch(
  [() => props.projectId, () => props.paper, other, retry],
  async ([project, paper, candidate], _, cleanup) => {
    const controller = new AbortController();
    cleanup(() => controller.abort());
    result.value = null;
    error.value = "";
    loading.value = Boolean(project && candidate);
    if (!loading.value) return;
    try {
      const next = await loadComparison(
        request,
        project,
        paper,
        candidate,
        controller.signal,
      );
      if (controller.signal.aborted) return;
      result.value = next;
    } catch (failure) {
      if (controller.signal.aborted) return;
      error.value = failure.message || "暂时无法比较，请重试或查看原件。";
    } finally {
      if (!controller.signal.aborted) loading.value = false;
    }
    await nextTick();
    if (!controller.signal.aborted && Number.isInteger(props.activeRow)) {
      changes.value?.children[props.activeRow]?.scrollIntoView({
        block: "nearest",
      });
    }
  },
  { immediate: true },
);
</script>

<style scoped>
.version-diff {
  background: #f6f9f8;
  border: 1px solid #d5e3df;
  border-radius: 10px;
  margin: 14px 0;
  padding: 15px;
  font-size: 14px;
  line-height: 1.55;
  color: #233c38;
}
h3 {
  font-size: 16px;
  margin: 0 0 8px;
}
.pair {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
.pair > * {
  min-width: 0;
  overflow-wrap: anywhere;
}
.edition {
  display: grid;
  align-content: start;
  gap: 4px;
}
.edition strong {
  font-size: 15px;
}
small,
.explain,
.unpaired,
.pick-hint {
  color: #526764;
  font-size: 13px;
}
button {
  cursor: pointer;
  border: none;
  font: inherit;
  text-align: left;
}
.edition button,
[role="alert"] button {
  padding: 3px 0;
  color: #006457;
  background: transparent;
  justify-self: start;
  text-decoration: underline;
}
.changes {
  list-style: none;
  max-height: 22rem;
  overflow: auto;
  padding: 0;
  margin: 8px 0 0;
}
.changes li {
  padding: 6px 4px 10px;
  border-top: 1px solid #d5e3df;
}
.row-no {
  font-size: 12px;
  color: #526764;
  margin-bottom: 5px;
}
.selected {
  background: #e0f2ed;
}
.passage {
  display: flex;
  flex-direction: column;
  align-items: start;
  gap: 5px;
  border: 1px solid #d5e3df;
  background: #fff;
  border-radius: 7px;
  padding: 10px 12px;
  color: #203634;
  white-space: pre-wrap;
}
.passage span {
  max-width: 100%;
}
.passage small {
  font-weight: 600;
  color: #05665e;
}
.passage:hover,
.passage:focus-visible {
  border-color: #19806f;
}
[role="alert"] {
  color: #864514;
}
@media (max-width: 640px) {
  .pair {
    grid-template-columns: minmax(0, 1fr);
    gap: 6px;
  }
  .version-diff {
    padding: 10px;
  }
  .edition + .edition {
    margin-top: 6px;
  }
}
</style>
