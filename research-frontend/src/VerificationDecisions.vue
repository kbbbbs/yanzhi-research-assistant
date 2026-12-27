<template>
  <section
    ref="judgments"
    tabindex="-1"
    class="decisions"
    aria-label="核验判定"
  >
    <header>
      <strong>逐项判定</strong>
      <span v-if="result.summary"
        >{{ verdicts[result.summary.verdict] || result.summary.verdict }} · 支持
        {{ result.summary.supported }} / {{ result.summary.total }}</span
      >
    </header>
    <p v-if="result.planRev">计划修订 {{ result.planRev }}</p>
    <details v-if="result.initialScopeId">
      <summary>范围变化 · 初核 {{ result.initialVersions.length }} 份 → 终检 {{ result.versions.length }} 份</summary>
      <p>S0　{{ result.initialScopeId }}　→　S1　{{ result.scopeId }}</p>
      <p v-for="v in result.supplement.added" :key="v.versionId">新增版本 {{ v.versionId }} · 解析修订 {{ v.parseRev }}</p>
      <p>筛查 {{ result.screenedClaimIds.length }} 条命题，重新核验 {{ result.recheckedClaimIds.length }} 条。</p>
    </details>
    <el-button :loading="exporting" @click="downloadReport">下载核验结果 Markdown</el-button>
    <p v-if="exportError" role="alert">{{ exportError }}</p>
    <div v-if="result.summary?.distribution" class="tags">
      <span v-for="(n, v) in result.summary.distribution" :key="v"
        >{{ verdicts[v] || v }} {{ n }}</span
      >
    </div>
    <section
      class="claim-result"
      v-for="(record, i) in records"
      :key="record.id"
    >
      <h3>命题 {{ i + 1 }}　{{ record.item?.text || record.id }}</h3>
      <template v-for="(s, k) of record.item?.origins || []" :key="k">
        <blockquote>
          {{ s.quote
          }}<small v-if="s.versionId"
            >　{{ source(s.versionId) }} ·
            {{ s.page ? "第 " + s.page + " 页 · " : "" }}{{ s.blockId }}</small
          >
        </blockquote>
        <p v-if="s.translation">参考译文 · {{ s.translation }}</p>
      </template>
      <p v-if="record.date">
        起点　{{ record.date.reportedDate || record.date.start || "时间待核"
        }}{{ record.date.end ? " 至 " + record.date.end : "" }}　{{
          record.date.dateBasis
        }}
      </p>
      <details
        v-if="
          record.date &&
          (record.date.precision ||
            record.date.scopeConfirmedBy != null ||
            record.date.locations?.length)
        "
        class="origin-dates"
      >
        <summary>起点日期与早版原句</summary>
        <p v-if="record.date.precision">
          精度 ·
          {{ datePrecision[record.date.precision] || record.date.precision }}
        </p>
        <p v-if="record.date.scopeConfirmedBy != null">
          账号
          {{
            record.date.scopeConfirmedBy
          }}
          仅确认范围，日期和结论仍须核对原文。
        </p>
        <ol v-if="record.date.locations?.length">
          <li v-for="(location, i) in record.date.locations" :key="i">
            <p>
              {{ location.date }} · 版本 {{ location.versionId }} · 解析修订
              {{ location.parseRev }}
              <span v-if="location.page"> · 第 {{ location.page }} 页</span>
              · 块 {{ location.blockId }} · 字符 [{{ location.start }},
              {{ location.end }})
            </p>
            <blockquote>{{ location.quote }}</blockquote>
            <button
              v-if="
                location.versionId &&
                location.quote &&
                location.blockId &&
                location.parseRev
              "
              @click="
                $emit('back', { anchor: location, quote: location.quote })
              "
            >
              查看起点原文
            </button>
          </li>
        </ol>
      </details>
      <div v-if="record.initial && record.final" class="compare">
        <span
          >初核 · {{ verdicts[record.initial.verdict] }} · 已核
          {{ record.initial.checkedCount }} / {{ record.initial.totalCount }} ·
          不可采用</span
        >
        <span>终检 · {{ verdicts[record.final.verdict] }}</span>
        <button type="button" @click="showChanges(record)">对照依据变化</button>
        <button v-if="result.parentRunId && record.final.previousEvidenceChanges"
          type="button" @click="showChanges(record, true)">与上次终检对照</button>
        <small v-else-if="result.parentRunId">缺少同一命题修订的上次对照记录。</small>
      </div>
      <div v-if="record.latest" class="judgment" :class="record.latest.verdict">
        <strong
          >{{ record.final ? "终检" : "初核" }} ·
          {{ verdicts[record.latest.verdict] || record.latest.verdict }}</strong
        >
        <span>{{
          eligibility(record.latest, result.scopeValid && !result.readOnly)
            ? "符合采用条件"
            : "不可采用"
        }}</span>
        <span
          >已核 {{ record.latest.checkedCount }} /
          {{ record.latest.totalCount }} 份 · 后续研究
          {{ record.latest.laterWorkCount }} 项</span
        >
      </div>
      <template v-if="record.latest">
        <p>{{ decisionReasons(record.latest) }}</p>
        <p
          v-if="eligibility(record.latest, result.scopeValid)"
          class="sentence"
        >
          {{ record.latest.sentence }}
        </p>
        <p v-if="record.latest.gaps?.length" class="gaps">
          还需核对　{{ record.latest.gaps.map(describe).join("、") }}
        </p>
        <div class="tags" v-if="record.latest.evidenceIds?.length">
          <button
            v-if="record.latest.verdict === 'CONFLICT'"
            @click="compare(record.latest.evidenceIds, record.id)"
          >
            对照正反证据
          </button>
          <button
            v-for="(id, k) in record.latest.evidenceIds"
            :key="id"
            @click="inspect(id, record.id)"
          >
            证据 {{ k + 1 }}
          </button>
        </div>
        <div
          v-if="focus?.claim === record.id"
          class="readback"
          aria-live="polite"
        >
          <button type="button" class="close" @click="close">收起证据</button>
          <p v-if="error" role="alert">{{ error }}</p>
          <template v-else-if="focus.changes">
            <p v-if="!changes">正在核对原文及出处…</p>
            <section v-else class="history-changes" data-testid="evidence-changes">
              <h3>新增 {{ changes.added.length }} · 撤回 {{ changes.withdrawn.length }} · 未变化 {{ changes.kept.length }}</h3>
              <p v-if="changes.previous">上次终检 · 计划修订 {{ changes.previous.planRev }} · 判断修订 {{ changes.before.decisionRev }} · 只读</p>
              <p>{{ changes.previous ? "上次终检" : "初核" }}判定理由 · {{ decisionReasons(changes.before) }}</p>
              <p>终检判定理由 · {{ decisionReasons(record.final) }}</p>
              <p v-if="changes.withdrawn.length" class="gaps">撤回表示本次终检不再列出该依据，旧快照仍可回查。</p>
              <p v-if="!changes.added.length && !changes.withdrawn.length && !changes.kept.length">
                两个阶段均未列出依据。
              </p>
              <template v-for="(title, group) in changeLabels" :key="group">
                <details v-if="changes[group].length" :open="group !== 'kept'">
                  <summary>{{ title }} · {{ changes[group].length }} 条</summary>
                  <article v-for="row in changes[group]" :key="row.entry.evidenceId" class="check-row">
                    <strong>{{ source(row.entry.anchor.versionId, row.after ? result : changes.previous || result) }}</strong>
                    <span v-if="row.entry.anchor.page"> · 第 {{ row.entry.anchor.page }} 页</span>
                    · 解析修订 {{ row.entry.anchor.parseRev }} · {{ directions[row.entry.direction] }}
                    <blockquote>{{ row.entry.quote }}</blockquote>
                    <p v-if="row.entry.conditions">{{ conditionText(row.entry.conditions) }}</p>
                    <p v-if="group !== 'kept'" class="change-reason" data-testid="change-reason">
                      {{ changeReason(row, title) }}
                    </p>
                    <p>{{ changes.previous ? "上次终检" : "初核" }}记录 · {{ row.initialReason ? describe(row.initialReason) : "未记录核查理由" }}</p>
                    <p>终检记录 · {{ row.finalReason ? describe(row.finalReason) : "未记录核查理由" }}</p>
                    <div class="tags">
                      <button v-if="row.before" type="button" @click="inspect(row.before.evidenceId, record.id, changes.previous)">
                        {{ changes.previous ? "回查上次终检依据" : "回查初核依据" }}
                      </button>
                      <button v-if="row.after" type="button" @click="inspect(row.after.evidenceId, record.id)">回查终检依据</button>
                    </div>
                  </article>
                </details>
              </template>
            </section>
          </template>
          <div v-else-if="focus.comparing" class="opposite">
            <section v-for="dir in ['FOR', 'AGAINST']" :key="dir">
              <h3>{{ directions[dir] }}</h3>
              <p v-if="!sides[dir].length">
                {{ reading ? "正在读取…" : "这组证据暂时未能定位。" }}
              </p>
              <div v-for="entry in sides[dir]" :key="entry.evidenceId">
                <blockquote>{{ entry.quote }}</blockquote>
                <p>
                  {{ source(entry.anchor.versionId) }} ·
                  {{
                    entry.anchor.page
                      ? "第 " + entry.anchor.page + " 页 · "
                      : ""
                  }}{{ entry.anchor.blockId }} · 解析
                  {{ entry.anchor.parseRev }} · [{{ entry.anchor.start }},
                  {{ entry.anchor.end }})
                </p>
                <p v-if="entry.conditions">
                  {{ conditionText(entry.conditions) }}
                </p>
                <small
                  >{{ entry.reportedDate || "时间待核" }}　{{
                    entry.dateBasis
                  }}</small
                >
              </div>
            </section>
          </div>
          <p v-else-if="!evidence">正在回查原文…</p>
          <template v-else>
            <strong
              >{{ directions[evidence.direction] }} ·
              {{ roles[evidence.role] }}</strong
            >
            <p>
              {{ source(evidence.anchor.versionId, focus.previous || result) }} ·
              {{
                evidence.anchor.page
                  ? "第 " + evidence.anchor.page + " 页 · "
                  : ""
              }}{{ evidence.anchor.blockId }} · 解析修订
              {{ evidence.anchor.parseRev }} · 字符 [{{
                evidence.anchor.start
              }}, {{ evidence.anchor.end }})
            </p>
            <blockquote>{{ evidence.quote }}</blockquote>
            <p v-if="focus.previous">上次终检的冻结摘录 · 只读</p>
            <button v-else @click="$emit('back', evidence)">定位原文</button>
            <p v-if="evidence.anchor.cell">
              表格　{{ cellText(evidence.anchor.cell) }}
              <button v-if="!focus.previous" type="button" @click="$emit('plot',evidence)">用该表绘图</button>
            </p>
            <p v-if="evidence.conditions">
              {{ conditionText(evidence.conditions) }}
            </p>
            <p>
              报告时间　{{ evidence.reportedDate || "待核" }}　{{
                evidence.dateBasis
              }}
            </p>
            <small
              >文献版本 {{ evidence.anchor.versionId }} · 证据
              {{ evidence.evidenceId }}</small
            >
          </template>
        </div>
        <div v-if="record.priority.length" class="reading-order">
          <strong>优先阅读 · 前 {{ record.priority.length }} 份</strong>
          <ol>
            <li v-for="entry in record.priority" :key="entry.versionId">
              {{ source(entry.versionId) }} ·
              {{ priorityReason(entry.priorityReason) }}
            </li>
          </ol>
        </div>
        <details>
          <summary>逐文核查 · {{ record.latest.totalCount }} 份版本</summary>
          <div
            class="check-row"
            v-for="{ check, trace } in record.checks"
            :key="check.versionId"
          >
            <div>
              <strong>{{ source(check.versionId) }}</strong> ·
              {{ check.checked ? "已核" : "未核" }} ·
              {{ describe(check.reason) }}
            </div>
            <p v-if="trace?.readingOrder">
              阅读顺序 {{ trace.readingOrder }} ·
              {{ priorityReason(trace.priorityReason) }}
            </p>
            <p v-if="trace">
              {{ relations[trace.dateRelation] || "时间待核" }} ·
              {{ trace.reportedDate || "日期不明" }}　{{ trace.dateBasis }}
            </p>
            <small v-if="trace?.mode"
              >{{
                trace.mode === "KEYWORD_ONLY" ? "本地关键词检索" : trace.mode
              }}
              · 目标命中 {{ trace.targetHits ?? "未知" }} · 反向检索命中
              {{ trace.counterHits ?? "未知" }}</small
            >
            <div class="tags">
              <button
                v-for="(id, j) in check.evidenceIds"
                :key="id"
                @click="inspect(id, record.id)"
              >
                查看该文证据 {{ j + 1 }}
              </button>
            </div>
          </div>
        </details>
        <details v-if="record.initial && record.final">
          <summary>回看初核记录</summary>
          <p>
            初核 · {{ verdicts[record.initial.verdict] }} · 不可采用 · 后续研究
            {{ record.initial.laterWorkCount }} 项
          </p>
          <p>{{ decisionReasons(record.initial) }}</p>
          <p v-for="check in record.initial.checks" :key="check.versionId">
            {{ source(check.versionId) }} ·
            {{ check.checked ? "已核" : "未核" }} · {{ describe(check.reason) }}
          </p>
          <div class="tags">
            <button
              v-for="(id, k) in record.initial.evidenceIds"
              :key="id"
              @click="inspect(id, record.id)"
            >
              初核证据 {{ k + 1 }}
            </button>
          </div>
        </details>
      </template>
      <p v-else>尚未完成此项判定。</p>
    </section>
    <VerifiedWriting
      v-if="
        !result.readOnly &&
        result.scopeValid &&
        ['SUCCEEDED', 'PARTIAL'].includes(result.status) &&
        result.scopeId
      "
      ref="writing"
      :initial-draft="initialDraft"
      :initial-compose="initialCompose"
      @review="judgments.focus()"
      @back="$emit('back', $event)"
      :records="records"
      :result="result"
      :project-id="projectId"
      :user-id="userId"
    />
  </section>
</template>
<script setup>
import { evidenceScope } from "./supplementScope.js";
import { compareEvidence } from "./evidenceChanges.js";
import { computed, ref, shallowRef, watch, onBeforeUnmount } from "vue";
import { request, downloadText } from "./api.js";
import { verificationReport } from "./verificationReport.js";
import { eligibility, labels, choices } from "./verificationClaims.js";
import VerifiedWriting from "./VerifiedWriting.vue";
defineEmits(["back","plot"]);
const judgments = ref(null);
const writing = ref(null);
defineExpose({
  pendingComposition: () => writing.value?.pendingComposition(),
  persistComposition: () => writing.value?.persistComposition(),
  resumeDraft: () => writing.value?.resumeDraft(),
  saveDraft: () => writing.value?.saveDraft() ?? true,
  downloadDraft: () => writing.value?.downloadDraft(),
});
const props = defineProps({
  result: Object,
  initialDraft: String,
  initialCompose: Boolean,
  projectId: String,
  userId: [String, Number],
});
const datePrecision = {
  DAY: "日",
  MONTH: "月",
  YEAR: "年",
  INTERVAL: "区间",
  UNKNOWN: "未知",
};
const verdicts = {
  SUPPORTED: "支持",
  REFUTED: "反驳",
  CONFLICT: "证据冲突",
  INCOMPARABLE: "不可直接比较",
  INSUFFICIENT: "证据不足",
  PENDING: "待核",
  PARTIAL: "部分支持",
};
const directions = { FOR: "支持证据", AGAINST: "反证", CONTEXT: "上下文" };
const roles = {
  ORIGIN: "原始问题",
  REFERENCE: "引文",
  METHOD: "方法",
  EXPERIMENT: "实验",
  RESULT: "结果",
  LIMITATION: "限制",
  COUNTER: "反例",
};
const relations = {
  LATER: "后续研究",
  PRIOR: "已有工作",
  UNCERTAIN: "时间待核",
  ORIGIN: "原始研究",
  SAME_WORK: "同文版本",
};
const reasons = {
  ...verdicts,
  ...relations,
  BOTH_DIRECTIONS: "同条件下同时出现支持与反对结果",
  ROW_NOT_ALIGNED: "配置不一致",
  TABLE_REVIEW_REQUIRED: "表格需人工复核",
  NO_RESOURCE_MEASUREMENT: "无所需资源实测",
  UNIT_MISMATCH: "单位不符",
  CONDITION_MISMATCH: "适用条件不一致",
  DIRECT_COUNTER: "直接反证",
  NO_BASELINE: "缺少对照基线",
  NO_DIRECT: "没有找到直接依据",
  PAGE_FAILED: "有页面解析失败",
  BATCH_FAILED: "批次加载失败，未核版本已单独列出",
  TARGET_INCOMPLETE: "指定研究尚未全部核实",
  VERSION_DISAGREEMENT: "同一研究的不同版本结论不一",
  IDENTITY_UNCERTAIN: "研究归属待确认",
  OUT_OF_SCOPE: "来源不在当前范围",
  COUNTER: "出现反证",
  DATE_UNKNOWN: "日期未知",
  SOURCE_INVALID: "来源失效",
  NO_EVIDENCE: "未找到直接证据",
  NO_MATCH: "未命中",
  NO_DIRECT_EVIDENCE: "缺少直接实证",
  KEY_PAGE_MISSING: "关键页缺失",
  DATE_OVERLAP: "时间区间重叠",
  SAME_WORK: "同一研究",
  INCOMPATIBLE_CONDITIONS: "条件不一致",
  CONFLICTING_EVIDENCE: "出现相反结果",
  DIRECT_SUPPORT: "有直接依据",
};
const describe = (k) => reasons[k] || k;
const decisionReasons = d => d.reasonCodes?.map(describe).join(" · ") || "未记录判定理由";
const source = (id, snapshot = props.result) =>
  snapshot.preparation?.find((p) => p.versionId === id)?.title || id;
const transitionReasons = {
  VERSION_ADDED: "本次纳入该文献版本，摘录随版本加入核验范围。",
  VERSION_REMOVED: "本次未纳入该文献版本，摘录退出核验范围。",
  DIRECTION_CHANGED: "同一原文位置的证据方向发生变化。",
  CONDITIONS_CHANGED: "同一原文位置对应的实验条件发生变化。",
  ROLE_CHANGED: "同一原文位置的证据用途发生变化。",
  QUOTE_CHANGED: "同一原文位置的摘录发生变化。",
  SOURCE_METADATA_CHANGED: "同一原文位置的来源信息发生变化。",
  INCLUDED_ON_RECHECK: "复核时首次列出这条摘录，未记录更具体的成因。",
  ABSENT_ON_RECHECK: "复核时未再列出这条摘录，未记录更具体的成因。",
};
const gates = {
  PRIOR: "该文献早于研究问题",
  SAME_WORK: "该文献属于同一研究",
  NOT_TARGET: "该版本不属于指定对象",
  BATCH_FAILED: "该批文献未能读取",
  PAGE_TIMEOUT: "关键页读取超时",
};
function changeReason(row, title) {
  const gate = gates[row.reason];
  const reason = gate
    ? (row.after ? "原先未纳入的原因" : "本次未纳入的原因") + " · " + gate
    : transitionReasons[row.reason];
  return reason ? title + "原因 · " + reason
    : "未记录单条依据的" + title + "原因，以下仅列文献核查理由。";
}
const conditionText = (c) =>
  Object.entries(c)
    .map(
      ([k, v]) =>
        (labels[k] || k) +
        " " +
        (Array.isArray(v) ? v.map(id => source(id)).join("、") : choices[k]?.[v] || v),
    )
    .join(" · ");
const cellText = (c) =>
  Object.entries(c)
    .map(
      ([k, v]) =>
        (({
          tableId: "表",
          row: "行",
          column: "列",
          rowLabel: "行",
          columnLabel: "列",
        })[k] || k) +
        " " +
        v,
    )
    .join(" · ");
const priorityReason = (code) =>
  ({
    METHOD_CITATION: "方法引用",
    CITATION: "引用原作",
    TOPIC: "主题相关",
    UNRESOLVED_DATE: "时间待核",
    EXCLUDED: "已排除",
  })[code] || "顺序待核";
const records = computed(() => {
  const r = props.result;
  const ids = [
    ...new Set(
      [...(r.claims || []), ...(r.origins || []), ...r.decisions]
        .map((c) => c.claimId)
        .filter(Boolean),
    ),
  ];
  return ids.map((id) => {
    const item = r.origins?.find((c) => c.claimId === id),
      date = r.originDates?.find((d) => d.claimId === id);
    const stage = (kind) =>
      r.decisions
        .filter((d) => d.claimId === id && d.stage === kind)
        .sort((a, b) => b.decisionRev - a.decisionRev)[0];
    const initial = stage("INITIAL"),
      final = stage("FINAL"),
      latest = final || initial;
    const checks = (latest?.checks || []).map((check) => ({
      check,
      trace: r.traces?.find(
        (t) => t.claimId === id && t.versionId === check.versionId,
      ),
    }));
    const priority = (r.traces || [])
      .filter((t) => t.claimId === id && t.readingOrder > 0)
      .sort((a, b) => a.readingOrder - b.readingOrder)
      .slice(0, 5);
    return { id, item, date, initial, final, latest, checks, priority };
  });
});
const evidence = ref(null),
  focus = ref(null),
  error = ref("");
const changes = shallowRef(null);
const changeLabels = { added: "新增", withdrawn: "撤回", kept: "未变化" };
let epoch = 0;
const sides = ref({ FOR: [], AGAINST: [] }),
  reading = ref(false);
function close() {
  epoch++;
  changes.value = null;
  focus.value = null;
  evidence.value = null;
  error.value = "";
}
watch([() => props.projectId, () => props.result], close);

async function showChanges({ id, initial, final }, linked = false) {
  close();
  const ticket = epoch;
  focus.value = { claim: id, changes: true };
  const current = () => ticket === epoch;
  try {
    const run = props.result;
    let previous;
    if (linked) {
      const priorId = run.parentRunId;
      previous = await request("/projects/" + props.projectId + "/runs/" +
        encodeURIComponent(priorId) + "?include=scope");
      if (!current()) return;
      if (previous.runId !== priorId || !previous.scopeId)
        throw new Error("上次核验快照不一致，无法对照。");
      initial = previous.decisions?.find(d => d.claimId === id &&
        d.claimRev === final.claimRev && d.stage === "FINAL");
    }
    const beforeIds = new Set(initial?.evidenceIds);
    const load = key => loadEvidence(key, previous && beforeIds.has(key) ? previous : run);
    const value = await compareEvidence(initial, final, load, current, {
      previousRunId: previous?.runId,
      fromScopeId: previous?.scopeId || run.initialScopeId || run.scopeId,
      toScopeId: run.scopeId,
    });
    if (current()) changes.value = { ...value, before: initial, previous };
  } catch (e) {
    if (current()) error.value = e.message || "无法核对证据，请重新读取快照。";
  }
}
async function inspect(id, claim, previous) {
  close();
  const ticket = epoch;
  focus.value = { id, claim, previous };
  try {
    const data = await loadEvidence(id, previous || props.result);
    if (ticket !== epoch) return;
    evidence.value = data;
  } catch (e) {
    if (ticket === epoch && e.code !== "STALE_CONTEXT") error.value = e.message;
  }
}
async function loadEvidence(id, run = props.result) {
  const data = await request(
    "/projects/" + props.projectId + "/evidence/" + encodeURIComponent(id),
  );
  const v = run.versions.find(
    (v) => v.versionId === data.anchor?.versionId,
  );
  if (
    data.evidenceId !== id ||
    data.scopeId !== evidenceScope(run, id, data.anchor?.versionId) ||
    !v ||
    v.parseRev !== data.anchor.parseRev ||
    v.workId !== data.workId
  )
    throw new Error("证据与本次版本不符，请刷新快照。");

  return data;
}
// Keep network fan-out bounded even when all 100 versions contain relevant excerpts.
async function compare(ids, claim) {
  close();
  const ticket = epoch;
  focus.value = { claim, comparing: true };
  sides.value = { FOR: [], AGAINST: [] };
  reading.value = true;
  try {
    for (let i = 0; i < ids.length; i += 4) {
      const batch = await Promise.all(ids.slice(i, i + 4).map(id => loadEvidence(id)));
      if (ticket !== epoch) return;
      for (const entry of batch) sides.value[entry.direction]?.push(entry);
    }
  } catch (e) {
    if (ticket === epoch && e.code !== "STALE_CONTEXT") error.value = e.message;
  } finally {
    if (ticket === epoch) reading.value = false;
  }
}
const exporting = ref(false), exportError = ref("");
let mounted = true;

async function downloadReport() {
  if (exporting.value) return;
  const snapshot = props.result, project = props.projectId;
  const current = () => mounted && project === props.projectId && props.result === snapshot;
  exporting.value = true;
  exportError.value = "";
  try {
    const report = await verificationReport(snapshot, loadEvidence, current);
    if (current()) downloadText(report, "核验结果-" + snapshot.runId + ".md", "text/markdown;charset=utf-8");
  } catch (err) {
    if (mounted && err.code !== "STALE_CONTEXT") exportError.value = err.message;
  } finally {
    if (mounted) exporting.value = false;
  }
}

onBeforeUnmount(() => { mounted = false; close(); });
</script>
<style scoped>
.change-reason {
  color: #175749;
  border-left: 3px solid #7bac9c;
  padding: 6px 10px;
  background: #eff8f4;
}
.decisions,
.claim-result {
  display: grid;
  gap: 12px;
  min-width: 0;
  grid-template-columns: minmax(0, 1fr);
}
.decisions {
  margin-block: 16px;
}
.claim-result {
  background: #fff;
  border: 1px solid #d0e0db;
  padding: 16px;
  border-radius: 10px;
}
header,
.tags,
.judgment,
.compare {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 18px;
  align-items: center;
}
header {
  justify-content: space-between;
}
h3,
p,
blockquote {
  margin: 0;
}
h3 {
  font-size: 16px;
}
blockquote {
  white-space: pre-wrap;
  padding-left: 12px;
  border-left: 3px solid #7eaaa0;
  max-height: 13rem;
  overflow: auto;
}
.judgment,
.readback,
.sentence {
  background: #edf3f6;
  border-radius: 7px;
  padding: 12px;
}
.SUPPORTED,
.sentence {
  background: #ecf7f1;
  color: #18563c;
}
.CONFLICT,
.REFUTED {
  background: #fdf1eb;
  color: #892d0c;
}
.gaps {
  color: #794208;
}
small,
.compare {
  color: #506760;
  font-size: 13px;
}
button {
  background: white;
  color: #12594f;
  border: 1px solid #94bbb4;
  padding: 5px 10px;
  border-radius: 6px;
  font: inherit;
  cursor: pointer;
}
button:hover {
  background: #e0f3ed;
}
.close {
  float: right;
}
summary {
  cursor: pointer;
  color: #12665c;
  font-weight: 600;
}
.check-row {
  border-bottom: 1px solid #e6eeec;
  padding-block: 10px;
}
details {
  max-height: 350px;
  overflow: auto;
}
.opposite {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 230px), 1fr));
  gap: 14px;
  clear: both;
  padding-top: 10px;
}
.opposite section {
  background: #fff;
  border-radius: 6px;
  padding: 12px;
}
.opposite section:last-child blockquote {
  border-left-color: #d2835d;
}
.opposite blockquote {
  margin: 8px 0;
}
.history-changes {
  display: grid;
  gap: 8px;
  overflow-wrap: anywhere;
}
.history-changes .check-row {
  padding: 10px;
  background: white;
}
.history-changes blockquote,
.history-changes .tags {
  margin-top: 6px;
}
</style>
