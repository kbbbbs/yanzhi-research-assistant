<template>
  <div v-if="data.nodes?.length" class="citations" data-testid="citation-workspace">
    <header class="summary">
      <div>
        <h2>引用图谱</h2>
        <p data-testid="graph-counts">
          <b>{{ data.nodes.length }}</b> 篇论文 · <b>{{ versions.length }}</b> 份文件 ·
          <b>{{ data.edges.length }}</b> 条有向引用
        </p>
      </div>
      <div class="buttons">
        <button type="button" data-testid="graph-discover" @click="handoff('discover', frozenIds)">
          发现设想
        </button>
        <button type="button" data-testid="graph-next" class="primary" @click="toCandidates">
          选后续论文
        </button>
      </div>
    </header>

    <div v-if="pending.length" class="additions" data-testid="graph-pending">
      <strong>待加入图谱 · {{ pending.length }} 份</strong>
      <p>原图谱保持不变。勾选文件后生成新的图谱。</p>
      <label v-for="paper in pending" :key="paper.id" class="check">
        <input v-model="checkedAdditions" type="checkbox" :value="paper.id" />{{
          paper.title || paper.name
        }}
      </label>
      <button
        type="button"
        class="primary"
        data-testid="graph-expand"
        :disabled="!chosenAdditions.length || expandedIds.length > 100"
        @click="handoff('expand', expandedIds)"
      >
        确认更新范围
      </button>
      <span v-if="expandedIds.length > 100" role="alert">文件超过 100 份，请减少勾选数量。</span>
    </div>

    <div class="columns">
      <aside class="filters">
        <div class="line">
          <h3>筛选</h3>
          <button type="button" class="link" @click="reset">重置</button>
        </div>
        <div class="segment">
          <button
            type="button"
            :aria-pressed="!view.local && !view.direct"
            @click="
              view.local = false;
              view.direct = false;
            "
          >
            全图
          </button>
          <button
            type="button"
            :aria-pressed="view.local || view.direct"
            @click="
              view.local = true;
              view.direct = false;
            "
          >
            局部
          </button>
        </div>
        <p v-if="view.local || view.direct">以「{{ focus?.label }}」为中心</p>
        <input
          type="search"
          placeholder="查找题名"
          v-model="view.query"
          aria-label="查找图谱题名"
        />
        <label class="filter-field"
          >发表年份
          <span class="range">
            <select v-model="view.from" aria-label="起始年">
              <option :value="null">不限</option>
              <option v-for="y in years" :key="y" :value="y">{{ y }}</option>
            </select>
            <span>–</span>
            <select v-model="view.to" aria-label="截止年">
              <option :value="null">不限</option>
              <option v-for="y in years" :key="y" :value="y">{{ y }}</option>
            </select>
          </span>
        </label>
        <span v-if="view.from && view.to && view.from > view.to" class="warn"
          >起始年晚于截止年</span
        >
        <label class="filter-field"
          >文献类型
          <select v-model="view.type" aria-label="图谱文献类型">
            <option value="">全部类型</option>
            <option v-for="type in types" :key="type" :value="type">{{ typeName(type) }}</option>
          </select>
        </label>
        <label class="check">
          <input
            type="checkbox"
            data-testid="graph-direct"
            v-model="view.direct"
            @change="view.direct && (view.related = false)"
          />仅看直接引用
        </label>
        <label class="check">
          <input type="checkbox" v-model="view.strong" />仅看方法与实验引用
        </label>
        <label class="check">
          <input
            type="checkbox"
            v-model="view.related"
            data-testid="graph-show-related"
            @change="view.related && (view.direct = false)"
          />显示主题相关
        </label>
        <p v-if="view.related">虚线标示主题相关，不计入引用和排名。</p>
        <details class="bucket" :open="isolates.length > 0">
          <summary>孤立研究 · {{ isolates.length }}</summary>
          <button
            type="button"
            v-for="n in isolates"
            :key="n.id"
            class="text-row"
            :class="{ current: n.id === view.focus && !view.edge }"
            @click="pickNode(n.id)"
          >
            {{ n.label }}
          </button>
        </details>
        <details class="bucket" data-testid="graph-unresolved">
          <summary>待核引文 · {{ missing.length }}</summary>
          <p v-if="!missing.length">选定文件中没有待核引文。</p>
          <div class="missing" v-for="(ref, i) in missing" :key="i">
            <span>{{ ref.reason === "AMBIGUOUS_IDENTITY" ? "匹配有歧义" : "范围内未匹配" }}</span>
            <div>{{ ref.title || ref.raw || ref.doi || ref.arxivId }}</div>
            <small v-if="fileMap.get(ref.versionId)"
              >来自 {{ fileMap.get(ref.versionId).node.label }}</small
            >
            <button
              type="button"
              v-if="lookupKey(ref)"
              class="link"
              data-testid="graph-lookup"
              @click="handoff('lookup', lookupKey(ref))"
            >
              去检索
            </button>
          </div>
        </details>
      </aside>

      <main class="plot">
        <div class="line display">
          <span data-testid="graph-visible"
            >显示 {{ network.nodes.length }} 篇 · {{ network.edges.length }} 条引用</span
          >
          <div class="segment">
            <button
              type="button"
              data-testid="graph-map"
              :aria-pressed="!view.list"
              @click="view.list = false"
            >
              网络
            </button>
            <button
              type="button"
              data-testid="graph-list"
              :aria-pressed="view.list"
              @click="view.list = true"
            >
              列表
            </button>
          </div>
        </div>
        <CitationCanvas
          v-show="!view.list"
          :data="data"
          :view="view"
          :visible="network"
          @node="pickNode"
          @edge="pickEdge"
          @viewport="saveViewport"
          @move="moveNode"
        />
        <div v-if="view.list" class="index">
          <div class="tabs">
            <button
              type="button"
              :aria-pressed="view.tab === 'papers'"
              @click="view.tab = 'papers'"
            >
              论文
            </button>
            <button
              type="button"
              :aria-pressed="view.tab === 'citations'"
              @click="view.tab = 'citations'"
            >
              实线引用
            </button>
            <button
              type="button"
              v-if="view.related"
              :aria-pressed="view.tab === 'related'"
              @click="view.tab = 'related'"
            >
              主题相关
            </button>
          </div>
          <div class="index-rows">
            <template v-if="view.tab === 'papers'">
              <button
                type="button"
                v-for="n in network.nodes"
                :key="n.id"
                class="text-row"
                :aria-pressed="view.focus === n.id && !view.edge"
                :data-node-id="n.id"
                @click="pickNode(n.id)"
              >
                <small
                  ><i :class="n.role" />{{ roles[n.role] }} · {{ n.year || "年份待核" }} ·
                  {{ n.versions.length }} 份文件</small
                >
                {{ n.label }}
              </button>
              <p v-if="!network.nodes.length">当前没有匹配论文。</p>
            </template>
            <template v-else>
              <button
                type="button"
                v-for="edge in listEdges"
                :key="edge.id"
                class="text-row"
                :data-edge-id="edge.id"
                :aria-pressed="view.edge === edge.id"
                @click="pickEdge(edge.id)"
              >
                <small>{{
                  edge.relation === "RELATED"
                    ? "主题相关 · 无方向"
                    : purposes[citationPurpose(edge)]
                }}</small>
                {{ nodeName(edge.source) }} {{ edge.relation === "RELATED" ? "⋯" : "→" }}
                {{ nodeName(edge.target) }}
              </button>
              <p v-if="!listEdges.length">当前没有匹配关系。</p>
            </template>
          </div>
        </div>
        <footer class="legend">
          <span v-for="(name, role) in roles" :key="role"><i :class="role" />{{ name }}</span>
          <span>→ 指向被引论文</span><span class="topic" v-if="view.related">┄ 主题相关</span>
        </footer>
      </main>

      <aside ref="details" class="inspector" data-testid="graph-details">
        <template v-if="activeEdge">
          <div class="line">
            <h3>{{ activeEdge.relation === "RELATED" ? "主题相关" : "引用详情" }}</h3>
            <button type="button" class="link" @click="pickNode(view.focus, view.version)">
              返回节点
            </button>
          </div>
          <button type="button" class="text-row endpoint" @click="pickNode(activeEdge.source)">
            {{ nodeName(activeEdge.source) }}
          </button>
          <span class="direction">{{
            activeEdge.relation === "RELATED" ? "┄ 相关 ┄" : "↓ 引用"
          }}</span>
          <button type="button" class="text-row endpoint" @click="pickNode(activeEdge.target)">
            {{ nodeName(activeEdge.target) }}
          </button>
          <div v-if="activeEdge.relation === 'RELATED'" class="related">
            <strong>相关原因</strong>
            <p>{{ activeEdge.reason }}</p>
            <p>未据此建立引用关系或判定研究结论。</p>
          </div>
          <template v-else>
            <p>合并 {{ activeEdge.citations?.length || 0 }} 条书目记录。引用用途需对照原文。</p>
            <section
              v-for="(citation, index) of activeEdge.citations"
              :key="index"
              class="citation"
            >
              <strong
                >{{ refNumber(citation, index) }} ·
                {{ matchName(citation.match || activeEdge.match) }}</strong
              >
              <small>施引版本 {{ fileTitle(citation.versionId) }}</small>
              <small v-if="citation.targetVersionIds?.length">
                命中版本 {{ citation.targetVersionIds.map(fileTitle).join("、") }}
              </small>
              <blockquote v-for="(ctx, j) of citation.contexts" :key="j">
                <b>{{ purposes[ctx.category] || "语境待核" }}</b>
                <span>{{ ctx.quote }}</span>
                <button
                  type="button"
                  v-if="resolveSource(data, ctx)"
                  data-testid="graph-edge-open"
                  class="link"
                  @click="openSource(ctx)"
                >
                  回到原句 · {{ citationPosition(ctx) }}
                </button>
                <small v-else>缺少可靠定位</small>
              </blockquote>
              <p v-if="!citation.contexts?.length">
                {{ purposes[citation.category] || "仅列书目" }} · 无可定位的正文引文
              </p>
              <details open>
                <summary>参考条目</summary>
                <p>{{ citation.raw || citation.quote }}</p>
                <button
                  type="button"
                  v-if="resolveSource(data, citation)"
                  class="link"
                  data-testid="graph-ref-open"
                  @click="openSource(citation)"
                >
                  查看书目 · {{ citationPosition(citation) }}
                </button>
              </details>
            </section>
          </template>
        </template>
        <template v-else-if="focus">
          <div class="line">
            <strong class="role"><i :class="focus.role" />{{ roles[focus.role] }}</strong>
            <small>{{ typeName(focus.type) }}</small>
          </div>
          <h3 class="graph-node-title">{{ focus.label }}</h3>
          <p v-if="!network.nodes.some((n) => n.id === focus.id)" class="warn">
            此节点已被筛选隐藏
          </p>
          <div class="scores">
            <span
              ><b>{{ focus.inDegree }}</b
              >入度</span
            >
            <span
              ><b>{{ Number(focus.rank || 0).toFixed(4) }}</b
              >PageRank</span
            >
            <span
              ><b>{{ Number(focus.betweenness || 0).toFixed(3) }}</b
              >中介中心性</span
            >
          </div>
          <p v-if="focus.role === 'ISOLATED'">在当前范围内未找到直接引文，独立列示。</p>
          <p v-else>
            分量 {{ focus.component }} · 第 {{ focus.position }} 位<br />
            {{
              focus.converged === false ? "PageRank 未收敛，按入度排序。" : roleNotes[focus.role]
            }}
          </p>
          <label class="filter-field"
            >原文版本 · {{ focus.versions.length }} 份
            <select v-model="view.version" aria-label="选择图谱原文版本">
              <option v-for="v in focus.versions" :key="v.versionId" :value="v.versionId">
                {{ versionTitle(v) }}
              </option>
            </select>
          </label>
          <div class="buttons">
            <button type="button" data-testid="graph-node-open" @click="readVersion">
              查看原文并选段
            </button>
            <button
              type="button"
              data-testid="graph-primary"
              @click="setPrimary(view.version)"
              :disabled="view.primary === view.version"
            >
              {{ view.primary === view.version ? "当前主论文" : "设为主论文" }}
            </button>
          </div>
          <h4>相邻关系 · {{ adjacent.length }}</h4>
          <button
            type="button"
            v-for="edge in adjacent"
            :key="edge.id"
            class="text-row"
            :data-adjacent-id="edge.id"
            @click="pickEdge(edge.id)"
          >
            <small>{{
              edge.relation === "RELATED"
                ? "主题相关"
                : (edge.source === focus.id ? "引用了" : "被引用") +
                  " · " +
                  purposes[citationPurpose(edge)]
            }}</small>
            {{ nodeName(edge.source === focus.id ? edge.target : edge.source) }}
          </button>
        </template>
      </aside>
    </div>

    <section ref="followups" class="followups" data-testid="graph-candidates">
      <div class="line">
        <h3>后续候选</h3>
        <span>已选 {{ view.selected.length }} 份</span>
      </div>
      <label class="principal">
        主论文
        <select
          :value="view.primary"
          aria-label="核验主论文"
          @change="setPrimary($event.target.value)"
        >
          <option
            v-for="{ node, version } of versions"
            :key="version.versionId"
            :value="version.versionId"
          >
            {{ node.label }} · {{ versionTitle(version) }}
          </option>
        </select>
      </label>
      <p>优先列出较晚发表、涉及方法或实验的施引论文。未直接引用也可勾选，实证须另行核验。</p>
      <div class="candidate-grid">
        <label
          v-for="row in previews"
          :key="row.version.versionId"
          class="candidate"
          :class="{ chosen: view.selected.includes(row.version.versionId) }"
        >
          <input
            type="checkbox"
            v-model="view.selected"
            :value="row.version.versionId"
            :data-candidate-id="row.version.versionId"
          />
          <span>
            <b>{{ row.node.label }}</b>
            <small>{{ versionTitle(row.version) }}</small>
            <small>{{ row.reason }}</small>
          </span>
        </label>
      </div>
      <p v-if="!candidates.length">没有其他研究。可以先从所选文献发现设想。</p>
      <div class="buttons">
        <button
          type="button"
          v-if="candidates.length > 5"
          class="link"
          @click="view.showMore = !view.showMore"
        >
          {{ view.showMore ? "只看前五项" : "查看全部 " + candidates.length + " 份" }}
        </button>
        <button type="button" class="link" v-if="view.selected.length" @click="view.selected = []">
          清空候选
        </button>
        <button type="button" @click="handoff('discover', selection.paperIds)">
          在主论文与勾选项中发现设想
        </button>
        <button type="button" class="primary" data-testid="graph-verify" @click="verify">
          送入核验
        </button>
      </div>
    </section>
  </div>
  <p v-else>未找到可构图的文件。</p>
</template>

<script setup>
import { computed, ref, reactive, watch, nextTick } from "vue";
import CitationCanvas from "./CitationCanvas.vue";
import {
  snapshotView,
  visibleNetwork,
  rankedFollowups,
  buildSelection,
  resolveSource,
  pendingVersions,
  citationPosition,
  citationPurpose,
  versionRows,
  versionTitle,
  purposes,
} from "./citationWorkspace.js";

const props = defineProps({
  data: { type: Object, required: true },
  focusId: String,
  papers: { type: Array, default: () => [] },
  pendingIds: { type: Array, default: () => [] },
  state: Object,
});
const emit = defineEmits(["open", "discover", "verify", "state", "lookup", "expand"]);

const roles = { FOUNDATION: "基石", BRIDGE: "连接节点", DERIVED: "衍生候选", ISOLATED: "孤立研究" };
const roleNotes = {
  FOUNDATION: "本分量内有入度且 PageRank 排名第一。",
  BRIDGE: "本分量内有其他研究引用此文。",
  DERIVED: "本分量内未被引用，列为衍生候选。",
};
const typeName = (t) =>
  ({
    ARTICLE: "期刊论文",
    JOURNAL: "期刊论文",
    BOOK: "专著",
    CONFERENCE: "会议论文",
    PREPRINT: "预印本",
    REVIEW: "综述",
    REPORT: "报告",
    THESIS: "学位论文",
    UNKNOWN: "类型待核",
  })[t] ||
  t ||
  "类型待核";
const matchName = (t) =>
  ({
    DOI: "DOI",
    TITLE: "完整题名",
    EXACT_TITLE: "完整题名",
    EXACT_TITLE_IN_REFERENCE: "书目完整题名",
    ARXIV: "arXiv 编号",
  })[String(t).toUpperCase()] ||
  t ||
  "待核";
function refNumber(c, i) {
  const label = String(c.label || "");
  return label ? (/^\d+$/.test(label) ? "[" + label + "]" : label) : "书目 " + (i + 1);
}
const details = ref(null),
  followups = ref(null),
  checkedAdditions = ref([]);
const view = reactive(snapshotView(props.data, props.focusId, props.state));
const versions = computed(() => versionRows(props.data));
const frozenIds = computed(() => versions.value.map(({ version }) => version.versionId));
const fileMap = computed(() => new Map(versions.value.map((row) => [row.version.versionId, row])));
const byWork = computed(() => new Map(props.data.nodes.map((n) => [n.id, n])));
const types = computed(() => [
  ...new Set(versions.value.map(({ node, version }) => version.type || node.type).filter(Boolean)),
]);
const years = computed(() =>
  [
    ...new Set(
      versions.value.map((v) => Number(v.version.year || v.node.year)).filter((y) => y > 0),
    ),
  ].sort((a, b) => a - b),
);
const network = computed(() => visibleNetwork(props.data, view));
const listEdges = computed(() =>
  view.tab === "related" ? network.value.related : network.value.edges,
);
const focus = computed(() => byWork.value.get(view.focus));
const relationships = computed(() => [...network.value.edges, ...network.value.related]);
const activeEdge = computed(() => relationships.value.find((e) => e.id === view.edge));
const adjacent = computed(() =>
  relationships.value.filter((e) => e.source === view.focus || e.target === view.focus),
);
const isolates = computed(() => network.value.nodes.filter((n) => n.role === "ISOLATED"));
const missing = computed(() => props.data.unresolvedReferences || []);
const candidates = computed(() => rankedFollowups(props.data, view.primary));
const previews = computed(() => (view.showMore ? candidates.value : candidates.value.slice(0, 5)));
const selection = computed(() => buildSelection(props.data, view.primary, view.selected));
const pending = computed(() => pendingVersions(props.data, props.pendingIds, props.papers));
const chosenAdditions = computed(() =>
  pending.value.filter((p) => checkedAdditions.value.includes(p.id)),
);
const expandedIds = computed(() => [...frozenIds.value, ...chosenAdditions.value.map((p) => p.id)]);

function save() {
  // Emit an independent plain-object snapshot, including dragged node positions.
  emit("state", {
    ...view,
    pan: view.pan && { ...view.pan },
    selected: [...view.selected],
    positions: Object.fromEntries(Object.entries(view.positions).map(([id, p]) => [id, { ...p }])),
  });
}
watch(view, save);
watch(network, () => {
  if (!view.related && view.tab === "related") view.tab = "papers";
  if (view.edge && !activeEdge.value) view.edge = "";
});
watch(
  () => props.focusId,
  (id) => {
    const row = fileMap.value.get(id);
    if (row) pickNode(row.node.id, id);
  },
);

function saveViewport(event) {
  view.pan = event.pan;
  view.zoom = event.zoom;
}
function moveNode(id, pos) {
  view.positions[id] = pos;
}
function handoff(name, payload) {
  save();
  emit(name, payload);
}
function openSource(source) {
  const anchor = resolveSource(props.data, source);
  if (anchor) handoff("open", anchor);
}
function readVersion() {
  const v = fileMap.value.get(view.version)?.version;
  if (v) handoff("open", { versionId: v.versionId, parseRev: v.parseRev });
}
function nodeName(id) {
  return byWork.value.get(id)?.label || "题名待核";
}
function fileTitle(id) {
  const row = fileMap.value.get(id);
  return row ? versionTitle(row.version) : "版本待核";
}
function lookupKey(ref) {
  return String(ref.doi || ref.arxivId || ref.title || ref.raw || "")
    .trim()
    .slice(0, 2000);
}
function reset() {
  Object.assign(view, {
    direct: false,
    related: false,
    local: false,
    strong: false,
    query: "",
    from: null,
    to: null,
    type: "",
  });
}
function scrollDetails() {
  nextTick(() => {
    if (details.value) details.value.scrollTop = 0;
  });
}
function pickNode(id, versionId) {
  const node = byWork.value.get(id);
  if (!node) return;
  view.focus = id;
  view.edge = "";
  const preferred = versionId || view.primary;
  view.version =
    fileMap.value.get(preferred)?.node.id === id ? preferred : node.versions[0].versionId;
  scrollDetails();
}
function pickEdge(id) {
  view.edge = id;
  scrollDetails();
}
function setPrimary(id) {
  const row = fileMap.value.get(id);
  if (!row || id === view.primary) return;
  view.primary = id;
  view.selected = [];
  view.showMore = false;
  pickNode(row.node.id, id);
}
function toCandidates() {
  followups.value?.scrollIntoView({ block: "nearest" });
  followups.value?.querySelector("select")?.focus({ preventScroll: true });
}
function verify() {
  if (!selection.value) return;
  const target = fileMap.value.get(view.primary).node.id;
  const citations = props.data.edges
    .filter((edge) => edge.target === target)
    .flatMap((edge) => edge.citations || [])
    .filter((c) => view.selected.includes(c.versionId))
    .flatMap((c) =>
      [...(c.contexts || []), c].map((ctx) => resolveSource(props.data, ctx)).filter(Boolean),
    );
  handoff("verify", { ...selection.value, citations });
}
</script>

<style scoped>
.citations {
  container-type: inline-size;
  width: 100%;
  min-width: 0;
  background: white;
  border: 1px solid var(--border);
  border-radius: 10px;
  overflow: hidden;
  color: #203b38;
  font-size: 13px;
  line-height: 1.55;
  overflow-wrap: anywhere;
  --accent: #116d64;
  --soft: #f0f7f5;
  --muted: #5c726f;
}
.citations * {
  min-width: 0;
}
.citations button,
.citations select,
.citations input[type="search"] {
  max-width: 100%;
  padding: 6px 11px;
  color: #2f4d49;
  font-size: 13px;
  background: #fff;
  border: 1px solid #d9e4df;
  border-radius: 6px;
}
.citations :is(select, input[type="search"]) {
  width: 100%;
  padding: 7px;
}
.citations button {
  line-height: 1.5;
  white-space: normal;
  overflow-wrap: anywhere;
}
.citations button:hover:not(:disabled) {
  background: #f2f7f5;
  border-color: #9ebfb7;
  color: #12675d;
}
.citations button:disabled {
  cursor: default;
  color: #617874;
  background: #f5f8f6;
  opacity: 0.85;
}
.citations button.primary {
  color: white;
  background: #106c62;
  border-color: #106c62;
}
.citations button.primary:hover:not(:disabled) {
  background: #0d534b;
  color: white;
}
.citations button.primary:disabled {
  background: #e4ebe8;
  color: #607570;
  border-color: transparent;
}
.citations button.link {
  border: 0;
  background: none;
  color: var(--accent);
  padding: 2px 0;
  text-align: left;
  font-weight: 600;
}
.citations button.link:hover:not(:disabled) {
  text-decoration: underline;
}
.citations :is(h2, h3, h4, p) {
  margin: 0;
  color: inherit;
}
.citations h2 {
  font-size: 19px;
  letter-spacing: 0.015em;
}
.citations h3 {
  font-size: 15px;
}
.citations h4 {
  margin-top: 16px;
  font-size: 13px;
  border-top: 1px solid var(--border);
  padding-top: 12px;
}
.citations p,
.citations small,
.display,
.legend {
  color: var(--muted);
  font-size: 12px;
}
.citations small {
  display: block;
  margin: 3px 0;
}
.citations i {
  display: inline-block;
  flex: none;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  margin-right: 5px;
}
.citations i.FOUNDATION {
  background: #0a776a;
}
.citations i.BRIDGE {
  background: #c7853e;
}
.citations i.DERIVED {
  background: #7596a7;
}
.citations i.ISOLATED {
  border: 1px dashed #7a8784;
  background: #efefeb;
}
.citations .warn {
  color: #94511e;
}
.summary,
.buttons,
.line,
.legend,
.segment,
.tabs,
.check,
.principal {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.summary,
.line {
  justify-content: space-between;
}
.summary {
  padding: 15px 18px;
  border-bottom: 1px solid var(--border);
}
.summary p {
  font-size: 13px;
  margin-top: 3px;
}
.summary b {
  color: var(--accent);
  font-variant-numeric: tabular-nums;
}
.additions {
  background: #f2f8f4;
  border-bottom: 1px solid #dbebe2;
  padding: 14px 18px;
}
.additions .check {
  margin: 7px 0;
}
.columns {
  display: grid;
  grid-template-columns: 20fr 52fr 28fr;
}
.filters,
.inspector {
  padding: 16px;
  background: #fcfdfc;
  max-height: clamp(560px, 69vh, 825px);
  overflow-y: auto;
  scrollbar-width: thin;
}
.filters {
  display: flex;
  flex-direction: column;
  gap: 12px;
  border-right: 1px solid var(--border);
}
.filters > * {
  flex: none;
}
.filter-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  color: #53655f;
  font-size: 12px;
}
.check {
  align-items: flex-start;
  flex-wrap: nowrap;
  cursor: pointer;
}
.citations input[type="checkbox"] {
  width: 14px;
  height: 14px;
  flex: none;
  accent-color: var(--accent);
  margin: 3px 0 0;
  cursor: pointer;
}
.range {
  display: grid;
  grid-template-columns: 1fr auto 1fr;
  gap: 3px;
  align-items: center;
}
.citations .range select {
  padding: 6px 1px;
  font-size: 12px;
}
.citations summary {
  cursor: pointer;
  font-weight: 600;
  padding: 4px 0;
}
.bucket {
  padding-top: 9px;
  border-top: 1px solid #e1e8e5;
}
.missing {
  display: grid;
  gap: 3px;
  margin: 8px 0;
  padding: 7px;
  background: white;
  border-left: 2px solid #c9d9d3;
}
.missing span {
  color: #9a612e;
  font-size: 12px;
}
.plot {
  display: flex;
  flex-direction: column;
  background: #fbfcf9;
  overflow: hidden;
}
.display {
  padding: 12px 13px;
  background: white;
  border-bottom: 1px solid #e8efea;
}
.segment {
  gap: 2px;
  border-radius: 8px;
  background: #edf2ef;
  padding: 3px;
  flex-wrap: nowrap;
}
.segment button {
  flex: 1;
  min-width: 44px;
  border: 0;
  padding: 4px 9px;
  font-size: 12px;
  background: none;
  white-space: nowrap;
}
.segment button[aria-pressed="true"] {
  background: white;
  color: var(--accent);
  box-shadow: 0 1px 3px #204f4520;
  font-weight: 600;
}
.legend {
  padding: 10px 13px 12px;
  gap: 6px 13px;
  background: white;
  border-top: 1px solid #e8efea;
  margin-top: auto;
}
.legend .topic,
.related strong {
  color: #805ba0;
}
.citations .index {
  height: clamp(430px, 54vh, 680px);
  display: flex;
  flex-direction: column;
  background: white;
}
.tabs {
  padding: 10px;
}
.tabs button {
  border: 0;
  color: #536e67;
}
.tabs button[aria-pressed="true"] {
  color: #116d64;
  background: #e6f1ed;
  font-weight: 600;
}
.index-rows {
  overflow-y: auto;
  padding: 0 10px 12px;
}
.citations button.text-row {
  display: block;
  text-align: left;
  width: 100%;
  padding: 9px 7px;
  border: 1px solid transparent;
  border-bottom-color: #edf1ef;
  border-radius: 0;
  background: none;
}
.citations .text-row small {
  margin: 0 0 3px;
}
.citations button.text-row:is([aria-pressed="true"], .current) {
  background: #eaf4f0;
  color: #125c55;
  border-radius: 6px;
}
.inspector {
  border-left: 1px solid var(--border);
  background: #fff;
}
.inspector .line {
  margin-bottom: 9px;
}
.inspector .role {
  display: inline-flex;
  align-items: center;
}
.inspector p {
  margin: 9px 0;
}
.inspector .graph-node-title {
  font-size: 16px;
  line-height: 1.5;
}
.inspector .scores {
  display: grid;
  grid-template-columns: 1fr 1.45fr 1.45fr;
  gap: 2px;
  margin: 10px 0;
  padding: 8px 6px;
  background: #f5f8f5;
  color: #50655e;
  border-radius: 7px;
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}
.scores b {
  display: block;
  font-size: 14px;
  color: #254b43;
  font-weight: 600;
}
.inspector .buttons {
  margin-top: 10px;
  gap: 6px;
}
.inspector button:not(.text-row) {
  padding: 5px 7px;
  font-size: 12px;
}
.inspector button.endpoint {
  padding: 8px 10px;
  background: #f2f7f4;
  border-radius: 6px;
  color: #0e6158;
  font-weight: 600;
}
.inspector .direction {
  display: block;
  margin: 4px 8px;
  font-size: 12px;
  color: var(--muted);
}
.citation,
.related {
  margin-top: 14px;
}
.citation + .citation {
  border-top: 1px solid var(--border);
  padding-top: 14px;
}
.citation blockquote {
  margin: 10px 0;
  padding: 9px 10px;
  background: #f4f8f6;
  border-left: 2px solid #3c8a7b;
}
.citation blockquote b {
  display: block;
  margin-bottom: 4px;
  font-size: 12px;
  color: #316356;
}
.citation blockquote span {
  display: block;
  white-space: pre-wrap;
}
.citation blockquote button.link {
  padding: 4px 0;
}
.followups {
  padding: 17px 18px;
  border-top: 1px solid var(--border);
}
.principal {
  margin: 10px 0;
}
.citations .principal select {
  flex: 1;
  max-width: 620px;
}
.candidate-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(240px, 100%), 1fr));
  gap: 8px;
  margin: 12px 0;
}
.candidate {
  padding: 11px;
  border: 1px solid var(--border);
  border-radius: 7px;
  display: flex;
  align-items: flex-start;
  gap: 9px;
  cursor: pointer;
}
.candidate:hover {
  border-color: #86b3a7;
}
.candidate.chosen {
  background: var(--soft);
  border-color: #74a99d;
}
.candidate small {
  font-size: 12px;
  color: #58706a;
}
.followups .buttons {
  justify-content: flex-end;
  gap: 10px 16px;
  margin-top: 10px;
}
@container (max-width:965px) {
  .filters,
  .inspector {
    padding: 11px;
  }
  .columns {
    grid-template-columns: 21fr 49fr 30fr;
  }
  .segment button {
    padding: 4px 6px;
  }
}
@container (max-width:800px) {
  .columns {
    grid-template-columns: 1fr minmax(215px, 35%);
  }
  .filters {
    grid-column: 1/-1;
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    align-items: center;
    border-right: 0;
    border-bottom: 1px solid var(--border);
    max-height: none;
  }
  .bucket {
    align-self: start;
  }
}
@container (max-width:600px) {
  .columns {
    display: block;
  }
  .filters {
    grid-template-columns: 1fr 1fr;
    gap: 10px;
  }
  .filters > input {
    grid-column: 1/-1;
  }
  .inspector {
    border: 0;
    border-top: 1px solid var(--border);
    max-height: none;
    padding: 14px;
  }
  .followups,
  .summary {
    padding: 14px;
  }
  .candidate-grid {
    grid-template-columns: 1fr;
  }
  .display {
    padding: 9px;
  }
}
@container (max-width:320px) {
  .filters {
    grid-template-columns: 1fr;
  }
}
</style>
