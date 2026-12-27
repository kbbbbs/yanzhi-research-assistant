<template>
  <section class="outline" aria-label="图谱综述">
    <header>
      <div>
        <h4>图谱综述</h4>
        <p>按本次核验的文献关系分组，先审阅提纲，再预览待核正文。</p>
      </div>
      <button
        v-if="!proposal"
        data-testid="review-plan"
        :disabled="locked"
        @click="generate(false)"
      >
        生成综述提纲
      </button>
    </header>
    <p v-if="problem" role="alert">{{ problem }}</p>
    <template v-if="proposal">
      <div class="bar">
        <strong>{{ bodyReady ? "正文预览 · 待核" : "提纲待确认" }}</strong>
        <small>{{ proposal.components.length }} 个研究分组 · 本地生成</small>
      </div>
      <article v-for="section in proposal.components" :key="section.component">
        <h5>
          {{ section.component }} · {{ section.title }}
          <small v-if="section.isolated">孤立研究</small>
        </h5>
        <p><b>基石问题</b>　{{ section.question || "未报告" }}</p>
        <p><b>分歧</b>　{{ section.disagreement || "未报告" }}</p>
        <div
          class="paper"
          v-for="paper in section.papers"
          :key="paper.versionId"
        >
          <div class="bar">
            <strong
              >{{ paper.title
              }}<span v-if="paper.versionLabel">
                · {{ paper.versionLabel }}</span
              ></strong
            >
            <small>{{ roles[paper.role] || paper.role }}</small>
          </div>
          <p>选文理由　{{ paper.reason || "未报告" }}</p>
          <p>方法　{{ paper.method || "未报告" }}</p>
          <p>局限　{{ paper.limitation || "未报告" }}</p>
          <blockquote v-if="paper.source?.quote">
            {{ paper.source.quote }}
          </blockquote>
          <button
            v-if="paper.source?.anchor"
            type="button"
            class="link"
            data-testid="review-source"
            @click="locate(paper.source)"
            :disabled="locked"
          >
            回查原文 · 第 {{ paper.source.anchor.page }} 页
          </button>
          <small v-else>缺少可定位原句，需回查文献。</small>
          <details v-if="paper.sentences?.length" data-testid="review-evidence">
            <summary>逐句依据 · {{ paper.sentences.length }} 条</summary>
            <div
              v-for="(sentence, i) of paper.sentences"
              :key="i"
              class="claim"
            >
              <p>
                <b>{{ kindLabel[sentence.kind] || "待核" }}</b>　{{
                  sentence.text
                }}
              </p>
              <template v-for="(source, j) of sentence.sources" :key="j">
                <blockquote v-if="source.quote">{{ source.quote }}</blockquote>
                <button
                  type="button"
                  class="link"
                  v-if="source.anchor?.versionId"
                  data-testid="review-evidence-source"
                  @click="locate(source)"
                  :disabled="locked"
                >
                  回查原文 · 第 {{ source.anchor.page || "?" }} 页 · 解析
                  {{ source.anchor.parseRev }}
                </button>
              </template>
            </div>
          </details>
        </div>
      </article>
      <template v-if="bodyReady">
        <p class="body" data-testid="review-body">{{ proposal.body }}</p>
        <section v-if="hasOriginal" class="review-diff" data-testid="review-diff" aria-label="重生成对照">
          <div class="bar">
            <h5>重生成对照 · {{ existing ? "草稿第 " + draft.draftRev + " 版" : "初始正文" }}</h5>
            <strong>已选 {{ selectedCount }} 项</strong>
          </div>
          <p>按正文非空行对照。相近内容并列供核对，原稿全部保留。勾选后只追加新内容。</p>
          <p class="counts">
            <span v-for="(label, key) in diffLabels" :key="key">{{ label }} {{ totals[key] }}</span>
          </p>
          <div v-if="totals.CHANGED + totals.ADDED" class="choices">
            <button type="button" class="link" :disabled="locked" @click="selectNew(true)">仅选新增</button>
            <button type="button" class="link" :disabled="locked" @click="selectNew(false)">清空选择</button>
          </div>
          <div class="diff-list" tabindex="0" aria-label="逐项差异">
            <div v-for="(item, i) in differences" :key="i" class="diff-item"
              :data-change="item.kind">
              <div class="bar">
                <strong>{{ diffLabels[item.kind] }}</strong>
                <label v-if="item.kind === 'ADDED' || item.kind === 'CHANGED'">
                  <input type="checkbox" v-model="item.checked" :disabled="locked" />
                  追加新稿第 {{ item.newNumber }} 行
                </label>
              </div>
              <p v-if="item.before"><b>原稿 {{ item.oldNumber }}</b>　{{ item.before }}</p>
              <p v-if="item.after && item.kind !== 'SAME'" class="candidate">
                <b>新稿 {{ item.newNumber }}</b>　{{ item.after }}
              </p>
            </div>
          </div>
          <p v-if="!totals.CHANGED && !totals.ADDED" role="status">没有可追加的新内容，原稿保持不变。</p>
        </section>
        <p>
          确认后在{{
            existing ? "当前草稿" : "初始正文"
          }}末尾追加，新增内容均为待核。原有手改与核验句保持不变。
        </p>
      </template>
      <footer>
        <button
          type="button"
          @click="clear"
          data-testid="review-cancel"
          :disabled="locked"
        >
          {{ bodyReady ? "取消综述预览" : "取消提纲" }}
        </button>
        <button
          v-if="!bodyReady"
          type="button"
          @click="generate(true)"
          data-testid="review-confirm-plan"
          class="primary"
          :disabled="locked"
        >
          确认提纲并预览
        </button>
        <button
          v-else
          type="button"
          class="primary"
          data-testid="review-insert"
          :disabled="locked || !selection"
          @click="append"
        >
          确认追加待核正文
        </button>
      </footer>
    </template>
  </section>
</template>
<script setup>
import { ref, computed, watch, onMounted, onBeforeUnmount } from "vue";
import { request } from "./api.js";
import { reviewProposal, reviewRequest } from "./verifiedWriting.js";
import { reviewChanges, selectedReview } from "./reviewChanges.js";

const props = defineProps({
  run: { type: Object, required: true },
  fields: { type: Object, required: true },
  projectId: String,
  userId: [String, Number],
  draft: Object,
  disabled: Boolean,
});
const emit = defineEmits(["append", "back", "active"]);
const proposal = ref(null),
  pending = ref(false),
  problem = ref("");
const existing = computed(() => !!props.draft);
const locked = computed(() => pending.value || props.disabled);
const bodyReady = computed(() => proposal.value?.mode === "REVIEW");
const differences = ref([]);
const diffLabels = { ADDED: "新增", CHANGED: "改动建议", PRESERVED: "仅原稿", SAME: "相同" };
const totals = computed(() => Object.fromEntries(Object.keys(diffLabels).map(kind =>
  [kind, differences.value.filter(row => row.kind === kind).length])));
const hasOriginal = computed(() => differences.value.some(item => item.before));
const selectedCount = computed(() => differences.value.filter(item => item.checked).length);
const selection = computed(() => selectedReview(differences.value));
watch(proposal, value => {
  differences.value = value?.mode === "REVIEW"
    ? reviewChanges(props.draft, props.fields, value.body) : [];
}, { flush: "sync" });
function selectNew(enabled) {
  for (const item of differences.value)
    item.checked = enabled && item.kind === "ADDED";
}
const context = computed(() =>
  JSON.stringify([
    props.userId,
    props.projectId,
    props.run.scopeId,
    props.run.runId,
    props.run.artifactRev,
    props.draft?.draftId,
    props.draft?.draftRev,
  ]),
);
const cacheKey = computed(() => "research-review:" + context.value);
const kindLabel = {
  CHECKED: "终检句",
  METHOD: "研究方法",
  LIMITATION: "研究局限",
  DISPUTED: "争议摘录",
};
const roles = {
  BRIDGE: "衔接研究",
  FOUNDATION: "基石研究",
  ROOT: "基石研究",
  DERIVED: "衍生证据",
  ISOLATED: "孤立研究",
  COUNTER: "反向证据",
};
let version = 0;
function clear() {
  version++;
  proposal.value = null;
  problem.value = "";
  try {
    sessionStorage.removeItem(cacheKey.value);
  } catch {
    /* No local entry is required. */
  }
}
watch(
  [
    context,
    () => props.run.scopeValid,
    () => props.run.readOnly,
    () => props.fields,
  ],
  clear,
  { deep: true, flush: "sync" },
);
onBeforeUnmount(() => {
  version++;
});
async function generate(confirm) {
  if (locked.value || (confirm && !proposal.value)) return;
  const ticket = ++version;
  pending.value = true;
  problem.value = "";
  emit("active", true);
  try {
    const body = reviewRequest(
      props.run,
      props.fields,
      confirm ? proposal.value : null,
    );
    const response = await request(
      "/projects/" + encodeURIComponent(props.projectId) + "/draft-assist",
      { method: "POST", body },
    );
    if (ticket === version) proposal.value = reviewProposal(response, body);
  } catch (e) {
    if (ticket === version && e.code !== "STALE_CONTEXT") {
      if (e.status === 409) clear();
      problem.value = e.message || "综述预览暂不可用，请重试。";
    }
  } finally {
    pending.value = false;
    emit("active", false);
  }
}
function append() {
  if (
    !bodyReady.value ||
    locked.value ||
    !props.run.scopeValid ||
    props.run.readOnly
  )
    return;
  const body = selection.value;
  if (!body) return;
  clear();
  emit("append", body);
}
function locate(source) {
  if (locked.value || !source?.anchor) return;
  try {
    sessionStorage.setItem(
      cacheKey.value,
      JSON.stringify({ proposal: proposal.value, fields: props.fields,
        checked: differences.value.filter(item => item.checked).map(item => item.newNumber) }),
    );
  } catch {
    problem.value = "暂时无法保存预览。请先确认或取消综述，再回查原文。";
    return;
  }
  emit("back", source);
}
onMounted(() => {
  try {
    const cached = JSON.parse(sessionStorage.getItem(cacheKey.value));
    if (!cached) return;
    sessionStorage.removeItem(cacheKey.value);
    if (
      Object.keys(props.fields).some(
        (key) => cached.fields?.[key] !== props.fields[key],
      )
    )
      return;
    const saved = cached.proposal;
    const plan =
      saved.mode === "REVIEW" ? { ...saved, mode: "REVIEW_PLAN" } : null;
    proposal.value = reviewProposal(
      saved,
      reviewRequest(props.run, props.fields, plan),
    );
    if (bodyReady.value && Array.isArray(cached.checked)) {
      for (const item of differences.value)
        item.checked = ["ADDED", "CHANGED"].includes(item.kind) && cached.checked.includes(item.newNumber);
    }
  } catch {
    problem.value = "未能恢复综述预览，请重新生成。";
  }
});
</script>
<style scoped>
.review-diff, .diff-item {
  display: grid;
  gap: 8px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.counts, .choices {
  display: flex;
  gap: 6px 16px;
  flex-wrap: wrap;
}
.diff-list {
  max-height: min(54vh, 480px);
  overflow: auto;
  background: white;
  border: 1px solid #c5d9d2;
  border-radius: 8px;
}
.diff-item {
  padding: 12px;
  border-bottom: 1px solid #d6e5de;
  font-size: 14px;
}
.diff-item[data-change="CHANGED"] {
  background: #fff8eb;
}
.diff-item label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
}
.diff-item input {
  width: 17px;
  height: 17px;
  accent-color: #126256;
}
.diff-item .candidate {
  color: #144c41;
  background: #e9f7f1;
  padding: 6px;
}
.outline {
  display: grid;
  gap: 12px;
  min-width: 0;
  border: 1px solid #bdd7cf;
  background: #f5f9f7;
  border-radius: 10px;
  padding: 15px;
  overflow-wrap: anywhere;
}
header,
footer,
.bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
h4,
h5,
p {
  margin: 0;
}
h4 {
  font-size: 17px;
}
h5 {
  font-size: 16px;
}
p,
small {
  font-size: 14px;
  color: #445e58;
}
p[role="alert"] {
  color: #873d1c;
}
article {
  border-top: 1px solid #cbded7;
  padding-top: 12px;
  display: grid;
  gap: 6px;
  min-width: 0;
}
.paper {
  background: white;
  padding: 12px;
  border-radius: 7px;
  border: 1px solid #d6e5de;
}
.paper p {
  margin-top: 5px;
}
blockquote {
  border-left: 3px solid #94bbae;
  margin: 10px 0;
  padding-left: 10px;
  color: #355751;
  font-size: 14px;
}
button {
  cursor: pointer;
  border: 1px solid #8eafa5;
  background: white;
  color: #17584e;
  padding: 7px 13px;
  border-radius: 7px;
  font-size: 14px;
  line-height: 1.55;
}
button.primary {
  background: #126256;
  color: white;
  border-color: #126256;
}
summary {
  cursor: pointer;
  color: #126256;
  font-weight: 600;
  font-size: 14px;
  margin-top: 7px;
}
.claim {
  padding: 8px 0;
  border-top: 1px solid #d5e2dd;
}
button.link {
  padding: 4px 0;
  color: #126256;
  text-decoration: underline;
  border: 0;
}
button:disabled {
  opacity: 0.55;
  cursor: default;
}
button:hover:not(:disabled) {
  background: #dcf3ea;
  color: #114d44;
}
.body {
  white-space: pre-wrap;
  border: 1px solid #ccdcd5;
  background: white;
  padding: 15px;
  font-size: 15px;
  max-height: 340px;
  overflow: auto;
  border-radius: 8px;
}
footer {
  justify-content: flex-end;
}
</style>
