<template>
  <section class="draft-shelf" data-testid="draft-shelf" aria-label="核验草稿与历史版本">
    <div class="shelf-line">
      <label for="saved-drafts">核验草稿</label>
      <select id="saved-drafts" data-testid="draft-shelf-select" :value="modelValue"
        :disabled="loading || switching" @change="select">
        <option value="">查看论文框架与其他写作成果</option>
        <option v-for="d in inventory" :key="d.draftId" :value="d.draftId">
          {{ d.title }} · 修订 {{ d.draftRev }} · {{ short(d.draftId) }}
        </option>
      </select>
      <button type="button" :disabled="loading || switching" @click="reload">刷新稿件</button>
    </div>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else-if="loading">正在核对来源与修订…</p>
    <div v-if="modelValue && current && scope">
      <div class="shelf-line">
        <span>范围 {{ short(current.scopeId) }}</span>
        <button v-if="!scope.question && current.runId" data-testid="draft-open-run"
          type="button" @click="emit('open-run',current)">回看执行 {{ short(current.runId) }}</button>
        <span v-else>问答稿</span>
        <label v-if="choices.length" for="copy-scope">另存到</label>
        <select v-if="choices.length" id="copy-scope" data-testid="draft-target-scope" :value="toRun"
          :disabled="switching || copying || loading" @change="changeScope">
          <option value="">原范围</option>
          <option v-for="d in choices" :key="d.runId" :value="d.runId">
            执行 {{ short(d.runId) }} · {{ d.date?.slice(0,10) }}
          </option>
        </select>
      </div>
      <p v-if="scope.readOnly" class="hint">来源或范围已变化，仅供回查与另存。旧结果不能直接沿用。</p>
      <p v-if="target" class="hint">另存目标为 {{ short(target) }}。跨范围的事实句和图注须重新核验，原稿不变。</p>
      <VerifiedWriting ref="editor" :key="JSON.stringify([userId, projectId, current.draftId])" :standalone="true"
        :result="scope" :records="[]" :project-id="projectId" :user-id="userId"
        :initial-draft="current.draftId" :target-scope-id="target" @copied="copied"
        @back="emit('back',$event)" />
    </div>
  </section>
</template>
<script setup>
import {computed,ref,watch,onBeforeUnmount} from "vue";
import {request} from "./api.js";
import {destinations,scopeForDraft} from "./runHistory.js";
import VerifiedWriting from "./VerifiedWriting.vue";
const props=defineProps({modelValue:String,projectId:String,userId:[String,Number],tasks:Array,
  switching:Boolean,guard:Function});
const emit=defineEmits(["update:modelValue","back","open-run"]);
const short=value=>String(value||"").slice(0,8);
const path=part=>"/projects/"+encodeURIComponent(props.projectId)+part;
const readRun=id=>request(path("/runs/"+encodeURIComponent(id)+"?include=scope"));
const inventory=ref([]), editor=ref(null), scope=ref(null), current=ref(null);
const loading=ref(false),error=ref(""),target=ref(""),toRun=ref(""),copying=ref(false);
const choices=computed(()=>destinations(props.tasks,current.value?.scopeId));
let epoch=0;
onBeforeUnmount(()=>{epoch++});
defineExpose({
  pendingComposition:()=>editor.value?.pendingComposition?.() ?? false,
  persistComposition:()=>editor.value?.persistComposition?.(),
  downloadDraft:()=>editor.value?.downloadDraft?.(),
  saveDraft:()=>editor.value?.saveDraft?.() ?? true,
  resumeDraft:()=>editor.value?.resumeDraft?.() || props.modelValue,
});
async function load(id){
  const ticket=++epoch;
  loading.value=true;
  error.value="";
  try{
    const drafts=await request(path("/drafts"));
    if(ticket!==epoch)return;
    inventory.value=Array.isArray(drafts)?drafts:[];
    const row=inventory.value.find(d=>d.draftId===id);
    if(!id){scope.value=current.value=null;return}
    if(!row)throw new Error("此稿不可用。请刷新或选择其他草稿。");
    const task=props.tasks?.find(t=>t.id===row.runId) ||
      (row.runId ? await request(path("/tasks/"+encodeURIComponent(row.runId))) : null);
    if(ticket!==epoch)return;
    let next;
    if(task?.type==="ask"){
      const valid=["SUCCEEDED","PARTIAL"].includes(task.status);
      next={scopeId:row.scopeId,runId:"",status:task.status,question:true,scopeValid:valid,readOnly:!valid};
    }else{
      next=scopeForDraft(row,task ? await readRun(row.runId) : null);
    }
    if(ticket!==epoch)return;
    scope.value=next;current.value=row;
  }catch(e){if(ticket===epoch)error.value=e.message;}
  finally{if(ticket===epoch)loading.value=false;}
}
function select(event){
  const id=event.target.value;
  event.target.value=props.modelValue;
  if(id!==props.modelValue)props.guard(()=>emit("update:modelValue",id));
}
function reload(){
  return props.guard(async()=>{
    if(props.modelValue!==current.value?.draftId || !props.modelValue)return load(props.modelValue);
    const ticket=epoch;
    const drafts=await request(path("/drafts"));
    if(ticket===epoch)inventory.value=drafts;
  });
}
async function changeScope(event){
  const id=event.target.value;
  event.target.value=toRun.value;
  target.value=toRun.value=error.value="";
  if(!id)return;
  const ticket=epoch;
  copying.value=true;
  try{
    const next=await readRun(id);
    if(ticket!==epoch)return;
    if(next.runId!==id || !next.scopeId || next.readOnly || next.scopeValid!==true ||
       !["SUCCEEDED","PARTIAL"].includes(next.status) || next.scopeId===current.value.scopeId)
      throw new Error("目标范围已变化，请重新选择可用执行。");
    target.value=next.scopeId;toRun.value=id;
  }catch(e){if(ticket===epoch)error.value=e.message;}
  finally{if(ticket===epoch)copying.value=false;}
}
function copied(receipt){
  if(receipt?.draftId && receipt.draftId!==props.modelValue)emit("update:modelValue",receipt.draftId);
}
watch([()=>props.modelValue,()=>props.projectId,()=>props.userId],([id,project,user],[,priorProject,priorUser]=[])=>{
  if(project!==priorProject || user!==priorUser)inventory.value=[];
  scope.value=current.value=null;
  target.value=toRun.value="";copying.value=false;
  load(id);
},{immediate:true});
</script>
<style scoped>
.draft-shelf{background:#fff;border:1px solid #dce6e0;border-radius:12px;padding:16px;margin:0 0 18px}
.shelf-line{display:flex;gap:10px;flex-wrap:wrap;align-items:center;min-width:0;color:#314f47}
.shelf-line+.shelf-line,.shelf-line+div,.shelf-line+div>.shelf-line{margin-top:12px}
.shelf-line select{flex:1 1 235px;max-width:100%;min-width:0;background:white;padding:9px;border-radius:7px;border:1px solid #b6cac3;font:inherit;color:#23423e}
.shelf-line button{font:inherit;border:0;background:#edf6f2;padding:9px 13px;border-radius:7px;color:#05665e;cursor:pointer}
.shelf-line button:disabled{opacity:.6}
.hint,[role=alert]{color:#854714;overflow-wrap:anywhere;font-size:14px}
</style>
