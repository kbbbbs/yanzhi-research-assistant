<template>
  <div class="artifact-view">
    <div class="section-heading">
      <div>
        <span class="eyebrow">{{ typeLabel }}</span>
        <h2>{{ artifact.title || "科研成果" }}</h2>
      </div>
      <div class="inline-actions">
        <el-button
          v-if="artifact.content && !artifact.incomplete"
          size="small"
          @click="
            downloadText(markdownContent, `${artifact.title || '科研成果'}.md`)
          "
          >导出 Markdown</el-button
        ><el-button v-if="editable" size="small" @click="editing = !editing">{{
          editing ? "查看预览" : "编辑草稿"
        }}</el-button>
      </div>
    </div>
    <aside v-if="chartReview" class="chart-review" role="note">
      <strong>图注待核</strong>
      <p>{{ chartReview }}</p>
      <template v-if="reviewSource">
        <p>{{ reviewSource.model }} · 第 {{reviewSource.page}} 页表 {{reviewSource.tableNumber}}
          · {{reviewSource.dataset}} {{reviewSource.split}} · {{reviewSource.filters}}</p>
        <p>{{reviewSource.xColumn}} → {{reviewSource.yColumn}}（{{reviewSource.unit}}）</p>
        <details v-if="artifact.data.plotPoints?.length">
          <summary>核对转录值（按上传顺序）</summary>
          <ol><li v-for="(pair,i) in artifact.data.plotPoints" :key="i">{{pair[0]}} → {{pair[1] || "缺失"}}</li></ol>
        </details>
        <el-button link type="primary" @click="$emit('source',{paperId:reviewSource.versionId,
          page:reviewSource.page,parseRevision:reviewSource.parseRevision})">打开原表复核</el-button>
        <span>请按原表修正 CSV 或配置后重新生成。</span>
      </template>
    </aside>
    <template v-if="graphData">
      <div class="graph-toolbar">
        <span
          >{{ graphData.nodes?.length || 0 }} 篇论文 ·
          {{ graphData.edges?.length || 0 }} 条引用</span
        >
        <div class="inline-actions">
          <el-button
            size="small"
            aria-label="放大引用图"
            @click="zoomGraph(1.25)"
            >放大</el-button
          >
          <el-button
            size="small"
            aria-label="缩小引用图"
            @click="zoomGraph(0.8)"
            >缩小</el-button
          >
          <el-button size="small" @click="fitGraph">适应画布</el-button>
          <el-button
            v-if="selectedNode"
            size="small"
            @click="clearGraphSelection"
            >显示全部关系</el-button
          >
        </div>
      </div>
      <div class="graph-stage">
        <div
          ref="graphElement"
          class="citation-graph"
          aria-label="论文引用网络"
        />
        <div
          v-if="hoveredNode"
          role="tooltip"
          class="graph-tooltip"
          :style="{ left: `${hoveredNode.x}px`, top: `${hoveredNode.y}px` }"
        >
          {{ hoveredNode.title }}
        </div>
      </div>
      <div class="graph-details">
        <div v-if="selectedNode">
          <strong class="graph-node-title">{{ selectedNode.fullTitle }}</strong>
          <el-button
            size="small"
            type="primary"
            link
            @click="
              $emit('source', {
                paperId: selectedNode.paperId || selectedNode.id,
                fromGraph: true,
              })
            "
          >
            查看原文并选段
          </el-button>
          <span class="muted"
            >PageRank {{ Number(selectedNode.rank || 0).toFixed(4) }}</span
          >
        </div>
        <span v-else class="muted"
          >悬停查看完整题名，点击节点聚焦相邻引用。可拖动画布和缩放。</span
        >
      </div>
    </template>
    <div v-if="figureUrl" class="figure-preview">
      <img :src="figureUrl" alt="根据上传CSV生成的科研图表" @load="imageLoaded=true" @error="imageLoaded=false" />
    </div>
    <div v-if="tableData.length" class="table-scroll">
      <table class="data-table">
        <thead>
          <tr>
            <th v-for="key in tableColumns" :key="key">{{ key }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(row, index) in tableData.slice(0, 100)" :key="index">
            <td v-for="key in tableColumns" :key="key">{{ row[key] }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <div v-if="mermaidSource" class="architecture-preview">
      <div v-if="mermaidError" class="error-message">{{ mermaidError }}</div>
      <div v-else v-html="mermaidSvg" />
      <details>
        <summary>查看架构图源码</summary>
        <pre>{{ mermaidSource }}</pre>
      </details>
      <el-button
        size="small"
        @click="downloadText(mermaidSource, 'architecture.mmd')"
        >下载 Mermaid</el-button
      >
    </div>
    <div v-if="editing" class="draft-editor">
      <textarea v-model="draft" aria-label="编辑科研草稿" @input="queueSave" />
      <div class="draft-status">
        <span>{{ saveStatus }}</span><el-button
          size="small"
          :disabled="saving"
          @click="saveDraft"
          >保存</el-button
        >
      </div>
    </div>
    <div
      v-else-if="artifact.content"
      class="markdown-content"
      v-html="renderedContent"
    />
    <ChartInsert v-if="!artifact.readOnly && verifiedChart(artifact)" :key="artifact.id" :chart="artifact" :project-id="projectId"
      :loaded="!!figureUrl && imageLoaded" :papers="papers" @source="$emit('source',$event)" @draft="$emit('draft',$event)" />
    <div v-if="scriptSource" class="script-output">
      <details>
        <summary>绘图脚本与参数</summary>
        <pre>{{ scriptSource }}</pre>
      </details>
      <el-button size="small" @click="downloadText(scriptSource, 'figure.py')"
        >下载绘图脚本</el-button
      >
    </div>
    <div v-if="downloads.length && !artifact.incomplete" class="download-row">
      <el-button
        v-for="item in downloads"
        :key="item.ref"
        size="small"
        @click="download(`/projects/${projectId}/files/${item.ref}`, item.name)"
        >{{ item.label }}</el-button
      >
    </div>
    <div v-if="evidence.length" class="artifact-evidence">
      <p class="small-label">使用的来源</p>
      <button
        v-for="(source, index) in evidence"
        :key="index"
        @click="$emit('source', source)"
      >
        [{{ index + 1 }}]
        {{ source.title || source.paperTitle || source.paperId }} · 第
        {{ source.page || source.pageNo || "?" }} 页
      </button>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import DOMPurify from "dompurify";
import cytoscape from "cytoscape";
import { authorizedBlob, download, downloadText, request } from "./api.js";
import { conflictMessage, localKey, restoreDraft } from "./state.js";
import { renderMarkdown } from "./markdown.js";
import {
  citationElements,
  citationLayout,
  citationStyles,
} from "./citationGraph.js";

import ChartInsert from "./ChartInsert.vue";
import { verifiedChart } from "./chartFlow.js";
const props = defineProps({
  papers: Array,
  artifact: { type: Object, required: true },
  projectId: String,
  userId: [String, Number],
});
const emit = defineEmits(["saved", "source", "draft"]);
const editing = ref(false),
  draft = ref(""),
  saveStatus = ref(""),
  saving = ref(false),
  graphElement = ref(null),
  selectedNode = ref(null),
  hoveredNode = ref(null),
  imageLoaded = ref(false),
  figureUrl = ref(""),
  mermaidSvg = ref(""),
  mermaidError = ref("");
let graph = null,
  saveTimer = null,
  revision = null,
  loadSequence = 0;
const typeLabel = computed(
  () =>
    ({
      GRAPH: "引用网络",
      REVIEW: "文献综述",
      FUTURE_WORK: "前沿探索",
      WRITING: "论文草稿",
      CHART: "科研绘图",
      ARCHITECTURE: "架构图",
      TRANSLATION: "译文",
    })[String(props.artifact.type).toUpperCase()] ||
    props.artifact.type ||
    "成果",
);
const graphData = computed(() =>
  props.artifact.data?.nodes
    ? props.artifact.data
    : props.artifact.data?.graph || null,
);
const tableData = computed(
  () => props.artifact.data?.rows || props.artifact.data?.table?.rows || [],
);
const tableColumns = computed(() =>
  tableData.value.length ? Object.keys(tableData.value[0]) : [],
);
const evidence = computed(
  () => props.artifact.evidence || props.artifact.data?.evidence || [],
);
const editable = computed(
  () => !props.artifact.readOnly && !["GRAPH", "CHART"].includes(String(props.artifact.type).toUpperCase()),
);
const renderedContent = computed(() => renderMarkdown(props.artifact.content));
const reviewSource=computed(()=>props.artifact.data?.source?.versionId?props.artifact.data.source:null);
const chartReview = computed(() => {
  const { type, data, verificationStatus, verificationNote } = props.artifact;
  if (String(type).toUpperCase() !== "CHART" || verifiedChart(props.artifact)) return "";
  const status = verificationStatus ?? data?.verificationStatus;
  const note = verificationNote ?? data?.verificationNote;
  if (status === "REVIEW_REQUIRED" && typeof note === "string" && note.trim())
    return note.trim();
  // 历史图表可能未记录来源核验状态，不能默认视为已核验。
  return "图表仅根据上传的 CSV 生成。重绘论文图表时，请人工核实论文版本、表号、行列、配置和单位。核实前请勿作为已核验的结论。";
});
const markdownContent = computed(() => {
  const content = props.artifact.content;
  if (!chartReview.value) return content;
  const note = chartReview.value.replace(/\r?\n/g, "\n> ");
  return "> 图注待核 · " + note + "\n\n" + content;
});
const mermaidSource = computed(
  () =>
    props.artifact.data?.mermaid ||
    (props.artifact.data?.script?.startsWith?.("graph ") &&
      props.artifact.data.script) ||
    (String(props.artifact.type).toUpperCase() === "ARCHITECTURE"
      ? props.artifact.content
          ?.replace(/^```mermaid\s*/, "")
          .replace(/```\s*$/, "")
      : ""),
);
const scriptSource = computed(
  () =>
    props.artifact.data?.python ||
    props.artifact.data?.script ||
    props.artifact.script ||
    "",
);
const downloads = computed(() => {
  const data = props.artifact.data || {},
    output = [];
  for (const [key, label, name] of [
    ["figureFileRef", "下载图表", "figure.png"],
    ["svgFileRef", "下载 SVG", "figure.svg"],
    ["pdfFileRef", "下载 PDF", "figure.pdf"],
    ["scriptFileRef", "下载脚本", "figure.py"],
    ["csvFileRef", "下载原数据", "data.csv"],
  ]) {
    const value = data[key] || props.artifact[key];
    if (value) output.push({ ref: value, label, name });
  }
  if (data.files && !Array.isArray(data.files))
    for (const [name, ref] of Object.entries(data.files))
      if (typeof ref === "string")
        output.push({ ref, label: `下载 ${name}`, name });
  if (Array.isArray(props.artifact.files))
    for (const file of props.artifact.files)
      if (!output.some((item) => item.ref === file.fileRef))
        output.push({
          ref: file.fileRef,
          label: `下载 ${file.name}`,
          name: file.name,
        });
  return output;
});
function draftKey() {
  return localKey(props.userId, props.projectId, props.artifact.id);
}
let pending = false;
let inFlight = null;
let disposed = false;

function cacheDraft() {
  try {
    localStorage.setItem(
      draftKey(),
      JSON.stringify({ content: draft.value, revision }),
    );
    return true;
  } catch {
    saveStatus.value = "无法在本机缓存，请保存或导出副本。";
    return false;
  }
}

function queueSave() {
  pending = true;
  if (cacheDraft()) saveStatus.value = "本地已保存，正在同步…";
  clearTimeout(saveTimer);
  saveTimer = setTimeout(saveDraft, 900);
}

async function persist() {
  saving.value = true;
  try {
    // If editing continues while a save is pending, commit the newer text
    // against the returned revision, never against the previous one.
    while (pending && !disposed) {
      const content = draft.value;
      const saved = await request(
        `/projects/${props.projectId}/artifacts/${props.artifact.id}`,
        { method: "PUT", body: { revision, content } },
      );
      if (disposed) return false;
      revision = saved.revision;
      pending = draft.value !== content;
      if (pending) cacheDraft();
      else {
        saveStatus.value = "已保存";
        try {
          const cached = JSON.parse(localStorage.getItem(draftKey()));
          if (cached?.content === content) localStorage.removeItem(draftKey());
        } catch {
          /* 本机存储不可用，服务端仍已保存。 */
        }
      }
      emit("saved", saved);
    }
    return !pending;
  } catch (failure) {
    if (!disposed) saveStatus.value = conflictMessage(failure.status);
    return false;
  } finally {
    saving.value = false;
  }
}

function saveDraft() {
  clearTimeout(saveTimer);
  if (!pending) return Promise.resolve(true);
  if (!inFlight)
    inFlight = persist().finally(() => {
      inFlight = null;
    });
  return inFlight;
}

function downloadDraft() {
  downloadText(
    draft.value,
    "科研草稿-本地副本.md",
    "text/markdown;charset=utf-8",
  );
}
defineExpose({ saveDraft, downloadDraft });
function fitGraph() {
  graph?.fit(undefined, 40);
  if (graph?.zoom() > 1.2) graph.zoom(1.2).center();
}
function zoomGraph(factor) {
  if (!graph) return;
  graph.zoom({
    level: Math.min(
      graph.maxZoom(),
      Math.max(graph.minZoom(), graph.zoom() * factor),
    ),
    renderedPosition: { x: graph.width() / 2, y: graph.height() / 2 },
  });
}
function clearGraphSelection() {
  selectedNode.value = null;
  graph?.elements().removeClass("graph-muted graph-connected").unselect();
}
async function renderGraph() {
  await nextTick();
  graph?.destroy();
  graph = null;
  selectedNode.value = null;
  hoveredNode.value = null;
  if (!graphData.value || !graphElement.value) return;
  graph = cytoscape({
    container: graphElement.value,
    elements: citationElements(graphData.value),
    style: citationStyles(),
    layout: citationLayout(
      graphData.value.nodes?.length || 0,
      graphElement.value.clientWidth,
      graphElement.value.clientHeight,
    ),
    minZoom: 0.25,
    maxZoom: 3,
  });
  fitGraph();
  graph.on("tap", "node", (event) => {
    selectedNode.value = event.target.data();
    const neighborhood = event.target.closedNeighborhood();
    graph.elements().removeClass("graph-muted graph-connected");
    graph.elements().difference(neighborhood).addClass("graph-muted");
    neighborhood.edges().addClass("graph-connected");
  });
  graph.on("tap", (event) => {
    if (event.target === graph) clearGraphSelection();
  });
  graph.on("mouseover", "node", (event) => {
    const position = event.target.renderedPosition();
    hoveredNode.value = {
      title: event.target.data("fullTitle"),
      x: Math.max(8, Math.min(position.x + 16, graph.width() - 320)),
      y: Math.max(8, position.y - 70),
    };
  });
  graph.on("mouseout", "node", () => {
    hoveredNode.value = null;
  });
  graph.on("pan zoom", () => {
    hoveredNode.value = null;
  });
  graph.on("tap", "edge", (event) => {
    const source = event.target.data("evidence");
    if (source) emit("source", Array.isArray(source) ? source[0] : source);
  });
}
async function renderFigure() {
  const sequence = ++loadSequence;
  if (figureUrl.value) URL.revokeObjectURL(figureUrl.value);
  figureUrl.value = "";
  imageLoaded.value=false;
  const data = props.artifact.data || {},
    ref =
      data.figureFileRef ||
      data.pngFileRef ||
      props.artifact.figureFileRef ||
      props.artifact.imageFileRef ||
      data.files?.["figure.png"];
  if (!ref) return;
  try {
    const blob = await authorizedBlob(
      `/projects/${props.projectId}/files/${ref}`,
    );
    if (sequence === loadSequence) figureUrl.value = URL.createObjectURL(blob);
  } catch (failure) {
    saveStatus.value = failure.message;
  }
}
async function renderMermaid() {
  mermaidSvg.value = "";
  mermaidError.value = "";
  if (!mermaidSource.value) return;
  try {
    const { default: mermaid } = await import("mermaid");
    mermaid.initialize({
      startOnLoad: false,
      securityLevel: "strict",
      // Keep node text in SVG, since the SVG-only sanitizer removes foreignObject.
      htmlLabels: false,
      flowchart: { htmlLabels: false },
      theme: "neutral",
    });
    const { svg } = await mermaid.render(
      `diagram-${Date.now()}`,
      mermaidSource.value,
    );
    mermaidSvg.value = DOMPurify.sanitize(svg, {
      USE_PROFILES: { svg: true, svgFilters: true },
    });
  } catch {
    mermaidError.value = "架构图脚本未通过渲染，请查看源码并修正。";
  }
}
watch(
  () => props.artifact.id,
  () => {
    clearTimeout(saveTimer);
    editing.value = false;
    pending = false;
    revision = props.artifact.revision;
    draft.value = props.artifact.content || "";
    saveStatus.value = "";
    try {
      const local = JSON.parse(localStorage.getItem(draftKey()));
      const recovered = restoreDraft(local, props.artifact);
      if (editable.value && recovered.recovered) {
        draft.value = recovered.content;
        revision = recovered.revision;
        pending = true;
        editing.value = true;
        saveStatus.value = "已恢复本地编辑，请核对后保存。";
      }
    } catch {}
    renderGraph();
    renderFigure();
    renderMermaid();
  },
  { immediate: true },
);
onBeforeUnmount(() => {
  disposed = true;
  ++loadSequence;
  clearTimeout(saveTimer);
  graph?.destroy();
  if (figureUrl.value) URL.revokeObjectURL(figureUrl.value);
});
</script>

<style scoped>
.chart-review {
  margin-block: 12px;
  padding: 10px 14px;
  border-inline-start: 3px solid var(--el-color-warning);
  background: var(--el-color-warning-light-9);
  color: var(--el-text-color-primary);
  overflow-wrap: anywhere;
}
.chart-review p {
  margin: 4px 0 0;
  line-height: 1.6;
}
</style>
