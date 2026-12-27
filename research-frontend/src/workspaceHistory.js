import {paperTitle} from "./state.js";

const epoch = value => Date.parse(value) || 0;
const dated = a => a.updatedAt || a.createdAt;
export function rankProjects(projects) {
  return [...projects].sort((a,b)=>epoch(b.lastVisitedAt)-epoch(a.lastVisitedAt));
}
export function recentItems(items, limit=3) {
  return [...items].sort((a,b)=>epoch(dated(b))-epoch(dated(a))).slice(0,limit);
}
export function libraryRows(papers, term="", status="ALL") {
  const query = term.trim().toLowerCase();
  return papers.filter(p => (status==="ALL" || (status==="READABLE"
    ? ["READY","PARTIAL"].includes(p.status) : p.status===status)) &&
    [paperTitle(p),p.metadata?.title,p.filename].some(text=>String(text||"").toLowerCase().includes(query)));
}
export function missingPages(paper) {
  const pages = [paper.missingPages, paper.failedPages,
    (paper.pages||[]).filter(x=>x.status==="FAILED" || x.error).map(x=>x.page)];
  return [...new Set(pages.filter(Array.isArray).flat().map(Number)
    .filter(n=>Number.isInteger(n)&&n>0))].sort((a,b)=>a-b);
}

export const types = {
  review:"文献综述",graph:"引用图谱",future:"未来方向",future_work:"未来方向",
  writing:"写作成果",write:"写作成果",translation:"论文翻译",chart:"数据图表",
  architecture:"方法架构图",draft:"核验草稿",verify_scope:"进展核验",ask:"文献问答",compare:"多文对比",
};
export const creationTab = type => ({
  review:"analysis",graph:"analysis",future:"analysis",future_work:"analysis",
  translation:"reader",chart:"plots",architecture:"plots",draft:"writing",
  writing:"writing",write:"writing",verify_scope:"analysis",ask:"ask",compare:"ask",
})[type] || "workbench";
export function taskTitle(row) {
  return row.title || row.input?.topic || row.input?.question || row.input?.objective ||
    row.input?.title || row.input?.filename || types[row.type] || row.step || "科研任务";
}
export function nextStep(row) {
  if(row.draftId) return {tab:"writing",label:"继续写作"};
  const r=row.result || {};
  const reason=[row.waitingFor,row.step,row.reason,row.pending?.type,r.reason,r.waitingFor,row.input?.waitingFor]
    .filter(Boolean).join(" ");
  if(row.status==="WAITING_INPUT"){
    if(/补.*全文|获取全文|FULL_?TEXT/i.test(reason))return {tab:"discovery",label:"补充全文"};
    if(/选.*(段|原句|原文)|PASSAGE|SELECT_TEXT|SELECT_ORIGIN/i.test(reason) || row.type==="future")
      return {tab:"reader",label:"选择原文"};
  }
  if(r.acquisition==="METADATA_ONLY" && r.reason!=="ARCHIVED")
    return {tab:"discovery",label:"补充全文"};
  if(["SUCCEEDED","PARTIAL","COMPLETED"].includes(row.status)){
    if(row.type==="verify_scope")return {tab:"analysis",label:"查看核验结果"};
    if(r.draftId)return {tab:"writing",label:"继续写作"};
    if(["ask","compare"].includes(row.type)&&row.result)return {tab:"ask",label:"查看回答"};
    if(row.type==="parse" && (row.input?.paperId || r.id))return {tab:"reader",label:"阅读论文"};
    if(r.id&&r.type)return {tab:"history",label:"查看成果"};
  }
  return {tab:"tasks",label:row.status==="WAITING_INPUT"?"核对待办":"查看任务"};
}

const order = (a,b) => Number(b.revision||1)-Number(a.revision||1);
function uniqVersions(items) {
  const versions=new Map();
  for(const item of items)if(!versions.has(item.revision||1))versions.set(item.revision||1,item);
  return [...versions.values()].sort(order);
}
export function mergeRevisions(row, older) {
  return uniqVersions([...row.versions,...older.filter(a=>a.id===row.item.id &&
    Number(a.revision)>0 && Number(a.revision)<Number(row.item.revision))]);
}
export function historyRows(artifacts,tasks,drafts) {
  const links=new Map(), groups=new Map(), rows=[];
  function link(id,task){
    if(!id||!task)return;
    if(!links.has(id))links.set(id,new Set());
    links.get(id).add(task);
  }
  for(const task of tasks){
    const r=task.result||{};
    link(r.id,task.id);
    for(const a of Array.isArray(r.artifacts)?r.artifacts:[])
      link(typeof a==="string"?a:a?.id||a?.artifactId,task.id);
    if(task.type==="verify_scope"&&["SUCCEEDED","PARTIAL","COMPLETED"].includes(task.status))
      rows.push({key:"run/"+task.id,item:task,type:"verify_scope",title:taskTitle(task),
        date:dated(task),tasks:[task.id],kind:"run"});
  }
  for(const a of artifacts){
    if(!a.id)continue;
    if(!groups.has(a.id))groups.set(a.id,[]);
    groups.get(a.id).push(a);
    link(a.id,a.taskId||a.runId||a.data?.taskId);
  }
  for(const [id,all] of groups){
    const versions=uniqVersions(all), item=versions[0], type=String(item.type||"other").toLowerCase();
    rows.push({key:"result/"+id,item,versions,type,title:item.title||types[type]||"科研成果",
      date:dated(item),tasks:[...(links.get(id)||[])],kind:"artifact"});
  }
  for(const d of drafts)rows.push({key:"draft/"+d.draftId,item:d,type:"draft",
    title:d.title||"核验草稿",date:dated(d),tasks:d.runId?[d.runId]:[],kind:"draft"});
  return rows.sort((a,b)=>epoch(b.date)-epoch(a.date));
}

function localDay(value){
  const d=new Date(value);
  if(!value || !Number.isFinite(d.getTime()))return "";
  return [d.getFullYear(),String(d.getMonth()+1).padStart(2,"0"),String(d.getDate()).padStart(2,"0")].join("-");
}
export function filterHistory(rows, {query="",type="",task="",from="",to=""}={}) {
  const search=query.trim().toLowerCase();
  return rows.filter(r=>{
    if(type&&r.type!==type || task&&!r.tasks.includes(task))return false;
    if(!r.title.toLowerCase().includes(search))return false;
    const day=localDay(r.date);
    return (!from || day>=from) && (!to || !!day&&day<=to);
  });
}

// Viewing an archived record must never re-enable insertion or draft autosave.
export function historyView(item) {
  const data=item.data||{}, source=data.source;
  const anchors=item.evidence || data.evidence || [];
  const hasPage=a=>Number.isInteger(Number(a?.page||a?.pageNo))&&Number(a.page||a.pageNo)>0;
  const scope=item.scopeId||data.scopeId||data.paperIds?.length||item.paperIds?.length;
  const chart=String(item.type).toLowerCase()==="chart";
  const complete=chart ? source?.versionId && source.parseRevision>0 && hasPage(source)
    : scope && Array.isArray(anchors) && anchors.length>0 && anchors.every(a=>{
      const at=a?.anchor||a;
      return hasPage(at)&&!!(at.paperId||at.versionId||at.documentId);
    });
  const locked={adoptable:false,verificationStatus:"REVIEW_REQUIRED",verified:false,
    verificationNote:complete?"历史记录仅供回看，引用前请复核。":"历史数据不完整，缺少原始范围或页码，请重新核验。"};
  return {...item,...locked,readOnly:true,incomplete:!complete,data:{...data,...locked}};
}
