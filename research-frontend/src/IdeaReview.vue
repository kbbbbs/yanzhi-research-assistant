<template>
  <section class="ideas" data-testid="idea-review" aria-labelledby="idea-title" :aria-busy="busy">
    <header>
      <div>
        <small>本地提取 · {{ data.paperIds.length }} 份文献 · 修订 {{ data.revision }}</small>
        <h2 id="idea-title">研究设想</h2>
      </div>
      <div class="actions">
        <button v-for="(label,key) in filters" :key="key" :aria-pressed="filter===key"
          @click="choose(key)">{{ label }} {{ visibleIdeas(data.groups,key).length }}</button>
      </div>
    </header>
    <p v-if="data.fallbackVersionIds?.length || data.omittedCount" class="note">
      <span v-if="data.fallbackVersionIds?.length">{{ data.fallbackVersionIds.length }} 份缺少章节线索，已改为全文查找。</span>
      <span v-if="data.omittedCount">还有 {{ data.omittedCount }} 项未展示，请缩小选文范围后再次发现。</span>
    </p>
    <div v-if="active" class="review-grid">
      <nav aria-label="设想列表">
        <button v-for="g in shown" :key="g.id" :data-idea-id="g.id" :aria-pressed="active.id===g.id"
          @click="select(g.id)">
          <small>{{ g.versionCount }} 份版本 · {{ stateText(g) }}</small>
          {{ g.question }}
        </button>
      </nav>
      <article>
        <div class="topline">
          <span>{{ active.sourceCount }} 条原句 · {{ active.versionCount }} 份版本</span>
          <span>最早日期 {{ active.earliestDate || "待核" }}{{ active.dateIncomplete ? "（部分待核）" : "" }}</span>
        </div>
        <h3>{{ active.question }}</h3>
        <form v-if="editing" @submit.prevent="edit('CORRECT',correction.trim())">
          <textarea aria-label="修正核验问法" v-model="correction" maxlength="4000" rows="2" />
          <div class="actions">
            <button type="submit" :disabled="busy || !correction.trim() || correction.trim()===active.question">保存并重新确认</button>
            <button type="button" @click="editing=false">取消修改</button>
          </div>
        </form>
        <div v-if="active.gaps?.length" class="gaps">
          <strong>还需核对</strong>
          <ul><li v-for="gap in active.gaps" :key="gap">{{ gap }}</li></ul>
        </div>
        <div v-for="m in active.members" :key="m.id" class="idea-origin">
          <div class="topline"><b>{{ m.title }}</b><span>{{ m.date }} · {{ m.intent }}</span></div>
          <blockquote>{{ m.quote }}</blockquote>
          <dl>
            <template v-for="(label,key) in dimensions" :key="key">
              <dt>{{ label }}</dt><dd>{{ m[key] || "待核" }}</dd>
            </template>
          </dl>
          <div class="actions">
            <button @click="open(m)">回到原句</button>
            <small>解析 {{ m.origin.parseRev }} · {{ m.origin.page ? '第 '+m.origin.page+' 页' : '原文块 '+m.origin.blockId }}</small>
          </div>
          <details v-if="m.context"><summary>前后文</summary><p>{{ m.context }}</p></details>
        </div>
        <div class="actions" v-if="!editing">
          <button v-if="active.state==='EXCLUDED'" class="primary" :disabled="busy" @click="edit('RESTORE')">恢复设想</button>
          <template v-else>
            <button v-if="active.category==='COVERED'" :disabled="busy" @click="edit('RESTORE')">重新探索</button>
            <button v-if="active.state!=='CONFIRMED'" class="primary" :disabled="busy" @click="edit('CONFIRM')">{{ multi ? "确认合并" : "确认设想" }}</button>
            <button v-else class="primary" :disabled="busy" @click="$emit('verify',active)">送入核验</button>
            <button v-if="multi" :disabled="busy" @click="edit(active.state==='CONFIRMED'?'SPLIT':'INDEPENDENT')">{{ active.state==='CONFIRMED' ? '拆回单条' : '保持独立' }}</button>
            <button :disabled="busy" @click="correction=active.question;editing=true">修正问法</button>
            <button :disabled="busy" @click="edit('EXCLUDE')">移出候选</button>
            <button v-if="active.runId || active.parentRunId" @click="$emit('history',active.runId || active.parentRunId)">查看核验记录</button>
          </template>
        </div>
      </article>
    </div>
    <p v-else class="empty-note">{{ filter==='pending'?'当前没有待探索的设想。可查阅已覆盖项、移出项和排除理由。':'暂无相应记录。' }}</p>
    <details v-if="data.excluded?.length" class="excluded">
      <summary>查看未列为设想的原句和原因 · {{ data.excluded.length }}</summary>
      <div v-for="m in data.excluded" :key="m.id">
        <b>{{ m.title }}</b> · {{ m.reason }}
        <p>{{ m.quote }}</p><button @click="open(m)">定位排除项</button>
      </div>
    </details>
  </section>
</template>

<script setup>
import { computed, ref, watch } from "vue";
import { visibleIdeas } from "./ideaHandoff.js";
const props=defineProps({ data:{type:Object,required:true}, busy:Boolean, view:Object });
const emit=defineEmits(["open","edit","verify","history","view"]);
const filters={pending:"待探索",covered:"已有覆盖",excluded:"已移出"};
const dimensions={object:"对象",method:"方法",goal:"目标",constraints:"条件"};
const editing=ref(false),correction=ref("");
const filter=computed(()=>props.view?.filter || "pending");
const shown=computed(()=>visibleIdeas(props.data.groups,filter.value));
const active=computed(()=>shown.value.find(g=>g.id===props.view?.id) || shown.value[0]);
const multi=computed(()=>active.value?.members.length>1);
function choose(key){emit("view",{filter:key});}
function select(id){emit("view",{filter:filter.value,id});}
function open(m){emit("open",{...m.origin,quote:m.quote});}
function edit(action,question){emit("edit",{action,groupId:active.value.id,...(question?{question}:{})});}
function stateText(g){
  if(g.state==="EXCLUDED")return "已移出";
  if(g.category==="COVERED")return "已有覆盖";
  if(g.category==="CONFLICT")return "存在分歧";
  if(g.category==="INCOMPLETE")return "材料未齐";
  if(g.state==="CONFIRMED")return "仍缺验证";
  return g.members.length>1?"建议合并":"待确认";
}
watch(()=>[active.value?.id,props.data.revision],()=>{ editing.value=false; });
</script>

<style scoped>
.ideas{--line:#dbe6e4;--ink:#1c3938;background:#fff;color:var(--ink);border:1px solid var(--line);border-radius:12px;padding:20px;margin:16px 0;overflow-wrap:anywhere;scroll-margin-top:18px;font-size:14px}
header,.topline,.actions{display:flex;flex-wrap:wrap;align-items:center;gap:8px}
header,.topline{justify-content:space-between}
small,.topline{color:#587271;font-size:13px;line-height:1.55}
.topline b{color:var(--ink);font-size:14px}
h2{font-size:21px;margin:4px 0}h3{font-size:18px;line-height:1.5;margin:10px 0}
button,textarea{background:#fff;color:var(--ink);font:inherit;border-radius:7px;padding:8px 12px;border:1px solid #bfcfcd;cursor:pointer}
button:hover,button:focus-visible,button[aria-pressed=true]{border-color:#188175;color:#055c54;background:#e9f6f2}
button.primary{background:#08685e;border-color:#08685e;color:white}button:disabled{opacity:.55;cursor:default}
textarea{display:block;box-sizing:border-box;width:100%;margin-bottom:6px;cursor:text}
.review-grid{display:grid;grid-template-columns:minmax(180px,29%) minmax(0,1fr);gap:24px;margin-top:16px}
nav{max-height:610px;overflow:auto;display:flex;flex-direction:column;gap:7px}
nav button{display:grid;gap:4px;text-align:left;line-height:1.55;font-weight:600}
nav small{font-weight:400}
.idea-origin,.excluded,.excluded>div{border-top:1px solid var(--line);margin-top:14px;padding:13px 0}
blockquote{margin:10px 0;line-height:1.7;font-size:15px;border-left:3px solid #67b6a4;padding-left:12px}
dl{background:#f3f7f6;border-radius:6px;padding:10px;display:grid;gap:8px;grid-template-columns:auto 1fr auto 1fr}dt{color:#57716e}dd{margin:0}
details{margin-top:10px}summary{color:#116d61;cursor:pointer}details p{white-space:pre-wrap;line-height:1.65}
.note,.empty-note,.gaps{padding:10px 14px;color:#486260;border-radius:7px;background:#f4f8f7;line-height:1.6}
.gaps{background:#fff6e5;color:#764912}.gaps ul{margin:2px 0;padding-left:18px}
@media(max-width:850px){.review-grid{grid-template-columns:minmax(0,1fr);gap:12px}nav{max-height:200px}dl{grid-template-columns:auto 1fr}.ideas{padding:14px}}
</style>
