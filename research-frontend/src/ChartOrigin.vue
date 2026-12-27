<template>
  <div class="origin">
    <label class="tick"
      ><input v-model="model.enabled" type="checkbox" />按论文原表重绘</label
    >
    <template v-if="model.enabled">
      <label
        >来源论文
        <select
          :value="model.versionId"
          @change="choose($event.target.value)"
          data-testid="chart-paper"
        >
          <option value="">选择已解析版本</option>
          <option v-for="p in ready" :key="p.id" :value="p.id">
            {{ p.title || p.filename }} ·
            {{ p.sourceVersion || "版本 " + p.documentVersion }} · 修订
            {{ p.parseRevision }}
          </option>
        </select>
      </label>
      <button
        v-if="selected"
        type="button"
        @click="
          $emit('open', {
            paperId: selected.id,
            page: model.page,
            parseRevision: model.parseRevision,
          })
        "
      >
        查看第 {{ model.page || 1 }} 页原文
      </button>
      <button
        v-if="selected?.title?.toLowerCase() === 'image transformer'"
        type="button"
        @click="preset"
      >
        使用表 4 的 CIFAR-10 条件
      </button>
      <div class="pair">
        <label
          >页码<input type="number" v-model.number="model.page" min="1"
        /></label>
        <label
          >表号<input
            v-model.trim="model.tableNumber"
            placeholder="如 4"
            maxlength="30"
        /></label>
      </div>
      <label>数据集<input v-model="model.dataset" maxlength="300" /></label>
      <label
        >数据划分<input
          v-model="model.split"
          placeholder="如 test"
          maxlength="300"
      /></label>
      <label>模型<input v-model="model.model" maxlength="300" /></label>
      <label
        >原表行与筛选条件<textarea
          v-model="model.filters"
          maxlength="300"
          rows="2"
        />
      </label>
      <p>原表列取自所选横轴与指标。每张重绘图只核对一列指标。</p>
      <label class="tick"
        ><input
          type="checkbox"
          v-model="model.confirmed"
          data-testid="chart-confirm-points"
        />已逐点核对行列、单位及配置</label
      >
    </template>
    <p v-else>未关联原表的 CSV 可直接作图，图注保留待核状态。</p>
  </div>
</template>
<script setup>
import { computed } from "vue";
import { emptyOrigin } from "./chartFlow.js";
const props = defineProps({ papers: { type: Array, required: true } });
const emit = defineEmits(["open", "preset"]);
const model = defineModel({ required: true });
const ready = computed(() =>
  props.papers.filter(
    (p) =>
      p.parseRevision && !p.archived && ["READY", "PARTIAL"].includes(p.status),
  ),
);
const selected = computed(() =>
  ready.value.find((p) => p.id === model.value.versionId),
);
function choose(id) {
  const paper = ready.value.find((p) => p.id === id);
  model.value = {
    ...emptyOrigin(),
    enabled: true,
    versionId: id,
    parseRevision: paper?.parseRevision,
    model: paper?.title || "",
  };
}
function preset() {
  model.value = {
    ...model.value,
    page: 6,
    tableNumber: "4",
    dataset: "CIFAR-10",
    model: "Image Transformer",
    split: "test",
    filters: "8 层、一维局部注意力、分类分布",
    confirmed: false,
  };
  emit("preset");
}
</script>
<style scoped>
.origin,
.origin label:not(.tick) {
  display: grid;
  gap: 6px;
  min-width: 0;
}
.origin {
  gap: 12px;
  font-size: 13px;
  color: #37544e;
}
.origin input:not([type="checkbox"]),
.origin select,
.origin textarea {
  width: 100%;
  min-width: 0;
  border: 1px solid #c5d2cc;
  border-radius: 6px;
  padding: 7px;
  background: #fff;
  color: #183d34;
  font: inherit;
}
.tick {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  font-weight: 600;
  line-height: 1.55;
}
.tick input {
  accent-color: #176854;
  flex: none;
  margin: 3px 0;
}
.origin button {
  color: #15634d;
  text-align: left;
  font-weight: 600;
  line-height: 1.55;
  padding: 0;
  border: none;
  background: none;
  cursor: pointer;
}
.pair {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}
p {
  margin: 0;
  color: #546e66;
  line-height: 1.7;
}
</style>
