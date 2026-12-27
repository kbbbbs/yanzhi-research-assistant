<template>
  <figure v-if="series" class="small-series" data-testid="chart-series-preview">
    <figcaption>
      <b>{{ spec.y[0] }} {{ spec.yUnit ? " · " + spec.yUnit : "" }}</b
      ><span>数据预览 · 未核验</span>
    </figcaption>
    <svg
      viewBox="0 0 502 244"
      role="img"
      :aria-label="spec.y[0] + ' 随 ' + spec.x + ' 的变化'"
    >
      <g v-for="tick in series.ticks" :key="tick.y">
        <path :d="'M65 ' + tick.y + ' H472'" stroke="#d4e1dc" />
        <text x="55" :y="tick.y + 4" text-anchor="end">{{ tick.label }}</text>
      </g>
      <path
        v-if="series.bar"
        :d="'M65 ' + series.zero + ' H472'"
        stroke="#82978e"
      />
      <g v-for="(p, i) in series.points" :key="i">
        <title>{{ p.label }} · {{ p.value.trim() || "缺失" }}</title>
        <template v-if="p.y !== null">
          <rect
            v-if="series.bar"
            :x="p.x - series.width / 2"
            :y="Math.min(series.zero, p.y)"
            :height="Math.abs(p.y - series.zero)"
            :width="series.width"
            rx="2"
            fill="#23745f"
          />
          <template v-else>
            <line
              v-if="i && series.points[i - 1].y !== null"
              :x1="series.points[i - 1].x"
              :y1="series.points[i - 1].y"
              :x2="p.x"
              :y2="p.y"
              stroke="#146451"
              stroke-width="2.5"
            />
            <circle
              :cx="p.x"
              :cy="p.y"
              r="4.5"
              stroke="white"
              stroke-width="1.4"
              fill="#146451"
            />
          </template>
        </template>
        <text
          v-if="labelAt(i)"
          :transform="'translate(' + p.x + ' 201) rotate(-50)'"
          text-anchor="end"
        >
          {{ p.label.slice(0, 6) }}
        </text>
      </g>
    </svg>
    <small>{{ spec.x }} {{ spec.xUnit ? " · " + spec.xUnit : "" }}</small>
  </figure>
</template>
<script setup>
import { computed } from "vue";
import { previewSeries } from "./chartFlow.js";
const props = defineProps({ data: Object, spec: Object });
const series = computed(() => previewSeries(props.data, props.spec));
function labelAt(i) {
  const points = series.value.points;
  if (i % Math.ceil(points.length / 10)) return false;
  return !points
    .slice(0, i)
    .some(
      (p, j) =>
        j % Math.ceil(points.length / 10) === 0 &&
        Math.abs(p.x - points[i].x) < 11,
    );
}
</script>
<style scoped>
.small-series {
  margin: 22px 0 0;
  padding: 16px 8px 12px;
  border: 1px solid #d7e5de;
  border-radius: 9px;
}
figcaption {
  display: flex;
  justify-content: space-between;
  gap: 6px;
  flex-wrap: wrap;
  color: #284d42;
  overflow-wrap: anywhere;
  font-size: 13px;
  margin: 0 8px 6px;
}
svg {
  display: block;
  width: 100%;
  font: 12px system-ui;
  fill: #445f58;
}
span,
small {
  display: block;
  font-size: 12px;
  color: #50695f;
  text-align: center;
  overflow-wrap: anywhere;
}
</style>
