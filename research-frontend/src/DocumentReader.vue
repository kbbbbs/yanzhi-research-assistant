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
      <label v-if="!textMode"
        >缩放
        <select
          aria-label="阅读缩放"
          v-model.number="zoom"
          @change="changeZoom"
        >
          <option v-for="scale in zoomLevels" :key="scale" :value="scale">
            {{ scale * 100 }}%
          </option>
        </select>
      </label>
      <span class="edition" v-if="structure">
        版本 {{ paper.sourceVersion || paper.documentVersion || 1 }} · 修订
        {{ edition.parseRevision || "待确认" }}
        <strong v-if="readOnly"> · 只读</strong>
      </span>
      <el-switch
        v-model="linked"
        active-text="联动定位"
        aria-label="联动定位"
      />
      <el-button
        v-if="backStack.length || canReturn"
        size="small"
        @click="goBack"
        >返回引用位置</el-button
      >
      <el-button
        v-if="pendingReview"
        size="small"
        type="primary"
        @click="switchReview"
      >
        切换至修订 {{ pendingReview.parseRevision }}
      </el-button>
      <el-button
        v-else-if="!textFile"
        size="small"
        :disabled="!canReview"
        @click="openReview()"
      >
        核对解析
      </el-button>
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
        :disabled="loading || !pdfReady || translationPending || readOnly"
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
    <p v-if="error && textMode" class="error-message">
      原件暂不可预览，已降级为解析文本。{{ error }}
    </p>
    <p v-if="locationMessage" class="location-message" role="status">
      {{ locationMessage }}
    </p>
    <p v-if="storageError" class="storage-message" role="status">
      {{ storageError }}
    </p>
    <p v-if="exportWarnings.length" class="translation-warning" role="status">
      译文待核对 · {{ exportWarnings.join("。") }}。导出时附原文。
    </p>
    <label v-if="ambiguity.length" class="reader-prompt">
      对应多个原文段落，请确认后定位
      <select
        aria-label="确认对应段落"
        value=""
        @change="confirmAlignment($event.target.value)"
      >
        <option disabled value="">请选择对应原文</option>
        <option v-for="item in ambiguity" :key="item.id" :value="item.id">
          第 {{ item.page || 1 }} 页 · {{ item.id }} ·
          {{ item.text?.slice(0, 64) }}
        </option>
      </select>
      <button @click="ambiguity = []">取消</button>
    </label>
    <div v-if="referenceChoices.length" class="reader-prompt">
      此处引用多篇文献，请选择
      <button
        v-for="ref in referenceChoices"
        :key="ref.id"
        @click="goReference(ref)"
      >
        [{{ ref.label }}] {{ ref.title || ref.raw }}
      </button>
    </div>
    <section
      v-if="currentReference"
      class="reference-detail"
      aria-label="参考文献及上下文"
    >
      <strong
        >[{{ currentReference.label || currentReference.id }}]
        {{ currentReference.raw || currentReference.title }}</strong
      >
      <button
        v-for="item in relatedPapers"
        :key="item.id"
        @click="followReference(item.id)"
      >
        阅读库内版本 {{ item.documentVersion || 1 }} ·
        {{ item.title || item.metadata?.title }}
      </button>
      <button v-if="referenceQuery" @click="followReference()">去检索</button>
      <details v-if="contexts.length" open>
        <summary>正文引用 · {{ contexts.length }} 处</summary>
        <button
          v-for="block in contexts"
          :key="block.id"
          @click="goContext(block)"
        >
          第 {{ block.page || 1 }} 页 · {{ block.text }}
        </button>
      </details>
      <span v-else>暂无可定位的正文引用。</span>
    </section>
    <div class="reader-grid" :class="{ 'text-mode': textMode && !splitText }">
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
      </nav>
      <div
        v-if="splitText"
        class="original-pane"
        ref="originalPane"
        @mouseup="selectText"
        @scroll.passive="onPdfScroll"
      >
        <p class="small-label">原文段落</p>
        <article
          v-for="block in visibleBlocks"
          :key="block.id"
          :ref="(el) => setBlockElement(block.id, el, sourceElements)"
          :data-block-id="block.id"
          class="reading-block"
          :class="blockClasses(block)"
          @click="!windowHasSelection() && goBlock(block)"
        >
          <span class="block-location"
            >第 {{ block.page || 1 }} 页 · {{ block.type || "正文" }}</span
          >
          <div
            class="source-paragraph"
            @click="clickInlineCitation($event, block)"
            v-html="block.sourceHtml"
          />
        </article>
      </div>
      <div
        ref="pdfPane"
        class="pdf-pane"
        v-show="!textMode"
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
          <div
            v-for="(style, index) in groupHighlights"
            :key="index"
            class="source-highlight"
            :style="style"
          />
        </div>
      </div>
      <div
        ref="translationPane"
        class="translation-pane"
        @mouseup="selectText"
        @scroll.passive="onTranslationScroll"
      >
        <p class="small-label">{{ translation ? "对照译文" : "原文段落" }}</p>
        <article
          v-for="block in visibleBlocks"
          :key="block.id"
          :ref="(element) => setBlockElement(block.id, element)"
          :class="[
            splitText ? 'translation-item' : 'reading-block',
            blockClasses(block),
          ]"
          :data-block-id="block.id"
          @click="!windowHasSelection() && clickParagraph(block, $event)"
        >
          <span class="block-location"
            >第 {{ block.page || 1 }} 页 · {{ block.type || "正文" }}</span
          >
          <span v-if="block.groupIds.length > 1" class="block-location">
            · 对应 {{ block.groupIds.length }} 段原文
          </span>
          <span v-if="block.preservedReason" class="block-location"> · {{ translationReview(block.preservedReason) || "原样保留" }}</span>
          <div
            v-if="!splitText"
            class="source-paragraph"
            @click="clickInlineCitation($event, block)"
            v-html="block.sourceHtml"
          />
          <div
            v-if="block.displayText"
            class="translated-paragraph"
            @click="clickInlineCitation($event, block)"
            v-html="block.translationHtml"
          />
          <p v-else-if="block.translation" class="muted">与同组原文共用译文</p>
          <p v-else-if="translation" class="muted">该段暂无译文</p>
          <div v-if="markers(block).length" class="citation-markers">
            <el-button
              v-for="(marker, index) in markers(block)"
              :key="marker.id || index"
              size="small"
              link
              @click.stop="openMarker(block, marker)"
              >[{{
                marker.label ||
                marker.text ||
                marker.targetReferenceId ||
                marker.referenceId ||
                marker.target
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
        aria-label="取消选段"
        @click="clearSelection"
      >
        ×
      </button>
      <p v-if="selectionIssue" role="alert">{{ selectionIssue }}</p>
      <p v-else-if="readOnly">此修订只读，请从论文库打开最新版本后操作。</p>
      <small>{{ selectionText }}</small>
      <p v-if="reviewSelection">{{ reviewSelection }}。请从原文中选取证据。</p>
      <p v-else-if="sharedSelection">译文对应多段原文。请点击译文定位，再从原文中选取证据。</p>
      <p v-else-if="!choices.length">无法对齐，请在原文段落中重新选取连续文字。</p>
      <label v-if="choices.length > 1"
        >核对原句与位置
        <select aria-label="选择对应原文" v-model="choice">
          <option :value="-1">请选择</option>
          <option v-for="(item, i) in choices" :key="i" :value="i">
            第 {{ item.anchor.page || 1 }} 页 · {{ item.anchor.blockId }} · 第
            {{ item.anchor.start + 1 }} 字 · {{ item.quote.slice(0, 40) }}
          </option>
        </select>
      </label>
      <p v-if="chosen?.translation">对应原文 · {{ chosen.quote }}</p>
      <p v-if="selectionBusy || selectionResult">
        {{ selectionBusy ? "翻译中…" : selectionResult }}
      </p>
      <div class="selection-actions">
        <el-button
          v-if="!textFile"
          size="small"
          :disabled="!chosen || !canReview"
          @click="openReview(chosen)"
          >核对解析</el-button
        >
        <el-button
          size="small"
          :disabled="readOnly || !chosen"
          @click="sendPassage('ask')"
          >提问</el-button
        >
        <el-button
          size="small"
          :disabled="readOnly || !chosen"
          type="primary"
          @click="sendPassage('verify')"
          >核验选段</el-button
        >
        <el-button
          size="small"
          :disabled="readOnly || !chosen"
          @click="sendPassage('save')"
          >存摘录</el-button
        >
        <el-button
          size="small"
          :disabled="selectionBusy || readOnly || Boolean(selectionIssue)"
          @click="translateSelection(selectionText)"
          >翻译选段</el-button
        >
      </div>
    </div>
    <RegionReview
      v-if="review"
      :project-id="projectId"
      :paper="paper"
      :structure="structure"
      :initial="review"
      :page-count="pageCount"
      @close="review = null"
      @updated="onReviewUpdated"
    />
  </section>
</template>

<script setup>
import { readerOutline } from "./readerOutline.js";
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import * as pdfjs from "pdfjs-dist";
import workerUrl from "pdfjs-dist/build/pdf.worker.min.js?url";
import { authorizedBlob, downloadText, request } from "./api.js";
import {
  passages,
  resolveLocation,
  boxCorners as normalizedBox,
} from "./researchHandoff.js";
import {
  citationMatches,
  blockedTranslationNotice,
  translationReview,
  exportCheck,
  libraryMatches,
  readingGroups,
  readingKey,
  readOnlyEdition,
  restorePosition,
  scrollCandidates,
  selectionError,
  translationMarkdown,
  zoomLevels,
} from "./readerState.js";
import { renderMarkdown } from "./markdown.js";
import RegionReview from "./RegionReview.vue";

pdfjs.GlobalWorkerOptions.workerSrc = workerUrl;
const props = defineProps({
  accountId: [String, Number],
  projectId: String,
  library: { type: Array, default: () => [] },
  resume: Object,
  canReturn: Boolean,
  paper: Object,
  structure: Object,
  translation: Object,
  translationTask: Object,
  anchor: Object,
});
const emit = defineEmits([
  "translate",
  "passage",
  "review-updated",
  "follow-reference",
  "return-reference",
]);
const targetLanguage = defineModel("language", { type: String, default: "zh" });
const canvas = ref(null),
  textLayer = ref(null),
  pdfPane = ref(null),
  originalPane = ref(null),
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
  backStack = ref([]),
  referenceId = ref(""),
  referenceChoices = ref([]),
  ambiguity = ref([]);
const selectionText = ref(""),
  selectionResult = ref(""),
  selectionBusy = ref(false);
const blocks = computed(
  () => props.structure?.blocks || props.paper?.blocks || [],
);
const groups = computed(() => readingGroups(blocks.value, props.translation));
const pairedBlocks = computed(() => groups.value.blocks);
const exportWarnings = computed(() =>
  props.translation ? exportCheck(groups.value) : [],
);
const byId = computed(
  () => new Map(pairedBlocks.value.map((block) => [block.id, block])),
);
const activeGroup = computed(
  () => byId.value.get(activeBlock.value)?.groupIds || [],
);
const selectionIssue = computed(() =>
  selectionText.value ? selectionError(selectionText.value) : "",
);
function blockClasses(block) {
  return {
    active: block.id === activeBlock.value,
    aligned:
      activeGroup.value.length > 1 && activeGroup.value.includes(block.id),
  };
}
const translationPending = computed(() =>
  ["QUEUED", "RUNNING"].includes(props.translationTask?.status),
);
const translationStatus = computed(() => {
  const task = props.translationTask;
  if (!task) return "";
  if (translationPending.value)
    return `全文翻译 ${task.progress || 0}% · ${task.step || "等待处理"}`;
  if (props.translation) return "";
  if (task.status === "PARTIAL") return blockedTranslationNotice(task);
  if (task.status === "FAILED")
    return task.error || "翻译未完成，可在科研任务中重试。";
  if (task.status === "CANCELLED") return "翻译已取消";
  return "";
});
const visibleBlocks = computed(() =>
  pairedBlocks.value
    .filter((block) => Number(block.page || 1) === Number(page.value))
    .map((block) => ({
      ...block,
      sourceHtml: paragraphHtml(block, block.text),
      translationHtml: block.displayText
        ? paragraphHtml(block, block.displayText, true)
        : "",
    })),
);
const sections = computed(
  () => readerOutline(props.structure?.sections || props.paper?.sections || [], blocks.value),
);
const references = computed(
  () => props.structure?.references || props.paper?.references || [],
);
const blockElements = new Map(),
  sourceElements = new Map();
const storageError = ref("");
let document = null,
  renderTask = null,
  loadSequence = 0,
  renderSequence = 0,
  navigating = false,
  initialized = false,
  saveTimer = null,
  hoverTimer = null,
  selectionSequence = 0,
  viewport = null;

function setBlockElement(id, element, elements = blockElements) {
  if (element) elements.set(String(id), element);
  else elements.delete(String(id));
}
const markerIndex = computed(() => {
  const groups = new Map();
  for (const marker of props.structure?.citationMarkers ||
    props.paper?.citationMarkers ||
    []) {
    if (!groups.has(marker.blockId)) groups.set(marker.blockId, []);
    groups.get(marker.blockId).push(marker);
  }
  return groups;
});
function markers(block) {
  return (
    block.citations ||
    block.referenceMarkers ||
    markerIndex.value.get(block.id) ||
    []
  );
}
// The translation is rendered once at the start of a group. Its citations may
// originate on any of the physical lines, including a continuation line.
function inlineCitations(block, translated) {
  const source = translated
    ? block.groupIds.map((id) => byId.value.get(id)).filter(Boolean)
    : [block];
  return source.flatMap((line) =>
    markers(line).map((marker) => ({ line, marker })),
  );
}
// Work on sanitized text nodes only. Never interpolate an externally supplied
// title or label into HTML, and leave code, math and existing links intact.
function paragraphHtml(block, text, translated = false) {
  const html = renderMarkdown(text);
  const citations = inlineCitations(block, translated);
  if (!citations.length) return html;
  const doc = window.document;
  const template = doc.createElement("template");
  template.innerHTML = html;
  const root = template.content;
  root
    .querySelectorAll("[data-reader-citation]")
    .forEach((el) => el.removeAttribute("data-reader-citation"));
  const tokens = new Map();
  citations.forEach(({ marker }, index) => {
    const token = marker.text || (marker.label ? "[" + marker.label + "]" : "");
    if (!token) return;
    if (!tokens.has(token)) tokens.set(token, []);
    tokens.get(token).push(index);
  });
  const nodes = [];
  const walker = doc.createTreeWalker(root, NodeFilter.SHOW_TEXT);
  while (walker.nextNode()) {
    const node = walker.currentNode;
    if (!node.parentElement?.closest("a,button,pre,code,.katex"))
      nodes.push(node);
  }
  for (const node of nodes) {
    let rest = node;
    for (;;) {
      let first = -1,
        label = "";
      for (const token of tokens.keys()) {
        const at = rest.data.indexOf(token);
        if (at >= 0 && (first < 0 || at < first)) {
          first = at;
          label = token;
        }
      }
      if (first < 0) break;
      const mention = rest.splitText(first);
      rest = mention.splitText(label.length);
      const button = doc.createElement("button");
      button.type = "button";
      button.dataset.readerCitation = tokens.get(label).join(",");
      button.textContent = label;
      button.setAttribute("aria-label", "查看参考文献 " + label);
      mention.replaceWith(button);
    }
  }
  return template.innerHTML;
}
function clickInlineCitation(event, block) {
  const index = event.target.closest("button[data-reader-citation]")?.dataset
    .readerCitation;
  if (index == null) return;
  event.stopPropagation();
  if (windowHasSelection()) return;
  const translated = event.currentTarget.classList.contains("translated-paragraph");
  const citations = inlineCitations(block, translated);
  const matches = index.split(",").map((i) => citations[Number(i)]).filter(Boolean);
  const ids = [...new Set(matches.map(({ line }) => line.id))];
  if (ids.length > 1) return chooseAlignment(ids);
  const match = matches[0];
  if (match) openMarker(match.line, match.marker);
}
const currentReference = computed(() =>
  references.value.find((item) => item.id === referenceId.value),
);
const contexts = computed(() => {
  const reference = currentReference.value;
  if (!reference) return [];
  return blocks.value.filter(
    (block) =>
      block.type !== "reference" &&
      markers(block).some(
        (marker) => citationMatches(marker, [reference]).length,
      ),
  );
});
const relatedPapers = computed(() =>
  currentReference.value
    ? libraryMatches(currentReference.value, props.library, props.paper.id)
    : [],
);
const referenceQuery = computed(() => {
  const ref = currentReference.value;
  return ref && (ref.arxivId || ref.doi || ref.title || ref.raw || "").trim();
});
const textFile = computed(() =>
  /\.(txt|md)$/i.test(props.paper.filename || props.paper.fileRef),
);
const textMode = computed(
  () => textFile.value || Boolean(error.value && blocks.value.length),
);
const splitText = computed(() => textMode.value && Boolean(props.translation));
const sourcePane = computed(() =>
  splitText.value ? originalPane.value : pdfPane.value,
);
const zoom = ref(
  zoomLevels.includes(props.anchor?.zoom) ? props.anchor.zoom : 1,
);
const locationMessage = ref("");
const edition = computed(() => ({
  id: props.paper.id,
  parseRevision:
    props.structure?.requestedRevision ??
    props.structure?.parseRevision ??
    props.paper.parseRevision,
}));
const review = ref(null),
  pendingReview = ref(null);
const readOnly = computed(
  () =>
    pendingReview.value != null ||
    readOnlyEdition(props.paper, props.structure) ||
    (props.anchor?.parseRevision &&
      props.anchor.parseRevision !== edition.value.parseRevision),
);
const canReview = computed(
  () =>
    !readOnly.value &&
    !loading.value &&
    !props.paper.archived &&
    !props.structure?.requestedRevision &&
    !props.structure?.snapshotId &&
    props.structure?.parseRevision > 0 &&
    props.structure.parseRevision === props.paper.parseRevision &&
    ["READY", "PARTIAL"].includes(props.structure.status || props.paper.status),
);
function openReview(selected) {
  if (!canReview.value) return;
  const block =
    selected && blocks.value.find((b) => b.id === selected.anchor.blockId);
  review.value = {
    page: selected?.anchor.page || page.value,
    quote: selected?.quote || "",
    bbox: normalizedBox(block?.bbox),
    parseRevision: edition.value.parseRevision,
  };
  clearHover();
  clearSelection();
}
function onReviewUpdated(receipt) {
  review.value = null;
  pendingReview.value = receipt;
  locationMessage.value =
    "关键词索引已更新。当前原文仍为修订 " +
    edition.value.parseRevision +
    "，可手动切换至新修订。";
}
function switchReview() {
  if (pendingReview.value) emit("review-updated", pendingReview.value);
}
watch(
  () => props.structure?.parseRevision,
  (revision) => {
    if (pendingReview.value?.parseRevision === revision)
      pendingReview.value = null;
  },
);
function prepareText() {
  pageCount.value = blocks.value.reduce(
    (max, b) => Math.max(max, Number(b.page) || 1),
    1,
  );
  pdfReady.value = blocks.value.length > 0;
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
    if (textFile.value) return;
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
      await enterReader();
    }
  } catch (failure) {
    if (sequence === loadSequence)
      error.value =
        failure.message || "PDF无法显示。可以在论文库下载原件核验。";
  } finally {
    if (sequence === loadSequence) {
      loading.value = false;
      if (textMode.value) {
        prepareText();
        await nextTick();
        await enterReader();
      }
    }
  }
}
async function render() {
  if (textMode.value || !document || !canvas.value) return;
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
    viewport = pdfPage.getViewport({
      scale: (available * zoom.value) / original.width,
    });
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
const expectedScroll = new WeakMap();
// Ignore only a scroll that lands at our own requested offset. A new wheel or
// touch gesture in the other pane can take over immediately, without a timer.
function scrollToPane(pane, top, left = pane?.scrollLeft || 0) {
  if (!pane) return;
  pane.scrollTop = Math.max(0, top);
  pane.scrollLeft = Math.max(0, left);
  expectedScroll.set(pane, [pane.scrollTop, pane.scrollLeft]);
}
function manualScroll(pane) {
  if (!pane || navigating || !initialized || loading.value || !pdfReady.value)
    return false;
  const expected = expectedScroll.get(pane);
  expectedScroll.delete(pane);
  return (
    !expected ||
    expected[0] !== pane.scrollTop ||
    expected[1] !== pane.scrollLeft
  );
}
function position(blockId = activeBlock.value) {
  return {
    page: page.value,
    zoom: zoom.value,
    blockId: blockId || "",
    sourceTop: sourcePane.value?.scrollTop || 0,
    sourceLeft: sourcePane.value?.scrollLeft || 0,
    sideTop: translationPane.value?.scrollTop || 0,
    sideLeft: translationPane.value?.scrollLeft || 0,
  };
}
const storageKey = computed(() =>
  readingKey(
    props.accountId,
    props.projectId,
    edition.value.id,
    edition.value.parseRevision,
  ),
);
function rememberPosition() {
  clearTimeout(saveTimer);
  // Source/evidence and citation detours must never replace normal reading.
  if (
    !storageKey.value ||
    !initialized ||
    !pdfReady.value ||
    navigating ||
    (props.anchor && !props.anchor.reviewPage) ||
    props.structure?.requestedRevision
  )
    return;
  try {
    const current = backStack.value[0]?.position || position();
    localStorage.setItem(storageKey.value, JSON.stringify({...current, savedAt:new Date().toISOString()}));
  } catch {
    storageError.value = "浏览器无法保存阅读位置，请检查本机存储空间。";
  }
}
function scheduleSave() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(rememberPosition, 180);
}
function readPosition() {
  if (!storageKey.value) return null;
  try {
    return restorePosition(
      JSON.parse(localStorage.getItem(storageKey.value)),
      blocks.value,
      pageCount.value,
    );
  } catch {
    storageError.value = "上次阅读位置不可用，已从首页打开。";
    return null;
  }
}
function sourceRect(block) {
  const box = normalizedBox(block.bbox);
  if (!box || !viewport || textMode.value) return null;
  const normalized =
    block.coordinateSystem === "normalized" ||
    box.every((n) => n >= 0 && n <= 1);
  const x = normalized ? viewport.width : viewport.scale;
  const y = normalized ? viewport.height : viewport.scale;
  if (box[2] * x > viewport.width || box[3] * y > viewport.height) return null;
  return {
    left: box[0] * x,
    top: box[1] * y,
    width: (box[2] - box[0]) * x,
    height: (box[3] - box[1]) * y,
  };
}
function markBlock(block) {
  activeBlock.value = block?.id || "";
  const rect = block && sourceRect(block);
  highlight.value = rect
    ? {
        top: rect.top + "px",
        left: rect.left + "px",
        width: rect.width + "px",
        height: rect.height + "px",
      }
    : null;
  return rect;
}
const groupHighlights = computed(() => {
  if (!highlight.value || activeGroup.value.length < 2) return [];
  return visibleBlocks.value
    .filter(
      (b) => b.id !== activeBlock.value && activeGroup.value.includes(b.id),
    )
    .map(sourceRect)
    .filter(Boolean)
    .map((r) => ({
      top: r.top + "px",
      left: r.left + "px",
      width: r.width + "px",
      height: r.height + "px",
    }));
});

let movement = 0;
async function goPage(number) {
  if (!pdfReady.value) return;
  const step = ++movement;
  navigating = true;
  clearSelection();
  clearHover();
  ambiguity.value = [];
  page.value = Math.max(
    1,
    Math.min(pageCount.value, Math.trunc(Number(number) || 1)),
  );
  markBlock(null);
  await nextTick();
  await render();
  if (step !== movement) return;
  scrollToPane(translationPane.value, 0, 0);
  scrollToPane(sourcePane.value, 0, 0);
  navigating = false;
  scheduleSave();
}
async function changeZoom() {
  const step = ++movement;
  navigating = true;
  await render();
  if (step !== movement) return;
  navigating = false;
  const current = byId.value.get(activeBlock.value);
  if (current) await goBlock(current, false);
  scheduleSave();
}
function alignSide(block) {
  const id = byId.value.get(block.id)?.displayBlockId ?? block.id;
  const element = blockElements.get(String(id));
  if (element) scrollToPane(translationPane.value, element.offsetTop - 24);
}
function alignSource(block, rect) {
  if (splitText.value) {
    const element = sourceElements.get(String(block.id));
    if (element) scrollToPane(originalPane.value, element.offsetTop - 24);
  } else if (rect && pdfPane.value) {
    const pane = pdfPane.value;
    const left = (pdfFrame.value?.offsetLeft || 0) + rect.left;
    const outside =
      left < pane.scrollLeft ||
      left + rect.width > pane.scrollLeft + pane.clientWidth;
    scrollToPane(
      pane,
      (pdfFrame.value?.offsetTop || 0) + rect.top - 50,
      outside ? left - 24 : pane.scrollLeft,
    );
  }
}
async function goBlock(block, syncSide = true) {
  if (!pdfReady.value || !block) return;
  const target = Number(block.page || block.pageNo || 1);
  if (target !== page.value) await goPage(target);
  if (target !== page.value || navigating) return;
  ambiguity.value = [];
  if (syncSide) alignSide(block);
  alignSource(block, markBlock(block));
  scheduleSave();
}
function goSection(section) {
  const block = byId.value.get(section.blockId || section.id);
  if (block) goBlock(block);
  else goPage(section.page || section.pageNo || 1);
}
async function restoreFrame(frame) {
  const current = restorePosition(
    frame.position,
    blocks.value,
    pageCount.value,
  );
  if (!current) {
    locationMessage.value = "原位置与当前版本不一致，请重新核对。";
    return;
  }
  const repaint = zoom.value !== current.zoom;
  zoom.value = current.zoom;
  if (current.page !== page.value || repaint) await goPage(current.page);
  referenceId.value = frame.referenceId || "";
  referenceChoices.value = [];
  ambiguity.value = [];
  markBlock(byId.value.get(current.blockId));
  await nextTick();
  scrollToPane(sourcePane.value, current.sourceTop, current.sourceLeft);
  scrollToPane(translationPane.value, current.sideTop, current.sideLeft);
}
function captureFrame(blockId) {
  return { position: position(blockId), referenceId: referenceId.value };
}
function followReference(paperId) {
  emit("follow-reference", {
    paperId,
    query: paperId ? "" : referenceQuery.value,
    state: {
      ...captureFrame(),
      revision: edition.value.parseRevision,
      backStack: backStack.value,
      linked: linked.value,
    },
  });
}
async function goReference(reference) {
  if (!pdfReady.value || navigating) return;
  backStack.value.push(captureFrame());
  referenceId.value = reference.id;
  referenceChoices.value = [];
  const block = byId.value.get(
    reference.blockId ||
      reference.source?.blockId ||
      reference.anchor?.blockId ||
      reference.sourceBlockIds?.[0],
  );
  if (block) await goBlock(block);
  else if (reference.page || reference.source?.page)
    await goPage(reference.page || reference.source.page);
}
function goContext(block) {
  backStack.value.push(captureFrame());
  referenceId.value = "";
  goBlock(block);
}
function openMarker(block, marker) {
  if (!pdfReady.value || navigating) return;
  const candidates = citationMatches(marker, references.value);
  if (!candidates.length) {
    locationMessage.value = "此处引文没有可唯一核对的书目，请查看参考文献。";
    return;
  }
  markBlock(block);
  if (candidates.length === 1) goReference(candidates[0]);
  else referenceChoices.value = candidates;
}
function goBack() {
  if (navigating) return;
  const frame = backStack.value.pop();
  if (frame) restoreFrame(frame);
  else if (props.canReturn) emit("return-reference");
}
function confirmAlignment(id) {
  const block = ambiguity.value.find((item) => String(item.id) === id);
  if (block) goBlock(block);
}
function chooseAlignment(ids) {
  // A scroll used to reveal the clicked translation may still be queued.
  // Ignore only those exact offsets. A new gesture can take over immediately.
  for (const pane of [sourcePane.value, translationPane.value]) {
    if (pane) expectedScroll.set(pane, [pane.scrollTop, pane.scrollLeft]);
  }
  ambiguity.value = ids.map((id) => byId.value.get(id)).filter(Boolean);
}
function clickParagraph(block, event) {
  if (
    (splitText.value || event.target.closest(".translated-paragraph")) &&
    block.groupIds.length > 1
  )
    chooseAlignment(block.groupIds);
  else goBlock(block);
}
function offsetRows(elements) {
  return visibleBlocks.value.flatMap((block) => {
    const el = elements.get(String(block.id));
    return el
      ? [
          {
            id: block.id,
            top: el.offsetTop,
            bottom: el.offsetTop + el.offsetHeight,
          },
        ]
      : [];
  });
}
function scrollAligned(ids, fromSource) {
  if (!ids.length) return;
  const block = byId.value.get(ids[0]);
  if (!block) return;
  if (ids.length > 1) return chooseAlignment(ids);
  if (!fromSource && block.groupIds.length > 1)
    return chooseAlignment(block.groupIds);
  ambiguity.value = [];
  const rect = markBlock(block);
  if (fromSource) alignSide(block);
  else alignSource(block, rect);
  scheduleSave();
}
function onTranslationScroll() {
  const pane = translationPane.value;
  if (!manualScroll(pane)) return;
  scheduleSave();
  if (!linked.value) return;
  scrollAligned(
    scrollCandidates(offsetRows(blockElements), pane.scrollTop + 42),
    false,
  );
}
function onPdfScroll() {
  const pane = sourcePane.value;
  if (!manualScroll(pane)) return;
  scheduleSave();
  if (!linked.value) return;
  const rows = splitText.value
    ? offsetRows(sourceElements)
    : visibleBlocks.value.flatMap((block) => {
        const rect = sourceRect(block);
        if (!rect) return [];
        const left = rect.left + (pdfFrame.value?.offsetLeft || 0);
        if (
          left + rect.width < pane.scrollLeft ||
          left > pane.scrollLeft + pane.clientWidth
        )
          return [];
        const top = rect.top + (pdfFrame.value?.offsetTop || 0);
        return [{ id: block.id, top, bottom: top + rect.height }];
      });
  scrollAligned(scrollCandidates(rows, pane.scrollTop + 42), true);
}
watch(linked, () => {
  ambiguity.value = [];
});
async function enterReader() {
  if (initialized || !props.structure || !pdfReady.value) return;
  initialized = true;
  if (props.resume) {
    if (
      Number(props.resume.revision) !== Number(edition.value.parseRevision) ||
      props.structure.requestedRevision
    ) {
      locationMessage.value = "无法确认原解析修订，请核对原文。";
      return;
    }
    backStack.value = [...props.resume.backStack];
    linked.value = props.resume.linked;
    await restoreFrame(props.resume);
  } else if (props.anchor && !props.anchor.citationVisit) {
    await applyAnchor(props.anchor, true);
  } else {
    const saved = readPosition();
    if (saved) await restoreFrame({ position: saved });
  }
}
async function translateSelection(text) {
  if (readOnly.value || !pdfReady.value || selectionBusy.value) return;
  const cleaned = text.trim();
  if (!cleaned) return;
  selectionText.value = cleaned;
  if (selectionError(cleaned)) return;
  const sequence = ++selectionSequence;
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
          blockId: chosen.value?.anchor.blockId,
          parseRevision: edition.value.parseRevision,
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
const reviewSelection = ref(""),
  sharedSelection = ref(false),
  choices = ref([]),
  choice = ref(-1);
const chosen = computed(() => choices.value[choice.value]);
function windowHasSelection() {
  return Boolean(window.getSelection()?.toString().trim());
}
function selectText(event) {
  clearHover();
  if (!pdfReady.value) return;
  const selection = window.getSelection();
  const selected = selection?.toString().trim();
  if (!selected) return;
  clearSelection();
  selectionText.value = selected;
  // A drag can end in a margin, over another paragraph or in the other pane.
  // Derive the origin from the selected range, never from the release target.
  if (selection.rangeCount !== 1) return;
  const range = selection.getRangeAt(0);
  const start = range.startContainer;
  const element = start.nodeType === Node.ELEMENT_NODE ? start : start.parentElement;
  const origin = element?.closest(".translated-paragraph,.source-paragraph,.textLayer");
  if (!origin || !event.currentTarget.contains(origin) || !origin.contains(range.endContainer))
    return;
  const translated = origin.classList.contains("translated-paragraph");
  const blockId = origin.closest("[data-block-id]")?.dataset.blockId;
  // The same words may also appear in an unrelated single-block translation.
  if (translated) {
    reviewSelection.value = translationReview(byId.value.get(blockId)?.preservedReason);
    if (reviewSelection.value) return;
  }
  if (translated && byId.value.get(blockId)?.groupIds.length > 1) {
    sharedSelection.value = true;
    return;
  }
  choices.value = passages(
    edition.value,
    translated
      ? pairedBlocks.value.filter((block) => !translationReview(block.preservedReason))
      : pairedBlocks.value,
    selected,
    translated
      ? { translated: true }
      : blockId
        ? { blockId }
        : { page: page.value },
  );
  choice.value = choices.value.length === 1 ? 0 : -1;
}
function sendPassage(action) {
  if (chosen.value && !readOnly.value)
    emit("passage", { action, ...chosen.value, zoom: zoom.value });
}
function hoverText(event) {
  clearHover();
  if (
    readOnly.value ||
    event.target.parentElement !== textLayer.value ||
    !event.altKey
  )
    return;
  const value = event.target.textContent;
  if (value?.trim())
    hoverTimer = setTimeout(() => {
      clearSelection();
      translateSelection(value);
    }, 650);
}
function clearHover() {
  clearTimeout(hoverTimer);
}
function clearSelection() {
  ++selectionSequence;
  sharedSelection.value = false;
  reviewSelection.value = "";
  choices.value = [];
  choice.value = -1;
  selectionText.value = "";
  selectionResult.value = "";
  selectionBusy.value = false;
}
function exportTranslation() {
  downloadText(
    translationMarkdown(groups.value, exportWarnings.value),
    (props.paper.title || "论文") + "-译文.md",
  );
}
window.addEventListener("pagehide", rememberPosition);
watch(
  () => props.paper?.id,
  () => {
    if (props.paper?.id) nextTick(load);
  },
  { immediate: true },
);
watch(targetLanguage, clearSelection);
watch(
  () => props.paper.parseRevision,
  () => {
    clearSelection();
    if (pendingReview.value) return;
    if (!props.anchor?.parseRevision) {
      highlight.value = null;
      locationMessage.value = "解析版本已变更，请重新打开原件。";
      pdfReady.value = false;
    }
  },
);
async function applyAnchor(anchor, initializing = false) {
  if (
    anchor?.reviewPage &&
    props.structure &&
    (!loading.value || initializing) &&
    anchor.parseRevision === props.structure.parseRevision &&
    document &&
    !error.value
  ) {
    pdfReady.value = true;
    await goPage(anchor.page);
    locationMessage.value =
      "已切换至修订 " + anchor.parseRevision + " · 第 " + page.value + " 页";
    return;
  }
  if (!anchor || !pdfReady.value || (loading.value && !initializing)) return;
  // A saved translation task may identify only an edition without a passage.
  if (!(
    anchor.blockId ||
    anchor.sourceBlockIds?.length ||
    anchor.id ||
    anchor.quote
  )) {
    if (anchor.page) await goPage(anchor.page);
    return;
  }
  if (!props.structure) return;
  highlight.value = null;
  activeBlock.value = "";
  // A legacy response may omit the revision even after an explicit
  // historical request. Show the matching quote for manual inspection only.
  const requested = props.structure.requestedRevision;
  const editionToInspect = requested
    ? { id: props.paper.id, parseRevision: requested }
    : edition.value;
  const { block, error: locationError } = resolveLocation(
    editionToInspect,
    blocks.value,
    {
      ...anchor,
      blockId: anchor.blockId || anchor.sourceBlockIds?.[0] || anchor.id,
    },
  );
  if (requested) {
    if (block && anchor.quote) {
      await goPage(block.page || 1);
      activeBlock.value = block.id;
    }
    locationMessage.value =
      "定位待核。历史响应未提供解析修订，不能自动确认坐标。请手动核对原句。";
    return;
  }
  if (locationError) {
    locationMessage.value = locationError;
    return;
  }
  await goBlock(block);
  locationMessage.value = highlight.value
    ? ""
    : "已定位到第 " +
      (block.page || 1) +
      " 页，暂无可靠坐标。原文 · " +
      (anchor.quote || block.text);
}
watch(
  () => props.structure,
  async () => {
    clearSelection();
    if (textMode.value) prepareText();
    await nextTick();
    if (!loading.value) await enterReader();
  },
);
onBeforeUnmount(() => {
  window.removeEventListener("pagehide", rememberPosition);
  rememberPosition();
  initialized = false;
  ++movement;
  ++selectionSequence;
  ++loadSequence;
  ++renderSequence;
  clearHover();
  if (renderTask) renderTask.cancel();
  document?.destroy();
});
</script>
<style scoped>
:deep(button[data-reader-citation]) {
  padding: 0 2px;
  border: 0;
  background: #e8f3df;
  color: #285634;
  cursor: pointer;
  font: inherit;
  text-decoration: underline;
}
.edition,
.reader-prompt,
.reference-detail {
  color: #405b37;
  font-size: 12px;
}
.reader-prompt,
.reference-detail {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 12px 16px;
  background: #f4f8f1;
  overflow-wrap: anywhere;
  border-bottom: 1px solid var(--border);
}
.reader-prompt select {
  max-width: 100%;
  min-width: 0;
}
.reader-prompt button,
.reference-detail button {
  background: white;
  color: #375e43;
  border: 1px solid #cbdac5;
  border-radius: 5px;
  padding: 6px 10px;
  text-align: left;
}
.reference-detail {
  max-height: 200px;
  overflow: auto;
}
.reference-detail details {
  width: 100%;
}
.reference-detail summary {
  cursor: pointer;
}
.reference-detail details button {
  display: block;
  margin-top: 6px;
  line-height: 1.5;
}
.original-pane {
  position: relative;
  overflow: auto;
  padding: 22px 24px;
}
.translation-item {
  cursor: pointer;
  padding: 12px 10px;
  margin: 0 -10px 10px;
  border: 1px solid transparent;
  border-radius: 5px;
}
.translation-item.active,
.aligned {
  background: #eff6e9;
  border-color: #c8ddba;
}
.reader-grid.text-mode {
  grid-template-columns: minmax(0, 1fr);
}
@media (max-width: 760px) {
  .original-pane {
    max-height: 60vh;
  }
}
.storage-message,
.translation-warning,
.location-message {
  padding: 8px 16px;
  color: #75541e;
  background: #fffaeb;
  overflow-wrap: anywhere;
}
.selection-actions {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin-top: 12px;
}
.selection-actions .el-button {
  margin: 0;
}
.selection-card {
  overflow-wrap: anywhere;
}
.selection-card small {
  overflow-y: auto;
  max-height: 5em;
}
.selection-card select {
  max-width: 100%;
}
@media (min-width: 1060px) {
  .reader-grid.text-mode {
    grid-template-columns: 170px minmax(0, 1fr);
  }
}
</style>
