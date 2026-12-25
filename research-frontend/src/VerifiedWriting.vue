<template>
  <div class="writing-entry">
    <button
      type="button"
      class="launch"
      @click="openEditor"
      :aria-expanded="opened"
    >
      {{ opened ? "收起草稿" : "写入与导出" }}
    </button>
    <span v-if="!opened">按本次核验范围创建或继续编辑草稿</span>
  </div>
  <section v-if="opened" class="verified-writing" aria-label="核验草稿">
    <header>
      <div>
        <strong>核验草稿</strong>
        <p>范围 {{ result.scopeId }} · 仅使用本次终检通过的句子</p>
      </div>
      <label class="field"
        >选择草稿
        <select
          aria-label="选择草稿"
          :value="draft?.draftId || ''"
          :disabled="locked || dirty || !!conflict || !!recovery"
          @change="loadDraft($event.target.value)"
        >
          <option value="">新建草稿</option>
          <option v-for="d in inventory" :key="d.draftId" :value="d.draftId">
            {{ d.title }} · 版本 {{ d.draftRev }}
          </option>
        </select>
      </label>
    </header>
    <p v-if="message" role="status">{{ message }}</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <section v-if="!draft" class="compose">
      <label class="field"
        >草稿标题<input
          v-model="fields.title"
          aria-label="草稿标题"
          placeholder="输入标题，例如局部注意力实验记录"
          :disabled="locked"
      /></label>
      <details>
        <summary>添加研究想法、摘要或初始正文</summary>
        <p>预填内容均为待核，不会自动生成结论或引用。</p>
        <label v-for="field in initialFields" :key="field.key" class="field"
          >{{ field.name }}
          <textarea
            :aria-label="field.name"
            :disabled="locked"
            v-model="fields[field.key]"
            rows="3"
          />
          <small v-if="field.max"
            >{{ Array.from(fields[field.key]).length }} /
            {{ field.max }} 字</small
          >
        </label>
      </details>
      <button
        type="button"
        class="primary"
        @click="create"
        :disabled="locked || !fields.title.trim() || !result.scopeValid"
      >
        创建草稿
      </button>
    </section>
    <template v-else>
      <header>
        <h3>{{ draft.title }} · 版本 {{ draft.draftRev }}</h3>
        <label class="field"
          >查看修订
          <select
            aria-label="查看修订"
            :value="draft.draftRev"
            :disabled="locked || dirty || !!conflict || !!recovery"
            @change="loadDraft(draft.draftId, +$event.target.value)"
          >
            <option
              v-for="revision in revisions"
              :key="revision"
              :value="revision"
            >
              {{ revision === latestRev ? "当前" : "历史" }}版本 {{ revision }}
            </option>
          </select>
        </label>
      </header>
      <p v-if="historical" class="notice">
        历史快照仅供回看，保留当时的核验标记。<button
          @click="loadDraft(draft.draftId)"
        >
          回到当前版本
        </button>
      </p>
      <section v-if="conflict" class="warning">
        <strong>服务器版本 {{ conflict.draftRev }} · 已保留本地修改</strong>
        <p>请核对两份内容。继续使用服务器版本会舍弃未保存的本地编辑。</p>
        <ol>
          <li v-for="l of conflict.lines" :key="l.lineId">{{ l.text }}</li>
        </ol>
        <div class="actions">
          <button @click="downloadDraft">保存本地副本</button
          ><button @click="discardConflict">
            放弃本地修改并读取服务器版本
          </button>
        </div>
      </section>
      <section v-if="recovery" class="warning">
        <strong
          >发现本账号未同步的本地编辑 · 版本 {{ recovery.draftRev }}</strong
        >
        <ol>
          <li v-for="l of recovery.rows" :key="l.localId">{{ l.text }}</li>
        </ol>
        <div class="actions">
          <button
            @click="restore"
            :disabled="recovery.draftRev !== draft.draftRev"
          >
            恢复到编辑区
          </button>
          <button @click="downloadDraft(recovery.rows)">保存本地副本</button>
          <button @click="discardCache">放弃本地副本</button>
        </div>
      </section>
      <section v-if="!historical && !conflict && !recovery" class="adoption">
        <strong>选取核验句</strong>
        <p v-if="!choices.length">
          本次没有可直接采用的句子。请复核范围及来源，仍可编辑工作稿。
        </p>
        <template v-else>
          <label v-for="c in choices" :key="c.decision.sentenceId" class="pick">
            <input
              type="checkbox"
              :aria-label="'采用命题 ' + c.number"
              :value="c.decision.sentenceId"
              v-model="selection"
              :disabled="
                locked ||
                dirty ||
                !!preview ||
                alreadyWritten(c.decision.sentence)
              "
            />
            <span
              >命题 {{ c.number }} · {{ c.decision.sentence }}
              <small v-if="alreadyWritten(c.decision.sentence)"
                >已在正文中</small
              >
            </span>
          </label>
          <div v-if="!preview" class="actions">
            <label
              >插入位置
              <select
                aria-label="插入位置"
                v-model="after"
                :disabled="locked || dirty"
              >
                <option value="">文末</option>
                <option
                  v-for="(l, i) of draft.lines"
                  :key="l.lineId"
                  :value="l.lineId"
                >
                  第 {{ i + 1 }} 句后
                </option>
              </select>
            </label>
            <button
              @click="previewInsert"
              :disabled="locked || dirty || !selection.length"
            >
              预览写入
            </button>
          </div>
        </template>
        <section v-if="preview" class="preview" aria-label="写入预览">
          <strong
            >写入预览 ·
            {{
              after
                ? "第 " +
                  (draft.lines.findIndex((l) => l.lineId === after) + 1) +
                  " 句后"
                : "文末"
            }}</strong
          >
          <p>
            目标版本 {{ draft.draftRev }}，确认后一次写入以下
            {{ selected.length }} 句及其来源。
          </p>
          <ol>
            <li v-for="d in selected" :key="d.sentenceId">
              {{ d.sentence }}
              <small>{{ d.evidenceIds.length }} 条关联证据</small>
            </li>
          </ol>
          <div class="actions">
            <button @click="preview = null" :disabled="locked">取消写入</button
            ><button
              class="primary"
              @click="confirmInsert"
              :disabled="locked || dirty"
            >
              确认写入
            </button>
          </div>
        </section>
      </section>
      <div class="actions">
        <strong>正文 · {{ rows.length }} 句</strong>
        <span v-if="!historical">{{
          saving ? "正在保存…" : dirty ? "修改待保存" : "已同步"
        }}</span>
        <button
          v-if="!historical && draft.lastInsertion?.length"
          :disabled="locked || dirty || !!conflict || !!recovery"
          @click="undo"
        >
          撤销本次写入
        </button>
      </div>
      <p v-if="!rows.length">正文为空，可选取核验句或手动添加待核内容。</p>
      <section v-for="(line, i) of rows" :key="line.localId" class="editor-row">
        <div class="actions">
          <label :for="'draft-' + line.localId">第 {{ i + 1 }} 句</label>
          <span :class="actualStatus(line, draft)">{{
            statusText[actualStatus(line, draft)]
          }}</span>
          <button
            v-if="!historical"
            :disabled="readOnly"
            @click="removeLine(i)"
            :aria-label="'删除第 ' + (i + 1) + ' 句'"
          >
            删除
          </button>
        </div>
        <textarea
          :id="'draft-' + line.localId"
          :aria-label="'第 ' + (i + 1) + ' 句'"
          rows="3"
          v-model="line.text"
          :readonly="readOnly"
          @input="markEdit"
        />
      </section>
      <div class="actions" v-if="!historical">
        <button @click="addLine" :disabled="readOnly">新增待核句</button>
        <button
          @click="saveDraft"
          class="primary"
          :disabled="locked || !dirty || readOnly"
        >
          保存修改
        </button>
        <button v-if="dirty" @click="resetEdits" :disabled="locked || readOnly">
          撤回未保存修改
        </button>
      </div>
      <details v-if="draft.referenceIds?.length">
        <summary>已保存的书目 · {{ draft.referenceIds.length }} 项</summary>
        <ol>
          <li v-for="id in draft.referenceIds" :key="id">
            {{ draft.references?.find((r) => r.workId === id)?.title || id }}
          </li>
        </ol>
      </details>
      <section v-if="!historical" class="exports">
        <strong>导出预检</strong>
        <p>工作稿保留并标注待核内容。核验稿仅保留有效正文和对应来源。</p>
        <div class="actions">
          <button
            v-for="(label, mode) in modes"
            :key="mode"
            :disabled="locked || dirty || readOnly"
            @click="preflight(mode)"
          >
            预检{{ label }}
          </button>
        </div>
        <section v-if="report" class="preview" aria-live="polite">
          <strong
            >{{ modes[report.mode] }} · 版本 {{ report.draftRev }} · 纳入
            {{ report.included.length }} 句 · 排除
            {{ report.excluded.length }} 句</strong
          >
          <ol>
            <li v-for="l in draft.lines" :key="l.lineId">
              <b>{{
                report.included.includes(l.lineId)
                  ? "纳入 · " + (statusText[l.status] || "待核")
                  : exclusion(l.lineId)
              }}</b>
              {{ l.text }}
            </li>
          </ol>
          <p>书目 {{ report.referenceIds.length }} 项</p>
          <ol v-if="report.referenceIds.length">
            <li v-for="id in report.referenceIds" :key="id">
              {{ draft.references?.find((r) => r.workId === id)?.title || id }}
            </li>
          </ol>
          <button
            class="primary"
            v-if="report.downloadable && report.ticket"
            @click="exportFile"
            :disabled="locked || dirty"
          >
            下载{{ modes[report.mode] }}
          </button>
          <p v-else>没有符合条件的正文，暂时无法下载。</p>
        </section>
      </section>
    </template>
  </section>
</template>
<script setup>
import { ref, computed, onBeforeUnmount, watch } from "vue";
import { request, download, downloadText } from "./api.js";
import {
  newDraft,
  candidateRows,
  insertPayload,
  editPayload,
  actualStatus,
  reconcile,
} from "./verifiedWriting.js";

const props = defineProps({
  result: Object,
  records: Array,
  projectId: String,
  userId: [String, Number],
});
const root = "/projects/" + encodeURIComponent(props.projectId) + "/drafts";
const path = (id) => root + "/" + encodeURIComponent(id);
const baseKey =
  "research-writing:" +
  JSON.stringify([props.userId, props.projectId, props.result.scopeId]);
const cacheKey = () => baseKey + ":" + draft.value.draftId;
const statusText = {
  VERIFIED: "已核验",
  UNVERIFIED: "待核",
  INVALIDATED: "已失效，待复核",
};
const modes = { WORK: "工作稿", VERIFIED: "核验稿" };
const initialFields = [
  { key: "idea", name: "研究想法", max: 6000 },
  { key: "abstract", name: "摘要", max: 3000 },
  { key: "body", name: "初始正文" },
];
const fields = ref({ title: "", idea: "", abstract: "", body: "" });
const inventory = ref([]),
  draft = ref(null),
  rows = ref([]),
  busy = ref(false),
  saving = ref(false);
const error = ref(""),
  message = ref(""),
  selection = ref([]),
  after = ref(""),
  preview = ref(null),
  report = ref(null);
const conflict = ref(null),
  recovery = ref(null),
  opened = ref(false);
const latestRev = ref(0),
  revisions = ref([]);
const historical = computed(
  () => draft.value && draft.value.draftRev < latestRev.value,
);
const choices = computed(() => candidateRows(props.records, props.result));
const selected = computed(() =>
  choices.value
    .map((c) => c.decision)
    .filter((d) => selection.value.includes(d.sentenceId)),
);
const locked = computed(() => busy.value || saving.value);
const readOnly = computed(
  () =>
    busy.value || !!historical.value || !!conflict.value || !!recovery.value,
);
const dirty = computed(
  () =>
    draft.value &&
    (rows.value.length !== draft.value.lines.length ||
      rows.value.some(
        (l, i) =>
          l.lineId !== draft.value.lines[i]?.lineId ||
          l.text !== draft.value.lines[i]?.text,
      )),
);
const alreadyWritten = (text) =>
  rows.value.some((l) => l.text.trim() === text.trim());
const rowWithId = (line) => ({ ...line, localId: crypto.randomUUID() });
let active = true,
  timer,
  pendingSave;
const receipts = new Map();
function clearSignals() {
  error.value = "";
  message.value = "";
}
function details(id, rev) {
  return request(path(id) + "?include=details" + (rev ? "&rev=" + rev : ""));
}
async function post(url, body) {
  const signature = JSON.stringify([url, body]);
  if (!receipts.has(signature)) receipts.set(signature, crypto.randomUUID());
  const r = await request(url, {
    method: "POST",
    headers: { "Idempotency-Key": receipts.get(signature) },
    body,
  });
  if (r.state === "PENDING")
    throw new Error("服务器正在处理，再次确认可查询同一操作。");
  receipts.delete(signature);
  return r;
}
function fail(e) {
  if (!active || e.code === "STALE_CONTEXT") return;
  const causes = {
    OUT_OF_SCOPE: "来源不在当前范围",
    ARTIFACT_CHANGED: "核验版本已变化",
    SOURCE_INVALID: "原文依据已失效",
    NOT_VERIFIED: "未通过终检",
    DUPLICATE: "正文已含此句",
  };
  const detail = (e.invalidItems || []).map((item) => {
    const candidate = choices.value.find(
      (c) => c.decision.sentenceId === item.id,
    );
    const label = candidate ? "命题 " + candidate.number : "所选句子";
    return (
      label +
      " · " +
      (item.reasonCodes || []).map((k) => causes[k] || k).join("、")
    );
  });
  if (detail.length) {
    preview.value = null;
    const invalid = new Set(e.invalidItems.map((i) => i.id));
    selection.value = selection.value.filter((id) => !invalid.has(id));
  }
  error.value = [e.message, ...detail].join("　");
}
async function handleError(e) {
  fail(e);
  if (!active || !draft.value || e.status !== 409 || e.code === "KEY_CONFLICT")
    return;
  preview.value = null;
  report.value = null;
  try {
    const latest = await details(draft.value.draftId);
    if (active && (dirty.value || latest.draftRev !== draft.value.draftRev))
      conflict.value = latest;
  } catch (second) {
    fail(second);
  }
}
async function perform(action) {
  if (locked.value) return;
  busy.value = true;
  clearSignals();
  try {
    await action();
  } catch (e) {
    await handleError(e);
  } finally {
    busy.value = false;
  }
}
function openEditor() {
  opened.value = !opened.value;
  if (!opened.value || draft.value) return;
  perform(async () => {
    const entries = await request(
      root + "?scopeId=" + encodeURIComponent(props.result.scopeId),
    );
    if (!active) return;
    inventory.value = entries;
    if (entries.length) await readDraft(entries[0].draftId);
  });
}
function setDraft(value, isHistory = false) {
  if (!active) return;
  if (value.scopeId !== props.result.scopeId)
    throw new Error("草稿与核验范围不一致。");
  draft.value = value;
  rows.value = value.lines.map(rowWithId);
  conflict.value = null;
  report.value = null;
  preview.value = null;
  selection.value = [];
  after.value = "";
  if (!isHistory) {
    latestRev.value = value.draftRev;
    revisions.value = [
      ...new Set([...(value.revisions || []), value.draftRev]),
    ].sort((a, b) => b - a);
    inventory.value = [
      { draftId: value.draftId, title: value.title, draftRev: value.draftRev },
      ...inventory.value.filter((d) => d.draftId !== value.draftId),
    ];
  }
}
async function readDraft(id, rev) {
  if (!id) {
    draft.value = null;
    rows.value = [];
    report.value = null;
    recovery.value = null;
    return;
  }
  const historicalRequest = !!rev && rev < latestRev.value;
  const value = await details(id, historicalRequest ? rev : null);
  if (!active) return;
  setDraft(value, historicalRequest);
  if (!historicalRequest) {
    try {
      const cached = JSON.parse(sessionStorage.getItem(cacheKey()));
      if (Array.isArray(cached?.rows)) recovery.value = cached;
    } catch {
      error.value = "无法读取本机副本。";
    }
  }
}
function loadDraft(id, rev) {
  if (!dirty.value && !recovery.value) perform(() => readDraft(id, rev));
}
function create() {
  perform(async () => {
    const saved = await post(
      root,
      newDraft(fields.value, props.result.scopeId),
    );
    setDraft({ ...saved, title: fields.value.title.trim() });
    fields.value = { title: "", idea: "", abstract: "", body: "" };
    await readDraft(saved.draftId);
    message.value = "已创建工作稿，预填内容均待核。";
  });
}
function previewInsert() {
  clearSignals();
  report.value = null;
  try {
    preview.value = insertPayload(
      props.result,
      draft.value,
      selected.value,
      after.value,
    );
  } catch (e) {
    fail(e);
  }
}
function confirmInsert() {
  if (!preview.value || dirty.value) return;
  perform(async () => {
    const d = draft.value;
    const body = insertPayload(props.result, d, selected.value, after.value);
    if (JSON.stringify(body) !== JSON.stringify(preview.value))
      throw new Error("终检或插入位置已变化，请重新预览。");
    const saved = await post(path(d.draftId) + "/insert", body);
    setDraft({
      ...saved,
      title: d.title,
      lastInsertion: saved.insertedLineIds,
    });
    await readDraft(saved.draftId);
    message.value =
      "已写入 " + saved.insertedLineIds.length + " 句，并同步书目。";
  });
}
function discardCache() {
  recovery.value = null;
  try {
    sessionStorage.removeItem(cacheKey());
  } catch {
    error.value = "本地副本清理失败。";
  }
}
function cache() {
  if (!active || !draft.value) return;
  if (!dirty.value) {
    discardCache();
    return;
  }
  try {
    sessionStorage.setItem(
      cacheKey(),
      JSON.stringify({ draftRev: draft.value.draftRev, rows: rows.value }),
    );
  } catch {
    error.value = "本地暂存失败，请及时保存修改。";
  }
}
function restore() {
  if (recovery.value?.draftRev !== draft.value.draftRev) return;
  rows.value = recovery.value.rows;
  recovery.value = null;
  message.value = "已恢复本地编辑，检查后请手动保存。";
}
function markEdit() {
  clearTimeout(timer);
  clearSignals();
  report.value = null;
  preview.value = null;
  after.value = "";
  cache();
  if (dirty.value) timer = setTimeout(saveDraft, 1800);
}
function addLine() {
  rows.value.push(rowWithId({ text: "" }));
  markEdit();
}
function removeLine(i) {
  rows.value.splice(i, 1);
  markEdit();
}
function resetEdits() {
  clearTimeout(timer);
  rows.value = draft.value.lines.map(rowWithId);
  discardCache();
  clearSignals();
}
function discardConflict() {
  discardCache();
  setDraft(conflict.value);
  clearSignals();
}
function downloadDraft(source = rows.value) {
  const copy = Array.isArray(source) ? source : rows.value;
  downloadText(
    "本地副本 · 全文待核\n\n" + copy.map((l) => l.text).join("\n\n"),
    "待核草稿副本.txt",
  );
}
async function saveLoop() {
  if (!dirty.value || !active) return true;
  if (readOnly.value) return false;
  clearSignals();
  saving.value = true;
  try {
    while (active && dirty.value) {
      clearTimeout(timer);
      const d = draft.value;
      const sent = rows.value.map((l) => ({ ...l }));
      const saved = await request(path(d.draftId), {
        method: "PUT",
        body: editPayload(d, sent),
      });
      if (!active) return false;
      const updated = reconcile(sent, rows.value, saved);
      draft.value = {
        ...saved,
        title: d.title,
        lastInsertion: [],
        references: d.references,
      };
      rows.value = updated;
      latestRev.value = saved.draftRev;
      revisions.value = [
        saved.draftRev,
        ...revisions.value.filter((n) => n !== saved.draftRev),
      ];
      const entry = inventory.value.find(
        (item) => item.draftId === saved.draftId,
      );
      if (entry) entry.draftRev = saved.draftRev;
      cache();
    }
    message.value = "已保存版本 " + draft.value.draftRev + "。";
    return true;
  } catch (e) {
    clearTimeout(timer);
    await handleError(e);
    return false;
  } finally {
    saving.value = false;
  }
}
function saveDraft() {
  clearTimeout(timer);
  if (pendingSave) return pendingSave;
  pendingSave = saveLoop().finally(() => (pendingSave = null));
  return pendingSave;
}
async function undo() {
  const ids = new Set(draft.value.lastInsertion);
  if (!ids.size || dirty.value || locked.value || readOnly.value) return;
  rows.value = rows.value.filter((l) => !ids.has(l.lineId));
  markEdit();
  if (await saveDraft()) message.value = "已撤销上次写入，并重建书目。";
}
function preflight(mode) {
  report.value = null;
  preview.value = null;
  perform(async () => {
    const result = await post(path(draft.value.draftId) + "/preflight", {
      draftRev: draft.value.draftRev,
      mode,
    });
    if (result.mode !== mode || result.draftRev !== draft.value.draftRev)
      throw new Error("预检版本不匹配，请重新预检。");
    report.value = result;
  });
}
function exclusion(id) {
  const reason = report.value.excluded.find((l) => l.lineId === id)?.reason;
  return "排除 · " + (statusText[reason] || reason || "待复核");
}
function exportFile() {
  if (dirty.value || !report.value?.downloadable) return;
  perform(async () => {
    const r = report.value;
    const filename =
      draft.value.title.replace(/[\\/:*?"<>|]/g, "_").slice(0, 90) +
      "_" +
      modes[r.mode] +
      "_v" +
      r.draftRev +
      ".md";
    try {
      await download(
        path(draft.value.draftId) + "/exports/" + encodeURIComponent(r.ticket),
        filename,
      );
    } catch (e) {
      report.value = null;
      throw e;
    }
  });
}
watch(
  () => props.result.scopeValid,
  () => {
    report.value = null;
    preview.value = null;
    selection.value = [];
  },
);
function guard(event) {
  if (dirty.value || busy.value) {
    event.preventDefault();
    event.returnValue = "";
  }
}
window.addEventListener("beforeunload", guard);
onBeforeUnmount(() => {
  clearTimeout(timer);
  if (dirty.value) cache();
  active = false;
  window.removeEventListener("beforeunload", guard);
});
defineExpose({ saveDraft, downloadDraft });
</script>
<style scoped>
.writing-entry,
.actions,
header {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.writing-entry {
  color: #51665f;
  font-size: 14px;
}
.verified-writing,
.compose,
.adoption,
.exports,
.editor-row,
.preview,
.field {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 10px;
  min-width: 0;
}
.verified-writing {
  padding: clamp(12px, 2vw, 22px);
  border: 1px solid #b3d3c9;
  border-radius: 12px;
  background: #fff;
  color: #1a3833;
  line-height: 1.6;
  overflow-wrap: anywhere;
  gap: 16px;
}
header {
  justify-content: space-between;
}
h3,
p {
  margin: 0;
}
p,
small {
  color: #506760;
}
p {
  font-size: 14px;
}
.field {
  gap: 4px;
  max-width: 100%;
}
select,
input:not([type="checkbox"]),
textarea {
  box-sizing: border-box;
  display: block;
  width: 100%;
  font: inherit;
  min-width: 0;
  border: 1px solid #b5ccc4;
  background: white;
  border-radius: 7px;
  color: inherit;
  padding: 8px;
}
select {
  max-width: 100%;
  font-size: 14px;
}
textarea {
  resize: vertical;
  min-height: 70px;
}
textarea:read-only {
  background: #f6f8fa;
}
input[type="checkbox"] {
  align-self: start;
  flex: none;
  height: 16px;
  width: 16px;
  margin: 4px 0;
  accent-color: #116556;
}
button,
.launch {
  cursor: pointer;
  justify-self: start;
  border: 1px solid #89afa3;
  background: #fff;
  border-radius: 7px;
  color: #155b4f;
  padding: 7px 13px;
  font-size: 14px;
  line-height: 1.5;
}
button.primary,
.launch {
  background: #136454;
  border-color: #136454;
  color: #fff;
}
button:hover:not(:disabled) {
  background: #e7f4ef;
  color: #104f44;
}
button:disabled {
  cursor: default;
  opacity: 0.55;
}
summary {
  color: #12665c;
  font-weight: 600;
  cursor: pointer;
}
details > .field {
  margin-top: 10px;
}
.pick {
  display: flex;
  gap: 10px;
  cursor: pointer;
}
.pick > span {
  min-width: 0;
}
.pick small {
  margin-left: 10px;
}
.adoption,
.preview,
.warning,
.notice {
  background: #f2f8f6;
  border: 1px solid #d2e8df;
  border-radius: 9px;
  padding: 14px;
}
.preview {
  background: #fff;
}
.exports {
  border-top: 1px solid #dbe8e2;
  padding-top: 15px;
}
.editor-row .actions {
  font-size: 14px;
}
.editor-row button {
  border: 0;
  margin-left: auto;
  color: #863917;
  padding: 3px 5px;
}
.VERIFIED,
.UNVERIFIED,
.INVALIDATED {
  border-radius: 5px;
  font-size: 13px;
  padding: 2px 8px;
  color: #794208;
  background: #fff4e0;
}
.VERIFIED {
  color: #155b42;
  background: #ecf7f1;
}
.INVALIDATED,
.warning,
[role="alert"] {
  color: #892d0c;
  background: #fdf1eb;
}
[role="alert"] {
  padding: 8px 12px;
}
ol {
  margin: 0;
  padding-inline-start: 22px;
  white-space: pre-wrap;
}
@media (max-width: 540px) {
  header > .field,
  .actions label {
    width: 100%;
  }
  .verified-writing {
    font-size: 14px;
  }
  .actions {
    gap: 8px;
  }
  .adoption,
  .preview {
    padding: 10px;
  }
}
</style>
