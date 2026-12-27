<template>
  <el-dialog :model-value="true" title="导入参考文献全文" width="min(720px, 94vw)" top="5vh"
    :show-close="!submitting" :close-on-click-modal="false" :close-on-press-escape="!submitting"
    @close="emit('cancel')">
    <div class="reference-list">
      <strong>《{{ choice.title }}》</strong>
      <p v-if="choice.pin" class="muted">
        原件版本 {{ choice.pin.documentVersion }} · 解析修订 {{ choice.pin.parseRevision }}
      </p>
      <p v-if="!choice.items.length">未识别到参考文献，请先核对解析结果。</p>
      <template v-else>
        <p>默认勾选前 5 篇方法或实验引用，最多可选 {{ referenceLimit }} 篇。请核对引文原句，分类仅供参考。</p>
        <p>仅获取勾选项。已有原件会复用，新原件将自动解析入库，不改变核验范围。未勾选项仍保留图谱引用关系。</p>
        <p v-if="supplement">获取成功的原件先进入待加清单，原范围保持不变。</p>
        <article v-for="(row, index) in choice.items" :key="index" class="reference-entry">
          <label>
            <input type="checkbox" v-model="ids" :value="row.id"
              :disabled="submitting || !row.selectable || (ids.length >= referenceLimit && !ids.includes(row.id))" />
            <strong>{{ row.label ? '[' + row.label + '] ' : '' }}{{ row.title || row.raw || row.id }}</strong>
          </label>
          <p class="muted">{{ metadata(row) }}</p>
          <p><b>{{ categories[row.category] || (row.contextEvidence?.length ? "用途待核" : "仅书目") }}</b> · {{ row.reason }}</p>
          <p v-if="!row.selectable" class="error-message">{{ row.unavailableReason || "引用标识缺失或重复，无法勾选。" }}</p>
          <blockquote v-if="row.contextEvidence?.length">
            <span v-if="row.contextEvidence[0].page">第 {{ row.contextEvidence[0].page }} 页 · </span>{{ row.contextEvidence[0].text }}
          </blockquote>
        </article>
      </template>
    </div>
    <template #footer>
      <p v-if="choice.error" class="error-message" role="alert">{{ choice.error }}</p>
      <div class="reference-actions">
        <strong aria-live="polite">已选 {{ ids.length }} / {{ referenceLimit }} 篇</strong>
        <el-button :disabled="submitting" @click="emit('cancel')">取消</el-button>
        <el-button type="primary" :disabled="!body" :loading="submitting"
          @click="emit('confirm', body)">确认导入</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed, ref } from "vue";
import { referenceLimit, referenceRequest } from "./referenceImport.js";
import { discoveryLink } from "./manualDiscovery.js";

const props = defineProps({ choice: { type: Object, required: true }, submitting: Boolean, supplement: Boolean });
const emit = defineEmits(["cancel", "confirm"]);
const ids = ref([...props.choice.selected]);
const body = computed(() => {
  const selected = props.choice.items.filter(row => ids.value.includes(row.id));
  return referenceRequest(props.choice, selected.map(row => row.id));
});
function metadata(row) {
  const status = row.libraryStatus === "ALREADY_IN_LIBRARY" ? "已入库，复用原件"
    : !row.selectable ? "" : discoveryLink(row.pdfUrl) ? "提供开放全文链接" : "按完整题名检索 arXiv，未命中则保留题录";
  return [row.authorText || (Array.isArray(row.authors) ? row.authors.join(", ") : row.authors),
    row.year, row.doi, row.arxivId && "arXiv " + row.arxivId, status].filter(Boolean).join(" · ");
}
const categories = {
  METHOD_DEPENDENCY: "方法依赖",
  EXPERIMENTAL_COMPARISON: "实验对比",
  BACKGROUND: "背景",
  BIBLIOGRAPHY: "仅书目",
};
</script>

<style scoped>
.reference-list {
  max-height: 60vh;
  overflow: auto;
  overflow-wrap: anywhere;
  line-height: 1.6;
  padding-right: 8px;
}
.reference-list p { margin: 5px 0; }
.reference-entry { padding: 12px 0; border-top: 1px solid var(--el-border-color); }
.reference-entry label { display: flex; gap: 10px; cursor: pointer; }
.reference-entry input { flex: 0 0 auto; width: 17px; height: 17px; margin: 3px 0; accent-color: var(--el-color-primary); }
.reference-entry p { margin-left: 27px; }
.reference-entry b { color: var(--el-color-primary); }
.reference-entry blockquote {
  margin: 6px 0 0 27px;
  padding: 6px 10px;
  background: var(--el-fill-color-light);
  border-left: 3px solid var(--el-border-color);
}
.reference-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.reference-actions strong { margin-right: auto; }
.reference-actions .el-button { margin: 0; }
</style>
