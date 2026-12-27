<template>
  <figure
    class="draft-figure"
    data-testid="draft-figure"
    :data-chart-id="figure.chartId"
    :data-chart-rev="figure.chartRev"
  >
    <img v-if="image" :key="image" :src="image" :alt="alt" @error="failed" />
    <p v-else-if="image === null" role="status">正在读取已保存的插图…</p>
    <p v-else role="alert">
      此版本的图片暂不可用。
      <button type="button" @click="retry++">重新读取图片</button>
    </p>
    <figcaption>
      <strong>原表重绘 · {{ kind }} · 图版本 {{ figure.chartRev }}</strong>
      <p>
        第 {{ source.page }} 页 · 表 {{ source.tableNumber }} ·
        {{ source.dataset }} · {{ source.split }}
      </p>
      <p>模型 {{ source.model }} · 筛选条件 {{ source.filters }}</p>
      <p>
        原表列 {{ source.xColumn }} → {{ source.yColumn }} · 单位
        {{ source.unit }}
      </p>
      <details>
        <summary>查看图表版本和数据来源</summary>
        <p>
          原文版本 {{ source.versionId }} · 解析修订 {{ source.parseRevision }}
        </p>
        <p>图表编号 {{ figure.chartId }} · 版本 {{ figure.chartRev }}</p>
        <p v-if="spec.title">图题 {{ spec.title }}</p>
        <p>横轴 {{ spec.xLabel || source.xColumn }} {{ spec.xUnit }}</p>
        <p>
          纵轴 {{ spec.yLabel || source.yColumn }}
          {{ spec.yUnit || source.unit }}
        </p>
        <p>
          数据 SHA-256 <code>{{ figure.dataSha256 }}</code>
        </p>
        <p>
          图片 SHA-256 <code>{{ figure.figureSha256 }}</code>
        </p>
      </details>
    </figcaption>
  </figure>
</template>

<script setup>
import { computed, ref, watch } from "vue";
import { authorizedBlob } from "./api.js";
import { mountDraftImage } from "./verifiedWriting.js";

const props = defineProps({
  projectId: { type: String, required: true },
  figure: { type: Object, required: true },
});
const spec = computed(() => props.figure.spec || {});
const source = computed(() => props.figure.source || {});
const kind = computed(
  () =>
    ({
      line: "折线图",
      bar: "柱状图",
      table: "表格",
      radar: "雷达图",
      radar3d: "三维雷达图",
    })[spec.value.kind] || "数据图",
);
const alt = computed(
  () =>
    spec.value.title ||
    source.value.dataset + " · " + source.value.yColumn + " · " + kind.value,
);
const image = ref(null);
const retry = ref(0);

watch(
  [
    () => props.projectId,
    () => props.figure.imageFileRef,
    () => props.figure.chartId,
    () => props.figure.chartRev,
    () => props.figure.figureSha256,
    retry,
  ],
  ([projectId, fileRef], previous, onCleanup) => {
    image.value = null;
    onCleanup(
      mountDraftImage(projectId, fileRef, authorizedBlob, (url) => {
        image.value = url;
      }),
    );
  },
  { immediate: true },
);

function failed(event) {
  if (event.target.src === image.value) image.value = "";
}
</script>

<style scoped>
.draft-figure {
  margin: 0;
  padding: 12px;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 10px;
  background: white;
  border: 1px solid var(--border);
  border-radius: 8px;
  color: #385956;
  font-size: 13px;
  line-height: 1.65;
  overflow-wrap: anywhere;
}
img {
  justify-self: center;
  max-width: 100%;
  max-height: 460px;
  object-fit: contain;
}
strong {
  color: #23423e;
  font-size: 14px;
}
details {
  margin-top: 6px;
}
summary,
button {
  color: #116d64;
  cursor: pointer;
}
button {
  background: white;
  border: 1px solid #b6cac3;
  border-radius: 5px;
  padding: 4px 8px;
}
[role="alert"] {
  color: #854714;
}
</style>
