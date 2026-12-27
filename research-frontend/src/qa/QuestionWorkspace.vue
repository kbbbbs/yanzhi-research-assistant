<template>
  <section
    ref="workspace"
    class="page-content question-page qa-workspace"
    data-testid="qa-workspace"
  >
    <div class="page-heading">
      <div>
        <span class="eyebrow">EVIDENCE &amp; COMPARISON</span>
        <h1>问答与对比</h1>
        <p>逐篇查找原文，核对事实与实验条件。</p>
      </div>
      <button
        v-if="readerSource"
        class="qa-link"
        type="button"
        @click="emit('return-passage', readerSource)"
      >
        回到选段
      </button>
    </div>
    <div class="question-card">
      <div class="qa-line">
        <label class="field-label" for="qa-files">文献范围</label>
        <span class="qa-note">已选 {{ ids.length }} / 30 份</span>
      </div>
      <el-select
        id="qa-files"
        :model-value="ids"
        :disabled="locked"
        multiple
        collapse-tags
        collapse-tags-tooltip
        aria-label="文献范围"
        placeholder="选择一篇或多篇论文"
        style="width: 100%"
        @update:model-value="emit('update:selected', $event)"
      >
        <el-option
          v-for="paper of papers"
          :key="paper.id"
          :label="fileTitle(paper.id)"
          :value="paper.id"
          :disabled="!!paper.archived"
        />
      </el-select>
      <blockquote v-if="readerSource?.quote" data-testid="qa-reader-source">
        <b>所选原句 · 第 {{ readerSource.page || readerSource.anchor?.page || "?" }} 页</b><br />
        {{ readerSource.quote }}
      </blockquote>
      <div class="qa-line qa-spaced">
        <label class="field-label" for="qa-question">研究问题</label>
        <span class="qa-note">{{ wordCount }} / 4000 字</span>
      </div>
      <el-input
        id="qa-question"
        :model-value="question"
        type="textarea"
        :rows="3"
        :disabled="locked"
        placeholder="例如，对比所选论文的模型结构、训练设置和实验结果。"
        @update:model-value="emit('update:question', $event)"
      />
      <div class="qa-line qa-spaced">
        <span class="qa-note">{{ inputNote }}</span>
        <div class="qa-buttons">
          <el-button
            data-testid="qa-compare"
            :disabled="locked || !!compareIssue"
            @click="emit('compare', question.trim())"
            >比较论文</el-button
          >
          <el-button
            type="primary"
            data-testid="qa-ask"
            :disabled="locked || !!askIssue"
            @click="emit('ask')"
            >基于所选论文提问</el-button
          >
        </div>
      </div>
    </div>

    <section
      v-if="inProgress || cancelled || failed"
      class="answer-card"
      data-testid="qa-preview"
      :data-run-id="task?.id"
      :data-seq="stream.seq"
      :data-link="stream.link"
    >
      <div class="qa-line">
        <h2 data-testid="qa-status">{{ progressTitle }}</h2>
        <button
          v-if="inProgress"
          class="qa-secondary"
          type="button"
          data-testid="qa-cancel"
          @click="cancelTask"
        >
          取消任务
        </button>
      </div>
      <p v-if="cancelled" class="qa-note">
        {{
          task.status === "CANCELLED" ? "任务已取消。" : "已停止预览，正在核对任务状态。"
        }}未核验内容不会写入草稿。
      </p>
      <template v-else-if="view.failure">
        <p v-if="task?.input?.question" class="qa-prompt">{{ task.input.question }}</p>
        <p class="qa-warning" role="alert" data-testid="qa-generation-error">
          {{ view.failure.message }}
        </p>
        <div v-if="task?.result" class="qa-coverage">
          <details v-for="c in view.coverage" :key="c.label">
            <summary>
              {{ c.label }} <b>{{ c.ids.length }}</b>
            </summary>
            <p v-if="!c.ids.length" class="qa-note">无</p>
            <p v-for="id in c.ids" :key="id" class="qa-note">{{ fileTitle(id) }}</p>
          </details>
        </div>
      </template>
      <p v-else-if="failed" class="qa-warning">
        {{ task?.error?.message || task?.message || "任务未完成，请查看科研任务。" }}
      </p>
      <template v-else-if="isAsk">
        <p v-if="stream.fallback" class="qa-warning">已降级为非流式响应。{{ stream.fallback }}</p>
        <p v-if="stream.incomplete" class="qa-warning" role="status">
          增量已过期或不连续，已清除不完整的预览。请等待核验结果。
        </p>
        <p v-else-if="stream.link === 'reconnecting'" class="qa-warning" role="status">
          预览连接中断，正在从第 {{ stream.seq }} 条事件后续看。
        </p>
        <p v-if="stream.link === 'unavailable'" class="qa-warning">
          预览通道不可用，请核对登录状态。任务结果以终检为准。
        </p>
        <p class="qa-note" role="status">
          {{
            stream.done
              ? "生成已结束，等待终检"
              : stream.text
                ? "以下内容仍可能修正"
                : "正在准备参考原文"
          }}
          <span v-if="stream.firstMs != null"> · 模型首段 {{ stream.firstMs }} 毫秒</span>
          <span v-if="stream.seq"> · 序号 {{ stream.seq }}</span>
        </p>
        <p class="qa-flow" data-testid="qa-preview-text">{{ stream.text }}</p>
        <button type="button" class="qa-action" data-testid="qa-adopt" disabled>预览写入</button>
      </template>
      <p v-else class="qa-note">正在逐篇核对实验条件和来源。</p>
    </section>

    <QuestionComparison
      v-else-if="result?.type?.toLowerCase() === 'comparison'"
      :result="result"
      :file-title="fileTitle"
      @locate="locate"
    />
    <section v-else-if="result" class="answer-card" data-testid="qa-final">
      <div class="qa-line">
        <h2>回答</h2>
        <strong
          class="qa-badge"
          :class="{ warning: result.status !== 'ANSWERED' }"
          data-testid="qa-status"
          >{{ resultLabel }}</strong
        >
      </div>
      <p v-if="task?.input?.question" class="qa-prompt">{{ task.input.question }}</p>
      <div class="qa-audit qa-note">
        <span v-if="result.actualMode">{{ retrievalLabel }}</span>
        <span v-if="view.modeLabel">{{ view.modeLabel }}</span>
        <span v-if="stream.firstMs != null">模型首段 {{ stream.firstMs }} 毫秒</span>
      </div>
      <p class="qa-warning" v-for="(message, i) in result.retrievalWarnings" :key="i">
        {{ message }}
      </p>
      <div class="qa-coverage" v-if="result.claimChecks || result.hitPaperIds">
        <details v-for="c in view.coverage" :key="c.label">
          <summary>
            {{ c.label }} <b>{{ c.ids.length }}</b>
          </summary>
          <p v-if="!c.ids.length" class="qa-note">无</p>
          <p v-for="id in c.ids" :key="id" class="qa-note">{{ fileTitle(id) }}</p>
        </details>
      </div>
      <p v-if="!view.claims.length" class="qa-flow">
        {{ result.answer || result.content || "当前范围没有通过核对的事实句。" }}
      </p>
      <p v-if="view.comparisonNote" class="qa-flow" data-testid="qa-comparison-note">
        {{ view.comparisonNote }}
      </p>
      <article v-for="c of view.claims" :key="c.key" class="qa-claim" :data-claim="c.key">
        <label class="qa-fact">
          <input
            v-model="picked"
            data-testid="qa-check"
            type="checkbox"
            :value="c.key"
            :disabled="!c.writable || applying"
          />
          <span>{{ c.text }}</span>
        </label>
        <div class="qa-buttons">
          <el-tooltip
            placement="top"
            :show-after="150"
            :content="c.source.quote || ''"
            popper-class="qa-popover"
          >
            <button
              type="button"
              class="qa-inline"
              data-testid="qa-source"
              :data-qa-key="'claim-' + c.key"
              :disabled="c.source.readingParts?.length === 0"
              @click="locate(c.source.readingParts?.[0] || c.source, 'claim-' + c.key)"
            >
              [{{ c.citation }}] {{ sourceLabel(c.source) }}
              <span v-if="c.source.readingParts?.length"> · 第 1 段</span>
            </button>
          </el-tooltip>
          <button
            v-for="(part, i) in c.source.readingParts?.slice(1)"
            :key="part.blockId"
            type="button"
            class="qa-inline"
            data-testid="qa-source-part"
            :data-qa-key="'claim-' + c.key + '-' + i"
            :title="part.quote"
            @click="locate(part, 'claim-' + c.key + '-' + i)"
          >
            第 {{ i + 2 }} 段
          </button>
          <button
            v-if="c.source.anchor"
            type="button"
            class="qa-link"
            data-testid="qa-verify"
            @click="choose(c.source, c.text)"
          >
            追问研究进展
          </button>
        </div>
        <blockquote>{{ c.source.quote }}</blockquote>
        <p v-if="c.source.readingParts?.length" class="qa-note">引句跨越多个原文段落，可逐段查看，暂不可写入。</p>
        <p v-else-if="!c.writable" class="qa-note">当前句的原文位置或采用资格仍需核对，暂不可写入。</p>
      </article>
      <details v-if="view.failures.length" class="qa-checks" data-testid="qa-failures" open>
        <summary>未通过的来源检查 · {{ view.failures.length }}</summary>
        <div v-for="(item, i) in view.failures" :key="i">
          <span v-if="item.paperId">{{ fileTitle(item.paperId) }} · </span>
          <span v-if="item.claimIndex">第 {{ item.claimIndex }} 句 · </span>
          <strong>{{ item.message || item.code }}</strong>
          <p v-if="item.text" class="qa-note">未采用　{{ item.text }}</p>
        </div>
        <p class="qa-note">可缩小问题范围或补充文献后重新提问。</p>
      </details>
      <details
        v-if="view.sources.length"
        :open="!result.claimChecks || !view.claims.length"
        class="qa-retrieved"
        data-testid="qa-retrieved"
      >
        <summary>检索原文 · {{ view.sources.length }} 处</summary>
        <div class="source-grid">
          <div v-for="(s, i) of view.sources" :key="i" class="qa-source-wrap">
            <button
              class="source-card"
              type="button"
              :title="s.quote"
              :data-qa-key="'source-' + i"
              data-testid="qa-source"
              @click="locate(s, 'source-' + i)"
            >
              <span>[{{ i + 1 }}] {{ sourceLabel(s) }}</span>
              <p>{{ s.quote }}</p>
            </button>
            <button
              v-if="s.anchor || s.anchors?.length"
              type="button"
              class="qa-link"
              data-testid="qa-verify"
              @click="choose(s, task?.input?.question || question)"
            >
              从原句追问进展
            </button>
          </div>
        </div>
      </details>
      <QuestionAdoption
        v-if="task && isAsk"
        :key="context"
        :task="task"
        :picked="picked"
        :drafts="drafts"
        :api="api"
        @applied="applied"
        @saved="emit('save-question', $event)"
        @busy="applying = $event"
      />
    </section>

    <el-dialog
      :model-value="!!review"
      title="确认研究设想的原句"
      width="min(620px, 94vw)"
      append-to-body
      @update:model-value="closeReview"
    >
      <template v-if="review">
        <p class="qa-dialog-note">选择一条提出研究设想的原句。模型概括只用来提示问题。</p>
        <div class="qa-options">
          <label v-for="(s, i) of review.options" :key="i">
            <input
              v-model="chosen"
              type="radio"
              :value="i"
              name="qa-original"
              data-testid="qa-original-choice"
            />
            <span
              ><small>{{ sourceLabel(s) }}</small
              >{{ s.quote }}</span
            >
          </label>
        </div>
        <label class="qa-consent">
          <input v-model="confirmed" type="checkbox" data-testid="qa-confirm-source" />
          我已核对原句和文献版本，确认用它追问研究进展。
        </label>
      </template>
      <template #footer>
        <el-button @click="closeReview">取消</el-button>
        <el-button
          type="primary"
          :disabled="!confirmed || !review?.options[chosen]"
          data-testid="qa-confirm-verify"
          @click="confirmReview"
          >进入核验</el-button
        >
      </template>
    </el-dialog>
  </section>
</template>

<script setup>
import { computed, nextTick, ref, watch } from "vue";
import QuestionAdoption from "./QuestionAdoption.vue";
import QuestionComparison from "./QuestionComparison.vue";
import {
  answerView,
  followPreview,
  newPreview,
  originalChoices,
  questionIssue,
  safeSelection,
} from "./question.js";

const props = defineProps({
  projectId: { type: String, required: true },
  selected: { type: Array, default: () => [] },
  papers: { type: Array, default: () => [] },
  question: { type: String, default: "" },
  active: { type: Boolean, default: true },
  task: Object,
  answer: Object,
  readerSource: Object,
  drafts: { type: Array, default: () => [] },
  api: Function,
  subscribe: Function,
  busy: Boolean,
  focusKey: String,
});
const emit = defineEmits([
  "update:question",
  "update:selected",
  "ask",
  "compare",
  "cancel",
  "locate",
  "verify",
  "applied",
  "save-question",
  "return-passage",
  "error",
]);
const workspace = ref(null);
const ids = computed(() => safeSelection(props.selected));
const wordCount = computed(() => Array.from(props.question.trim()).length);
const askIssue = computed(() => questionIssue("ask", ids.value, props.question));
const compareIssue = computed(() => questionIssue("compare", ids.value, props.question));
const inputNote = computed(() =>
  ids.value.length === 0
    ? "提问需选择 1–30 份文献，比较至少需 2 份。"
    : ids.value.length > 30 || wordCount.value > 4000
      ? askIssue.value
      : ids.value.length === 1
        ? "再选一份文献即可比较实验条件。"
        : "比较时可留空问题，按六项条件逐篇对照。",
);
const isAsk = computed(() => String(props.task?.type || "").toLowerCase() === "ask");
const context = computed(() => JSON.stringify([props.projectId, props.task?.id]));
const cancelledId = ref("");
const cancelled = computed(
  () => props.task && (props.task.status === "CANCELLED" || cancelledId.value === context.value),
);
const view = computed(() =>
  answerView(props.task || { type: "ask", status: "SUCCEEDED", result: props.answer }),
);
const failed = computed(
  () => !cancelled.value && (!!view.value.failure || props.task?.status === "FAILED"),
);
const finished = computed(() => ["SUCCEEDED", "COMPLETED", "PARTIAL"].includes(props.task?.status));
const inProgress = computed(
  () => !!props.task && !cancelled.value && !failed.value && !finished.value,
);
const stream = ref(newPreview(""));
const applying = ref(false);
const locked = computed(() => inProgress.value || props.busy || applying.value);
const result = computed(() => {
  if (cancelled.value || failed.value) return null;
  return props.task ? (finished.value ? props.task.result : null) : props.answer;
});
const progressTitle = computed(() =>
  cancelled.value
    ? props.task.status === "CANCELLED"
      ? "已取消"
      : "已停止预览"
    : failed.value
      ? view.value.failure?.title || "任务未完成"
      : !isAsk.value
        ? "正在比较论文"
        : "生成中，未核验",
);
const resultLabel = computed(
  () =>
    ({ ANSWERED: "已完成来源检查", PARTIAL: "部分有依据", NO_EVIDENCE: "依据不足" })[
      result.value?.status
    ] || "已返回",
);
const retrievalLabel = computed(
  () =>
    ({ HYBRID: "混合检索", KEYWORD: "关键词检索" })[result.value?.actualMode] ||
    result.value?.actualMode,
);
function nameOf(paper) {
  const file = paper.filename || paper.fileName;
  if (!paper.title) return file || paper.id;
  return file && !paper.title.includes(file) ? paper.title + " · " + file : paper.title;
}
function fileTitle(id) {
  const paper = props.papers.find((p) => p.id === id);
  const label = paper
    ? nameOf(paper)
    : result.value?.comparison?.find?.((p) => p.paperId === id)?.title || id;
  const tag =
    paper?.sourceVersion || (paper?.documentVersion ? "版本 " + paper.documentVersion : "");
  return tag ? label + " · " + tag : label;
}
function sourceLabel(source) {
  const label = source.title || source.paperTitle || fileTitle(source.paperId || source.versionId);
  const version =
    source.sourceVersion || (source.documentVersion ? "版本 " + source.documentVersion : "");
  return [
    label,
    version,
    source.parseRev ? "解析 " + source.parseRev : "",
    source.page ? "第 " + source.page + " 页" : "",
  ]
    .filter(Boolean)
    .join(" · ");
}

const picked = ref([]),
  review = ref(null),
  chosen = ref(0),
  confirmed = ref(false);
watch(chosen, () => {
  confirmed.value = false;
});
watch(
  context,
  () => {
    picked.value = [];
    review.value = null;
    cancelledId.value = "";
    applying.value = false;
    stream.value = newPreview(props.task?.id);
  },
  { immediate: true, flush: "sync" },
);
watch(
  () => props.task?.status,
  (status) => {
    if (status === "CANCELLED") cancelledId.value = context.value;
  },
  { immediate: true, flush: "sync" },
);

watch(
  [context, inProgress, isAsk, () => props.active, () => props.subscribe],
  ([id, running, ask, visible, subscribe], _, cleanup) => {
    if (!running || !ask || !visible || !subscribe || !props.task?.id) return;
    cleanup(
      followPreview({
        taskId: props.task.id,
        subscribe,
        snapshot: (taskId,signal) => props.api("/tasks/" + encodeURIComponent(taskId), { signal }),
        changed: (next) => {
          if (id === context.value && inProgress.value && props.active) stream.value = next;
        },
      }),
    );
  },
  { immediate: true },
);

function cancelTask() {
  if (!inProgress.value) return;
  cancelledId.value = context.value;
  emit("cancel", props.task);
}
function locate(source, key) {
  emit("locate", source, key);
}
watch(
  [() => props.focusKey, () => props.active, result],
  async ([key, visible]) => {
    if (!key || !visible) return;
    await nextTick();
    const target = [...(workspace.value?.querySelectorAll("[data-qa-key]") || [])].find(
      (el) => el.dataset.qaKey === key,
    );
    if (!target) return;
    const details = target.closest("details");
    if (details) details.open = true;
    target.focus({ preventScroll: true });
    target.scrollIntoView({ block: "center", inline: "nearest" });
  },
  { immediate: true },
);

function choose(source, hint) {
  const options = originalChoices(source);
  if (!options.length) return emit("error", new Error("原句位置不完整，请打开原文并重新选段。"));
  review.value = { options, hint };
  chosen.value = 0;
  confirmed.value = false;
}
function closeReview() {
  review.value = null;
  confirmed.value = false;
}
function confirmReview() {
  const selected = review.value?.options[chosen.value];
  if (!selected || !confirmed.value || !result.value) return;
  emit("verify", { ...selected, questionHint: review.value.hint });
  closeReview();
}
function applied(receipt) {
  picked.value = [];
  emit("applied", receipt);
}
</script>

<style src="./question.css"></style>
