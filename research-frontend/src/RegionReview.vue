<template>
  <el-dialog
    :model-value="true"
    append-to-body
    width="min(1280px, 96vw)"
    top="3vh"
    title="核对解析"
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    :show-close="!saving"
    @close="close"
  >
    <div class="review-head">
      <strong>{{ paper.title || paper.filename }}</strong>
      <span>修订 {{ initial.parseRevision }}</span>
      <el-button
        size="small"
        :disabled="busy || page <= 1"
        @click="load(page - 1)"
        >上一页</el-button
      >
      <el-input-number
        :model-value="page"
        :min="1"
        :max="pageCount"
        controls-position="right"
        aria-label="核对页码"
        size="small"
        :disabled="busy"
        @change="load"
      />
      <span>/ {{ pageCount }}</span>
      <el-button
        size="small"
        :disabled="busy || page >= pageCount"
        @click="load(page + 1)"
        >下一页</el-button
      >
    </div>
    <div v-if="stale" role="alert" class="notice">
      修订已变，请关闭核对窗口，重新打开文献。
    </div>
    <div v-if="loading" class="notice" role="status">正在读取原页与文字…</div>
    <div class="review-panes" v-else-if="source && !stale">
      <div class="original">
        <div class="controls">
          <strong>第 {{ page }} 页原图</strong>
          <span>拖动框选待补正区域</span>
          <select aria-label="原页缩放" v-model.number="zoom">
            <option :value="100">适合宽度</option>
            <option :value="150">150%</option>
            <option :value="200">200%</option>
          </select>
        </div>
        <div class="scroll-frame">
          <div
            class="page-image"
            ref="frame"
            :style="{ width: zoom + '%' }"
            @pointerdown="begin"
            @pointermove="move"
            @pointerup="finish"
            @pointercancel="resetBox"
          >
            <img
              :src="imageUrl"
              :alt="'第 ' + page + ' 页原图'"
              draggable="false"
            />
            <div v-if="box" class="region" :style="overlay"></div>
          </div>
        </div>
      </div>
      <div class="review-side">
        <div class="controls">
          <strong>{{ layout }}</strong>
          <span>{{ method }}</span>
          <span v-if="source.needsReview" class="notice">待核对</span>
        </div>
        <details>
          <summary>
            本页结构 ·
            {{ groups.filter((g) => g.items.length).length }} 类有内容
          </summary>
          <p>未提取的项目可能本页没有，请对照原图检查缺失块。</p>
          <div v-for="g in groups" :key="g.label" class="field">
            <strong>{{ g.label }}</strong>
            <span v-if="!g.items.length" class="faint">本页未提取</span>
            <div v-else>
              <p v-for="(s, i) in g.items" :key="i">{{ s }}</p>
            </div>
          </div>
        </details>
        <details v-if="source.repairs?.length">
          <summary>本页补正记录 · {{ source.repairs.length }}</summary>
          <div v-for="item in source.repairs" :key="item.id">
            <button class="locate" :disabled="busy" @click="locate(item.bbox)">
              修订 {{ item.parseRevision + 1 }} · {{ methods[item.mode] }} ·
              定位原图
            </button>
            <p>
              <del>{{ item.oldText }}</del> <ins>{{ item.newText }}</ins>
            </p>
          </div>
        </details>
        <h3>框选补识别</h3>
        <p>在下方选中要替换的文字，或单击设置插入点。请核对自动匹配的行。</p>
        <textarea
          ref="editor"
          rows="5"
          readonly
          :value="source.text"
          aria-label="本页旧文本"
          placeholder="本页暂无解析文字，可框选补入内容。"
          :disabled="busy"
          @select="selectRange"
          @click="selectRange"
          @keyup="selectRange"
        ></textarea>
        <div class="controls">
          <span>{{
            start === end
              ? "在第 " + start + " 字后插入"
              : "替换 " + (end - start) + " 个字符"
          }}</span>
          <button
            class="locate"
            :disabled="busy"
            @click="setRange(source.text.length, source.text.length)"
          >
            改为页末补入
          </button>
          <button class="locate" :disabled="!box || busy" @click="resetBox">
            清除框选
          </button>
        </div>
        <div class="controls">
          <label
            >处理方式
            <select v-model="mode" :disabled="busy" aria-label="处理方式">
              <option v-for="(label, key) in methods" :key="key" :value="key">
                {{ label }}
              </option>
            </select>
          </label>
        </div>
        <textarea
          v-if="mode === 'MANUAL'"
          v-model="manual"
          :disabled="busy"
          rows="3"
          maxlength="20000"
          placeholder="对照左侧原图，输入核对后的文字"
          aria-label="人工补录内容"
        ></textarea>
        <label class="controls"
          ><input
            type="checkbox"
            v-model="numberedReference"
            :disabled="busy"
          />
          选区为一条带编号参考文献（如 [36]）</label
        >
        <label v-if="mode === 'CONFIGURED'" class="notice">
          <input type="checkbox" v-model="allowed" :disabled="busy" />
          仅本次同意把框选图像发送给已配置的 OCR 服务。服务可能在外部网络。
        </label>
        <div v-if="!preview" class="controls">
          <el-button
            type="primary"
            :disabled="!canPreview"
            :loading="recognizing"
            @click="recognize"
          >
            {{ mode === "MANUAL" ? "预览补录" : "预览识别" }}
          </el-button>
          <span v-if="!box">请先在原图框选</span>
        </div>
        <div class="comparison" v-if="preview">
          <strong>旧文本</strong>
          <p>{{ preview.oldText || "此处插入，不替换原文" }}</p>
          <strong>{{ mode === "MANUAL" ? "人工补录" : "新识别" }}</strong>
          <p>{{ preview.newText }}</p>
          <strong>差异</strong>
          <p>
            {{ diff.prefix }}<del>{{ diff.removed }}</del
            ><ins>{{ diff.added }}</ins
            >{{ diff.suffix }}
          </p>
          <button
            v-if="mode !== 'MANUAL'"
            :disabled="busy"
            class="locate"
            @click="editRecognition"
          >
            转为人工修正
          </button>
        </div>
      </div>
    </div>
    <template #footer>
      <div class="review-foot">
        <span v-if="error" class="notice" role="alert">{{ error }}</span>
        <span v-else role="status">{{
          saving
            ? "正在创建修订并重建关键词索引…"
            : "确认后生成新修订，历史证据保留原锚点。"
        }}</span>
        <div>
          <el-button :disabled="saving" @click="close">取消</el-button>
          <el-button
            type="primary"
            :disabled="!canSubmit"
            :loading="saving"
            @click="confirm"
            >确认修订</el-button
          >
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<script setup>
import {
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
  ref,
  watch,
} from "vue";
import { authorizedBlob, request } from "./api.js";
import {
  canConfirmRegion,
  changedFragment,
  rangeForBox,
  reviewGroups,
  selectionBox,
} from "./regionReview.js";

const props = defineProps({
  projectId: String,
  paper: Object,
  structure: Object,
  initial: Object,
  pageCount: Number,
});
const emit = defineEmits(["close", "updated"]);
const page = ref(props.initial.page),
  source = ref(null),
  imageUrl = ref(""),
  frame = ref(null),
  editor = ref(null);
const zoom = ref(100),
  box = ref(null),
  preview = ref(null),
  start = ref(0),
  end = ref(0),
  error = ref("");
const loading = ref(false),
  recognizing = ref(false),
  saving = ref(false),
  invalid = ref(false);
const mode = ref("LOCAL"),
  manual = ref(""),
  allowed = ref(false),
  numberedReference = ref(false);
const methods = {
  LOCAL: "本地 OCR（英文）",
  MANUAL: "人工补录",
  CONFIGURED: "已配置的 OCR",
};
let drag = null,
  sequence = 0,
  closed = false;
const stale = computed(
  () =>
    invalid.value ||
    props.paper.parseRevision !== props.initial.parseRevision ||
    props.structure?.parseRevision !== props.initial.parseRevision ||
    props.paper.archived,
);
const layout = computed(
  () =>
    ({ SINGLE: "单栏候选", DOUBLE: "双栏候选", UNKNOWN: "栏位待核对" })[
      source.value?.layout
    ],
);
const method = computed(() => {
  if (source.value?.status === "FAILED")
    return source.value.repairs?.length ? "仅选区有补正，整页未识别" : "整页未识别";
  if (source.value?.status === "BLANK") return "空白页";
  return ({ PDF_TEXT: "PDF 文字层", DEEPSEEK_OCR: "OCR 解析" })[
    source.value?.method
  ] || "原件";
});
const groups = computed(() => reviewGroups(props.structure, page.value));
const busy = computed(() => loading.value || recognizing.value || saving.value);
const state = computed(() => ({
  paperId: props.paper.id,
  page: page.value,
  parseRevision: props.initial.parseRevision,
  bbox: box.value,
  start: start.value,
  end: end.value,
}));
const canPreview = computed(
  () =>
    box.value &&
    !busy.value &&
    !stale.value &&
    (mode.value !== "MANUAL" || manual.value.trim()) &&
    (mode.value !== "CONFIGURED" || allowed.value),
);
const canSubmit = computed(
  () =>
    !busy.value && !stale.value && canConfirmRegion(preview.value, state.value),
);
const diff = computed(() =>
  changedFragment(preview.value.oldText, preview.value.newText),
);
const overlay = computed(() => {
  const [x, y, r, b] = box.value.map((v) => (v * 100) / 999);
  return {
    left: x + "%",
    top: y + "%",
    width: r - x + "%",
    height: b - y + "%",
  };
});
function route(n = page.value) {
  return (
    "/projects/" + props.projectId + "/papers/" + props.paper.id + "/pages/" + n
  );
}
function receipt(p) {
  return {
    previewId: p.previewId,
    bbox: p.bbox,
    parseRevision: p.parseRevision,
  };
}
function discard(p) {
  if (p)
    request(route(p.page) + "/review/cancel", {
      method: "POST",
      body: receipt(p),
    }).catch(() => {});
}
function invalidate() {
  discard(preview.value);
  preview.value = null;
  allowed.value = false;
  error.value = "";
}
watch([mode, manual, numberedReference], invalidate, { flush: "sync" });
function resetBox() {
  if (busy.value) return;
  drag = null;
  box.value = null;
  invalidate();
}
function begin(e) {
  if (busy.value || e.button !== 0 || !e.isPrimary) return;
  resetBox();
  drag = [e.clientX, e.clientY];
  frame.value.setPointerCapture(e.pointerId);
}
function move(e) {
  if (drag && e.isPrimary)
    box.value = selectionBox(frame.value.getBoundingClientRect(), drag, [
      e.clientX,
      e.clientY,
    ]);
}
function finish(e) {
  if (!drag || !e.isPrimary) return;
  move(e);
  drag = null;
  const found = rangeForBox(source.value.ranges, box.value);
  if (found) setRange(found.start, found.end);
}
function locate(bbox) {
  if (busy.value) return;
  invalidate();
  box.value = bbox;
  nextTick(() =>
    frame.value
      ?.querySelector(".region")
      ?.scrollIntoView({ block: "center", inline: "nearest" }),
  );
}
function setRange(a, b) {
  if (start.value !== a || end.value !== b) invalidate();
  start.value = a;
  end.value = b;
  editor.value?.setSelectionRange(a, b);
}
function selectRange(e) {
  if (busy.value || !editor.value) return;
  const a = e.target.selectionStart,
    b = e.target.selectionEnd;
  if (a !== start.value || b !== end.value) setRange(a, b);
}
async function load(n) {
  if (!n || busy.value) return;
  const ticket = ++sequence;
  resetBox();
  if (imageUrl.value) URL.revokeObjectURL(imageUrl.value);
  imageUrl.value = "";
  manual.value = "";
  numberedReference.value = false;
  page.value = n;
  loading.value = true;
  source.value = null;
  try {
    const [description, image] = await Promise.all([
      request(route() + "/review?parseRevision=" + props.initial.parseRevision),
      authorizedBlob(route() + "/image"),
    ]);
    if (ticket !== sequence) return;
    source.value = description;
    imageUrl.value = URL.createObjectURL(image);
    loading.value = false;
    await nextTick();
    const { quote, bbox } = props.initial;
    const offset =
      n === props.initial.page && quote ? description.text.indexOf(quote) : -1;
    if (offset >= 0 && offset === description.text.lastIndexOf(quote)) {
      setRange(offset, offset + quote.length);
      if (bbox?.every((v) => v >= 0 && v <= 1))
        locate(bbox.map((v) => Math.round(v * 999)));
    } else setRange(description.text.length, description.text.length);
  } catch (failure) {
    if (ticket === sequence) error.value = failure.message;
  } finally {
    if (ticket === sequence) loading.value = false;
  }
}
async function recognize() {
  if (!canPreview.value) return;
  const ticket = ++sequence;
  recognizing.value = true;
  error.value = "";
  try {
    const result = await request(route() + "/review/preview", {
      method: "POST",
      body: {
        ...state.value,
        mode: mode.value,
        insertLine: start.value === end.value,
        numberedReference: numberedReference.value,
        text: mode.value === "MANUAL" ? manual.value : undefined,
        allowExternalOcr: mode.value === "CONFIGURED" && allowed.value,
      },
    });
    if (
      ticket !== sequence ||
      stale.value ||
      !canConfirmRegion(result, state.value)
    )
      return discard(result);
    preview.value = result;
    await nextTick();
    editor.value
      ?.closest(".review-side")
      ?.querySelector(".comparison")
      ?.scrollIntoView({ block: "nearest" });
  } catch (failure) {
    if (ticket === sequence) {
      error.value = failure.message;
      invalid.value = failure.status === 409;
    }
  } finally {
    allowed.value = false;
    recognizing.value = false;
  }
}
function editRecognition() {
  const text = preview.value.newText;
  mode.value = "MANUAL";
  manual.value = text;
}
async function confirm() {
  if (!canSubmit.value) return;
  saving.value = true;
  error.value = "";
  try {
    const result = await request(route() + "/review/confirm", {
      method: "POST",
      body: receipt(preview.value),
    });
    preview.value = null;
    if (!closed) emit("updated", result);
  } catch (failure) {
    invalidate();
    error.value = failure.message;
    invalid.value = failure.status === 409;
  } finally {
    saving.value = false;
  }
}
function close() {
  if (saving.value || closed) return;
  closed = true;
  ++sequence;
  invalidate();
  emit("close");
}
onMounted(() => load(page.value));
onBeforeUnmount(() => {
  closed = true;
  ++sequence;
  if (!saving.value) discard(preview.value);
  if (imageUrl.value) URL.revokeObjectURL(imageUrl.value);
});
</script>

<style scoped>
.review-head,
.review-foot,
.controls {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.review-head {
  margin-bottom: 12px;
}
.review-head strong {
  flex: 1;
  min-width: 120px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.review-foot {
  justify-content: space-between;
  text-align: left;
}
.review-foot > span {
  flex: 1;
  min-width: 190px;
}
.review-panes {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 420px;
  height: calc(90vh - 165px);
  gap: 16px;
  color: #253836;
}
.original {
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: #f1f4f3;
  border-radius: 8px;
}
.controls {
  padding: 9px 0;
  font-size: 13px;
}
.original .controls {
  padding: 10px 12px;
  justify-content: space-between;
}
.scroll-frame,
.review-side {
  overflow: auto;
  overscroll-behavior: contain;
}
.review-side {
  padding-right: 8px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}
.page-image {
  position: relative;
  cursor: crosshair;
  touch-action: none;
  user-select: none;
}
img {
  width: 100%;
  display: block;
  pointer-events: none;
}
.region {
  position: absolute;
  border: 2px solid #106b63;
  box-shadow: 0 0 0 1px white;
  background: #09786e2b;
  pointer-events: none;
}
summary {
  cursor: pointer;
  font-weight: 600;
  color: #116d64;
}
details {
  border-bottom: 1px solid var(--border);
  padding: 10px 0;
}
.field {
  display: grid;
  grid-template-columns: 115px 1fr;
  padding: 4px 0;
  gap: 6px;
}
.notice {
  display: block;
  color: #724a12;
  background: #fff6df;
  padding: 5px 8px;
  border-radius: 5px;
}
.locate {
  color: #0d665e;
  background: transparent;
  border: 0;
  padding: 2px 0;
}
.faint {
  color: #697974;
}
textarea,
select {
  padding: 6px 8px;
  border: 1px solid #ccd8d3;
  border-radius: 6px;
  background: white;
  color: #253836;
}
textarea {
  display: block;
  resize: vertical;
  width: 100%;
  line-height: 1.5;
}
textarea::selection {
  background: #bce8dd;
}
p {
  white-space: pre-wrap;
  margin: 3px 0 9px;
}
h3 {
  margin: 14px 0 4px;
}
.comparison {
  margin-top: 12px;
  padding: 12px;
  background: #f3f7f5;
  border-radius: 8px;
}
del {
  color: #8a3127;
  background: #ffe5e0;
}
ins {
  color: #0b5645;
  background: #d2f3e5;
}
@media (max-width: 780px) {
  .review-panes {
    grid-template-columns: 1fr;
    grid-template-rows: 34vh auto;
    height: auto;
  }
  .review-side {
    padding-right: 0;
  }
  .review-head strong {
    flex-basis: 100%;
  }
}
</style>
