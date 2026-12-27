<template>
  <section class="scope" aria-labelledby="scope-title">
    <header>
      <h2 id="scope-title">{{ planning ? "确认原文与命题" : "研究进展核验" }}</h2>
      <span v-if="result?.externalCalls">本次补检 · 外部调用 {{ result.externalCalls }} 次</span>
      <span v-else-if="!planning">仅限所选文献 · 外部调用 0 次</span>
    </header>
    <p>
      每条命题独立核对，分别保留初核与终检，不自动写入综述。
    </p>
    <p v-if="!selectedIds.length">
      请在上方选择原文及需要一同检查的文献，最多 100 份。
    </p>
    <p v-else-if="scope.error" role="alert">{{ scope.error }}</p>
    <template v-else>
      <details v-if="!planning">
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

      <nav class="line questions" aria-label="待核验命题">
        <button
          v-for="(item, i) in items"
          :key="i"
          :aria-pressed="i === active"
          @click="active = i"
        >
          命题 {{ i + 1 }}
        </button>
        <el-button @click="add" :disabled="busy">新增命题</el-button>
      </nav>
      <div class="line">
        <strong>原文依据</strong
        ><small>每条命题可以绑定多处原文。编辑问法不会修改已绑定的内容。</small>
      </div>
      <div v-for="(entry, i) in current.sources" :key="i" class="bound">
        <blockquote>{{ entry.quote }}</blockquote>
        <p v-if="entry.translation">参考译文 · {{ entry.translation }}</p>
        <el-button link type="primary" @click="$emit('back', entry)"
          >回到选段</el-button
        >
        <div class="line">
          <small
            >{{ title(entry.anchor.versionId) }} · {{ entry.anchor.blockId }} ·
            解析 {{ entry.anchor.parseRev }}</small
          >
          <el-button link type="danger" @click="current.sources.splice(i, 1)"
            >移除此处</el-button
          >
        </div>
      </div>
      <div class="pair">
        <label
          >原句所在文献
          <select v-model="current.sourceId" @change="resetSource">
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
          <select
            v-model="current.blockId"
            @change="current.quote = ''"
            :disabled="!blocks.length"
          >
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
          @click="current.quote = block.text"
          >使用整段</el-button
        >
      </div>
      <textarea
        id="scope-quote"
        v-model="current.quote"
        rows="2"
        placeholder="从上方原文复制需要核验的句子"
      ></textarea>

      <div class="line">
        <el-button
          @click="bindSource"
          :disabled="!current.quote.trim() || !block"
          >绑定此处原句</el-button
        ><small>预览时也会确认输入框中尚未绑定的原句。</small>
      </div>
      <label
        >核验问题<textarea
          v-model="current.text"
          rows="2"
          placeholder="每个问题只核对一个目标。多句可用问号或换行分隔。"
        ></textarea>
      </label>
      <div class="line">
        <el-button v-if="planning && objective?.trim()" @click="current.text = objective.trim()"
          >使用研究目标</el-button
        >
        <el-button @click="split" :disabled="busy || !current.text.trim()"
          >拆分问题</el-button
        >
        <el-button v-if="active > 0" @click="merge" :disabled="busy"
          >与上一条合并</el-button
        >
        <el-button v-if="items.length > 1" @click="remove" :disabled="busy"
          >删除命题</el-button
        >
      </div>
      <div class="pair">
        <label
          >命题类型<select v-model="current.claimType" aria-label="命题类型">
            <option v-for="(name, code) in types" :key="code" :value="code">
              {{ name }}
            </option>
          </select></label
        >
        <label
          >量词<select v-model="current.quantifier" aria-label="量词">
            <option
              v-for="(name, code) in quantifiers"
              :key="code"
              :value="code"
            >
              {{ name }}
            </option>
          </select></label
        >
        <label v-for="key in visibleFields" :key="key"
          >{{ labels[key] }}{{ spec.optional.includes(key) ? "（可选）" : "" }}
          <select
            v-if="choices[key]"
            :aria-label="labels[key]"
            v-model="current.conditions[key]"
          >
            <option value="">请选择</option>
            <option
              v-for="(name, value) in choices[key]"
              :key="value"
              :value="value"
            >
              {{ name }}
            </option>
          </select>
          <input
            v-else
            v-model="current.conditions[key]"
            :aria-label="labels[key]"
            :placeholder="examples[key] || ''"
          />
        </label>
      </div>
      <small
        v-if="
          current.claimType === 'EFFICIENCY' &&
          current.conditions.efficiencyType !== 'THEORY'
        "
      >
        请填写同环境、同工作量下的对照基线和指标方向，并明确指标，例如峰值显存。
      </small>
      <small v-else-if="current.claimType === 'EFFICIENCY'">
        理论复杂度需要人工复核推导、变量定义和适用条件。实测耗时、吞吐或显存不能证明复杂度。
      </small>
      <small v-if="spec.optional.includes('tableNumber')">
        限定表格时，输入正整数表号，并在下方勾选目标版本。请核对表中配置、行列和单位。
      </small>
      <fieldset v-if="spec.required.includes('versionIds')">
        <legend>目标版本</legend>
        <small v-if="current.claimType === 'RELATION'"
          >按顺序勾选两份。第一份为发起方，第二份为引用、采用或回应的对象。</small
        >
        <label v-for="v in scope.pins" :key="v.versionId" class="tick"
          ><input
            type="checkbox"
            :value="v.versionId"
            v-model="current.conditions.versionIds"
          />{{ title(v.versionId) }} · {{ v.versionId.slice(0, 8) }}</label
        >
        <ol>
          <li v-for="id in current.conditions.versionIds" :key="id">
            {{ title(id)
            }}<button
              type="button"
              v-if="!selectedIds.includes(id)"
              @click="
                current.conditions.versionIds =
                  current.conditions.versionIds.filter((x) => x !== id)
              "
            >
              移出已失效的版本
            </button>
          </li>
        </ol>
      </fieldset>
      <small v-if="validation.message">{{ validation.message }}</small>
      <div class="line" v-if="!planning">
        <el-button :disabled="busy || !current.text.trim()" @click="saveDraft"
          >保存当前命题</el-button
        ><span role="status">{{ notice }}</span>
      </div>
    </template>
    <p v-if="error" role="alert">{{ error }}</p>
    <div class="line">
      <el-button v-if="!planning" :disabled="!validation.ready || busy" @click="preview"
        >预览核验范围</el-button
      >
      <el-button v-if="loadFailed" @click="loadPaper">重新加载原文</el-button>
    </div>
    <section v-if="plan" class="receipt" aria-live="polite">
      <p v-if="plan.expiresAt">确认截止时间　{{ new Date(plan.expiresAt).toLocaleString("zh-CN") }} · 过期请重新预览</p>
      <strong
        >待确认 · 第 {{ plan.planRev }} 版计划 · {{ items.length }} 条命题 ·
        {{ plan.versions.length }} 份版本</strong
      >
      <ol>
        <li v-for="(item, i) in prepared" :key="i">
          <strong>{{ item.body.text }}</strong> ·
          {{ types[item.body.claimType] }} ·
          {{ quantifiers[item.body.quantifier] }}
          <template v-for="(s, n) in item.sources" :key="n">
            <blockquote>{{ s.quote }} · {{ title(s.anchor.versionId) }}</blockquote>
            <p v-if="s.translation">参考译文 · {{ s.translation }}</p>
          </template>
          <p>{{ conditionText(item.body.conditions) }}</p>
        </li>
      </ol>
      <p v-for="line in coverageNotes(plan)" :key="line">{{ line }}</p>
      <p v-for="line in plan.warnings" :key="line">{{ line }}</p>
      <p>关闭外查、生成、向量和 OCR 服务。确认后依次准备原文、初核与终检。</p>
      <div v-if="result" class="changes">
        <p
          v-for="(ids, key) in versionDelta(result.versions, plan.versions)"
          :key="key"
        >
          {{ categories[key] }} {{ ids.length }} 份　{{
            ids.map(snapshotTitle).join("、")
          }}
        </p>
      </div>
      <ol>
        <li v-for="v in plan.versions" :key="v.versionId">
          {{ title(v.versionId) }} · {{ v.versionId }} · 解析 {{ v.parseRev }} ·
          索引 {{ v.indexRev }}
        </li>
      </ol>
      <el-button type="primary" :loading="busy" @click="confirm"
        >确认并冻结范围</el-button
      >
    </section>
    <label v-if="!planning && history.length"
      >查看已确认的范围
      <select
        :value="runId"
        @change="switchHistory"
        :disabled="busy || switching"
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
        >核验未完成。若资料没有变化，可重试本次任务。</strong
      >
      <strong v-else-if="result?.status === 'PARTIAL'"
        >部分完成。仅允许采用已独立通过终检的命题，其余保留待核。</strong
      >
      <strong v-else-if="result?.stage === 'COMPLETE'">本次核验已结束</strong>
      <strong v-else-if="result?.stage === 'INITIAL'">正在初核</strong>
      <strong v-else-if="result?.stage === 'FINAL'">正在终检</strong>
      <strong v-else>正在核对范围，请稍候。</strong>
      <p v-if="snapshotError" role="alert">{{ snapshotError }}</p>
      <el-button v-if="snapshotError" @click="readRun">重新读取快照</el-button>
      <el-button
        v-if="
          ['FAILED', 'CANCELLED'].includes(result?.status) &&
          result.scopeValid !== false
        "
        :disabled="busy"
        @click="retry"
        >重试本次核验</el-button
      >
      <p>执行编号 {{ runId }}</p>
      <HistoryRerun v-if="result && !planning" :key="runId" :run-id="runId"
        :project-id="projectId" :status="result.status" :guard="guardTransition"
        :disabled="busy || switching || !!snapshotError" @started="startLinkedRun" />
      <template v-if="result">
        <p v-for="line in coverageNotes(result)" :key="line">{{ line }}</p>
        <p v-for="line in result.warnings" :key="line">{{ line }}</p>
        <p v-if="batchStatus.error" role="alert">{{ batchStatus.error }}</p>
        <div v-else-if="batchStatus.groups.length" class="missing" role="group" aria-label="未加载的文献版本">
          <div v-for="{ batch, missing } in batchStatus.groups" :key="batch">
            <strong>第 {{ batch }} 批加载失败，以下 {{ missing.length }} 份未计入已核数量。</strong>
            <ul tabindex="0" :aria-label="'第 ' + batch + ' 批未加载版本'">
              <li v-for="{ id, title } in missing" :key="id">
                {{ title ? title + " · " : "" }}{{ id }}
              </li>
            </ul>
          </div>
          <el-button
            v-if="result.status === 'PARTIAL' && result.scopeValid === true && !result.readOnly"
            :disabled="busy || switching || !!snapshotError"
            @click="retry"
          >重试未加载的批次</el-button>
        </div>
        <p v-if="result.scopeValidationMessage" role="alert">
          {{ result.scopeValidationMessage }}
          <el-button v-if="!snapshotError" :disabled="busy || switching" @click="readRun">重新读取快照</el-button>
        </p>
        <p v-else-if="result.readOnly" role="alert">
          历史规则
          {{ result.rules }} 的记录只供回看，需要按当前规则重新核验后才能采用。
        </p>
        <p v-else-if="result.scopeValid === false" role="alert">
          核验依据已变更。历史结果只供回看，请重新预览。
        </p>
        <div
          v-if="
            result.decisions?.some(
              (d) =>
                d.gaps?.length ||
                ['INSUFFICIENT', 'PENDING', 'INCOMPARABLE'].includes(d.verdict),
            )
          "
        >
          <p>
            请按下方各命题的缺口补充文献。检索和导入需手动操作，返回后请勾选新增版本，重新确认命题和范围。
          </p>
          <p v-if="frozenSupplement.error" role="alert">{{ frozenSupplement.error }}</p>
          <p v-else>将恢复本次执行的命题和文献清单。只回看历史时，上方编辑区仍保留当前内容。</p>
          <el-button :disabled="busy || switching || !!frozenSupplement.error" @click="supplement">
            手动补文
          </el-button>
        </div>
        <p v-if="result.waitingFor">{{ result.waitingFor }}</p>
        <template v-if="!result.decisions?.length"
          ><div v-for="item in result.origins" :key="item.claimId">
            <p>{{ item.text }}</p>
            <template v-for="(s, i) in item.origins" :key="i">
              <blockquote>{{ s.quote }}</blockquote>
              <p v-if="s.translation">参考译文 · {{ s.translation }}</p>
            </template>
          </div></template
        >
        <VerificationDecisions
          ref="decisionView"
          @plot="$emit('plot',$event)"
          :initial-draft="initialRun === runId ? initialDraft : ''"
          :initial-compose="initialRun === runId && initialCompose"
          @back="$emit('back', $event)"
          :user-id="userId"
          v-if="result.decisions?.length"
          :key="runId"
          :result="result"
          :project-id="projectId"
        />
        <details v-if="result.timeline?.length">
          <summary>执行记录 · 第 {{ result.attempt }} 次尝试</summary>
          <ol>
            <li v-for="(event, i) in result.timeline" :key="i">
              {{ event.stepId }} · 第 {{ event.attempt }} 次 ·
              {{ event.status }}　{{ event.detail }}
            </li>
          </ol>
        </details>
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

import { resolveLocation } from "./researchHandoff.js";
import { missingBatches } from "./verificationReport.js";
import HistoryRerun from "./HistoryRerun.vue";
import VerificationDecisions from "./VerificationDecisions.vue";
import {
  row,
  splitQuestions,
  mergeSources,
  types,
  quantifiers,
  fields,
  choices,
  labels,
  serialize,
  versionDelta,
} from "./verificationClaims.js";
const decisionView = ref(null);
defineExpose({
  edited: () => editKey.value !== initialEditKey || Boolean(props.initialPassage),
  claimEntries: () => {
    if (!validation.value.ready)
      throw new Error(validation.value.message || "请等原文加载完成后再确认。");
    return validation.value.built;
  },
  pendingComposition: () => decisionView.value?.pendingComposition(),
  persistComposition: () => decisionView.value?.persistComposition(),
  resume: () => ({
    run: runId.value,
    draft: decisionView.value?.resumeDraft(),
    compose: decisionView.value?.pendingComposition(),
  }),
  saveDraft: () => decisionView.value?.saveDraft() ?? true,
  downloadDraft: () => decisionView.value?.downloadDraft(),
});
const props = defineProps({
  planning: Boolean,
  objective: String,
  userId: [String, Number],
  projectId: String,
  papers: Array,
  selectedIds: Array,
  tasks: Array,
  initialRun: String,
  initialDraft: String,
  initialCompose: Boolean,
  initialPassage: Object,
  initialItems: Array,
  parentExecution: String,
  guardTransition: { type: Function, required: true },
  switching: Boolean,
});
const emit = defineEmits(["plot", "refresh", "back", "supplement", "history", "changed", "completed"]);
const root = () => "/projects/" + props.projectId;
const examples = {
  object: "例如，图像建模",
  method: "例如，局部注意力",
  configuration: "例如，八层、相同训练预算",
  split: "例如，split-A",
  precision: "例如，2",
  tableNumber: "例如，4",
  baseline: "例如，Global-A",
};
const categories = {
  kept: "保留",
  added: "新增",
  removed: "移出",
  changed: "修订变化",
};
const source = props.initialPassage;
const items = ref(
    props.initialItems?.length
      ? JSON.parse(JSON.stringify(props.initialItems))
      : [
          source
            ? {
                ...row(),
                text: (props.planning && props.objective?.trim()) || source.quote,
                sourceId: source.anchor.versionId,
                blockId: source.anchor.blockId,
                sources: [source],
              }
            : row(),
        ],
  ),
  active = ref(0),
  current = computed(() => items.value[active.value]);
const spec = computed(() => fields(current.value));
const visibleFields = computed(() =>
  [...spec.value.required, ...spec.value.optional].filter(
    (k) => k !== "versionIds",
  ),
);
const error = ref(""),
  notice = ref(""),
  snapshotError = ref(""),
  loading = ref(false),
  loadFailed = ref(false),
  busy = ref(false);
const plan = ref(null),
  prepared = ref([]),
  runId = ref(""),
  linkedRun = ref(props.parentExecution || (props.initialItems?.length ? props.initialRun : "")),
  result = ref(null);
const batchStatus = computed(() => {
  try {
    return { groups: missingBatches(result.value) };
  } catch (error) {
    return { error: error.message };
  }
});
const history = computed(() =>
  props.tasks.filter((t) => t.type === "verify_scope"),
);
const paper = (id) => props.papers.find((p) => p.id === id);
const title = (id) => paper(id)?.title || paper(id)?.filename || id;
const snapshotTitle = (id) =>
  result.value?.preparation?.find((p) => p.versionId === id)?.title ||
  title(id);
const conditionText = (c) =>
  Object.entries(c)
    .map(
      ([k, v]) =>
        labels[k] +
        " " +
        (Array.isArray(v) ? v.map(title).join("、") : choices[k]?.[v] || v),
    )
    .join(" · ");
const docs = ref({});
const blocks = computed(() => docs.value[current.value.sourceId]?.blocks || []);
const block = computed(() =>
  blocks.value.find((b) => b.id === current.value.blockId),
);
const scope = computed(() => {
  try {
    return { pins: selection(props.papers, props.selectedIds) };
  } catch (e) {
    return { pins: [], error: e.message };
  }
});
const signature = computed(() => scopeKey(props.projectId, scope.value.pins));
// Browsing an old result does not transfer ownership of unrelated editor rows to that run.
const editKey = computed(() => JSON.stringify(items.value.map(
  ({ text, claimType, quantifier, conditions, quote, sources }) =>
    ({ text, claimType, quantifier, conditions, quote, sources }),
)));
let initialEditKey = editKey.value;
const frozenSupplement = computed(() => {
  const snapshot = result.value;
  const missing = { error: "命题快照不完整，请重新选择原文并预览核验范围。" };
  const changed = { error: "文献版本已变化或不可用，请重新核对原文和范围。" };
  if (!snapshot || snapshot.runId !== runId.value || snapshotError.value ||
      !Array.isArray(snapshot.versions) || !snapshot.versions.length) return changed;
  const ids = snapshot.versions.map((pin) => pin?.versionId);
  try {
    const pins = selection(props.papers, ids);
    if (versionDelta(snapshot.versions, pins).kept.length !== ids.length) return changed;
  } catch {
    return changed;
  }
  const { claims, origins } = snapshot;
  if (!Array.isArray(claims) || !claims.length || !Array.isArray(origins) ||
      origins.length !== claims.length ||
      claims.some((c) => !c?.claimId || !Number.isInteger(c.claimRev) || c.claimRev < 1) ||
      new Set(claims.map((c) => c.claimId)).size !== claims.length) return missing;
  const restored = [];
  for (const reference of claims) {
    const claim = origins.find((c) => c?.claimId === reference.claimId && c.claimRev === reference.claimRev);
    if (!claim || typeof claim.text !== "string" || !claim.text.trim() ||
        !Object.hasOwn(types, claim.claimType) || !Object.hasOwn(quantifiers, claim.quantifier) ||
        !claim.conditions || !Array.isArray(claim.origins) || !claim.origins.length ||
        claim.origins.some((s) => !s?.blockId)) return missing;
    const sources = [];
    for (const { versionId, parseRev, blockId, page, start, end, quote, translation } of claim.origins) {
      const pin = snapshot.versions.find((p) => p.versionId === versionId);
      if (!pin || pin.parseRev !== parseRev || typeof quote !== "string" ||
          (page != null && (!Number.isInteger(page) || page < 1)) ||
          !quote.trim() || !Number.isInteger(start) || !Number.isInteger(end) ||
          start < 0 || end - start !== Array.from(quote).length) return missing;
      const anchor = { versionId, parseRev, blockId, start, end };
      if (page != null) anchor.page = page;
      sources.push({ anchor, quote, translation });
    }
    const entry = {
      ...row(), text: claim.text, claimType: claim.claimType, quantifier: claim.quantifier,
      conditions: { versionIds: [], ...claim.conditions },
      sourceId: sources[0].anchor.versionId, blockId: sources[0].anchor.blockId, sources,
    };
    try {
      const body = serialize(entry, ids);
      if (Object.keys(claim.conditions).some((key) =>
        JSON.stringify(body.conditions[key]) !== JSON.stringify(claim.conditions[key])))
        return missing;
    } catch {
      return missing;
    }
    restored.push(entry);
  }
  return { run: snapshot.runId, ids, items: restored };
});
function supplement() {
  const frozen = frozenSupplement.value;
  if (frozen.error || props.switching || busy.value) return;
  emit("supplement", {
    ...frozen,
    edited: editKey.value !== initialEditKey || Boolean(props.initialPassage),
    stillCurrent: () => JSON.stringify(frozenSupplement.value) === JSON.stringify(frozen),
  });
}
function origin(item) {
  const p = paper(item.sourceId),
    doc = docs.value[item.sourceId];
  if (
    !p ||
    !doc ||
    !props.selectedIds.includes(p.id) ||
    doc.pin !== pinFor(p.id)
  )
    throw new Error("原文修订已变化，请重新选取。");
  const b = doc.blocks.find((b) => b.id === item.blockId);
  return { quote: item.quote, anchor: originFromQuote(p, b, item.quote) };
}
function sourcesOf(item) {
  const all = [...item.sources];
  if (item.quote.trim()) all.push(origin(item));
  for (const s of all) {
    const p = paper(s.anchor.versionId),
      doc = docs.value[s.anchor.versionId];
    if (
      !p ||
      p.parseRevision !== s.anchor.parseRev ||
      (doc &&
        resolveLocation(p, doc.blocks, { ...s.anchor, quote: s.quote }).error)
    )
      throw new Error("绑定的原文修订已变化，请移除后重新确认。");
  }
  return mergeSources(all);
}
function build(item, draft = false) {
  const sources = sourcesOf(item);
  return {
    sources,
    body: serialize({ ...item, sources }, props.selectedIds, draft),
  };
}
const validation = computed(() => {
  if (loading.value || scope.value.error) return {};
  const built = [];
  for (const [i, item] of items.value.entries()) {
    try {
      built.push(build(item));
    } catch (e) {
      return { message: "命题 " + (i + 1) + " · " + e.message };
    }
  }
  return { ready: true, built };
});
function bindSource() {
  try {
    current.value.sources = sourcesOf(current.value);
    current.value.quote = "";
  } catch (e) {
    error.value = e.message;
  }
}
function add() {
  items.value.push({
    ...row(),
    sourceId: current.value.sourceId,
    blockId: current.value.blockId,
  });
  active.value = items.value.length - 1;
}
function remove() {
  const i = active.value;
  active.value = Math.max(0, i - 1);
  items.value.splice(i, 1);
}
function split() {
  const parts = splitQuestions(current.value);
  if (parts.length < 2) {
    error.value = "请用问号、换行或分号区分各个问题。";
    return;
  }
  items.value.splice(active.value, 1, ...parts);
  notice.value = "已按问句拆分。请逐条确认原句、对象和条件。";
}
function merge() {
  const previous = items.value[active.value - 1];
  try {
    const all = [...sourcesOf(previous), ...sourcesOf(current.value)];
    previous.sources = mergeSources(all);
    previous.quote = "";
    previous.text += " " + current.value.text;
    remove();
    notice.value =
      "已保留两条命题的原文依据，沿用上一条的条件，请将问法整理为一个验证目标。";
  } catch (e) {
    error.value = e.message;
  }
}
function resetSource() {
  current.value.blockId = "";
  current.value.quote = "";
}
let epoch = 0,
  readEpoch = 0,
  snapshotEpoch = 0,
  timer,
  replacement,
  keys = {};
function invalidate() {
  epoch++;
  if (props.planning) emit("changed");
  if (plan.value)
    replacement = {
      replacePlanId: plan.value.planId,
      expectedPlanRev: plan.value.planRev,
    };
  plan.value = null;
  error.value = "";
  notice.value = "";
  keys = {};
}
watch([signature, items], invalidate, { deep: true, flush: "sync" });
function pinFor(id) {
  return JSON.stringify(scope.value.pins.find((p) => p.versionId === id));
}
watch(
  signature,
  () => {
    const selected = scope.value.pins;
    for (const item of items.value) {
      if (
        !selected.some((v) => v.versionId === item.sourceId) ||
        (docs.value[item.sourceId] &&
          docs.value[item.sourceId].pin !== pinFor(item.sourceId))
      ) {
        if (!selected.some((v) => v.versionId === item.sourceId))
          item.sourceId = selected[0]?.versionId || "";
        item.blockId = "";
        item.quote = "";
      }
    }
  },
  { immediate: true, flush: "sync" },
);
watch([current, () => pinFor(current.value.sourceId)], loadPaper, {
  immediate: true,
});
async function loadPaper() {
  const n = ++readEpoch,
    item = current.value,
    id = item.sourceId,
    pin = pinFor(id);
  loading.value = false;
  loadFailed.value = false;
  if (!pin) return;
  const existing = docs.value[id];
  if (existing?.pin === pin) {
    item.blockId ||= existing.blocks[0].id;
    return;
  }
  loading.value = true;
  try {
    const doc = await request(root() + "/papers/" + id);
    if (n !== readEpoch) return;
    if (JSON.stringify(selection([doc], [id])[0]) !== pin)
      throw new Error("原文已更新，请刷新列表后重新选择。");
    const blocks = (doc.blocks || []).filter((b) => b.id && b.text?.trim());
    if (!blocks.length) throw new Error("没有可定位的原文，请检查解析状态。");
    docs.value[id] = { pin, blocks };
    if (!blocks.some((b) => b.id === item.blockId)) item.blockId = blocks[0].id;
  } catch (e) {
    if (n === readEpoch && e.code !== "STALE_CONTEXT") {
      error.value = e.message;
      loadFailed.value = true;
    }
  } finally {
    if (n === readEpoch) loading.value = false;
  }
}
function post(path, body, operation = path) {
  const key = (keys[operation] ??= crypto.randomUUID());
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
async function register(entry, index) {
  const c = await post("claims", entry.body, "claim-" + index);
  if (
    c.quotes.length !== entry.sources.length ||
    c.quotes.some((v, i) => v !== entry.sources[i].quote)
  )
    throw new Error("定位原句与原文存在差异，请重新选取。");
  return c;
}
function saveDraft() {
  execute(async (valid) => {
    const c = await register(build(current.value, true), active.value);
    if (valid())
      notice.value =
        "已保存命题 " +
        c.claimId.slice(0, 8) +
        (c.missingFields?.length
          ? "。还需填写" + c.missingFields.map((k) => labels[k] || k).join("、")
          : "。");
  });
}
function preview() {
  if (!validation.value.ready) return;
  execute(async (valid) => {
    const built = validation.value.built,
      claims = [];
    for (const [i, entry] of built.entries()) {
      const c = await register(entry, i);
      if (!valid()) return;
      if (c.missingFields?.length)
        throw new Error(
          "命题 " +
            (i + 1) +
            " 还需填写" +
            c.missingFields.map((k) => labels[k] || k).join("、"),
        );
      claims.push({ claimId: c.claimId, claimRev: c.claimRev });
    }
    const value = await post("plans", {
      goal: "VERIFY",
      versions: scope.value.pins,
      claims,
      grants: { externalSearch: false, generation: [], embedding: [], ocr: [] },
      ...(linkedRun.value ? { parentRunId: linkedRun.value } : {}),
      ...replacement,
    });
    if (valid()) {
      plan.value = value;
      prepared.value = built;
    }
  });
}
function retry() {
  const submitted = result.value;
  return props.guardTransition(() => {
    if (submitted !== result.value || submitted?.runId !== runId.value) return;
    return execute(async (valid) => {
      await request(root() + "/tasks/" + runId.value + "/retry", {
        method: "POST",
        body: {},
      });
      if (valid()) {
        emit("refresh");
        await readRun();
      }
    });
  });
}
let createdRun = "";
function confirm() {
  if (!plan.value) return;
  const submitted = plan.value;
  return props.guardTransition(() => {
    if (submitted !== plan.value) return;
    return execute(async (valid) => {
      const run = await post("runs", confirmBody(submitted));
      if (!valid()) return;
      linkedRun.value = run.runId;
      createdRun = run.runId;
      initialEditKey = editKey.value;
      openRun(run.runId);
      emit("refresh");
    });
  });
}
function startLinkedRun({runId:id}) {
  linkedRun.value = "";
  openRun(id);
  emit("history",id);
  emit("refresh");
}
function switchHistory(event) {
  const id = event.target.value;
  event.target.value = runId.value;
  if (id === runId.value || busy.value || props.switching) return;
  return props.guardTransition(() => {
    linkedRun.value = "";
    openRun(id);
    emit("history", id);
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
  snapshotError.value = "";
  const n = ++snapshotEpoch;
  if (!runId.value) return;
  try {
    const value = await request(
      root() + "/runs/" + runId.value + "?include=scope",
    );
    if (n !== snapshotEpoch) return;
    result.value = value;
    if (createdRun && value.runId === createdRun && ["SUCCEEDED","PARTIAL"].includes(value.status)) {
      createdRun = "";
      emit("completed", value);
    }
    if (["QUEUED", "RUNNING"].includes(value.status))
      timer = setTimeout(readRun, 1800);
  } catch (e) {
    if (n === snapshotEpoch && e.code !== "STALE_CONTEXT")
      snapshotError.value = e.message;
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
    if (id && id !== runId.value) openRun(id);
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
  max-height: 340px;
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
.questions button[aria-pressed] {
  border: 1px solid #cadfdb;
  color: #20584f;
  background: #fff;
  padding: 7px 12px;
  font: inherit;
  border-radius: 6px;
  cursor: pointer;
}
.questions button[aria-pressed="true"] {
  background: #17695c;
  border-color: #17695c;
  color: white;
}
.scope label.tick {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 8px 0;
}
.scope .tick input {
  width: 16px;
}
.scope fieldset {
  min-width: 0;
  border: 1px solid #dce6e4;
  border-radius: 8px;
}
.scope .bound {
  padding: 8px 12px;
  background: #f7f9f8;
}
.scope .changes {
  border-block: 1px solid #cddbd9;
  padding: 10px 0;
}
.scope .missing {
  margin-block: 12px;
  padding: 12px;
  background: #fff7e8;
  border-left: 3px solid #b36d26;
}
.scope .missing ul {
  max-height: 180px;
  overflow: auto;
  padding-inline-start: 24px;
}
</style>
