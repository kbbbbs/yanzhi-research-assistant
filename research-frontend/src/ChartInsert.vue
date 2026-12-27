<template>
  <section class="adopt-chart" aria-label="核对图形与图注">
    <div class="top">
      <strong>原表逐点核验通过</strong
      ><span>图版本 {{ chart.revision }} · {{ chart.id.slice(0, 8) }}</span>
    </div>
    <p>
      {{ source.model }} · 第 {{ source.page }} 页表 {{ source.tableNumber }} ·
      {{ source.filters }} · {{ source.dataset }} {{ source.split }}
    </p>
    <div class="points">
      <button
        v-for="point in chart.data.tableRows"
        :key="point.blockId"
        @click="locate(point)"
      >
        <span>原表第 {{ point.tableRow }} 行</span>
        <strong>{{ point.x }} → {{ point.y }}</strong>
      </button>
    </div>
    <small
      >点击数据点回查原文。纵轴单位为
      {{ source.unit }}。新图不会替换已插入稿件的旧图。</small
    >
    <p v-if="outdated" role="alert">
      原件已更新或不可用。请重新核对来源。此处保留历史图。
    </p>
    <button
      v-else-if="!editing"
      class="primary"
      @click="load"
      :disabled="!loaded"
    >
      预览并插入草稿
    </button>
    <div v-else class="compose">
      <p><b>将插入的图注</b>　{{ chart.content }}</p>
      <p v-if="pending" role="status">正在核对草稿…</p>
      <p v-else-if="!drafts.length && !error">
        请先在写作页建立包含此原件的核验稿。
      </p>
      <label v-if="drafts.length"
        >目标稿件
        <select
          :disabled="saving || pending"
          @change="choose($event.target.value)"
          :value="selected"
        >
          <option value="">选择草稿</option>
          <option v-for="d in drafts" :key="d.draftId" :value="d.draftId">
            {{ d.title }} · 修订 {{ d.draftRev }}
          </option>
        </select>
      </label>
      <template v-if="draft">
        <label
          >插入位置
          <select
            v-model="position"
            :disabled="saving"
            @change="confirmed = false"
          >
            <option value="">稿件末尾</option>
            <option
              v-for="(l, i) in draft.lines"
              :key="l.lineId"
              :value="l.lineId"
            >
              第 {{ i + 1 }} 句后 · {{ l.text.slice(0, 34) }}
            </option>
          </select>
        </label>
        <label
          ><input type="checkbox" :disabled="saving" v-model="confirmed" />
          确认将上图与此图注插入所选稿件</label
        >
        <button
          class="primary"
          :disabled="!confirmed || saving || pending || !loaded"
          @click="save"
        >
          确认插入
        </button>
      </template>
      <button :disabled="saving" @click="close">取消</button>
    </div>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-if="saved" role="status">
      已插入修订 {{ saved.draftRev }}。<button
        @click="$emit('draft', saved.draftId)"
      >
        查看稿件
      </button>
    </p>
  </section>
</template>
<script setup>
import { computed, onBeforeUnmount, ref } from "vue";
import { request } from "./api.js";
import { chartInsert } from "./chartFlow.js";
const props = defineProps({
  chart: Object,
  projectId: String,
  papers: Array,
  loaded: Boolean,
});
const emit = defineEmits(["source", "draft"]);
const source = computed(() => props.chart.data.source);
const outdated = computed(
  () =>
    !props.papers?.some(
      (p) =>
        p.id === source.value.versionId &&
        p.parseRevision === source.value.parseRevision &&
        !p.archived,
    ),
);
function locate(row) {
  emit("source", {
    ...row,
    paperId: source.value.versionId,
    parseRevision: source.value.parseRevision,
  });
}
const editing = ref(false),
  pending = ref(false),
  saving = ref(false),
  confirmed = ref(false),
  selected = ref(""),
  position = ref(""),
  error = ref(""),
  saved = ref(null),
  draft = ref(null),
  drafts = ref([]);
const root = () => "/projects/" + props.projectId + "/drafts";
let seq = 0,
  lastRequest = "",
  key = "";
onBeforeUnmount(() => seq++);
function close() {
  seq++;
  editing.value = pending.value = confirmed.value = false;
  draft.value = null;
  selected.value = position.value = error.value = "";
}
async function load() {
  close();
  saved.value = null;
  drafts.value = [];
  editing.value = pending.value = true;
  const epoch = seq;
  try {
    const list = await request(root());
    if (epoch === seq) drafts.value = list;
  } catch (e) {
    if (epoch === seq) error.value = e.message;
  } finally {
    if (epoch === seq) pending.value = false;
  }
}
async function choose(id) {
  const epoch = ++seq;
  draft.value = null;
  selected.value = id;
  confirmed.value = false;
  position.value = error.value = "";
  if (!id) return;
  pending.value = true;
  try {
    const data = await request(
      root() + "/" + encodeURIComponent(id) + "?include=details",
    );
    if (epoch !== seq) return;
    if (
      data.draftId !== id ||
      data.draftRev !== drafts.value.find((d) => d.draftId === id)?.draftRev
    )
      throw new Error("稿件版本已变，请取消后重新选择。");
    draft.value = data;
  } catch (e) {
    if (epoch === seq) error.value = e.message;
  } finally {
    if (epoch === seq) pending.value = false;
  }
}
async function save() {
  if (saving.value || pending.value || outdated.value || !props.loaded) return;
  const epoch = seq;
  saving.value = true;
  error.value = "";
  try {
    const body = chartInsert(
      props.chart,
      draft.value,
      position.value,
      confirmed.value,
    );
    const url =
      root() + "/" + encodeURIComponent(draft.value.draftId) + "/insert-chart";
    const fingerprint = url + JSON.stringify(body);
    if (fingerprint !== lastRequest) {
      key = crypto.randomUUID();
      lastRequest = fingerprint;
    }
    const result = await request(url, {
      method: "POST",
      headers: { "Idempotency-Key": key },
      body,
    });
    if (epoch !== seq) return;
    if (
      result.draftId !== draft.value.draftId ||
      result.draftRev !== body.draftRev + 1
    )
      throw new Error("插稿回执不匹配，请回到稿件核对。");
    saved.value = result;
    editing.value = false;
  } catch (e) {
    if (epoch === seq) error.value = e.message;
  } finally {
    if (epoch === seq) saving.value = false;
  }
}
</script>
<style scoped>
.adopt-chart {
  margin: 16px 0;
  padding: 16px 18px;
  background: #eff7f3;
  border: 1px solid #c9e5d7;
  border-radius: 10px;
  font-size: 14px;
  line-height: 1.7;
  color: #204e43;
}
.top,
.points {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}
.top {
  justify-content: space-between;
}
.top span,
.points span,
small {
  font-size: 12px;
  color: #4a6c62;
}
.adopt-chart p {
  margin: 10px 0;
}
.adopt-chart button,
.adopt-chart select {
  font: inherit;
  border-radius: 6px;
  border: 1px solid #a8c6bc;
  background: white;
  color: #125947;
  cursor: pointer;
  padding: 6px 12px;
  max-width: 100%;
}
.points button {
  text-align: left;
  flex: 1;
  min-width: 112px;
  display: grid;
  gap: 2px;
}
.adopt-chart button:hover {
  border-color: #0b6d56;
}
.adopt-chart button:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.adopt-chart .primary {
  display: inline-block;
  background: #126653;
  color: white;
  border-color: #126653;
  margin: 12px 10px 0 0;
}
small {
  display: block;
  margin-top: 8px;
}
.compose label {
  display: block;
  margin-top: 10px;
}
.compose select {
  margin-left: 8px;
}
[role="alert"] {
  color: #983516;
}
</style>
