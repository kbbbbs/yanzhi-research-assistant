<template>
  <section
    class="csv-preview"
    data-testid="chart-data-preview"
    aria-label="数据预览"
  >
    <header>
      <h3>数据预览</h3>
      <span v-if="data"
        >{{ data.rowCount }} 行 · {{ data.headers.length }} 列</span
      >
    </header>
    <p v-if="!data" class="empty">
      上传 CSV 后可查看原始行和所选列的校验结果。
    </p>
    <template v-else>
      <p v-if="assessment.error" class="error" role="alert">
        {{ assessment.error }}
      </p>
      <p v-if="assessment.missingCount" class="missing" role="status">
        {{ assessment.missingRowCount }} 行有
        {{ assessment.missingCount }} 个缺失值。{{ missingPolicy }}
      </p>
      <div class="row-controls">
        <template v-if="position < 0">
          <span
            >原始顺序<span v-if="data.preview.length < data.rowCount">
              · 前 {{ data.preview.length }} 行</span
            ></span
          >
          <button
            v-if="assessment.issueRows.length"
            type="button"
            @click="locate(Math.max(assessment.firstError, 0))"
          >
            定位问题行
          </button>
        </template>
        <template v-else>
          <button type="button" @click="locate(-1)">返回预览</button>
          <span aria-live="polite"
            >问题行 {{ position + 1 }} / {{ assessment.issueRows.length }}</span
          >
          <button
            type="button"
            :disabled="position === 0"
            @click="locate(position - 1)"
          >
            上一处
          </button>
          <button
            type="button"
            :disabled="position === assessment.issueRows.length - 1"
            @click="locate(position + 1)"
          >
            下一处
          </button>
        </template>
      </div>
      <div class="scroll" ref="scroll" tabindex="0" aria-label="原始数据行列">
        <table aria-label="CSV 数据预览">
          <thead>
            <tr>
              <th scope="col">CSV 行</th>
              <th
                v-for="(name, column) in data.headers"
                :key="column"
                scope="col"
              >
                <span v-if="assessment.x === name" class="axis">X</span>
                <span v-else-if="assessment.y?.includes(name)" class="axis"
                  >Y</span
                >
                {{ shorten(name) }}
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in rows" :key="row.index">
              <th scope="row" :title="'第 ' + (row.index + 1) + ' 条数据'">
                {{ row.line }}
              </th>
              <td
                v-for="(cell, column) in row.cells"
                :key="column"
                :class="{ issue: cell.problem, invalid: cell.invalid }"
              >
                <span v-if="cell.value">{{ cell.value }}</span>
                <strong v-if="cell.problem">{{ cell.problem }}</strong>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-if="position >= 0" class="caption">
        第 {{ rows[0].index + 1 }} 条数据始于 CSV 第 {{ rows[0].line }} 行。
      </p>
    </template>
  </section>
</template>

<script setup>
import { computed, nextTick, ref, watch } from "vue";

const props = defineProps({
  data: Object,
  spec: { type: Object, required: true },
  assessment: { type: Object, required: true },
});
const scroll = ref(null);
const position = ref(-1);

const missingPolicy = computed(
  () =>
    ({
      line: "折线在缺失处断开。",
      bar: "柱状图跳过缺失值。",
      table: "表格标出缺失值所在行。",
    })[props.spec.kind] || "雷达图要求数据完整。",
);

function shorten(value) {
  return value.length > 160 ? value.slice(0, 160) + "…" : value;
}

const rows = computed(() => {
  const { data, assessment, spec } = props;
  if (!data) return [];
  const source =
    position.value < 0
      ? data.preview
      : [data.rowAt(assessment.issueRows[position.value])];
  return source.map(({ index, line, values }) => ({
    index,
    line,
    cells: values.map((raw, column) => {
      const problem = assessment.problem(index, column);
      const invalid =
        problem !== "" &&
        (problem !== "缺失" ||
          assessment.x === data.headers[column] ||
          spec.kind?.startsWith("radar"));
      return {
        value: problem === "缺失" ? "" : shorten(raw),
        problem,
        invalid,
      };
    }),
  }));
});

async function locate(index) {
  position.value = index;
  await nextTick();
  const box = scroll.value;
  if (!box) return;
  const cell = box.querySelector(".invalid") || box.querySelector(".issue");
  box.scrollTop = 0;
  box.scrollLeft =
    index < 0 || !cell
      ? 0
      : cell.offsetLeft - box.querySelector("th").offsetWidth;
}

watch([() => props.data, () => props.assessment], () => locate(-1));
</script>

<style scoped>
.csv-preview {
  min-width: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  align-content: start;
  gap: 10px;
  font-size: 13px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
header,
.row-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
}
header {
  justify-content: space-between;
}
header span,
.row-controls,
.caption,
.empty {
  color: #526761;
  font-size: 12px;
}
.empty {
  padding: 24px 12px;
  background: #f6f8f7;
  border-radius: 6px;
  text-align: center;
}
button {
  border: 1px solid #c5dcd6;
  border-radius: 5px;
  background: white;
  color: #116d64;
  padding: 3px 8px;
}
button:disabled {
  cursor: default;
  opacity: 0.5;
}
button:hover:not(:disabled) {
  background: #edf4f2;
}
.scroll {
  position: relative;
  min-width: 0;
  overflow: auto;
  max-height: 348px;
  border: 1px solid var(--border);
  border-radius: 6px;
}
table {
  width: 100%;
  border-spacing: 0;
  font-variant-numeric: tabular-nums;
  text-align: left;
}
th,
td {
  padding: 7px 10px;
  min-width: 76px;
  max-width: 230px;
  width: max-content;
  vertical-align: top;
  white-space: pre-wrap;
  background: white;
  border-bottom: 1px solid var(--border);
}
tbody tr:last-child > * {
  border-bottom: 0;
}
th {
  font-weight: 500;
  color: #3d5551;
  background: #f3f7f5;
  position: sticky;
  z-index: 1;
}
thead th {
  top: 0;
}
th:first-child {
  left: 0;
  width: 1%;
  white-space: nowrap;
  border-right: 1px solid var(--border);
}
thead th:first-child {
  z-index: 2;
}
.axis {
  color: #116d64;
  font-weight: 600;
  font-size: 11px;
}
.missing,
.issue {
  background: #fff7e5;
  color: #805113;
}
.error,
.invalid {
  background: #fff0eb;
  color: #9c3628;
}
.missing,
.error {
  padding: 7px 10px;
  border-radius: 5px;
}
td strong {
  display: block;
  font-size: 12px;
}
</style>
