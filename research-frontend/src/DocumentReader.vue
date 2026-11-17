<template>
  <section class="reader-shell">
    <div class="reader-toolbar">
      <div class="pager">
        <el-button
          size="small"
          :disabled="loading || !pdfReady || page <= 1"
          @click="goPage(page - 1)"
          >上一页</el-button
        ><el-input-number
          v-model="page"
          :min="1"
          :max="pageCount"
          :disabled="loading || !pdfReady"
          controls-position="right"
          size="small"
          @change="goPage"
        /><span>/ {{ pageCount }}</span
        ><el-button
          size="small"
          :disabled="loading || !pdfReady || page >= pageCount"
          @click="goPage(page + 1)"
          >下一页</el-button
        >
      </div>
      <el-switch v-model="linked" active-text="联动定位" />
      <el-select
        v-model="targetLanguage"
        aria-label="译文语言"
        :disabled="loading || !pdfReady"
        size="small"
        style="width: 105px"
        ><el-option label="简体中文" value="zh" /><el-option
          label="学术英文"
          value="en"
      /></el-select>
      <el-button
        size="small"
        :disabled="loading || !pdfReady || translationPending"
        @click="$emit('translate', targetLanguage)"
        >翻译全文</el-button
      >
      <el-button v-if="translation" size="small" @click="exportTranslation"
        >导出译文</el-button
      >
      <span v-if="translationStatus" class="muted" role="status">
        {{ translationStatus }}
      </span>
    </div>
    <div class="reader-grid">
      <nav class="reader-outline" aria-label="论文目录">
        <p class="small-label">目录</p>
        <button
          v-for="section in sections"
          :key="section.id"
          :disabled="!pdfReady"
          :style="{
            paddingLeft: `${8 + (Number(section.level || 1) - 1) * 12}px`,
          }"
          @click="goSection(section)"
        >
          {{ section.title || section.text || section.label }}
        </button>
        <p v-if="!sections.length" class="muted">尚无可定位的章节</p>
        <p class="small-label">参考文献</p>
        <button
          v-for="reference in references"
          :key="reference.id"
          :disabled="!pdfReady"
          @click="goReference(reference)"
        >
          [{{ reference.label || reference.id }}]
          {{ reference.title || reference.raw }}
        </button>
        <el-button v-if="backAnchor" size="small" @click="goBack"
          >返回引用位置</el-button
        >
      </nav>
      <div
        ref="pdfPane"
        class="pdf-pane"
        @mouseup="selectText"
        @mouseover="hoverText"
        @mouseleave="clearHover"
        @scroll.passive="onPdfScroll"
      >
        <div v-if="loading" class="reader-message">正在加载原文…</div>
        <div v-if="error" class="reader-message error-message">{{ error }}</div>
        <div ref="pdfFrame" class="pdf-frame">
          <canvas ref="canvas" />
          <div ref="textLayer" class="textLayer" />
          <div v-if="highlight" class="source-highlight" :style="highlight" />
        </div>
      </div>
      <div
        ref="translationPane"
        class="translation-pane"
        @scroll.passive="onTranslationScroll"
      >
        <p class="small-label">{{ translation ? "对照译文" : "原文段落" }}</p>
        <article
          v-for="block in visibleBlocks"
          :key="block.id"
          :ref="(element) => setBlockElement(block.id, element)"
          class="reading-block"
          :class="{ active: activeBlock === block.id }"
          :data-block-id="block.id"
          @click="goBlock(block)"
        >
          <span class="block-location"
            >第 {{ block.page || 1 }} 页 · {{ block.type || "正文" }}</span
          >
          <div class="source-paragraph" v-html="renderMarkdown(block.text)" />
          <div
            v-if="block.translation"
            class="translated-paragraph"
            v-html="renderMarkdown(block.translation)"
          />
          <p v-else-if="translation" class="muted">该段暂无译文</p>
          <div v-if="markers(block).length" class="citation-markers">
            <el-button
              v-for="marker in markers(block)"
              :key="marker.id || marker.referenceId"
              size="small"
              link
              @click.stop="openMarker(block, marker)"
              >[{{
                marker.label || marker.referenceId || marker.target
              }}]</el-button
            >
          </div>
        </article>
        <p v-if="!pairedBlocks.length" class="muted">
          解析完成后显示段落及出处。
        </p>
      </div>
    </div>
    <div v-if="selectionText" class="selection-card" role="status">
      <button
        class="close-button"
        aria-label="关闭划词翻译"
        @click="clearSelection"
      >
        ×</button
      ><small>{{ selectionText }}</small>
      <p>{{ selectionBusy ? "翻译中…" : selectionResult }}</p>
    </div>
  </section>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import * as pdfjs from "pdfjs-dist";
import workerUrl from "pdfjs-dist/build/pdf.worker.min.js?url";
import { authorizedBlob, downloadText, request } from "./api.js";
import { anchoredTranslation } from "./state.js";
import { renderMarkdown } from "./markdown.js";

pdfjs.GlobalWorkerOptions.workerSrc = workerUrl;
const props = defineProps({
  projectId: String,
  paper: Object,
  structure: Object,
  translation: Object,
  translationTask: Object,
  anchor: Object,
});
defineEmits(["translate"]);
const targetLanguage = defineModel("language", { type: String, default: "zh" });
const canvas = ref(null),
  textLayer = ref(null),
  pdfPane = ref(null),
  translationPane = ref(null),
  pdfFrame = ref(null);
const page = ref(1),
  pageCount = ref(1),
  loading = ref(true),
  pdfReady = ref(false),
  error = ref(""),
  linked = ref(true),
  highlight = ref(null),
  activeBlock = ref(""),
  backAnchor = ref(null);
const selectionText = ref(""),
  selectionResult = ref(""),
  selectionBusy = ref(false);
const blocks = computed(
  () => props.structure?.blocks || props.paper?.blocks || [],
);
const pairedBlocks = computed(() =>
  anchoredTranslation(blocks.value, props.translation),
);
const translationPending = computed(() =>
  ["QUEUED", "RUNNING"].includes(props.translationTask?.status),
);
const translationStatus = computed(() => {
  const task = props.translationTask;
  if (!task) return "";
  if (translationPending.value)
    return `全文翻译 ${task.progress || 0}% · ${task.step || "等待处理"}`;
  if (props.translation) return "";
  if (task.status === "FAILED")
    return task.error || "翻译未完成，可在科研任务中重试。";
  if (task.status === "CANCELLED") return "翻译已取消";
  return "";
});
const visibleBlocks = computed(() =>
  pairedBlocks.value.filter(
    (block) => Number(block.page || 1) === Number(page.value),
  ),
);
const sections = computed(
  () => props.structure?.sections || props.paper?.sections || [],
);
const references = computed(
  () => props.structure?.references || props.paper?.references || [],
);
const blockElements = new Map();
let document = null,
  renderTask = null,
  loadSequence = 0,
  renderSequence = 0,
  scrollLocked = false,
  hoverTimer = null,
  selectionSequence = 0,
  viewport = null;

function setBlockElement(id, element) {
  if (element) blockElements.set(String(id), element);
  else blockElements.delete(String(id));
}
function markers(block) {
  return (
    block.citations ||
    block.referenceMarkers ||
    (
      props.structure?.citationMarkers ||
      props.paper?.citationMarkers ||
      []
    ).filter((marker) => marker.blockId === block.id)
  );
}
function normalizedBox(box) {
  if (Array.isArray(box)) return box;
  if (box && typeof box === "object")
    return [
      box.x || box.left || 0,
      box.y || box.top || 0,
      box.width || 0,
      box.height || 0,
    ];
  return null;
}
async function load() {
  const sequence = ++loadSequence;
  loading.value = true;
  pdfReady.value = false;
  if (renderTask) renderTask.cancel();
  if (document) await document.destroy();
  document = null;
  error.value = "";
  highlight.value = null;
  loading.value = true;
  page.value = 1;
  try {
    const blob = await authorizedBlob(
      `/projects/${props.projectId}/papers/${props.paper.id}/file`,
    );
    const loaded = await pdfjs.getDocument({
      data: new Uint8Array(await blob.arrayBuffer()),
      isEvalSupported: false,
    }).promise;
    if (sequence !== loadSequence) {
      loaded.destroy();
      return;
    }
    document = loaded;
    pageCount.value = loaded.numPages;
    await nextTick();
    await render();
    if (sequence === loadSequence && !error.value) {
      pdfReady.value = true;
      await applyAnchor(props.anchor, true);
    }
  } catch (failure) {
    if (sequence === loadSequence)
      error.value =
        failure.message || "PDF无法显示。可以在论文库下载原件核验。";
  } finally {
    if (sequence === loadSequence) loading.value = false;
  }
}
async function render() {
  if (!document || !canvas.value) return;
  const sequence = ++renderSequence;
  if (renderTask) {
    renderTask.cancel();
    try {
      await renderTask.promise;
    } catch {}
  }
  try {
    const pdfPage = await document.getPage(Number(page.value));
    if (sequence !== renderSequence) return;
    const available = Math.max(360, (pdfPane.value?.clientWidth || 600) - 44);
    const original = pdfPage.getViewport({ scale: 1 });
    viewport = pdfPage.getViewport({ scale: available / original.width });
    const ratio = Math.min(window.devicePixelRatio || 1, 2);
    canvas.value.width = viewport.width * ratio;
    canvas.value.height = viewport.height * ratio;
    canvas.value.style.width = `${viewport.width}px`;
    canvas.value.style.height = `${viewport.height}px`;
    pdfFrame.value.style.width = `${viewport.width}px`;
    pdfFrame.value.style.height = `${viewport.height}px`;
    textLayer.value.innerHTML = "";
    textLayer.value.style.setProperty("--scale-factor", viewport.scale);
    renderTask = pdfPage.render({
      canvasContext: canvas.value.getContext("2d"),
      viewport,
      transform: ratio === 1 ? null : [ratio, 0, 0, ratio, 0, 0],
    });
    await renderTask.promise;
    const content = await pdfPage.getTextContent();
    if (sequence !== renderSequence) return;
    await pdfjs.renderTextLayer({
      textContentSource: content,
      container: textLayer.value,
      viewport,
      textDivs: [],
    }).promise;
    highlight.value = null;
  } catch (failure) {
    if (failure.name !== "RenderingCancelledException")
      error.value = failure.message;
  }
}
async function goPage(number) {
  if (!pdfReady.value) return;
  page.value = Math.max(
    1,
    Math.min(pageCount.value, Math.trunc(Number(number) || 1)),
  );
  activeBlock.value = null;
  await nextTick();
  if (translationPane.value) translationPane.value.scrollTop = 0;
  await render();
  if (pdfPane.value) pdfPane.value.scrollTop = 0;
}
async function goBlock(block, syncSide = true) {
  if (!pdfReady.value) return;
  const target = Number(block.page || block.pageNo || 1);
  if (target !== page.value) await goPage(target);
  activeBlock.value = block.id;
  if (syncSide) {
    scrollLocked = true;
    const element = blockElements.get(String(block.id));
    if (element && translationPane.value)
      translationPane.value.scrollTop = Math.max(0, element.offsetTop - 24);
    setTimeout(() => {
      scrollLocked = false;
    }, 400);
  }
  const bbox = normalizedBox(block.bbox);
  if (bbox && viewport) {
    const normalized =
      block.coordinateSystem === "normalized" ||
      bbox.every((value) => Number(value) >= 0 && Number(value) <= 1);
    const factor = normalized ? 1 : viewport.scale;
    const x = Number(bbox[0]) * (normalized ? viewport.width : factor),
      y = Number(bbox[1]) * (normalized ? viewport.height : factor);
    const width =
        (Number(bbox[2]) - Number(bbox[0])) *
        (normalized ? viewport.width : factor),
      height =
        (Number(bbox[3]) - Number(bbox[1])) *
        (normalized ? viewport.height : factor);
    highlight.value = {
      left: `${x}px`,
      top: `${y}px`,
      width: `${Math.max(4, width)}px`,
      height: `${Math.max(14, height)}px`,
    };
    scrollLocked = true;
    pdfPane.value?.scrollTo({ top: Math.max(0, y - 80), behavior: "smooth" });
    setTimeout(() => {
      scrollLocked = false;
    }, 400);
  } else highlight.value = null;
}
function goSection(section) {
  const block = blocks.value.find(
    (item) => item.id === (section.blockId || section.id),
  );
  if (block) goBlock(block);
  else goPage(section.page || section.pageNo || 1);
}
function goReference(reference) {
  const block = blocks.value.find(
    (item) =>
      item.id ===
      (reference.blockId ||
        reference.source?.blockId ||
        reference.anchor?.blockId),
  );
  if (block) goBlock(block);
  else if (reference.page || reference.source?.page)
    goPage(reference.page || reference.source.page);
}
function openMarker(block, marker) {
  if (!pdfReady.value) return;
  const reference = references.value.find(
    (item) =>
      item.id === (marker.referenceId || marker.target) ||
      String(item.label) === String(marker.label),
  );
  if (reference) {
    backAnchor.value = block;
    goReference(reference);
  }
}
function goBack() {
  if (backAnchor.value) goBlock(backAnchor.value);
  backAnchor.value = null;
}
function onTranslationScroll() {
  if (!linked.value || scrollLocked) return;
  const pane = translationPane.value;
  const nearest = visibleBlocks.value.find((item) => {
    const element = blockElements.get(String(item.id));
    return (
      element && element.offsetTop + element.offsetHeight > pane.scrollTop + 40
    );
  });
  if (nearest) {
    scrollLocked = true;
    goBlock(nearest, false).finally(() =>
      setTimeout(() => {
        scrollLocked = false;
      }, 400),
    );
  }
}
function onPdfScroll() {
  if (!linked.value || scrollLocked || !viewport) return;
  const candidates = blocks.value.filter(
    (item) => Number(item.page || 1) === page.value && normalizedBox(item.bbox),
  );
  const current =
    candidates.find((item) => {
      const box = normalizedBox(item.bbox);
      const normalized = box.every((value) => value >= 0 && value <= 1);
      return (
        Number(box[1]) * (normalized ? viewport.height : viewport.scale) >=
        pdfPane.value.scrollTop - 30
      );
    }) || candidates.at(-1);
  if (current) {
    activeBlock.value = current.id;
    scrollLocked = true;
    blockElements
      .get(String(current.id))
      ?.scrollIntoView({ block: "start", behavior: "smooth" });
    setTimeout(() => {
      scrollLocked = false;
    }, 400);
  }
}
async function translateSelection(text) {
  const cleaned = text.trim().slice(0, 1000);
  if (!cleaned) return;
  const sequence = ++selectionSequence;
  selectionText.value = cleaned;
  selectionResult.value = "";
  selectionBusy.value = true;
  try {
    const result = await request(
      `/projects/${props.projectId}/papers/${props.paper.id}/translate-selection`,
      {
        method: "POST",
        body: {
          text: cleaned,
          targetLanguage: targetLanguage.value,
          blockId: activeBlock.value || undefined,
        },
      },
    );
    if (sequence === selectionSequence)
      selectionResult.value =
        result.translation || result.text || result.content || "";
  } catch (failure) {
    if (sequence === selectionSequence) selectionResult.value = failure.message;
  } finally {
    if (sequence === selectionSequence) selectionBusy.value = false;
  }
}
function selectText() {
  const selected = window.getSelection()?.toString();
  if (selected && selected.trim()) translateSelection(selected);
}
function hoverText(event) {
  clearHover();
  if (event.target.parentElement !== textLayer.value || !event.altKey) return;
  const value = event.target.textContent;
  if (value?.trim())
    hoverTimer = setTimeout(() => translateSelection(value), 650);
}
function clearHover() {
  clearTimeout(hoverTimer);
}
function clearSelection() {
  ++selectionSequence;
  selectionText.value = "";
  selectionResult.value = "";
  selectionBusy.value = false;
}
function exportTranslation() {
  downloadText(
    pairedBlocks.value
      .map(
        (block) =>
          `<!-- ${block.id} / page ${block.page || 1} -->\n${block.translation || "（该段暂无译文）"}\n`,
      )
      .join("\n"),
    `${props.paper.title || "论文"}-译文.md`,
  );
}
watch(
  () => props.paper?.id,
  () => {
    if (props.paper?.id) nextTick(load);
  },
  { immediate: true },
);
watch(targetLanguage, clearSelection);
async function applyAnchor(anchor, initializing = false) {
  if (!anchor || !pdfReady.value || (loading.value && !initializing)) return;
  const blockId = anchor.blockId || anchor.sourceBlockIds?.[0] || anchor.id;
  const block = blocks.value.find((item) => item.id === blockId);
  if (block) await goBlock(block);
  else await goPage(anchor.page || anchor.pageNo || 1);
}
watch(
  () => props.anchor,
  (anchor) => applyAnchor(anchor),
  { deep: true },
);
watch(
  () => props.structure,
  () => applyAnchor(props.anchor),
);
onBeforeUnmount(() => {
  ++loadSequence;
  ++renderSequence;
  clearHover();
  if (renderTask) renderTask.cancel();
  document?.destroy();
});
</script>
