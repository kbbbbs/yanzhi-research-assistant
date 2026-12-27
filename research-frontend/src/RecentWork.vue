<template>
  <section class="recent" data-testid="recent-work" aria-label="继续上次操作">
    <div class="heading"><h2>继续上次操作</h2><button type="button" @click="$emit('history','')">全部成果 →</button></div>
    <div class="columns">
      <section>
        <h3>最近任务</h3>
        <div class="item" v-for="job in recentItems(tasks)" :key="job.id">
          <strong>{{taskTitle(job)}}</strong>
          <div><span>{{formatStatus(job.status)}}</span>
            <button type="button" @click="$emit('resume',job)">{{nextStep(job).label}}</button>
          </div>
        </div>
        <p v-if="!tasks.length">启动任务后可在这里查看下一步。</p>
      </section>
      <section>
        <h3>上次阅读</h3>
        <div class="item" v-for="entry in positions" :key="entry.paper.id">
          <strong>{{paperTitle(entry.paper)}}</strong>
          <div><span>第 {{entry.page}} 页</span>
            <button type="button" @click="$emit('read',entry.paper)">继续阅读</button>
          </div>
        </div>
        <p v-if="!positions.length">本机暂无此项目的阅读进度。</p>
      </section>
      <section>
        <h3>近期成果</h3>
        <div class="item" v-for="entry in outputs" :key="entry.key">
          <strong>{{entry.title}}</strong>
          <div><span>{{entry.item.sample?'预置简报':types[entry.type]||'成果'}} · 修订 {{entry.item.draftRev||entry.item.revision||1}}</span>
            <button type="button" v-if="entry.kind==='draft'" @click="$emit('resume',entry.item)">打开草稿</button>
            <button type="button" v-else @click="$emit('history',entry.key)">回看</button>
          </div>
        </div>
        <p v-if="!outputs.length">还没有保存的成果。</p>
      </section>
    </div>
  </section>
</template>
<script setup>
import {computed} from "vue";
import {historyRows,nextStep,taskTitle,recentItems,types} from "./workspaceHistory.js";
import {formatStatus,paperTitle} from "./state.js";
import {readingKey} from "./readerState.js";
const props=defineProps({tasks:Array,artifacts:Array,drafts:Array,papers:Array,projectId:String,userId:[String,Number]});
defineEmits(["read","resume","history"]);
const outputs=computed(()=>historyRows(props.artifacts,[],props.drafts).slice(0,3));
const positions=computed(()=>{
  const items=[];
  for(const p of props.papers){
    if(p.archived)continue;
    try{
      const k=readingKey(props.userId,props.projectId,p.id,p.parseRevision);
      const at=k && JSON.parse(localStorage.getItem(k));
      if(Number.isInteger(at?.page)&&at.page>=1&&(!p.pageCount||at.page<=p.pageCount))
        items.push({paper:p,page:at.page,updatedAt:at.savedAt});
    }catch{/* Storage may be disabled or contain a stale entry. */}
  }
  return recentItems(items);
});
</script>
<style scoped>
.recent{margin-top:24px;color:#1e4141}
.heading,.item>div{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}
.heading{margin-bottom:12px}h2{font-size:19px;margin:0}h3{font-size:15px;margin:0 0 8px}
.columns{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:12px}
.columns>section{background:white;border:1px solid #dce7e2;padding:15px 18px;border-radius:12px}
.item{font-size:14px;padding:10px 0;overflow-wrap:anywhere}.item+.item{border-top:1px solid #e3ece8}
.item>div{margin-top:6px}.item strong{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;line-height:1.6}
span,p{color:#536d6a;font-size:13px;line-height:1.6}
button{cursor:pointer;font:inherit;font-size:14px;color:#00685f;background:transparent;border:none;padding:4px 0}
button:hover{text-decoration:underline}
@media(max-width:930px){.columns{grid-template-columns:1fr}}
</style>
