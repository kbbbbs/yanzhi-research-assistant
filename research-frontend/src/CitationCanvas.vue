<template>
  <div class="network-stage">
    <div
      ref="canvas"
      class="citation-graph"
      data-testid="graph-chart"
      role="img"
      aria-label="实线箭头指向被引用的论文。可切换到列表逐项打开详情。"
      :data-ready="ready"
      :data-focus="view.focus"
      :data-edge="view.edge"
    />
    <div class="network-tools" aria-label="视图操作">
      <button type="button" title="放大" aria-label="放大引用图" @click="zoom(1.3)">＋</button>
      <button type="button" title="缩小" aria-label="缩小引用图" @click="zoom(1 / 1.3)">−</button>
      <button type="button" @click="centerFocus">回到中心</button>
      <button type="button" @click="fit">适应画布</button>
    </div>
    <span
      v-if="hover"
      role="tooltip"
      class="graph-tooltip"
      :style="{ left: hover.x + 'px', top: hover.y + 'px' }"
      >{{ hover.text }}</span
    >
    <div class="empty" v-if="!visible.nodes.length">当前筛选没有匹配的论文</div>
  </div>
</template>

<script setup>
import { ref, onMounted, onBeforeUnmount, watch } from "vue";
import cytoscape from "cytoscape";
import { graphPositions } from "./citationWorkspace.js";

const props = defineProps({ data: Object, visible: Object, view: Object });
const emit = defineEmits(["node", "edge", "viewport", "move"]);
const canvas = ref(null),
  ready = ref(false),
  hover = ref(null);
let cy,
  resize,
  frame,
  initialized = false,
  dirty = false,
  autoFit = true,
  lastRatio = 0;

function shorten(text) {
  const chars = Array.from(String(text).replace(/\s+/g, " ").trim());
  if (chars.length <= 10) return chars.join("");
  return chars.slice(0, 5).join("") + "…" + chars.slice(-3).join("");
}

const styles = [
  {
    selector: "node",
    style: {
      width: 24,
      height: 24,
      label: "data(short)",
      "font-size": 11,
      "font-family": "Arial,sans-serif",
      color: "#263e3c",
      "text-valign": "bottom",
      "text-margin-y": 7,
      "text-background-color": "#fcfdfa",
      "text-background-opacity": 0.96,
      "text-background-padding": 2,
      "background-color": "#7596a7",
      "border-width": 2,
      "border-color": "#ffffff",
    },
  },
  {
    selector: ".FOUNDATION",
    style: { width: 38, height: 38, "background-color": "#0a776a", "font-weight": "bold" },
  },
  {
    selector: ".BRIDGE",
    style: { width: 31, height: 31, "background-color": "#c7853e", "font-weight": "bold" },
  },
  {
    selector: ".ISOLATED",
    style: { "background-color": "#efefeb", "border-color": "#939b99", "border-style": "dashed" },
  },
  {
    selector: "edge",
    style: {
      width: 1.6,
      "line-color": "#95b6af",
      "target-arrow-color": "#658f87",
      "target-arrow-shape": "triangle",
      "arrow-scale": 0.9,
      "curve-style": "bezier",
    },
  },
  {
    selector: ".topic",
    style: {
      "line-style": "dashed",
      "line-dash-pattern": [6, 4],
      "line-color": "#9277b1",
      "target-arrow-shape": "none",
    },
  },
  { selector: ".muted", style: { opacity: 0.5 } },
  {
    selector: "edge.active",
    style: { width: 2.4, "line-color": "#25877b", "target-arrow-color": "#25877b" },
  },
  {
    selector: "edge.chosen",
    style: { width: 3.6, "line-color": "#c36b29", "target-arrow-color": "#c36b29", "z-index": 10 },
  },
  { selector: "edge.topic.active, edge.topic.chosen", style: { "line-color": "#8561b1" } },
  {
    selector: "node.chosen",
    style: {
      "border-width": 3,
      "border-color": "#163f3b",
      "underlay-color": "#c5ebe0",
      "underlay-padding": 6,
      "underlay-opacity": 0.9,
      "font-weight": "bold",
    },
  },
  { selector: ".hidden", style: { display: "none" } },
];

function focus() {
  if (!cy) return;
  const node = cy.getElementById(props.view.focus);
  const edge = props.view.edge && cy.getElementById(props.view.edge);
  cy.batch(() => {
    const all = cy.elements();
    all.removeClass("active muted chosen");
    if (edge && edge.length && !edge.hasClass("hidden")) {
      edge.addClass("chosen");
      edge.connectedNodes().addClass("chosen");
      all.difference(edge.connectedNodes().union(edge)).addClass("muted");
    } else if (node.length && !node.hasClass("hidden")) {
      node.addClass("chosen");
      node.connectedEdges().addClass("active");
      all.difference(node.closedNeighborhood()).addClass("muted");
    }
  });
}
function updateVisible() {
  if (!cy) return;
  const { nodes, edges, related } = props.visible;
  const ids = new Set([...nodes, ...edges, ...related].map((item) => item.id));
  cy.batch(() => cy.elements().forEach((item) => item.toggleClass("hidden", !ids.has(item.id()))));
  focus();
  hover.value = null;
}
function fit() {
  autoFit = true;
  if (!cy || !props.visible.nodes.length) return;
  const visible = cy.elements().not(".hidden");
  cy.fit(visible, 40);
  if (cy.zoom() > 1.25) cy.zoom(1.25).center(visible);
}
function centerFocus() {
  autoFit = false;
  if (!cy) return;
  const target = cy.getElementById(props.view.edge || props.view.focus);
  if (!target.length || target.hasClass("hidden")) fit();
  else cy.center(target);
}
function zoom(factor) {
  autoFit = false;
  if (!cy) return;
  cy.zoom({
    level: Math.min(cy.maxZoom(), Math.max(cy.minZoom(), cy.zoom() * factor)),
    renderedPosition: { x: cy.width() / 2, y: cy.height() / 2 },
  });
}

function viewport() {
  if (!cy) return;
  emit("viewport", { zoom: cy.zoom(), pan: { ...cy.pan() } });
}

function create() {
  const { data, view } = props;
  lastRatio = canvas.value.clientWidth / canvas.value.clientHeight;
  const positions = graphPositions(data, lastRatio);
  const edges = (items, classes) =>
    items.map(({ id, source, target }) => ({ data: { id, source, target }, classes }));
  cy = cytoscape({
    container: canvas.value,
    elements: [
      ...data.nodes.map((n) => ({
        data: { id: n.id, title: n.label, short: shorten(n.label) },
        position: { ...(view.positions[n.id] || positions[n.id]) },
        classes: n.role,
      })),
      ...edges(data.edges, "reference"),
      ...edges(data.related || [], "topic"),
    ],
    layout: { name: "preset", fit: false },
    style: styles,
    minZoom: 0.08,
    maxZoom: 3.5,
    autounselectify: true,
    boxSelectionEnabled: false,
  });
  cy.on("tap", "node", (e) => emit("node", e.target.id()));
  cy.on("tap", "edge", (e) => emit("edge", e.target.id()));
  cy.on("mouseover", "node", (e) => {
    const p = e.target.renderedPosition();
    hover.value = {
      text: e.target.data("title"),
      x: Math.max(8, Math.min(p.x + 17, cy.width() - 308)),
      y: Math.max(8, p.y - 75),
    };
  });
  cy.on("mouseout", () => {
    hover.value = null;
  });
  cy.on("viewport", () => {
    hover.value = null;
    if (!initialized) return;
    dirty = true;
    if (frame) return;
    frame = requestAnimationFrame(() => {
      frame = null;
      if (dirty) viewport();
      dirty = false;
    });
  });
  cy.on("dragfree", "node", (e) => emit("move", e.target.id(), { ...e.target.position() }));
  updateVisible();
  cy.on("dragpan scrollzoom pinchzoom", () => {
    autoFit = false;
  });
  if (view.pan && view.zoom) {
    autoFit = false;
    cy.viewport({ zoom: view.zoom, pan: { ...view.pan } });
  } else fit();
  initialized = true;
  viewport();
  ready.value = true;
}

function size() {
  if (!canvas.value?.clientWidth || !canvas.value.clientHeight) return;
  if (!cy) create();
  else {
    cy.resize();
    const ratio = canvas.value.clientWidth / canvas.value.clientHeight;
    if (autoFit && ratio !== lastRatio && !Object.keys(props.view.positions).length) {
      const next = graphPositions(props.data, ratio);
      cy.nodes().positions((n) => next[n.id()]);
      lastRatio = ratio;
    }
    if (autoFit) fit();
  }
}
watch(() => props.visible, updateVisible);
watch(() => [props.view.edge, props.view.focus], focus);
onMounted(() => {
  size();
  resize = new ResizeObserver(size);
  resize.observe(canvas.value);
});
onBeforeUnmount(() => {
  resize?.disconnect();
  if (frame) cancelAnimationFrame(frame);
  if (dirty) viewport();
  cy?.destroy();
  cy = null;
});
</script>

<style scoped>
.network-stage {
  position: relative;
  min-width: 0;
  overflow: hidden;
  isolation: isolate;
}
.citation-graph {
  height: clamp(430px, 54vh, 680px);
  border-radius: 0;
  border: 0;
  background-color: #fbfcf9;
  background-image: radial-gradient(#dbe6de 0.85px, transparent 0.85px);
  background-size: 17px 17px;
}
.network-tools {
  position: absolute;
  top: 8px;
  right: 8px;
  display: flex;
  align-items: center;
  border: 1px solid #dfe7e2;
  border-radius: 7px;
  box-shadow: 0 2px 6px #293d3710;
  background: white;
  overflow: hidden;
  z-index: 2;
}
.network-tools button {
  font-size: 12px;
  font-weight: 500;
  color: #39514d;
  line-height: 1;
  padding: 7px 8px;
  min-height: 30px;
  background: none;
  border: 0;
  outline-offset: -3px;
}
.network-tools button + button {
  border-left: 1px solid #edf1ee;
}
.network-tools button:nth-child(-n + 2) {
  font-size: 17px;
  font-weight: 600;
}
.network-tools button:hover {
  background: #f0f7f5;
  color: #076d61;
}
.empty {
  position: absolute;
  inset: 45% 0 auto;
  text-align: center;
  color: #617773;
  font-size: 13px;
  pointer-events: none;
}
.graph-tooltip {
  overflow-wrap: anywhere;
  white-space: normal;
  max-height: 60%;
  overflow: hidden;
}
</style>
