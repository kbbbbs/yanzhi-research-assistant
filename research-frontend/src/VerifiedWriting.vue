<template>
  <div v-if="!standalone" class="writing-entry">
    <button
      type="button"
      class="launch"
      @click="openEditor()"
      :aria-expanded="opened"
    >
      {{ opened ? "收起草稿" : "写入与导出" }}
    </button>
    <span v-if="!opened">按本次核验范围创建或继续编辑草稿</span>
  </div>
  <section
    v-if="opened"
    class="verified-writing"
    aria-label="核验草稿"
    data-testid="draft-editor"
  >
    <header>
      <div>
        <strong>核验草稿</strong>
        <p>
          {{
            historical
              ? "历史修订 · 只读"
              : archive
                ? "当前范围只读"
                : "仅采用来源核对通过的句子"
          }}
        </p>
        <details class="scope-proof">
          <summary>核验范围</summary>
          <small>{{ result.scopeId }}</small>
        </details>
      </div>
      <label v-if="!standalone" class="field"
        >选择草稿
        <select
          aria-label="选择草稿"
          :value="draft?.draftId || ''"
          :disabled="
            locked || dirty || !!conflict || !!recovery || compositionPending
          "
          @change="loadDraft($event.target.value)"
        >
          <option value="" :disabled="archive">
            {{ archive ? "请选择已有草稿" : "新建草稿" }}
          </option>
          <option v-for="d in inventory" :key="d.draftId" :value="d.draftId">
            {{ d.title }} · 版本 {{ d.draftRev }}
          </option>
        </select>
      </label>
    </header>
    <p v-if="message" role="status">{{ message }}</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <ReviewOutline
      v-if="canReview"
      :project-id="projectId"
      :user-id="userId"
      :run="result"
      :fields="fields"
      :draft="draft"
      :disabled="locked || dirty || !!preview || !!undoChanges"
      @active="reviewBusy = $event"
      @back="$emit('back', $event)"
      @append="appendReview"
    />
    <p v-if="!draft && archive" class="notice">
      历史范围仅供复查，请选择已保存的稿件。
    </p>
    <section v-else-if="!draft" class="compose">
      <label class="field"
        >草稿标题<input
          v-model="fields.title"
          aria-label="草稿标题"
          placeholder="输入标题，例如局部注意力实验记录"
          :disabled="locked"
      /></label>
      <details :open="restored">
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
        <div class="actions">
          <button
            type="button"
            @click="assist('OUTLINE')"
            :disabled="
              locked ||
              !result.scopeValid ||
              !(fields.idea.trim() || fields.abstract.trim())
            "
          >
            生成草稿预览
          </button>
          <button
            type="button"
            @click="confirmEnglish = true"
            :disabled="locked || !result.scopeValid || !fields.body.trim()"
          >
            英译预览
          </button>
        </div>
        <section v-if="confirmEnglish" class="warning">
          <p>
            仅将当前初始正文发送给已配置的翻译模型，可能涉及外部服务。请先确认正文可以外发。
          </p>
          <button type="button" :disabled="locked" @click="assist('ENGLISH')">
            授权本次英译
          </button>
          <button type="button" @click="confirmEnglish = false">
            取消英译
          </button>
        </section>
        <section v-if="suggestion" class="assist-preview">
          <strong
            >{{ suggestion.mode === "OUTLINE" ? "本地草稿" : "英文翻译" }} ·
            待核</strong
          >
          <p>
            外部调用
            {{ suggestion.externalCalls }} 次。保留上方手改，仅在确认后追加。
          </p>
          <p class="preview-text">{{ suggestion.body }}</p>
          <ul>
            <li v-for="ref in suggestion.references" :key="ref.workId">
              {{ ref.title }} · {{ ref.workId }}
            </li>
          </ul>
          <button type="button" :disabled="locked" @click="appendSuggestion">
            追加待核正文
          </button>
          <button type="button" @click="suggestion = null">取消预览</button>
        </section>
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
            data-testid="draft-history"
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
      <section
        v-if="draft.copyOf"
        data-testid="draft-provenance"
        class="notice"
      >
        <strong
          >来源 · {{ draft.copyOf.title }} · 版本
          {{ draft.copyOf.draftRev }}</strong
        >
        <p>
          {{
            draft.copyOf.scopeId === draft.scopeId
              ? "沿用原稿范围，已重新检查来源。"
              : "范围已变更，需在当前范围重新核验。"
          }}
          未解决 {{ draft.reviewIssues?.length || 0 }} 项。
        </p>
        <ol v-if="draft.reviewIssues?.length">
          <li v-for="issue in draft.reviewIssues" :key="issue.lineId">
            {{ issue.message }}
          </li>
        </ol>
      </section>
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
          ><button
            data-testid="draft-load-latest"
            @click="discardConflict"
            :disabled="locked"
          >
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
            :disabled="
              locked || archive || recovery.draftRev !== draft.draftRev
            "
          >
            恢复到编辑区
          </button>
          <button @click="downloadDraft(recovery.rows)">保存本地副本</button>
          <button :disabled="locked" @click="discardCache">放弃本地副本</button>
        </div>
      </section>
      <div class="actions" v-if="!copyForm">
        <button
          type="button"
          data-testid="draft-copy"
          @click="prepareCopy"
          :disabled="locked || (dirty && !conflict)"
        >
          {{ copyLabel }}
        </button>
        <small v-if="historical || conflict || recovery"
          >另存后原稿及其历史保持不变。</small
        >
      </div>
      <section class="preview" v-else aria-label="另存草稿">
        <strong>{{ copyLabel }} · 来源版本 {{ copyForm.sourceRev }}</strong>
        <label class="field"
          >副本标题
          <input
            :disabled="locked"
            type="text"
            v-model="copyForm.title"
            data-testid="draft-copy-title"
            maxlength="200"
          />
        </label>
        <p v-if="targetScopeId && targetScopeId !== draft.scopeId">
          将另存到新范围，所有正文和图注都要重新核验。原稿不会改动。
        </p>
        <p v-else>保留原稿，新稿将重新检查每条来源。失效句标为待核。</p>
        <div class="actions">
          <button type="button" @click="copyForm = null" :disabled="locked">
            取消另存
          </button>
          <button
            type="button"
            class="primary"
            @click="confirmCopy"
            data-testid="draft-copy-confirm"
            :disabled="locked || !copyForm.title.trim()"
          >
            确认另存
          </button>
        </div>
      </section>
      <section
        v-if="
          !archive &&
          !historical &&
          !conflict &&
          !recovery &&
          !copyForm &&
          !result.question
        "
        class="adoption"
      >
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
                >已在正文中，待核句可在下方预览原位重核</small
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
          <strong v-if="replacement"
            >原位重核 · 第
            {{ draft.lines.findIndex((l) => l.lineId === replacement) + 1 }} 句
            · 原文保持不变，服务端复查终检依据</strong
          >
          <strong v-else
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
              {{ replacement ? "确认原位重核" : "确认写入" }}
            </button>
          </div>
        </section>
      </section>
      <div class="actions">
        <strong>正文 · {{ rows.length }} 句</strong>
        <span v-if="!historical && !archive">{{
          saving ? "正在保存…" : dirty ? "修改待保存" : "已同步"
        }}</span>
        <button
          v-if="
            !archive &&
            !historical &&
            (draft.lastInsertion?.length || draft.undoPreview?.items?.length)
          "
          :disabled="locked || dirty || !!conflict || !!recovery"
          @click="undo"
        >
          撤销本次写入
        </button>
      </div>
      <section
        v-if="undoChanges"
        class="undo-preview preview"
        aria-label="撤销变更预览"
      >
        <strong>撤销变更预览 · 稿件版本 {{ undoChanges.draftRev }}</strong>
        <p v-if="undoChanges.changedSinceInsert">
          写入后已有其他修改。仅撤销未被改写的内容。
        </p>
        <ol>
          <li v-for="entry in undoChanges.items" :key="entry.lineId">
            <strong>{{ undoLabels[entry.action] }}</strong>
            <p>写入时 · {{ entry.originalText }}</p>
            <p>当前 · {{ entry.text || "已删除" }}</p>
          </li>
        </ol>
        <p v-if="!undoChanges.canUndo">
          没有可安全撤销的内容，手改和已删除项保持不变。
        </p>
        <button :disabled="locked" @click="undoChanges = null">取消撤销</button>
        <button
          v-if="undoChanges.canUndo"
          :disabled="locked || dirty || readOnly"
          @click="confirmUndo"
        >
          确认撤销
        </button>
      </section>
      <div
        v-if="
          !recovery &&
          !conflict &&
          rows.some((line) => actualStatus(line, draft) !== 'VERIFIED')
        "
        class="review-notice"
      >
        手改内容保留待核。请对照本次判定和证据，重新选取通过终检的句子。
        <button
          v-if="!standalone && !archive"
          type="button"
          @click="$emit('review')"
        >
          回到核验
        </button>
      </div>
      <p v-if="!rows.length">正文为空，可选取核验句或手动添加待核内容。</p>
      <section v-for="(line, i) of rows" :key="line.localId" class="editor-row">
        <div class="actions">
          <label :for="'draft-' + line.localId">第 {{ i + 1 }} 句</label>
          <span :class="actualStatus(line, draft)">{{
            statusText[actualStatus(line, draft)]
          }}</span>
          <select
            class="kind"
            data-testid="draft-kind"
            :aria-label="'第 ' + (i + 1) + ' 句类型'"
            :disabled="readOnly || !!line.figure"
            :title="line.figure ? '插图与图注绑定，不能改为正文' : undefined"
            :value="line.kind || 'BODY'"
            @change="
              line.kind = $event.target.value;
              markEdit();
            "
          >
            <option value="BODY">正文</option>
            <option value="CAPTION">图注</option>
          </select>
          <small v-if="citationNumbers(line).length"
            >引用
            {{
              citationNumbers(line)
                .map((n) => "[" + n + "]")
                .join(" ")
            }}</small
          >
          <button
            v-if="!historical && !archive"
            :disabled="readOnly"
            @click="removeLine(i)"
            :aria-label="'删除第 ' + (i + 1) + ' 句'"
          >
            删除
          </button>
        </div>
        <DraftFigure
          v-if="
            line.figure && projectId === editorProject && userId === editorUser
          "
          :figure="line.figure"
          :project-id="projectId"
        />
        <textarea
          :id="'draft-' + line.localId"
          :aria-label="'第 ' + (i + 1) + ' 句'"
          rows="3"
          v-model="line.text"
          :readonly="readOnly"
          @input="markEdit"
        />
        <div v-if="issueFor(line)" class="review-notice">
          <p>本版复核 · {{ issueFor(line).message }}</p>
          <p v-if="issueFor(line).originalText">
            原句 · {{ issueFor(line).originalText }}
          </p>
        </div>
        <button
          v-if="!archive && !historical && matchFor(line)"
          :disabled="locked || dirty || readOnly || !!preview"
          @click="previewRecheck(line)"
        >
          预览原位重核
        </button>
      </section>
      <div class="actions" v-if="!historical && !archive">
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
      <details v-if="bibliography.length" class="bibliography">
        <summary>
          {{ dirty ? "当前书目" : "已保存的书目" }} ·
          {{ bibliography.length }} 项
        </summary>
        <ol>
          <li
            v-for="ref in bibliography"
            :key="ref.workId"
            data-testid="draft-reference"
          >
            <strong>{{ ref.title || ref.workId }}</strong>
            <div v-for="(loc, j) in ref.locations" :key="j" class="cite-place">
              <button
                v-if="loc.blockId && loc.quote"
                :disabled="locked || dirty || !!conflict || !!recovery"
                type="button"
                @click="$emit('back', { anchor: loc, quote: loc.quote })"
              >
                原文 · 第 {{ loc.page || "?" }} 页 · 解析 {{ loc.parseRev }}
              </button>
              <small>版本 {{ loc.versionId }}</small>
              <blockquote v-if="loc.quote">{{ loc.quote }}</blockquote>
            </div>
          </li>
        </ol>
      </details>
      <section v-if="!archive && !historical" class="exports">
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
import { ref, computed, onBeforeUnmount, onMounted, watch } from "vue";
import { request, download, downloadText } from "./api.js";
import ReviewOutline from "./ReviewOutline.vue";
import DraftFigure from "./DraftFigure.vue";
import {
  newDraft,
  candidateRows,
  insertPayload,
  recheckPayload,
  editPayload,
  actualStatus,
  reconcile,
  restoreWritingRows,
  copyRequest,
  localReferences,
  canEditHistory,
} from "./verifiedWriting.js";

const emit = defineEmits(["review", "back", "copied"]);
const props = defineProps({
  result: Object,
  initialDraft: String,
  initialCompose: Boolean,
  standalone: Boolean,
  targetScopeId: String,
  records: { type: Array, default: () => [] },
  projectId: String,
  userId: [String, Number],
});
const editorProject = props.projectId,
  editorUser = props.userId;
const root = "/projects/" + encodeURIComponent(editorProject) + "/drafts";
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
const suggestion = ref(null),
  confirmEnglish = ref(false);
watch(
  [fields, () => props.result.scopeValid],
  () => {
    suggestion.value = null;
    confirmEnglish.value = false;
  },
  { deep: true, flush: "sync" },
);

function assist(mode) {
  const remote = mode === "ENGLISH";
  if (!props.result.scopeValid || (remote && !confirmEnglish.value)) return;
  confirmEnglish.value = false;
  suggestion.value = null;
  perform(async () => {
    const scopeId = props.result.scopeId;
    const input = { scopeId, mode, confirmed: true, allowRemote: remote };
    if (remote) input.body = fields.value.body;
    else {
      const validated = newDraft({ ...fields.value, title: "预览" }, scopeId);
      if (validated.idea) input.idea = validated.idea;
      if (validated.abstract) input.abstract = validated.abstract;
    }
    const preview = await request(
      "/projects/" + encodeURIComponent(props.projectId) + "/draft-assist",
      {
        method: "POST",
        body: input,
      },
    );
    if (!active || !props.result.scopeValid || scopeId !== props.result.scopeId)
      return;
    if (
      preview.mode !== mode ||
      preview.status !== "UNVERIFIED" ||
      !preview.body?.trim()
    )
      throw new Error("草稿预览不可用，已保留现有内容。");
    suggestion.value = preview;
  });
}
function appendSuggestion() {
  if (!suggestion.value || !props.result.scopeValid) return;
  fields.value.body = [fields.value.body, suggestion.value.body]
    .filter(Boolean)
    .join("\n\n");
}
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
const archive = computed(() => !canEditHistory(props.result, false));
const reviewBusy = ref(false);
const editorReady = ref(false);
const copyForm = ref(null);
const canReview = computed(
  () =>
    !archive.value &&
    !historical.value &&
    !conflict.value &&
    !recovery.value &&
    !copyForm.value &&
    !!props.result.runId &&
    editorReady.value,
);
const copyLabel = computed(() =>
  conflict.value || recovery.value
    ? "另存本地修改"
    : historical.value
      ? "恢复为新草稿"
      : "另存新稿",
);
const bibliography = computed(() => {
  const d = draft.value;
  if (!d) return [];
  if (d.references?.some((r) => Array.isArray(r.locations)))
    return localReferences(d, rows.value);
  // Older receipts contain only the ordered IDs. Do not infer links for changed text.
  if (dirty.value) return [];
  return (d.referenceIds || []).map(
    (workId) => d.references?.find((r) => r.workId === workId) || { workId },
  );
});
function citationNumbers(line) {
  if (actualStatus(line, draft.value) !== "VERIFIED") return [];
  const ids =
    draft.value.lines.find((l) => l.lineId === line.lineId)?.evidenceIds || [];
  return bibliography.value.flatMap((ref, i) =>
    ref.locations?.some((loc) => ids.includes(loc.evidenceId)) ? [i + 1] : [],
  );
}
function appendReview(body) {
  if (!body?.trim() || !canReview.value || locked.value || dirty.value) return;
  if (!draft.value) {
    fields.value.body = [fields.value.body, body].filter(Boolean).join("\n\n");
    restored.value = true;
  } else {
    const additions = body
      .split(/\n\s*\n/)
      .map((t) => t.trim())
      .filter(Boolean);
    rows.value.push(
      ...additions.map((text) => rowWithId({ text, kind: "BODY" })),
    );
    markEdit();
  }
}
function prepareCopy() {
  if (!draft.value || locked.value || (dirty.value && !conflict.value)) return;
  clearSignals();
  preview.value = null;
  report.value = null;
  undoChanges.value = null;
  const title =
    Array.from(draft.value.title || "草稿")
      .slice(0, 192)
      .join("") + " · 副本";
  copyForm.value = {
    title,
    sourceRev: recovery.value?.draftRev ?? draft.value.draftRev,
  };
}
function confirmCopy() {
  const form = copyForm.value,
    d = draft.value;
  if (!form || !d || locked.value) return;
  perform(async () => {
    const local =
      recovery.value ||
      (conflict.value && dirty.value
        ? { draftRev: d.draftRev, rows: rows.value }
        : null);
    const body = copyRequest(d, form.title, local, props.targetScopeId);
    if (body.draftRev !== form.sourceRev)
      throw new Error("来源版本已变化，请重新选择。");
    const url = path(d.draftId) + "/copy";
    const signature = JSON.stringify([url, body]);
    if (!receipts.has(signature)) receipts.set(signature, crypto.randomUUID());
    const receipt = await request(url, {
      method: "POST",
      headers: { "Idempotency-Key": receipts.get(signature) },
      body,
    });
    if (!active) return;
    if (receipt.state === "PENDING")
      throw new Error("副本正在生成，稍后请再次确认同一操作。");
    if (
      !receipt.draftId ||
      receipt.draftId === d.draftId ||
      receipt.scopeId !== (body.scopeId || d.scopeId)
    )
      throw new Error("副本回执异常，已保留原稿。");
    const saved = await details(receipt.draftId);
    if (!active) return;
    if (saved.scopeId !== receipt.scopeId || saved.draftId !== receipt.draftId)
      throw new Error("副本范围已变化，请重新查看。");
    receipts.delete(signature);
    if (local) discardCache();
    copyForm.value = null;
    if (saved.scopeId === props.result.scopeId) setDraft(saved);
    else {
      // Keep the source read-only; its lines must never be edited/saved under a new scope.
      rows.value = d.lines.map(rowWithId);
      conflict.value = null;
    }
    message.value = "已另存为新稿，原稿与历史版本保留。";
    emit("copied", { ...receipt, title: saved.title });
  });
}
watch(
  () => props.targetScopeId,
  () => {
    copyForm.value = null;
  },
);
async function flush() {
  if (
    busy.value ||
    reviewBusy.value ||
    compositionPending.value ||
    recovery.value ||
    conflict.value
  )
    return false;
  return await saveDraft();
}
const choices = computed(() => candidateRows(props.records, props.result));
const selected = computed(() =>
  choices.value
    .map((c) => c.decision)
    .filter((d) => selection.value.includes(d.sentenceId)),
);
const locked = computed(() => busy.value || saving.value || reviewBusy.value);
const readOnly = computed(
  () =>
    busy.value ||
    reviewBusy.value ||
    archive.value ||
    !!copyForm.value ||
    !!historical.value ||
    !!conflict.value ||
    !!recovery.value,
);
const dirty = computed(
  () =>
    draft.value &&
    (rows.value.length !== draft.value.lines.length ||
      rows.value.some(
        (l, i) =>
          l.lineId !== draft.value.lines[i]?.lineId ||
          l.text !== draft.value.lines[i]?.text ||
          (l.kind || "BODY") !== (draft.value.lines[i]?.kind || "BODY"),
      )),
);
const alreadyWritten = (text) =>
  rows.value.some((l) => l.text.trim() === text.trim());
const rowWithId = (line) => ({ ...line, localId: crypto.randomUUID() });
let active = true,
  timer,
  pendingSave;
const receipts = new Map();
const lastAppend = ref(null);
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
    REPLACEMENT_MISMATCH: "正文与终检句不一致或已被核验，请重新检查。",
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
const compositionKey =
  "research-new-writing:" +
  JSON.stringify([props.userId, props.projectId, props.result.scopeId]);
const compositionPending = computed(
  () =>
    !draft.value &&
    Object.values(fields.value).some((value) => value.length > 0),
);
const restored = ref(false);
function persistComposition() {
  try {
    if (compositionPending.value)
      sessionStorage.setItem(compositionKey, JSON.stringify(fields.value));
    else sessionStorage.removeItem(compositionKey);
    return true;
  } catch {
    error.value = "本机暂存失败。请导出副本，或先完成草稿创建。";
    return false;
  }
}
function restoreComposition() {
  try {
    const cached = JSON.parse(sessionStorage.getItem(compositionKey));
    if (
      !cached ||
      !Object.keys(fields.value).every((key) => typeof cached[key] === "string")
    )
      return false;
    fields.value = {
      title: cached.title,
      body: cached.body,
      idea: cached.idea,
      abstract: cached.abstract,
    };
    restored.value = true;
    message.value =
      "已恢复本账号在本标签页暂存的初填内容。新稿尚未创建，正文待核。";
    return true;
  } catch {
    error.value = "无法读取本机暂存的初填内容。";
    return false;
  }
}
watch(fields, persistComposition, { deep: true, flush: "sync" });

onMounted(() => {
  if (props.standalone || props.initialDraft || props.initialCompose)
    openEditor(props.initialDraft);
});
function openEditor(resumeId) {
  opened.value = !opened.value;
  if (!opened.value || draft.value) return;
  perform(async () => {
    const entries = await request(
      root + "?scopeId=" + encodeURIComponent(props.result.scopeId),
    );
    if (!active) return;
    inventory.value = entries;
    if (resumeId) {
      if (!entries.some((item) => item.draftId === resumeId))
        throw new Error("该内容不可用");
      await readDraft(resumeId);
    } else if (
      (archive.value || !restoreComposition()) &&
      entries.length &&
      !props.initialCompose
    )
      await readDraft(entries[0].draftId);
    if (active) editorReady.value = true;
  });
}
function setDraft(value, isHistory = false) {
  if (!active) return;
  if (value.scopeId !== props.result.scopeId)
    throw new Error("草稿与核验范围不一致。");
  undoChanges.value = null;
  copyForm.value = null;
  recovery.value = null;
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
    copyForm.value = null;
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
  if (!dirty.value && !recovery.value && !locked.value)
    perform(() => readDraft(id, rev));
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
  undoChanges.value = null;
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
    const body = replacement.value
      ? recheckPayload(props.result, d, selected.value[0], replacement.value)
      : insertPayload(props.result, d, selected.value, after.value);
    if (JSON.stringify(body) !== JSON.stringify(preview.value))
      throw new Error("终检或插入位置已变化，请重新预览。");
    const saved = await post(path(d.draftId) + "/insert", body);
    lastAppend.value = replacement.value
      ? null
      : JSON.stringify([saved.draftId, saved.draftRev]);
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
  copyForm.value = null;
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
      JSON.stringify({
        draftRev: draft.value.draftRev,
        rows: rows.value.map(({ figure, ...edit }) => edit),
      }),
    );
  } catch {
    error.value = "本地暂存失败，请及时保存修改。";
  }
}
function restore() {
  if (recovery.value?.draftRev !== draft.value.draftRev) return;
  rows.value = restoreWritingRows(draft.value, recovery.value.rows);
  recovery.value = null;
  copyForm.value = null;
  message.value = "已恢复本地编辑，检查后请手动保存。";
}
function markEdit() {
  undoChanges.value = null;
  clearTimeout(timer);
  clearSignals();
  report.value = null;
  preview.value = null;
  after.value = "";
  cache();
  if (dirty.value) timer = setTimeout(saveDraft, 900);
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
  if (compositionPending.value) {
    const text = [
      fields.value.title,
      ...initialFields.map(({ key, name }) => name + "\n" + fields.value[key]),
    ].join("\n\n");
    downloadText("本地副本 · 全文待核\n\n" + text, "待核新稿.txt");
    return;
  }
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
        copyOf: saved.copyOf || d.copyOf,
        lastInsertion: saved.lastInsertion || [],
        references: saved.references || d.references,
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
      // Re-read the server's review and undo information without replacing
      // the editor. A user may already have typed their next change.
      if (
        !dirty.value &&
        (d.copyOf ||
          d.references?.length ||
          d.lastInsertion?.length ||
          saved.lines.some((l) => l.status !== "VERIFIED"))
      ) {
        try {
          const current = await details(d.draftId);
          if (
            active &&
            current.draftRev === saved.draftRev &&
            current.scopeId === d.scopeId &&
            current.draftId === d.draftId
          ) {
            const { lastInsertion, undoPreview, reviewIssues, references } =
              current;
            Object.assign(draft.value, {
              lastInsertion,
              undoPreview,
              reviewIssues,
              references,
            });
          }
        } catch (e) {
          if (!active || e.status === 401 || e.code === "STALE_CONTEXT")
            return false;
          error.value = "保存成功，复核与撤销详情暂不可用。请重新打开草稿。";
        }
      }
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
const undoChanges = ref(null);
const undoLabels = {
  REMOVE: "移除未改写句",
  RESTORE: "恢复原句状态",
  KEEP_EDIT: "保留手改",
  ALREADY_REMOVED: "已移除，保持删除",
};
function issueFor(line) {
  return draft.value?.reviewIssues?.find((item) => item.lineId === line.lineId);
}
function matchFor(line) {
  if (line.figure) return;
  if (!["UNVERIFIED", "INVALIDATED"].includes(line.status)) return;
  return choices.value.find(({ decision }) => decision.sentence === line.text)
    ?.decision;
}
function previewRecheck(line) {
  clearSignals();
  undoChanges.value = null;
  report.value = null;
  const decision = matchFor(line);
  if (!decision) return;
  try {
    const body = recheckPayload(
      props.result,
      draft.value,
      decision,
      line.lineId,
    );
    selection.value = [decision.sentenceId];
    preview.value = body;
  } catch (e) {
    fail(e);
  }
}
const replacement = computed(() => preview.value?.selected[0]?.replaceLineId);
async function undo() {
  if (dirty.value || locked.value || readOnly.value) return;
  const d = draft.value;
  if (d.undoPreview?.items?.length) {
    preview.value = null;
    report.value = null;
    undoChanges.value = { ...d.undoPreview, draftRev: d.draftRev };
    return;
  }
  // Older responses do not advertise /undo. Only a just-acknowledged,
  // untouched append in this tab can use the legacy revision-checked edit.
  const ids = new Set(d.lastInsertion);
  if (
    !ids.size ||
    lastAppend.value !== JSON.stringify([d.draftId, d.draftRev]) ||
    ![...ids].every((id) =>
      d.lines.some((l) => l.lineId === id && l.status === "VERIFIED"),
    )
  ) {
    error.value = "无法核对变更，请刷新稿件并查看修订。";
    return;
  }
  rows.value = rows.value.filter((l) => !ids.has(l.lineId));
  markEdit();
  if (await saveDraft()) message.value = "已撤销上次写入，并重建书目。";
}
function confirmUndo() {
  const d = draft.value,
    change = undoChanges.value;
  if (
    !change?.canUndo ||
    d.draftRev !== change.draftRev ||
    dirty.value ||
    readOnly.value
  )
    return;
  perform(async () => {
    const saved = await post(path(d.draftId) + "/undo", {
      draftRev: d.draftRev,
      confirmed: true,
    });
    setDraft({ ...saved, title: d.title });
    await readDraft(d.draftId);
    message.value = "已撤销未改写部分，保留后续手改。";
  });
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
  if (dirty.value || busy.value || compositionPending.value) {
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
defineExpose({
  flush,
  saveDraft,
  downloadDraft,
  pendingComposition: () => compositionPending.value,
  persistComposition,
  resumeDraft: () => (opened.value ? draft.value?.draftId : undefined),
});
</script>
<style scoped>
select.kind {
  width: auto;
  min-width: 80px;
  padding: 4px 8px;
}
.scope-proof {
  font-size: 13px;
  color: #446a5b;
}
.cite-place {
  display: grid;
  gap: 6px;
  justify-items: start;
  margin: 10px 0;
  overflow-wrap: anywhere;
}
.cite-place blockquote {
  margin: 0;
  border-left: 3px solid #bdd7cf;
  padding-left: 10px;
  color: #385956;
  font-size: 14px;
}
.bibliography ol {
  padding-inline-start: 25px;
}
.bibliography li + li {
  border-top: 1px solid #cfded8;
  padding-top: 10px;
}

.review-notice,
.assist-preview {
  margin: 12px 0;
  padding: 12px;
  background: #eef6ef;
  border-radius: 8px;
  overflow-wrap: anywhere;
}
.preview-text {
  white-space: pre-wrap;
  max-height: 280px;
  overflow: auto;
}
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
