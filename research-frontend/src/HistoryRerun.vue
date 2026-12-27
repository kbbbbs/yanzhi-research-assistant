<template>
  <div v-if="completed" class="history-action">
    <el-button data-testid="rerun-preview" :disabled="busy || disabled" @click="show">
      按此条件重跑
    </el-button>
    <p v-if="notice && !visible" role="alert">{{ notice }}</p>
    <el-dialog v-model="visible" title="重跑前核对范围" width="min(710px, 94vw)" append-to-body
      :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy">
      <div data-testid="rerun-scope" class="rerun-body">
        <p v-if="notice" class="warning" role="alert">{{ notice }}</p>
        <template v-if="preview">
          <p>原执行 {{ runId.slice(0,8) }} · 计划修订 {{ preview.planRev }}</p>
          <strong v-if="preview.objective">{{ preview.objective }}</strong>
          <ol v-if="preview.questions?.length"><li v-for="(question,i) in preview.questions" :key="i">{{ question }}</li></ol>
          <div class="rerun-note">只使用本地文献，外部补检已关闭。旧执行、判断和草稿保留，新执行须独立核验。</div>
          <section v-for="[key,description] in sections" :key="key" :data-testid="'rerun-'+key">
            <h3>{{ description }} · {{ preview[key].length }}</h3>
            <details v-for="row in preview[key]" :key="row.versionId" :open="key !== 'kept'">
              <summary>{{ row.title }} · {{ row.versionId.slice(0,8) }}</summary>
              <p v-if="row.reason" class="warning">{{ row.reason }}</p>
              <p>原范围　{{ pin(row.previous) }}</p>
              <p v-if="row.current">现版本　{{ pin(row.current) }}</p>
            </details>
          </section>
          <p v-for="reason in preview.blockers" :key="reason" class="warning">{{ reason }}</p>
          <label v-if="preview.canRun" class="consent">
            <input data-testid="rerun-consent" type="checkbox" v-model="checked" :disabled="busy" />
            已核对上述变化，仅使用可用的 {{ preview.kept.length+preview.changed.length }} 份版本。
          </label>
        </template>
        <p v-else-if="busy">正在核对历史版本…</p>
      </div>
      <template #footer>
        <el-button :disabled="busy" @click="visible=false">取消重跑</el-button>
        <el-button v-if="!preview || !preview.canRun" :disabled="busy" @click="show">重新读取</el-button>
        <el-button type="primary" data-testid="rerun-confirm" :disabled="busy || disabled || !approval" @click="confirm">
          确认新建执行
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>
<script setup>
import { computed, onBeforeUnmount, ref } from "vue";
import { rerunApproval } from "./runHistory.js";
import { request } from "./api.js";
const props=defineProps({runId:String,projectId:String,status:String,disabled:Boolean,guard:Function});
const emit=defineEmits(["started"]);
const completed=computed(()=>["SUCCEEDED","PARTIAL","FAILED","CANCELLED"].includes(props.status));
const visible=ref(false), busy=ref(false), notice=ref(""), checked=ref(false), preview=ref(null);
const approval=computed(()=>rerunApproval(props.runId,preview.value,checked.value));
const sections=[["unavailable","不可用，将排除"],["changed","使用当前修订"],["kept","保留原版本"]];
const path=()=>"/projects/"+encodeURIComponent(props.projectId)+"/runs/"+encodeURIComponent(props.runId)+"/rerun";
const pin=p=>"解析 "+p.parseRev+" · 索引 "+p.indexRev+" · 作品修订 "+p.workRev;
let current=true, key="";
onBeforeUnmount(()=>{current=false;});
async function show(){
  if(busy.value || props.disabled)return;
  visible.value=busy.value=true;
  notice.value="";preview.value=null;checked.value=false;
  try{
    const value=await request(path()+"/preview",{method:"POST",body:{}});
    if(!current)return;
    if(value?.runId!==props.runId || value.externalSearch!==false ||
      ![value.kept,value.changed,value.unavailable,value.blockers].every(Array.isArray))
      throw new Error("范围不完整，无法确认本次重跑。");
    preview.value=value;
    key=crypto.randomUUID();
  }catch(e){if(current)notice.value=e.message;}
  finally{busy.value=false;}
}
async function confirm(){
  if(!approval.value || busy.value || props.disabled)return;
  const body=approval.value;
  const start=async()=>{
    if(!current || !visible.value || !checked.value)return;
    busy.value=true;notice.value="";
    try{
      const value=await request(path(),{method:"POST",body,headers:{"Idempotency-Key":key}});
      if(!current)return;
      if(!value?.runId || value.runId===props.runId)throw new Error("未收到新的执行编号。");
      visible.value=false;
      emit("started",value);
    }catch(e){
      if(!current)return;
      if([409,422,404].includes(e.status)){preview.value=null;checked.value=false;}
      notice.value=e.message;
    }finally{busy.value=false;}
  };
  if(props.guard)await props.guard(start);
  else await start();
}
</script>
<style scoped>
.history-action{display:inline-block;margin:6px 0}
.rerun-body{color:#253e39;max-height:57vh;overflow:auto;line-height:1.65;overflow-wrap:anywhere}
.rerun-body h3{font-size:15px;margin:18px 0 4px}
.rerun-body p{margin:4px 0}
.rerun-body details{padding:9px 2px;border-top:1px solid #dfebe6}
.rerun-body summary{cursor:pointer}
.rerun-body .rerun-note{padding:12px;border-radius:7px;background:#ebf5f1}
.warning{color:#924808}
.consent{display:block;margin-top:18px;font-weight:600}
</style>
