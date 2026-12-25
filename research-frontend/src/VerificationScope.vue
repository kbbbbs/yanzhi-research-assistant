<template>
  <section class="scope" aria-labelledby="scope-title">
    <header>
      <h2 id="scope-title">研究进展核验</h2>
      <span>仅限所选文献 · 外部调用 0 次</span>
    </header>
    <p>
      先固定原句和文献版本。本阶段只准备核验范围，不判定研究进展，也不会写入综述。
    </p>
    <p v-if="!selectedIds.length">
      请在上方选择原文及需要一同检查的文献，最多 100 份。
    </p>
    <p v-else-if="scope.error" role="alert">{{ scope.error }}</p>
    <template v-else>
      <details>
        <summary>
          已选 {{ scope.pins.length }} 份版本 ·
          {{ splitBatches(scope.pins.length).join(" + ") }} 份分批准备
        </summary>
        <ol>
          <li v-for="v in scope.pins" :key="v.versionId">
            {{ title(v.versionId) }} · 解析修订 {{ v.parseRev }} ·
            {{ v.indexRev }}
          </li>
        </ol>
      </details>
      <div class="pair">
        <label
          >原句所在文献
          <select v-model="sourceId">
            <option
              v-for="v in scope.pins"
              :key="v.versionId"
              :value="v.versionId"
            >
              {{ title(v.versionId) }} · {{ v.versionId.slice(0, 8) }}
            </option>
          </select>
        </label>
        <label
          >原文段落
          <select v-model="blockId" :disabled="!blocks.length">
            <option v-for="(b, i) in blocks" :key="b.id" :value="b.id">
              {{ b.page ? "第 " + b.page + " 页 · " : "" }}段 {{ i + 1 }}　{{
                b.text.slice(0, 26)
              }}
            </option>
          </select>
        </label>
      </div>
      <p v-if="loading">正在读取所选版本的原文…</p>
      <article v-if="block">{{ block.text }}</article>
      <div class="line">
        <label for="scope-quote">待核验原句</label>
        <el-button
          link
          type="primary"
          :disabled="!block"
          @click="quote = block.text"
          >使用整段</el-button
        >
      </div>
      <textarea
        id="scope-quote"
        v-model="quote"
        rows="2"
        placeholder="从上方原文复制需要核验的句子"
      ></textarea>
      <div class="pair">
        <label
          >研究对象<input v-model.trim="subject" placeholder="例如，地震反演"
        /></label>
        <label
          >研究方法<input v-model.trim="method" placeholder="例如，局部注意力"
        /></label>
      </div>
      <label
        >核验问题<input
          v-model.trim="question"
          placeholder="是否已有文献对该方法开展实验？"
      /></label>
      <small
        >当前支持登记一个实验是否存在的问题。至少一个符合条件的研究即可支持该命题。</small
      >
    </template>
    <p v-if="error" role="alert">{{ error }}</p>
    <div class="line">
      <el-button :disabled="!available || busy" @click="preview"
        >预览核验范围</el-button
      >
      <el-button v-if="plan" type="primary" :loading="busy" @click="confirm"
        >确认并冻结范围</el-button
      >
      <el-button v-if="loadFailed" @click="loadPaper">重新加载原文</el-button>
    </div>
    <section v-if="plan" class="receipt" aria-live="polite">
      <strong
        >待确认 · 第 {{ plan.planRev }} 版计划 ·
        {{ plan.versions.length }} 份版本</strong
      >
      <p>{{ question }}</p>
      <blockquote>{{ savedQuote }}</blockquote>
      <p v-for="line in coverageNotes(plan)" :key="line">{{ line }}</p>
      <p>只准备以下版本，关闭外查、生成、向量和 OCR 服务。</p>
      <ol>
        <li v-for="v in plan.versions" :key="v.versionId">
          {{ title(v.versionId) }} · {{ v.versionId }} · 解析 {{ v.parseRev }} ·
          索引 {{ v.indexRev }}
        </li>
      </ol>
    </section>
    <label v-if="history.length"
      >查看已确认的范围
      <select
        :value="runId"
        @change="openRun($event.target.value)"
        :disabled="busy"
      >
        <option value="">选择执行记录</option>
        <option v-for="t in history" :value="t.id" :key="t.id">
          {{ t.createdAt }} · {{ t.id.slice(0, 8) }}
        </option>
      </select>
    </label>
    <section v-if="runId" class="receipt" aria-live="polite">
      <strong v-if="result?.stage === 'SCOPE_READY'"
        >范围已就绪，尚未核验科研结论。</strong
      >
      <strong v-else-if="result?.status === 'WAITING_INPUT'"
        >版本已变化，请按当前选择重新预览。</strong
      >
      <strong v-else-if="['FAILED', 'CANCELLED'].includes(result?.status)"
        >准备未完成，请重新预览。</strong
      >
      <strong v-else>正在核对范围，请稍候。</strong>
      <p>执行编号 {{ runId }}</p>
      <template v-if="result">
        <p v-for="line in coverageNotes(result)" :key="line">{{ line }}</p>
        <p v-for="item in result.origins" :key="item.claimId">
          {{ item.text }} · 原句「{{ item.origins[0]?.quote }}」
        </p>
        <details>
          <summary>查看冻结的 {{ result.versions.length }} 份版本</summary>
          <ol>
            <li v-for="v in result.versions" :key="v.versionId">
              {{
                result.preparation?.find((p) => p.versionId === v.versionId)
                  ?.title
              }}
              版本 {{ v.versionId }} · 研究 {{ v.workId }}（修订
              {{ v.workRev }}） · 解析 {{ v.parseRev }} · 索引
              {{ v.indexRev }} · SHA-256 {{ v.sha256 }}
            </li>
          </ol>
        </details>
        <p>再次预览将关联本次记录，原有快照保持不变。</p>
      </template>
      <el-button v-else @click="readRun">刷新状态</el-button>
    </section>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { request } from "./api.js";
import {
  selection,
  scopeKey,
  originFromQuote,
  splitBatches,
  confirmBody,
} from "./verificationScope.js";

const props = defineProps({
  projectId: String,
  papers: Array,
  selectedIds: Array,
  tasks: Array,
  initialRun: String,
});
const emit = defineEmits(["refresh"]);
const root = () => "/projects/" + props.projectId;
const sourceId = ref(""),
  blockId = ref(""),
  blocks = ref([]),
  quote = ref("");
const subject = ref(""),
  method = ref(""),
  question = ref(""),
  error = ref("");
const loading = ref(false),
  loadFailed = ref(false),
  busy = ref(false);
const plan = ref(null),
  savedQuote = ref(""),
  runId = ref(""),
  result = ref(null);
const history = computed(() =>
  props.tasks.filter((t) => t.type === "verify_scope"),
);
const paper = (id) => props.papers.find((p) => p.id === id);
const title = (id) => paper(id)?.title || paper(id)?.filename || id;
const block = computed(() => blocks.value.find((b) => b.id === blockId.value));
const scope = computed(() => {
  try {
    return { pins: selection(props.papers, props.selectedIds) };
  } catch (e) {
    return { pins: [], error: e.message };
  }
});
const signature = computed(() => scopeKey(props.projectId, scope.value.pins));
const available = computed(
  () =>
    !loading.value &&
    !scope.value.error &&
    block.value &&
    quote.value.trim() &&
    question.value &&
    subject.value &&
    method.value,
);
let epoch = 0,
  readEpoch = 0,
  snapshotEpoch = 0,
  timer,
  replacement,
  keys = {};
function invalidate() {
  epoch++;
  if (plan.value)
    replacement = {
      replacePlanId: plan.value.planId,
      expectedPlanRev: plan.value.planRev,
    };
  plan.value = null;
  error.value = "";
  keys = {};
}
watch(
  [signature, sourceId, blockId, quote, subject, method, question],
  invalidate,
  { flush: "sync" },
);
watch(
  signature,
  () => {
    const pins = scope.value.pins;
    if (!pins.some((v) => v.versionId === sourceId.value))
      sourceId.value = pins[0]?.versionId || "";
  },
  { immediate: true, flush: "sync" },
);
watch(
  () =>
    JSON.stringify(
      scope.value.pins.find((p) => p.versionId === sourceId.value),
    ),
  loadPaper,
  { immediate: true },
);
watch(
  blockId,
  () => {
    quote.value = "";
  },
  { flush: "sync" },
);
async function loadPaper() {
  const n = ++readEpoch;
  blocks.value = [];
  blockId.value = "";
  quote.value = "";
  loading.value = false;
  loadFailed.value = false;
  const id = sourceId.value;
  if (!id || scope.value.error) return;
  loading.value = true;
  try {
    const doc = await request(root() + "/papers/" + id);
    if (n !== readEpoch) return;
    if (
      scopeKey(props.projectId, selection([doc], [id])) !==
      scopeKey(props.projectId, selection(props.papers, [id]))
    )
      throw new Error("原文已更新，请刷新文献列表后重新选择。");
    blocks.value = (doc.blocks || []).filter((b) => b.id && b.text?.trim());
    if (!blocks.value.length)
      throw new Error("这份文献暂时没有可定位的文字，请在文献库检查解析。");
    blockId.value = blocks.value[0].id;
  } catch (e) {
    if (n === readEpoch && e.code !== "STALE_CONTEXT") {
      error.value = e.message;
      loadFailed.value = true;
    }
  } finally {
    if (n === readEpoch) loading.value = false;
  }
}
function post(path, body) {
  const key = (keys[path] ??= crypto.randomUUID());
  const endpoint = path === "plans" ? "plans?include=scope" : path;
  return request(root() + "/" + endpoint, {
    method: "POST",
    headers: { "Idempotency-Key": key },
    body,
  });
}
async function execute(action) {
  if (busy.value) return;
  const current = epoch;
  busy.value = true;
  error.value = "";
  try {
    await action(() => current === epoch);
  } catch (e) {
    if (current !== epoch || e.code === "STALE_CONTEXT") return;
    if (e.status === 409 || e.status === 404) {
      invalidate();
      replacement = undefined;
      emit("refresh");
    }
    error.value = e.message;
  } finally {
    busy.value = false;
  }
}
function preview() {
  if (!available.value) return;
  execute(async (valid) => {
    const origin = originFromQuote(
      paper(sourceId.value),
      block.value,
      quote.value,
    );
    const c = await post("claims", {
      text: question.value,
      claimType: "EXISTS",
      quantifier: "ANY",
      conditions: {
        object: subject.value,
        method: method.value,
        workType: "实验",
      },
      origins: [origin],
    });
    if (!valid()) return;
    if (c.quotes[0] !== quote.value)
      throw new Error("定位原句与原文存在差异，请重新选取。");
    const value = await post("plans", {
      goal: "VERIFY",
      versions: scope.value.pins,
      claims: [{ claimId: c.claimId, claimRev: c.claimRev }],
      grants: { externalSearch: false, generation: [], embedding: [], ocr: [] },
      ...(runId.value ? { parentRunId: runId.value } : {}),
      ...replacement,
    });
    if (valid()) {
      plan.value = value;
      savedQuote.value = c.quotes[0];
    }
  });
}
function confirm() {
  if (!plan.value) return;
  execute(async (valid) => {
    const run = await post("runs", confirmBody(plan.value));
    if (!valid()) return;
    openRun(run.runId);
    emit("refresh");
  });
}
function openRun(id) {
  invalidate();
  replacement = undefined;
  runId.value = id;
  result.value = null;
  readRun();
}
async function readRun() {
  clearTimeout(timer);
  const n = ++snapshotEpoch;
  if (!runId.value) return;
  try {
    const value = await request(root() + "/runs/" + runId.value + "?include=scope");
    if (n !== snapshotEpoch) return;
    result.value = value;
    if (["QUEUED", "RUNNING"].includes(value.status))
      timer = setTimeout(readRun, 1800);
  } catch (e) {
    if (n === snapshotEpoch && e.code !== "STALE_CONTEXT")
      error.value = e.message;
  }
}
function coverageNotes(source) {
  const reasons = {
    PAGE_FAILED: "解析失败",
    BLANK: "空白页",
    NEEDS_REVIEW: "需复核",
    UNKNOWN: "状态未知",
  };
  return (source.preparation || []).flatMap((p) => {
    const pages = p.missingPages || [];
    if (pages.length) {
      const text = pages
        .slice(0, 12)
        .map(
          (item) =>
            "第 " +
            item.page +
            " 页（" +
            (reasons[item.reason] || "状态未知") +
            "）",
        )
        .join("、");
      return [
        p.title +
          " · " +
          text +
          (pages.length > 12 ? " 等共 " + pages.length + " 页" : ""),
      ];
    }
    return p.pageStatusKnown === false || p.status === "PARTIAL"
      ? [p.title + " · 页码信息不完整，需复核。"]
      : [];
  });
}
watch(
  () => props.initialRun,
  (id) => {
    if (id) openRun(id);
  },
  { immediate: true },
);
onBeforeUnmount(() => {
  epoch++;
  readEpoch++;
  snapshotEpoch++;
  clearTimeout(timer);
});
</script>

<style scoped>
.scope {
  background: white;
  border: 1px solid #dce6e4;
  border-radius: 14px;
  padding: 20px;
  margin: 16px 0;
  display: grid;
  gap: 12px;
  overflow-wrap: anywhere;
  grid-template-columns: minmax(0, 1fr);
  font-size: 14px;
  color: #294743;
}
.scope header,
.line {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.scope header {
  justify-content: space-between;
}
.scope header span,
summary {
  color: #12665c;
  font-weight: 600;
}
.scope h2,
.scope p,
.scope blockquote {
  margin: 0;
}
.scope h2 {
  font-size: 18px;
}
.scope p,
.scope small {
  color: #526963;
  line-height: 1.7;
}
.scope details {
  max-height: 220px;
  overflow: auto;
}
.scope summary {
  cursor: pointer;
}
.scope li {
  margin: 6px 0;
}
.pair {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}
.scope label {
  min-width: 0;
  display: grid;
  gap: 6px;
  font-weight: 600;
}
.scope input,
.scope select,
.scope textarea {
  min-width: 0;
  width: 100%;
  border-radius: 7px;
  border: 1px solid #cddbd9;
  box-sizing: border-box;
  padding: 9px;
  color: #264841;
  background: white;
  font: inherit;
  font-weight: 400;
  line-height: 1.5;
}
.scope article,
.receipt {
  padding: 14px;
  border-radius: 8px;
  background: #f2f8f6;
  line-height: 1.7;
}
.scope article {
  white-space: pre-wrap;
  max-height: 175px;
  overflow: auto;
}
.scope blockquote {
  border-left: 3px solid #328879;
  padding-left: 10px;
}
.scope [role="alert"] {
  color: #a04022;
}
@media (max-width: 720px) {
  .pair {
    grid-template-columns: minmax(0, 1fr);
  }
  .scope {
    padding: 14px;
  }
}
</style>
