<template>
  <section class="work-plan" aria-label="发起研究任务">
    <header class="row">
      <h2>发起研究任务</h2>
      <div class="goals" role="group" aria-label="任务类型">
        <button v-for="(option, value) in goalTypes" :key="value" type="button"
          :aria-pressed="goal === value" @click="goal = value" :disabled="busy">
          {{ option.name }}
        </button>
      </div>
    </header>
    <div class="row">
      <label for="research-objective">研究目标</label>
      <button class="link" type="button" @click="objective = goalTypes[goal].example" :disabled="busy">
        填入示例
      </button>
    </div>
    <textarea id="research-objective" v-model="objective" rows="2" aria-label="研究目标"
      :disabled="busy" :placeholder="goalTypes[goal].example"></textarea>
    <div class="row hint">
      <span>{{ hints[goal] }}</span>
      <span :class="{ warn: length > 4000 }">{{ length }} / 4000</span>
    </div>
    <div class="divider"></div>
    <div class="row">
      <h3>研究范围 · 已选 {{ selectedIds.length }} 份</h3>
      <button class="link" type="button" :disabled="busy" @click="$emit('library', goal)">从论文库选文</button>
    </div>
    <select :disabled="busy || !available.length || selectedIds.length >= limit"
      aria-label="添加文献版本" value="" @change="addPaper">
      <option value="" disabled>{{ available.length ? '选择一个文献版本加入范围' : '请先从论文库导入或查看文献' }}</option>
      <option v-for="p in available" :key="p.id" :value="p.id" :disabled="!readable(p)">
        {{ describe(p) }} · {{ readable(p) ? (p.status === 'PARTIAL' ? '部分可读' : '可阅读') : '未就绪' }}
      </option>
    </select>
    <ul v-if="selectedIds.length" class="picked">
      <li class="row" v-for="id in selectedIds" :key="id">
        <span class="name">{{ byId.has(id) ? describe(byId.get(id)) : '已不可用的版本' }}</span>
        <span class="actions">
          <button type="button" v-if="readable(byId.get(id))" class="link" :disabled="busy"
            @click="$emit('read',id)">定位原文</button>
          <button type="button" class="link" :disabled="busy"
            @click="$emit('selection',selectedIds.filter((x)=>x!==id))">移出</button>
        </span>
      </li>
    </ul>
    <p v-if="scopeError" class="hint warn">{{ scopeError }}</p>
    <p v-if="partial.length" class="hint warn">
      {{ partial.length }} 份文献仅部分可读。请补识别关键缺页，或先检查可用原文。
    </p>
    <template v-if="goal === 'VERIFY'">
      <div class="row hint">
        <span>每条命题都要绑定当前版本的原句。</span>
        <button class="link" type="button" @click="$emit('discover')" :disabled="busy">去引用与前沿查找设想</button>
      </div>
      <VerificationScope v-if="selectedIds.length && !scopeError" ref="editor"
        :key="passageKey" planning :objective="objective" :project-id="projectId" :papers="papers"
        :selected-ids="selectedIds" :tasks="tasks" :initial-passage="passage" :guard-transition="allow"
        @changed="resetTargets" @back="$emit('read',$event.anchor.versionId)" />
      <label class="check">
        <input type="checkbox" v-model="searchEnabled" :disabled="busy" />
        允许按证据缺口补检
      </label>
      <fieldset v-if="searchEnabled" :disabled="busy" class="supplement">
        <legend>补检授权范围</legend>
        <p>仅允许发送下列关键词和公开标识。请勿填写私有内容或本机路径。</p>
        <p v-if="!questions.length" class="warn">请先填完命题并确认原句，随后为每条检索式选择对应命题。</p>
        <div v-for="(_,i) in queries" :key="i" class="query">
          <input v-model="queries[i]" type="text" :aria-label="'补检词 '+(i+1)" :placeholder="i?'补检词 2（可选）':'补检词 1'" />
          <select v-model="targets[i]" :aria-label="'补检命题 '+(i+1)">
            <option :value="null">选择对应命题</option>
            <option v-for="(question,j) in questions" :key="j" :value="j">Q{{ j+1 }}　{{ question }}</option>
          </select>
        </div>
        <div class="actions">
          <label class="check" v-for="(name, source) in searchSources" :key="source">
            <input type="checkbox" v-model="sources" :value="source" />{{ name }}
          </label>
        </div>
        <p>限 1 轮、2 条检索式、5 个候选、3 份新增开放全文，范围最多 100 份。单次请求 15 秒，检索及下载共 90 秒。</p>
        <p>确认执行后，只有对应命题证据不足才会外发检索词。新增开放全文会在本地逐题筛查。</p>
      </fieldset>
    </template>
    <details class="privacy">
      <summary>本地执行 · 远程生成、向量与 OCR 均关闭</summary>
      <ul>
        <li>本地固定计划。远程生成不发送问题或证据片段。</li>
        <li>本地关键词检索。向量服务不接收文本块。</li>
        <li>不发送扫描页或选区。无法读出的内容单列为缺口。</li>
        <li>只在本项目生成候选成果，写入草稿需要另行确认。</li>
      </ul>
    </details>
    <section v-if="parent && !receipt" class="revision">
      <h3>关联执行 · {{ parent.slice(0,8) }}</h3>
      <template v-if="predecessor">
        <p>原目标　{{ goalTypes[predecessor.goal]?.name }} · {{ predecessor.objective }}</p>
        <p>新目标　{{ goalTypes[goal].name }} · {{ objective || '待填写' }}</p>
        <p>原补检授权　{{ grantsText(predecessor.grants) }}</p>
        <p>本次授权　{{ grantsText(input.body?.grants) }}</p>
        <p v-for="(ids,kind) in differences" :key="kind">
          {{ groups[kind] }} {{ ids.length }} 份　{{ ids.map(title).join('、') }}
        </p>
        <button v-if="oldIds.length" type="button" class="link"
          :disabled="busy || !oldIds.every((id)=>readable(byId.get(id)))" @click="$emit('selection',oldIds)">
          沿用这些版本
        </button>
      </template>
      <label class="check"><input type="checkbox" v-model="reviewedChanges" :disabled="busy" />
        已核对变化，另建执行并保留历史</label>
    </section>
    <p v-if="error" role="alert" class="warn">{{ error }}</p>
    <div v-if="receipt" class="row ready" role="status">
      <span>已创建执行 {{ receipt.runId.slice(0,8) }}</span>
      <button type="button" class="link" @click="$emit('fresh')">另起研究任务</button>
      <el-button type="primary" @click="$emit('started',receipt)">查看任务</el-button>
    </div>
    <section v-else-if="preview" class="ready" aria-label="待确认计划" aria-live="polite">
      <p v-if="preview.expiresAt">确认截止时间　{{ new Date(preview.expiresAt).toLocaleString("zh-CN") }} · 过期请重新预览授权</p>
      <h3>第 {{ preview.planRev }} 版计划 · {{ goalTypes[goal].name }}</h3>
      <p>{{ objective.trim() }}</p>
      <p>冻结 {{ preview.versions.length }} 份版本 · {{ grantsText(preview.grants) }}</p>
      <p v-if="preview.limits && preview.grants.externalSearch">
        {{ preview.limits.rounds }} 轮 · {{ preview.limits.queries }} 条检索式 ·
        {{ preview.limits.candidates }} 个候选 · 至多新增 {{ preview.limits.additions }} 份 · 含重试最多 {{ preview.maxExternalCalls }} 次请求
      </p>
      <p v-for="(id,i) in preview.supplementClaims" :key="i">
        仅在「{{ registered.find(c => c.claimId === id)?.text }}」证据不足时发送「{{ preview.grants.queries[i] }}」
      </p>
      <div v-for="entry in registered" :key="entry.claimId" class="claim">
        <b>{{ entry.text }}</b>
        <p v-for="(quote, i) in entry.quotes" :key="i">“{{ quote }}”</p>
      </div>
      <ol class="steps">
        <li v-for="step in preview.steps" :key="step.stepId">
          <b>{{ step.stepId }} · {{ tools[step.tool] || step.tool }}</b>
          <p>依赖 {{ display(step.dependsOn) }}　输入 {{ display(step.inputs) }}</p>
          <p>条件 {{ display(step.when) }}　失败时 {{ display(step.onFailure) }}</p>
        </li>
      </ol>
      <p v-for="line in gaps" :key="line" class="warn">{{ line }}</p>
      <p v-for="line in preview.warnings" :key="line">{{ line }}</p>
      <div class="actions">
        <el-button type="primary" :loading="busy" :disabled="!!parent && !reviewedChanges" @click="confirm">确认执行</el-button>
        <el-button :disabled="busy" @click="invalidate">返回修改</el-button>
      </div>
    </section>
    <div v-else class="row">
      <span class="hint">{{ input.message || "先查看计划，确认后才会启动任务。" }}</span>
      <el-button type="primary" :loading="busy" :disabled="!input.body || (!!parent && !reviewedChanges)" @click="prepare">
        查看计划
      </el-button>
    </div>
  </section>
</template>

<script setup>
import { computed, onActivated, onBeforeUnmount, onDeactivated, ref, watch } from "vue";
import VerificationScope from "./VerificationScope.vue";
import { confirmBody, selection } from "./verificationScope.js";
import { versionDelta } from "./verificationClaims.js";
import {
  goalTypes, searchSources, operationKeys, planRequest, researchInput, validatePreview,
} from "./planWorkbench.js";

const props = defineProps({
  projectId: { type: String, required: true },
  papers: { type: Array, required: true },
  selectedIds: { type: Array, required: true },
  tasks: { type: Array, default: () => [] },
  request: { type: Function, required: true },
  parentRunId: String,
  replan: Object,
  initialPassage: Object,
});
const emit = defineEmits(["selection", "library", "read", "discover", "started", "fresh"]);
const hints = {
  VERIFY: "选择 1 至 100 份版本，确认命题与原文。",
  COMPARE: "选择 2 至 30 份版本，在目标中写明比较对象、条件与指标。",
  REVIEW: "选择 1 至 100 份版本，写明章节和关注点。提纲需另行确认。",
};
const groups = { kept: "保留", added: "新增", removed: "移出", changed: "修订变化" };
const tools = {
  prepare: "校验版本与可读页", select: "选择候选", retrieve: "逐文检索", check: "逐项初核",
  decide: "根据证据缺口决定是否补检", finalize: "终检与交付", compare: "对照原文",
  outline: "整理提纲，等待确认", compose: "按提纲整理候选摘录", approve: "确认提纲", graph: "整理引用关系",
  final: "复核原句与版本", OUTLINE_CONFIRMED: "提纲经用户确认后",
  ALWAYS: "必经", AFTER_INITIAL: "完成初核后", STOP: "停止执行",
  BLOCK_DEPENDENTS: "阻断依赖此步的任务", WAITING_INPUT: "等待确认", SKIP: "跳过",
  versions: "文献版本", claims: "命题", objective: "研究目标",
};
function display(item) {
  if (Array.isArray(item)) return item.map(display).join("、") || "无";
  if (/^s\d+\.output$/.test(item)) return item.split(".")[0] + " 的产物";
  return tools[item] || item || "无";
}
function grantsText(g) {
  if (!g?.externalSearch) return "关闭补检";
  return (g.sources || []).map((k) => searchSources[k] || k).join("、") + " · " +
    (g.queries || []).join(" / ");
}

const goal = ref("VERIFY"), objective = ref(""), editor = ref(null);
const queries = ref(["",""]), sources = ref([]), searchEnabled = ref(false);
const targets = ref([null,null]);
const questions = computed(() => {
  try { return editor.value?.claimEntries().map(e => e.body.text) || []; }
  catch { return []; }
});
function resetTargets() {
  targets.value = [null,null];
  invalidate();
}
const reviewedChanges = ref(false), error = ref(""), busy = ref(false);
const receipt = ref(null), preview = ref(null), registered = ref([]);
const keys = operationKeys();
let replace, visible = true;
const allow = (action) => action();
const length = computed(() => Array.from(objective.value.trim()).length);
const limit = computed(() => goal.value === "COMPARE" ? 30 : 100);
const byId = computed(() => new Map(props.papers
  .filter((p) => !p.projectId || p.projectId === props.projectId)
  .map((p) => [p.id,p])));
const available = computed(() => [...byId.value.values()]
  .filter((p) => !p.archived && !props.selectedIds.includes(p.id)));
const partial = computed(() => props.selectedIds.filter((id) => byId.value.get(id)?.status === "PARTIAL"));
const title = (id) => {
  const p = byId.value.get(id);
  return p?.filename && /\.txt$/i.test(p.filename) ? p.filename : p?.title || p?.filename || id;
};
const describe = (p) => title(p.id) + " · " + (p.version || p.id.slice(0,8)) +
  " · 解析修订 " + (p.parseRevision ?? "待处理");
function readable(p) {
  return p && !p.archived && ["READY","PARTIAL"].includes(p.status);
}
function addPaper(event) {
  const value = event.target.value;
  event.target.value = "";
  if (props.selectedIds.length < limit.value && readable(byId.value.get(value)) &&
      !props.selectedIds.includes(value))
    emit("selection", [...props.selectedIds,value]);
}
const scope = computed(() => {
  try { return { pins: selection([...byId.value.values()],props.selectedIds) }; }
  catch (e) { return { error: e.message, pins: [] }; }
});
const scopeError = computed(() => props.selectedIds.length ? scope.value.error : "");
const passage = computed(() => props.selectedIds.includes(props.initialPassage?.anchor?.versionId)
  ? props.initialPassage : undefined);
const passageKey = computed(() => JSON.stringify([props.projectId, passage.value?.anchor]));
const predecessor = ref(null);
const oldIds = computed(() => (predecessor.value?.versions || []).map((p) => p.versionId));
const parent = ref("");
const differences = computed(() => {
  const delta = versionDelta(predecessor.value?.versions || [], scope.value.pins);
  return Object.fromEntries(Object.entries(delta).filter(([, ids]) => ids.length));
});
const options = computed(() => ({
  externalSearch: searchEnabled.value, sources: sources.value,
  queries: queries.value.filter((s) => s.trim()),
  targets: targets.value.filter((_,i) => queries.value[i].trim()),
}));
const input = computed(() => {
  try {
    return { body: researchInput({
      projectId: props.projectId, goal: goal.value, objective: objective.value,
      papers: props.papers, selectedIds: props.selectedIds, options: options.value,
    }) };
  } catch (e) { return { message: e.message }; }
});
const gaps = computed(() => (preview.value?.preparation || []).flatMap((p) => {
  const pages = p.missingPages || [];
  if (!pages.length) return [];
  return [title(p.versionId) + " · 请补识别或复核第 " +
    pages.slice(0,12).map((item) => item.page).join("、") +
    (pages.length > 12 ? " 等 " + pages.length + " 页" : " 页")];
}));

function closeGrants() {
  searchEnabled.value = false;
  queries.value = ["",""];
  targets.value = [null,null];
  sources.value = [];
}
function invalidate() {
  if (preview.value) replace = { planId: preview.value.planId, planRev: preview.value.planRev };
  preview.value = null;
  receipt.value = null;
  registered.value = [];
  reviewedChanges.value = false;
  error.value = "";
  keys.clear();
}
watch(goal, closeGrants, {flush:"sync"});
watch([goal,objective,() => JSON.stringify(options.value),passageKey,
  () => JSON.stringify([props.projectId, props.selectedIds, scope.value.pins])], invalidate,
  {flush:"sync"});
watch([() => props.projectId, () => props.parentRunId], ([project,id], old) => {
  if (old?.[0] && old[0] !== project) {
    objective.value = "";
    goal.value = "VERIFY";
    if (id === old[1]) id = "";
  }
  invalidate();
  replace = undefined;
  parent.value = id || "";
  predecessor.value = id ? props.replan : null;
  closeGrants();
  if (id && props.replan) {
    goal.value = Object.hasOwn(goalTypes,props.replan.goal) ? props.replan.goal : "VERIFY";
    objective.value = props.replan.objective || "";
  }
}, {immediate:true,flush:"sync"});

function post(path, body) {
  return props.request("/projects/" + props.projectId + "/" + path, {
    method: "POST", headers: { "Idempotency-Key": keys.for(path,body) }, body,
  });
}
function execute(fn) {
  return keys.run(() => props.projectId, async (current) => {
    busy.value = true;
    error.value = "";
    try {
      await fn(current);
    } catch (e) {
      if (!current() || e.code === "STALE_CONTEXT") return;
      if (e.status === 409 || e.status === 404) {
        invalidate();
        replace = undefined;
      }
      error.value = e.message;
    } finally {
      busy.value = false;
    }
  });
}
function prepare() {
  if (!visible || preview.value || receipt.value || !input.value.body ||
      (parent.value && !reviewedChanges.value)) return;
  execute(async (current) => {
    const request = input.value.body;
    const claims = [];
    if (request.goal === "VERIFY") {
      const entries = editor.value?.claimEntries();
      if (!entries?.length) throw new Error("请确认核验命题与原文。");
      for (const entry of entries) {
        const saved = await post("claims",entry.body);
        if (!current() || !visible) return;
        if (saved.missingFields?.length || saved.quotes?.length !== entry.sources.length ||
            saved.quotes.some((quote,i) => quote !== entry.sources[i].quote))
          throw new Error("命题缺少必要条件或原句位置有变化，请重新核对。");
        claims.push({ ...saved, text:entry.body.text });
      }
    }
    const body = planRequest(request,claims,parent.value,replace,options.value.targets);
    const data = await post("plans?include=scope", body);
    if (!current()) return;
    validatePreview(body,data);
    preview.value = data;
    registered.value = claims;
  });
}
function confirm() {
  const plan = preview.value;
  if (!visible || !plan || !input.value.body || (parent.value && !reviewedChanges.value)) return;
  execute(async (current) => {
    const run = await post("runs",confirmBody(plan));
    if (!current()) return;
    if (!run?.runId || run.scopeId !== plan.scopeId)
      throw new Error("任务回执与确认范围不一致，请在任务中心核对。");
    preview.value = null;
    replace = undefined;
    parent.value = run.runId;
    predecessor.value = input.value.body;
    receipt.value = run;
    reviewedChanges.value = false;
    keys.clear();
  });
}
onActivated(() => { visible = true; });
onDeactivated(() => { visible = false; });
onBeforeUnmount(() => { visible = false; keys.clear(); });
</script>

<style scoped>
.work-plan {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 12px;
  border-radius: 14px;
  border: 1px solid #dfe7e4;
  background: #fff;
  color: #213f3b;
  padding: clamp(16px, 2.4vw, 28px);
  font-size: 14px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.work-plan h2 { font-size: 20px; }
.work-plan h3, .work-plan > .row label { font-weight: 600; font-size: 15px; }
.row, .actions, .check { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
.row { justify-content: space-between; }
.goals { display: flex; gap: 4px; background: #f0f5f4; border-radius: 9px; padding: 4px; }
.goals button, .link {
  border: 0;
  background: transparent;
  padding: 5px 10px;
  color: #3e635d;
  border-radius: 6px;
}
.goals button[aria-pressed=true] { color: #fff; font-weight: 600; background: #116d64; }
.link { color: #116d64; font-weight: 500; padding: 2px 0; }
.link:hover { text-decoration: underline; }
button:disabled { cursor: not-allowed; opacity: .6; }
.work-plan > textarea, .work-plan > select, .supplement input[type=text] {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  padding: 10px;
  border: 1px solid #bcd1cb;
  color: #213f3b;
  background: white;
  border-radius: 8px;
  text-overflow: ellipsis;
}
.work-plan > textarea { resize: vertical; min-height: 70px; }
:where(select, input, textarea):focus-visible { outline: 2px solid #197e72; outline-offset: 2px; }
.divider { border-top: 1px solid #e4ebe8; margin-block: 3px; }
.hint, .privacy, .steps p { font-size: 13px; color: #4d6662; }
.warn { color: #934314; }
.picked { margin: 0; padding: 0; list-style: none; max-height: 218px; overflow: auto; }
.picked li { padding: 8px 2px; border-bottom: 1px solid #ebf1ef; }
.name { flex: 1 1 160px; }
.work-plan :deep(.scope) { margin: 0; background: #fafcfb; padding: clamp(10px, 1.4vw, 20px); }
.check { cursor: pointer; }
.check input { margin: 0; width: 16px; height: 16px; accent-color: #116d64; }
.privacy summary { cursor: pointer; }
.supplement, .revision, .ready {
  min-width: 0;
  margin: 0;
  padding: 16px;
  border-radius: 10px;
  background: #f3f8f6;
  border: 1px solid #d3e5df;
}
.supplement, .revision, section.ready { display: grid; grid-template-columns: minmax(0,1fr); gap: 10px; }
.supplement legend { font-weight: 600; }
.query { display: grid; gap: 8px; grid-template-columns: repeat(auto-fit,minmax(min(220px,100%),1fr)); }
.query select { min-width: 0; max-width: 100%; padding: 8px; border-radius: 6px; border: 1px solid #aabdb8; }
.steps { margin: 0; padding: 0 0 0 24px; }
.steps li { padding: 8px 0; }
.steps li + li { border-top: 1px solid #d3e5df; }
.claim { padding: 10px 14px; background: white; border-left: 3px solid #4a9388; }
@media (max-width: 560px) {
  .goals { width: 100%; }
  .goals button { flex: 1; padding: 6px 2px; font-size: 13px; }
  .work-plan :deep(.scope .pair) { grid-template-columns: minmax(0,1fr); }
}
</style>
