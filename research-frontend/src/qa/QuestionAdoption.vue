<template>
  <section class="qa-adopt" aria-label="采用回答">
    <div class="qa-line">
      <div>
        <h3>采用事实句</h3>
        <p class="qa-note">
          {{
            writable
              ? "已选 " + picked.length + " 句。先预览出处，确认后才会写入。"
              : "暂无可写入的事实句。"
          }}
        </p>
      </div>
      <button
        v-if="canSave(task)"
        type="button"
        data-testid="qa-save-question"
        :disabled="busy || !!saved"
        @click="saveQuestion"
      >
        {{ saved ? "已保存问题与未解原因" : "另存问题与未解原因" }}
      </button>
    </div>
    <div v-if="writable" class="qa-target">
      <label
        >目标草稿
        <select v-model="draftId" data-testid="qa-draft" :disabled="busy">
          <option value="NEW">新建草稿</option>
          <option v-for="d of inventory" :key="d.draftId" :value="d.draftId">
            {{ d.title }} · 版本 {{ d.draftRev }}
          </option>
        </select>
      </label>
      <label v-if="draftId === 'NEW'"
        >草稿标题
        <input v-model="title" type="text" maxlength="120" :disabled="busy" />
      </label>
      <label v-else
        >插入位置
        <select v-model="after" :disabled="busy || loadingDraft">
          <option value="">追加至草稿末尾</option>
          <option v-for="(line, i) in target?.lines || []" :key="line.lineId" :value="line.lineId">
            第 {{ i + 1 }} 句后 · {{ String(line.text || "").slice(0, 32) }}
          </option>
        </select>
      </label>
      <button
        type="button"
        class="qa-link"
        @click="refreshInventory"
        :disabled="busy || loadingDraft"
      >
        刷新草稿
      </button>
    </div>
    <p v-if="problem" role="alert" class="qa-warning">{{ problem }}</p>
    <p v-if="notice" role="status" class="qa-notice">{{ notice }}</p>
    <button
      v-if="!preview"
      type="button"
      data-testid="qa-adopt"
      class="qa-action"
      :disabled="
        !writable ||
        !picked.length ||
        !target ||
        busy ||
        loadingDraft ||
        (draftId === 'NEW' && !title.trim())
      "
      @click="openPreview"
    >
      预览写入
    </button>
    <div v-else class="qa-proof" data-testid="qa-proof">
      <h3>写入预览 · {{ target.title }}</h3>
      <p class="qa-note">
        {{ draftId === "NEW" ? "确认后创建新稿" : "目标版本 " + target.draftRev }} · 共
        {{ preview.lines.length }} 句
      </p>
      <ol>
        <li v-for="(line, i) of preview.lines" :key="i">
          <p>{{ line.text }}</p>
          <blockquote v-for="(source, j) of line.sources" :key="j">
            <b>{{ source.title || source.paperId }} · 第 {{ source.page || "?" }} 页</b><br />
            {{ source.quote }}
          </blockquote>
        </li>
      </ol>
      <div class="qa-line">
        <button type="button" :disabled="busy" @click="preview = null">取消写入</button>
        <button
          type="button"
          data-testid="qa-confirm-adopt"
          class="qa-action"
          :disabled="busy"
          @click="confirm"
        >
          确认写入
        </button>
      </div>
    </div>
  </section>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import { answerView, canSave, previewRequest, retryKey, samePreview } from "./question.js";

const props = defineProps({
  task: { type: Object, required: true },
  picked: { type: Array, required: true },
  drafts: { type: Array, default: () => [] },
  api: Function,
});
const emit = defineEmits(["applied", "saved", "busy"]);
const busy = ref(false),
  loadingDraft = ref(false),
  preview = ref(null),
  saved = ref(null);
const inventory = ref(props.drafts),
  detail = ref(null),
  draftId = ref("NEW"),
  title = ref("问答草稿"),
  after = ref("");
const problem = ref(""),
  notice = ref("");
watch(busy, (value) => emit("busy", value), { flush: "sync" });
const keys = new Map();
const writable = computed(() => answerView(props.task).claims.some((c) => c.writable));
const target = computed(() =>
  draftId.value === "NEW"
    ? { draftId: "NEW", draftRev: 0, title: title.value.trim() }
    : detail.value,
);
const selection = computed(() =>
  JSON.stringify([
    props.task.id,
    props.task.revision,
    props.task.status,
    props.picked,
    draftId.value,
    title.value,
    detail.value?.draftRev,
    after.value,
  ]),
);
let epoch = 0,
  readTicket = 0,
  active = true;
onBeforeUnmount(() => {
  active = false;
  epoch++;
  readTicket++;
});

watch(
  selection,
  () => {
    epoch++;
    preview.value = null;
    notice.value = "";
  },
  { flush: "sync" },
);

async function loadDraft(id) {
  const ticket = ++readTicket;
  detail.value = null;
  after.value = "";
  if (id === "NEW") {
    loadingDraft.value = false;
    return;
  }
  loadingDraft.value = true;
  try {
    const data = await props.api("/drafts/" + encodeURIComponent(id) + "?include=details");
    if (!active || ticket !== readTicket) return;
    if (data.draftId !== id) throw new Error("请重新选择目标草稿。");
    detail.value = data;
    inventory.value = inventory.value.map((item) => (item.draftId === id ? data : item));
  } catch (err) {
    if (active && ticket === readTicket) problem.value = err.message;
  } finally {
    if (active && ticket === readTicket) loadingDraft.value = false;
  }
}
watch(
  draftId,
  (id) => {
    problem.value = "";
    loadDraft(id);
  },
  { flush: "sync" },
);
async function refreshInventory() {
  if (!props.api || !writable.value) return;
  const ticket = ++readTicket;
  loadingDraft.value = true;
  problem.value = "";
  try {
    const data = await props.api("/drafts");
    if (active && ticket === readTicket) {
      inventory.value = data;
      if (draftId.value !== "NEW") await loadDraft(draftId.value);
    }
  } catch (err) {
    if (active && ticket === readTicket) problem.value = err.message;
  } finally {
    if (active && ticket === readTicket) loadingDraft.value = false;
  }
}
if (!props.drafts.length) refreshInventory();

function requestBody() {
  return previewRequest(props.task, props.picked, target.value, after.value);
}
async function act(kind) {
  if (busy.value || !props.api || !active) return;
  busy.value = true;
  problem.value = notice.value = "";
  const stamp = epoch;
  try {
    const body = kind === "save" ? { taskRev: props.task.revision } : requestBody();
    if (kind === "save" && !canSave(props.task)) throw new Error("此问题状态已更新。");
    if (kind === "apply" && !samePreview(props.task, body, preview.value)) {
      preview.value = null;
      throw new Error("问题或草稿已更新，请重新预览。");
    }
    const command = kind === "apply" ? { previewId: preview.value.previewId } : body;
    const path = "/questions/" + encodeURIComponent(props.task.id) + "/" + kind;
    const headers =
      kind === "preview" ? {} : { "Idempotency-Key": retryKey(keys, [path, command]) };
    const receipt = await props.api(path, { method: "POST", headers, body: command });
    if (!active || stamp !== epoch) return;
    if (kind === "preview") {
      if (!samePreview(props.task, body, receipt))
        throw new Error("预览内容与当前选择不一致，请刷新后重试。");
      preview.value = receipt;
    } else if (kind === "apply") {
      preview.value = null;
      emit("applied", receipt);
      await nextTick();
      notice.value = "已写入草稿，可在学术写作中查看。";
    } else {
      saved.value = receipt;
      emit("saved", receipt);
    }
  } catch (err) {
    if (!active || stamp !== epoch) return;
    if (err.code === "KEY_CONFLICT") keys.clear();
    if (err.status === 409 || err.status === 422 || err.status === 404) preview.value = null;
    if (err.status === 409 && err.code !== "KEY_CONFLICT") {
      const previous = target.value?.draftRev;
      if (draftId.value !== "NEW") await loadDraft(draftId.value);
      const latest = target.value?.draftRev;
      problem.value =
        latest && latest !== previous
          ? "草稿已从版本 " +
            previous +
            " 更新到版本 " +
            latest +
            "。已保留选句，请重新选择位置并预览。"
          : "草稿、来源或任务已更新。已保留选句，请核对并重新预览。";
    } else problem.value = err.message || "操作未完成，请重试。";
  } finally {
    if (active) busy.value = false;
  }
}
const openPreview = () => act("preview"),
  confirm = () => act("apply"),
  saveQuestion = () => act("save");
</script>
