<template>
  <section class="page-content archive" data-testid="history-library">
    <div class="page-heading">
      <div><h1>成果与历史</h1><p>按成果汇总修订。历史版本只供回看，引用前请核对来源。</p></div>
      <el-button @click="clear">清除筛选</el-button>
    </div>
    <details v-if="excerpts?.length" class="local-excerpts">
      <summary>本机摘录 · 当前项目 {{ excerpts.length }} 条</summary>
      <ol>
        <li v-for="(entry,index) in excerpts" :key="index">
          <strong>{{ entry.title }}</strong>
          <small v-if="entry.anchor?.page"> · 第 {{ entry.anchor.page }} 页 · 解析修订 {{ entry.anchor.parseRev }}</small>
          <blockquote>{{ entry.quote }}</blockquote>
          <p v-if="entry.translation">{{ entry.translation }}</p>
          <el-button v-if="canLocate(entry)" size="small" @click="$emit('excerpt',entry)">查看原文</el-button>
          <small v-else>原文位置不可用，已保留本机摘录。</small>
        </li>
      </ol>
    </details>
    <div class="filters">
      <label>成果标题<input type="search" v-model="query.query" placeholder="搜索标题" /></label>
      <label>成果类型<select v-model="query.type">
        <option value="">全部类型</option>
        <option v-for="[id,name] in categories" :key="id" :value="id">{{name}}</option>
      </select></label>
      <label>起始日期<input type="date" v-model="query.from" /></label>
      <label>截止日期<input type="date" v-model="query.to" /></label>
      <label>关联任务<select v-model="query.task">
        <option value="">全部任务</option>
        <option v-for="t in tasks" :key="t.id" :value="t.id">{{taskTitle(t)}} · {{short(t.id)}}</option>
      </select></label>
    </div>
    <p v-if="query.to && query.from > query.to" class="warning" role="alert">截止日期不能早于起始日期。</p>
    <p class="muted">共 {{visible.length}} 项 · 按最后更新排序，使用本地日期</p>
    <div v-if="!visible.length" class="empty-state compact">
      <h3>{{rows.length?'没有匹配的成果':'项目中还没有成果'}}</h3>
      <el-button type="primary" @click="$emit('create',creationTab(query.type))">
        {{query.type ? '前往创建'+(types[query.type]||'成果') : '前往科研工作台'}}
      </el-button>
    </div>
    <div v-else class="archive-body">
      <nav aria-label="成果列表">
        <button v-for="a in visible" :key="a.key" type="button" :aria-pressed="active?.key===a.key"
          @click="choice=a.key" :data-entry="a.key">
          <small>{{types[a.type]||a.type}} · {{when(a.date)}}</small>
          <strong>{{a.title}}</strong>
          <small v-if="a.kind==='artifact'">修订 {{a.item.revision||1}} · {{a.item.sample?'样例简报':a.tasks.length?'关联任务 '+short(a.tasks[0]):'未关联任务'}}</small>
          <small v-else-if="a.kind==='draft'">修订 {{a.item.draftRev}} · {{short(a.item.draftId)}}</small>
          <small v-else>{{short(a.item.id)}}</small>
        </button>
      </nav>
      <section class="details" v-if="active">
        <template v-if="active.kind==='artifact'">
          <div class="revision-bar">
            <label>回看修订<select :disabled="loading" :value="revision" @change="revision=Number($event.target.value)">
              <option v-for="a in versions" :key="a.revision||1" :value="a.revision||1">
                修订 {{a.revision||1}} · {{when(a.updatedAt||a.createdAt)}}
              </option>
            </select></label>
            <span>只读</span>
            <el-button v-if="!active.item.readOnly && !active.item.sample && types[active.type]" size="small"
              @click="$emit('current',active.item)">打开当前版本</el-button>
          </div>
          <p v-if="loading" role="status">正在读取历史修订…</p>
          <p v-if="error" class="warning" role="alert">{{error}} <button type="button" @click="load">重试</button></p>
          <p v-else-if="!loading && Number(active.item.revision)>versions.length" class="warning">
            部分历史正文未留存，仅显示实际保存的修订。
          </p>
          <template v-if="view">
            <p v-if="view.incomplete" class="warning" role="note">{{view.verificationNote}}</p>
            <p v-if="view.sample" class="warning">样例简报 · 来源页码对应内置摘录，请按正文中的论文页码复核原件。</p>
            <ArtifactView :key="active.key+'@'+revision" :artifact="view" :project-id="projectId"
              :user-id="userId" :papers="papers" @source="locate" />
          </template>
        </template>
        <template v-else>
          <h2>{{active.title}}</h2>
          <p>{{active.kind==='draft'?'草稿修订 '+active.item.draftRev:'执行记录 '+short(active.item.id)}} · {{when(active.date)}}</p>
          <p v-if="active.kind==='draft' && !active.item.scopeId" class="warning">历史数据不完整，原始范围缺失。</p>
          <el-button type="primary" @click="$emit('resume',active.item)">
            {{active.kind==='draft'?'查看草稿与修订':'查看核验快照'}}
          </el-button>
        </template>
      </section>
    </div>
  </section>
</template>
<script setup>
import {computed,defineAsyncComponent,onBeforeUnmount,reactive,ref,watch} from "vue";
const ArtifactView=defineAsyncComponent(()=>import("./ArtifactView.vue"));
import {request} from "./api.js";
import {types,taskTitle,creationTab,filterHistory,historyRows,historyView,mergeRevisions} from "./workspaceHistory.js";
const props=defineProps({projectId:String, userId:[String,Number], artifacts:Array,tasks:Array,drafts:Array,papers:Array,excerpts:Array,initial:String});
const emit=defineEmits(["resume","current","create","source","excerpt"]);
function canLocate({anchor,quote}) {
  const paper=props.papers?.find(p=>p.id===anchor?.versionId);
  return paper && typeof quote==="string" && quote.trim() && anchor.blockId &&
    Number.isInteger(anchor.parseRev) && anchor.parseRev>0 && anchor.parseRev<=paper.parseRevision &&
    Number.isInteger(anchor.page) && anchor.page>0 &&
    Number.isInteger(anchor.start) && anchor.start>=0 && anchor.end===anchor.start+Array.from(quote).length;
}
const blank=()=>({query:"",type:"",from:"",to:"",task:""});
const query=reactive(blank()), choice=ref(props.initial||""), revision=ref(1);
const rows=computed(()=>historyRows(props.artifacts,props.tasks,props.drafts));
const categories=computed(()=>{
  const all=new Map(Object.entries(types));
  for(const {type} of rows.value)if(!all.has(type))all.set(type,type);
  return [...all].filter(([k])=>!["future_work","write"].includes(k)||rows.value.some(r=>r.type===k));
});
const visible=computed(()=>filterHistory(rows.value,query));
const active=computed(()=>visible.value.find(row=>row.key===choice.value)||visible.value[0]);
const older=ref([]), loading=ref(false), error=ref("");
const versions=computed(()=>active.value?.kind==="artifact"?mergeRevisions(active.value,older.value):[]);
const view=computed(()=>{
  const item=versions.value.find(v=>(v.revision||1)===revision.value);
  return item?historyView(item):null;
});
const short=id=>String(id||"").slice(0,8);
const when=date=>date?new Date(date).toLocaleString("zh-CN",{year:"numeric",month:"2-digit",day:"2-digit",hour:"2-digit",minute:"2-digit"}):"时间未记录";
function clear(){Object.assign(query,blank());}
function locate(source){
  const at=source.anchor||source;
  emit("source",{...at,paperId:at.versionId||at.paperId||at.documentId,
    parseRevision:at.parseRevision||at.parseRev,quote:source.quote||at.quote});
}
let sequence=0;
async function load(){
  const id=++sequence, row=active.value;
  older.value=[];error.value="";loading.value=false;
  if(row?.kind!=="artifact")return;
  revision.value=row.item.revision||1;
  if(revision.value<=row.versions.length)return;
  loading.value=true;
  try {
    const path="/projects/"+encodeURIComponent(props.projectId)+"/artifacts/"+encodeURIComponent(row.item.id)+"/revisions";
    const result=await request(path);
    if(id===sequence) older.value=Array.isArray(result)?result:[];
  }catch{if(id===sequence)error.value="无法读取旧修订，当前版本仍可回看。";}
  finally{if(id===sequence)loading.value=false;}
}
watch(()=>[props.projectId,active.value?.key,active.value?.item.revision].join("|"),load,{immediate:true});
onBeforeUnmount(()=>{++sequence;});
</script>
<style scoped>
.archive{color:#233f43;min-width:0}
.local-excerpts{margin-bottom:14px;overflow-wrap:anywhere}
.local-excerpts summary{cursor:pointer;color:#17655d;font-weight:600;padding:8px 0}
.local-excerpts ol{margin:0;padding-left:24px}
.local-excerpts li{padding:12px 0;border-top:1px solid #dae5df}
.local-excerpts blockquote,.local-excerpts p{margin:7px 0;line-height:1.6;white-space:pre-wrap}
.filters,.revision-bar{display:flex;gap:12px;align-items:end;flex-wrap:wrap}
.filters{padding:16px;border:1px solid #d9e6e1;background:#fff;border-radius:12px}
.filters label,.revision-bar label{display:grid;gap:5px;min-width:0;font-size:13px;color:#4d6866}
.filters label{flex:1 1 134px}.filters label:first-child,.filters label:last-child{flex-basis:185px}
.archive input,.archive select{box-sizing:border-box;min-width:0;width:100%;border:1px solid #bccfc9;color:#243f41;font:inherit;background:white;padding:8px;border-radius:7px;height:38px}
.archive-body{display:grid;grid-template-columns:minmax(205px,27%) minmax(0,1fr);gap:18px;align-items:start}
nav{max-height:68vh;overflow-y:auto;display:grid;gap:8px}
nav button{display:grid;gap:7px;width:100%;padding:15px;border:1px solid #dae5df;border-radius:10px;background:#fff;text-align:left;font:inherit;color:#203f43;cursor:pointer;overflow-wrap:anywhere}
nav button[aria-pressed=true]{background:#eaf6f3;border-color:#138674;box-shadow:inset 3px 0 #138674}
small{color:#496964;font-size:13px}
.details{background:#fff;border:1px solid #dae5df;border-radius:12px;padding:16px;min-width:0;overflow-wrap:anywhere}
.revision-bar{align-items:center;gap:12px;margin-bottom:12px;color:#466763;font-size:14px}
.revision-bar label{flex:1 1 176px}
.warning{padding:10px 14px;background:#fff6e7;border-left:3px solid #ca8433;color:#714412;font-size:14px;line-height:1.6}
@media(max-width:850px){.archive-body{grid-template-columns:1fr}nav{max-height:240px}}
</style>
