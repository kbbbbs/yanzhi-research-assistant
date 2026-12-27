<template>
  <section class="run-details" aria-label="执行详情">
    <div class="heading">
      <h3>执行详情</h3>
      <span v-if="connection" role="status">{{ links[connection] }}</span>
      <el-button size="small" :disabled="Boolean(busy)" @click="restart">刷新详情</el-button>
    </div>
    <p v-if="message" role="alert" class="warning">{{ message }}</p>
    <template v-if="run">
      <p class="goal">{{ goals[run.goal] }}　{{ safeLabel(run.objective) }}</p>
      <div class="facts">
        <div>
          <h4>任务状态</h4>
          <strong>{{ statuses[run.status] || "待同步" }}</strong>
          <p>第 {{ run.attempt }} 次尝试 · 事件 {{ run.lastSeq || 0 }}</p>
          <p v-if="run.step">{{ safeLabel(run.step) }}</p>
        </div>
        <div>
          <h4>学术判定</h4>
          <p v-if="run.goal !== 'VERIFY'">本次产物供审阅，不授予核验句采用资格。</p>
          <ol v-else-if="judgments.length">
            <li v-for="item in judgments" :key="item.claimId">
              <strong>{{ verdicts[item.verdict] || "待核" }}</strong>
              <span v-if="item.stage !== 'FINAL'"> · 初核</span>
              <span v-if="item.totalCount != null"> · 已核 {{ item.checkedCount }} / {{ item.totalCount }}</span>
              <p v-if="item.gaps?.length">{{ texts(item.gaps) }}</p>
            </li>
          </ol>
          <strong v-else>{{ verdicts[run.summary?.verdict] || "暂无终检判断" }}</strong>
        </div>
      </div>
      <p v-if="run.status === 'PARTIAL'" class="warning">部分步骤未完成。已保存的结果仍可查看，请核对缺口后再重试。</p>
      <p v-if="readOnly && !canAbandon" class="warning">当前范围仅供回查。请刷新复核，或修改后新建计划。</p>
      <details v-if="pageIssues.length" class="warning">
        <summary>缺页与待复核原文 · {{ pageIssues.length }} 个版本</summary>
        <p v-for="issue in pageIssues" :key="issue.versionId">{{ issue.title }}（{{ issue.versionId }}） · {{ issue.message }}</p>
      </details>
      <p v-if="run.status === 'FAILED'" class="warning">{{ safeLabel(run.error?.message || run.error) || "任务失败，请检查执行记录与选文状态。" }}</p>
      <p v-if="run.missingVersionIds?.length" class="warning">未核版本　{{ texts(run.missingVersionIds) }}</p>
      <section class="output" v-if="run.supplement" aria-label="补检记录">
        <h4>补检记录 · {{ reasons[run.supplement.reason] || safeLabel(run.supplement.reason) }}</h4>
        <p>查询 {{ run.supplement.budget.sourceRequests || 0 }} 次 · 下载 {{ run.supplement.budget.downloadRequests || 0 }} 次 ·
          尝试 {{ run.supplement.budget.candidates }} 个候选 · 新增 {{ run.supplement.budget.additions }} 份 ·
          纳入核验 {{ run.supplement.budget.adopted || 0 }} 份</p>
        <template v-if="run.initialScopeId">
          <p>初核 {{ run.initialVersions.length }} 份 → 终检 {{ run.versions.length }} 份 ·
            筛查 {{ run.screenedClaimIds.length }} 条命题，重核 {{ run.recheckedClaimIds.length }} 条</p>
          <p>在“查看核验结果”中，可逐条对照初核和终检的依据及核查理由。</p>
          <ol>
            <li v-for="(d,i) in run.decisions.filter(d=>d.stage==='FINAL')" :key="d.claimId">
              Q{{ i+1 }}　{{ verdicts[run.decisions.find(x=>x.claimId===d.claimId && x.stage==='INITIAL')?.verdict] }}
              → {{ verdicts[d.verdict] }} · {{ d.adoptable ? "可采用" : "不可采用" }}
            </li>
          </ol>
        </template>
        <details>
          <summary>查看检索式、请求和版本差异</summary>
          <p v-for="(id,i) in run.supplementClaims" :key="i">
            命题 {{ safeLabel(id) }} · {{ safeLabel(run.grants.queries[i]) }}
          </p>
          <p v-if="run.initialScopeId">S0　{{ run.initialScopeId }}　→　S1　{{ run.scopeId }}</p>
          <p v-for="v in run.supplement.added" :key="v.versionId">新增 {{ v.versionId }} · 解析修订 {{ v.parseRev }}</p>
          <ol>
            <li v-for="(record,i) in run.supplement.records" :key="i">
              {{ safeLabel(record.source) }} · {{ actionsText[record.type] || safeLabel(record.type) }} ·
              {{ actionsText[record.status] || safeLabel(record.status) }} · 请求序号 {{ record.request }}
            </li>
          </ol>
        </details>
      </section>
      <p v-for="(w, i) in warnings" :key="i" class="warning">{{ w }}</p>

      <section v-if="run.result?.rows?.length" class="output">
        <h4>{{ kinds[run.result.kind] || "已保存结果" }}</h4>
        <p v-if="run.result.kind === 'COMPARE'">逐篇列出与目标匹配的原句。请核实数据、条件和指标，缺项不得用于排名。</p>
        <p v-else>按选定文献列出原文摘录。请核对版本、页码与实验条件，缺少原句的部分需要补证。</p>
        <p v-if="run.result.id">产物 {{ safeLabel(run.result.id) }} · 命中 {{ run.result.hits ?? "未统计" }}</p>
        <ol>
          <li v-for="(row, i) in run.result.rows" :key="i">
            <strong>{{ sourceTitle(row, i) }}</strong>
            <p v-if="row.missing" class="warning">{{ safeLabel(row.missing) || "缺少可用证据，请核对原文。" }}</p>
            <p v-if="row.excerpt">{{ safeLabel(row.excerpt) || "请回到原文查看此段。" }}</p>
            <small>版本 {{ safeLabel(row.versionId) }} · 解析修订 {{ row.parseRev }}
              <template v-if="row.page"> · 第 {{ row.page }} 页</template>
              <template v-if="row.blockId"> · 段落 {{ safeLabel(row.blockId) }}</template>
            </small>
          </li>
        </ol>
      </section>

      <div v-if="run.status === 'WAITING_INPUT'" class="waiting">
        <p v-if="canConfirm">确认后按以上提纲整理综述候选，沿用本次 {{ run.versions?.length }} 个版本及原授权。不会新增外发许可或写入草稿。</p>
        <p v-else-if="canAbandon">上次补查的结果尚未确认。放弃后只用原选文完成终检，已用额度保留，系统不会重发请求。</p>
        <p v-else-if="readOnly || run.actions?.includes('REPLAN')">原输入需要重新核对。请修改并新建关联计划，旧执行和已保存成果保留。</p>
        <p v-else>请先核对已执行操作的结果。状态未确认前，请勿重复提交。</p>
        <p v-if="run.deadline">待办截止时间　{{ time(run.deadline) }}{{ expired ? "（已过期）" : "" }}</p>
      </div>
      <div class="actions">
        <el-button v-if="canConfirm" type="primary"
          :disabled="locked || expired" @click="act('resume')">确认继续</el-button>
        <el-button v-if="canAbandon" type="primary"
          :disabled="locked || expired" @click="act('abandon')">放弃补查并继续</el-button>
        <el-button v-if="['FAILED','PARTIAL','CANCELLED'].includes(run.status)"
          :disabled="locked || readOnly || run.retryable === false" @click="act('retry')">重试本次执行</el-button>
        <el-button v-if="!isTerminalTask(run) && (run.status !== 'WAITING_INPUT' || run.actions?.includes('CANCEL'))"
          :disabled="locked" @click="act('cancel')">取消执行</el-button>
        <el-button v-if="run.goal === 'VERIFY'" :disabled="locked" @click="$emit('view', task)">查看核验结果</el-button>
        <HistoryRerun :project-id="projectId" :run-id="task.id" :status="run.status"
          :disabled="locked" @started="$emit('started',$event)" />
        <el-button :disabled="locked" @click="$emit('replan', run)">修改并新建计划</el-button>
      </div>

      <details open>
        <summary>实际路径</summary>
        <p v-if="!records.length">等待执行记录</p>
        <ol v-else class="timeline">
          <li v-for="event in records" :key="event.seq">
            <span class="sequence">#{{ event.seq }} · 第 {{ event.attempt }} 次</span>
            <div>
              <b>{{ stepLabel(event) }}</b>
              <span v-if="event.payload?.status"> · {{ statuses[event.payload.status] || safeLabel(event.payload.status) }}</span>
              <p v-if="event.payload?.detail">{{ safeLabel(event.payload.detail) }}</p>
              <p v-if="event.payload?.reason">原因　{{ reasons[event.payload.reason] || safeLabel(event.payload.reason) }}</p>
              <p v-if="texts(event.payload?.inputIds)">输入　{{ texts(event.payload.inputIds) }}</p>
              <p v-if="texts(event.payload?.outputIds)">产物　{{ texts(event.payload.outputIds) }}</p>
              <small>{{ time(event.time) }}
                <template v-if="event.payload?.hits != null"> · 命中 {{ event.payload.hits }}</template>
                <template v-if="event.payload?.elapsedMs != null"> · {{ event.payload.elapsedMs }} 毫秒</template>
                <template v-if="event.payload?.reusedFrom"> · 复用第 {{ texts(event.payload.reusedFrom) }} 次尝试的产物</template>
              </small>
            </div>
          </li>
        </ol>
      </details>

      <details>
        <summary>已确认计划 · 修订 {{ run.planRev }}</summary>
        <p>计划 {{ safeLabel(run.planId) }} · 执行 {{ safeLabel(run.runId) }}</p>
        <p v-if="run.parentRunId">关联前序执行 {{ safeLabel(run.parentRunId) }}</p>
        <ol class="plan">
          <li v-for="step in run.steps" :key="step.stepId">
            <b>{{ stepLabel(step) }}</b> · 依赖 {{ texts(step.dependsOn) || "无" }}
            <p>输入 {{ stepInputs(step.inputs) }} · 条件 {{ rules[step.when] || safeLabel(step.when) }}
              · 失败时{{ rules[step.onFailure] || safeLabel(step.onFailure) }}</p>
          </li>
        </ol>
      </details>

      <details>
        <summary>范围与授权 · {{ run.versions?.length || 0 }} 个版本</summary>
        <p>范围 {{ safeLabel(run.scopeId) }}</p>
        <p>外部补检 {{ run.grants?.externalSearch ? "已授权" : "未授权" }} · 已请求 {{ run.budget?.requests ?? "未记录" }} 次</p>
        <p v-if="run.grants?.externalSearch">许可来源 {{ texts(run.grants.sources) }} · 查询式 {{ texts(run.grants.queries) }}</p>
        <p>生成 {{ grant("generation") }} · 向量 {{ grant("embedding") }} · OCR {{ grant("ocr") }}</p>
        <p v-if="run.budget?.remaining" class="remaining">
          预算余额 / 上限
          <span v-for="(label, key) in quotas" :key="key">
            {{ label }} {{ run.budget.remaining[key] ?? "—" }} / {{ run.limits?.[key] ?? "—" }}
          </span>
        </p>
        <ol>
          <li v-for="v in run.versions" :key="v.versionId">
            {{ safeLabel(v.title) }} {{ safeLabel(v.versionId) }} · 解析修订 {{ v.parseRev }}
          </li>
        </ol>
      </details>
    </template>
  </section>
</template>

<script setup>
import { computed, ref, watch } from "vue";
import HistoryRerun from "./HistoryRerun.vue";
import { getToken } from "./api.js";
import { isTerminalTask } from "./state.js";
import { followRun, latestDecisions, pageGaps, readRunEvents, runAction, safeLabel } from "./runEvents.js";

const props = defineProps({ projectId: String, task: Object, request: Function, papers: Array });
const emit = defineEmits(["refresh", "replan", "view", "started"]);
const run = ref(null), busy = ref(""), message = ref(""), connection = ref(""), expired = ref(false);
const locked = computed(() => Boolean(busy.value) || connection.value === "loading");
const readOnly = computed(() => run.value?.readOnly || run.value?.scopeValid === false);
const pageIssues = computed(() => pageGaps(run.value?.preparation));
const canConfirm = computed(() => !readOnly.value && run.value?.status === "WAITING_INPUT" &&
  run.value.pendingId && Array.isArray(run.value.actions) && run.value.actions.includes("CONFIRM"));
const canAbandon = computed(() => run.value?.goal === "VERIFY" && !run.value.readOnly &&
  run.value.status === "WAITING_INPUT" && run.value.pendingId && run.value.actions?.includes("ABANDON_SUPPLEMENT"));
const judgments = computed(() => latestDecisions(run.value?.decisions));
const warnings = computed(() => (run.value?.warnings || []).map(safeLabel).filter(Boolean));
const records = computed(() => (run.value?.events || []).filter(e => e.type !== "DELTA"));
const links = {
  loading: "正在同步", ready: "已同步，正在连接事件流", live: "实时更新", done: "执行已结束",
  poll: "连接中断，每 3 秒重新同步", unavailable: "任务不存在或无权访问",
};
const goals = { VERIFY: "核验进展", COMPARE: "多文对比", REVIEW: "准备综述" };
const kinds = { OUTLINE: "综述提纲", REVIEW: "综述候选", COMPARE: "对比结果" };
const quotas = { rounds: "轮次", queries: "查询式", candidates: "候选", additions: "新增" };
const statuses = {
  QUEUED: "排队中", RUNNING: "执行中", WAITING_INPUT: "等待确认", PARTIAL: "部分完成",
  FAILED: "失败", CANCELLED: "已取消", SUCCEEDED: "已完成", SKIPPED: "已跳过", REUSED: "已复用",
};
const verdicts = {
  SUPPORTED: "支持", REFUTED: "反驳", CONFLICT: "证据冲突", INCOMPARABLE: "不可直接比较",
  INSUFFICIENT: "证据不足", PARTIAL: "部分支持", PENDING: "待核",
};
const tools = {
  prepare: "核对选文", graph: "梳理引用", select: "筛选候选", retrieve: "检索原文", check: "初核",
  decide: "评估缺口", finalize: "终检", final: "复核原句", compare: "对齐比较", outline: "生成提纲", compose: "生成候选",
  confirm: "确认提纲", supplement: "补检", STEP: "步骤", RESULT: "产物", END: "本次结束",
  INPUT_REQUIRED: "等待确认", DECISION: "分支判断", START: "开始执行",
};
const rules = {
  AFTER_INITIAL: "初核后", ALWAYS: "始终执行", STOP: "停止", BLOCK_DEPENDENTS: "暂停依赖步骤",
  WAIT: "等待输入", SKIP: "跳过", CONFIRMED: "确认后", AFTER_CONFIRMATION: "确认后", OUTLINE_CONFIRMED: "提纲确认后",
};
const actionsText = {
  search:"检索", download:"获取原件", candidate:"候选", acquire:"入库", prepare:"解析",
  METADATA_ONLY:"仅题录", DUPLICATE:"重复，已排除", INCOMPLETE:"解析不完整", IDENTITY_REVIEW:"待核对研究归属",
  READY:"可核验", PENDING:"已预留", SUCCEEDED:"成功", FAILED:"失败", TIMEOUT:"超时", INVALID_OR_ARCHIVED:"无效或已归档",
};
const reasons = {
  ABANDONED:"已放弃补查，按原范围终检，未重发请求",
  EXHAUSTED:"已处理可用候选", CAPACITY:"已到新增上限", CANDIDATE_LIMIT:"已到候选上限",
  NO_APPROVED_QUERY:"缺口未绑定授权检索式", IN_PROGRESS:"处理中", UNCERTAIN:"上次响应未确认，已停止重发",
  DEADLINE:"时间已用完", RETRY_EXCEEDS_DEADLINE:"重试将超过剩余时间", GAP_APPROVED:"证据不足，已匹配授权检索式",
  NEW_EVIDENCE:"新增材料可能改变判断，重新核对", NO_CHANGE:"新增材料没有影响，保留判断", INCOMPLETE:"先补齐未读内容",
  SEARCH_NOT_CONNECTED: "外部补检尚未接入，按已选材料完成核验",
  NO_GRANT: "未获外部补检授权，仅核对已选材料", NO_GAP: "初核未发现需要补检的缺口",
  REUSED: "本次输入未发生变化，沿用已核对的成果", INPUT_REQUIRED: "待办已超时，请重新核对输入",
  PLAN_STALE: "选文或授权已变化，须重新预览计划", BUDGET_EXHAUSTED: "已达到本次补检上限",
};
function time(value) {
  return Number.isFinite(Date.parse(value)) ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "";
}
function texts(value) {
  return (Array.isArray(value) ? value : [value]).map(v =>
    Number.isFinite(v) ? String(v) : safeLabel(v)).filter(Boolean).join("、");
}
function grant(name) {
  return run.value?.grants?.[name]?.length ? "已授权" : "未授权";
}
function stepLabel(item) {
  if (item.stepId === "run") return "执行状态";
  const name = item.tool || run.value?.steps?.find(s => s.stepId === item.stepId)?.tool || item.type;
  return [safeLabel(item.stepId), tools[name] || safeLabel(name)].filter(Boolean).join(" · ");
}
function sourceTitle(row, i) {
  const name = props.papers?.find(p => p.id === row.versionId)?.filename;
  const original = safeLabel(row.title);
  return (original && original !== safeLabel(row.excerpt) ? original : safeLabel(name)) || "文献 " + (i + 1);
}
function stepInputs(inputs) {
  const labels = { versions:"文献版本", claims:"命题", objective:"研究目标" };
  return (inputs || []).map(k => labels[k] || safeLabel(k).replace(/\.output$/, " 的产物")).join("、") || "未记录";
}

let stop, deadline, generation = 0;
const keys = new Map();
const endpoint = computed(() => "/projects/" + encodeURIComponent(props.projectId) + "/runs/" + encodeURIComponent(props.task.id));
function reset() {
  ++generation;
  stop?.();
  clearTimeout(deadline);
}
function restart() {
  reset();
  const epoch = generation, path = endpoint.value;
  connection.value = "loading";
  let status = props.task.status;
  stop = followRun({
    runId: props.task.id,
    load: signal => props.request(path + "/execution", { signal }),
    async connect(last, signal, receive, ready) {
      const response = await fetch("/api/research" + path + "/events", {
        signal,
        headers: {
          Accept: "text/event-stream", Authorization: "Bearer " + getToken(), "Last-Event-ID": String(last),
        },
      });
      if (signal.aborted) return;
      if (!response.ok || !response.headers.get("content-type")?.includes("text/event-stream"))
        throw new Error("事件连接中断");
      ready();
      await readRunEvents(response.body, receive);
    },
    changed(snapshot) {
      if (epoch !== generation) return;
      run.value = snapshot;
      clearTimeout(deadline);
      const waiting = snapshot.status === "WAITING_INPUT";
      const remaining = Date.parse(snapshot.deadline) - Date.now();
      expired.value = waiting && !(remaining > 0);
      if (waiting && remaining > 0) {
        deadline = setTimeout(() => {
          expired.value = true;
          if (!busy.value) restart();
        }, remaining);
      }
      if (status !== snapshot.status) {
        status = snapshot.status;
        emit("refresh");
      }
    },
    link(state) {
      if (epoch !== generation) return;
      if (state === "unavailable") run.value = null;
      connection.value = state;
    },
  });
}
watch(endpoint, (_, previous, cleanup) => {
  keys.clear();
  run.value = null;
  busy.value = message.value = "";
  restart();
  cleanup(reset);
}, { immediate: true });

async function act(action) {
  if (locked.value) return;
  const current = run.value;
  reset();
  const epoch = generation;
  busy.value = action;
  message.value = "";
  try {
    const options = runAction(action, current, keys);
    const operation = action === "abandon" ? "resume" : action;
    await props.request(endpoint.value + "/" + operation, options);
    if (epoch === generation) emit("refresh");
  } catch (error) {
    if (epoch !== generation) return;
    message.value = error.status === 409 ? "任务或输入已变化，请核对最新状态。" :
      error.status === 0 ? "未收到操作回执。核对当前状态后，可用相同请求重试。" :
      "本次操作未完成，请核对输入、权限和待办期限。";
  } finally {
    if (epoch === generation) {
      busy.value = "";
      restart();
    }
  }
}
</script>

<style scoped>
.run-details { margin-top: 18px; border-top: 1px solid var(--border); padding-top: 16px; min-width: 0; width: 100%; color: #233d39; font-size: 14px; line-height: 1.7; overflow-wrap: anywhere; }
.run-details h3, .run-details h4 { margin: 0; }
.run-details h4, .sequence, small { color: #516962; font-size: 13px; }
.heading, .actions, .remaining { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 15px; }
.heading h3 { flex: 1; font-size: 17px; }
.heading span { color: #496761; font-size: 13px; }
.goal { margin: 10px 0; font-weight: 600; }
.facts { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.facts > div { padding: 12px 16px; background: #f2f7f5; border-radius: 6px; }
.facts strong { font-size: 16px; }
.facts ol, .timeline { margin: 0; padding: 0; list-style: none; }
.warning, .waiting { color: #874714; margin-top: 10px; }
.actions { margin: 15px 0; }
.actions .el-button { margin-left: 0; }
details { border-top: 1px solid var(--border); padding: 10px 0; }
summary { font-size: 14px; font-weight: 600; cursor: pointer; }
details[open] summary { margin-bottom: 10px; }
.timeline { max-height: 340px; overflow: auto; }
.timeline li { display: grid; grid-template-columns: 120px 1fr; padding: 8px 0; border-bottom: 1px solid #edf2f0; }
.plan li, .output li { margin-bottom: 12px; }
.output { margin: 16px 0; padding-left: 14px; border-left: 3px solid #569c90; }
.output ol, details > ol:not(.timeline) { padding-left: 22px; }
@media (max-width: 680px) {
  .facts, .timeline li { grid-template-columns: minmax(0, 1fr); }
  .actions { gap: 8px; }
}
</style>
