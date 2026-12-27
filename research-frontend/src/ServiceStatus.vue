<template>
  <section class="model-status-panel" aria-labelledby="services-heading" :aria-busy="busy">
    <div class="section-heading">
      <h2 id="services-heading">模型配置状态</h2>
      <el-button size="small" text :disabled="busy" @click="refresh">
        {{ busy ? "正在检查…" : failed ? "重新检查" : "更新状态" }}
      </el-button>
    </div>
    <p class="explanation">
      检查本地配置和绘图环境，显示本次服务启动后近 15 分钟的调用情况。更新状态不会调用外部模型。
    </p>
    <p v-if="failed" class="error-message" role="alert">
      无法更新服务状态。{{ saved ? "下方保留上次检查结果。" : "请检查连接后重试。" }}
    </p>
    <div class="model-status-grid" aria-live="polite">
      <article
        v-for="card in cards"
        :key="card.role"
        class="model-status-card"
        :data-testid="'service-' + card.role"
      >
        <strong>{{ card.label }}</strong>
        <span :class="['status-pill', { partial: !card.success }]">{{ card.state }}</span>
        <small>检查时间
          <time v-if="card.checkedAt" :datetime="card.checkedAt">{{ when(card.checkedAt) }}</time>
          <template v-else>待更新</template>
        </small>
        <small v-if="card.observedAt">上次调用
          <time :datetime="card.observedAt">{{ when(card.observedAt) }}</time>
        </small>
        <p class="alternative">{{ card.fallback }}</p>
      </article>
    </div>
  </section>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref } from "vue";
import { request } from "./api.js";
import { statusCards } from "./serviceStatus.js";

const busy = ref(false), failed = ref(false), saved = ref(false);
const cards = ref(statusCards(null));
const format = new Intl.DateTimeFormat("zh-CN", {
  month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", second: "2-digit", hour12: false,
});
const when = value => format.format(new Date(value));
const controller = new AbortController();

async function refresh() {
  if (busy.value) return;
  busy.value = true;
  try {
    const result = await request("/models", { signal: controller.signal, cache: "no-store" });
    if (controller.signal.aborted) return;
    const next = statusCards(result);
    if (!next.some(card => card.state !== "状态待更新")) throw new Error();
    cards.value = next;
    saved.value = true;
    failed.value = false;
  } catch {
    // Network errors can carry sensitive upstream details. Never interpolate them.
    if (!controller.signal.aborted) failed.value = true;
  } finally {
    busy.value = false;
  }
}
onMounted(refresh);
onBeforeUnmount(() => controller.abort());
</script>

<style scoped>
.model-status-panel { min-width: 0; }
.explanation { color: #516660; font-size: 13px; margin: 0 0 16px; line-height: 1.6; }
.model-status-grid { grid-template-columns: repeat(auto-fit, minmax(min(100%, 175px), 1fr)); }
.model-status-card { display: flex; min-width: 0; gap: 8px; }
.model-status-card strong { font-size: 14px; font-weight: 600; }
.model-status-card small { color: #506863; font-size: 12px; line-height: 1.5; }
.model-status-card time { white-space: nowrap; font-variant-numeric: tabular-nums; }
.model-status-card .alternative {
  margin: auto 0 0; padding-top: 9px; border-top: 1px solid #dce6df; color: #345b50;
  font-size: 13px; line-height: 1.6;
}
</style>
