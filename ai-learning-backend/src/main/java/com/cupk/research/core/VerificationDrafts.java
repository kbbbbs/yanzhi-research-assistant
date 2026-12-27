package com.cupk.research.core;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.util.stream.IntStream;

import static com.cupk.research.core.ResearchOperations.*;
import static com.cupk.research.core.VerificationProblem.*;
import static org.springframework.http.HttpStatus.NOT_FOUND;

/**
 * V1.1 P10 / P13. Keep verified writing out of the free-form artifact editor.
 * Project row locking, receipt writes, draft updates, bibliography and snapshots
 * all share the same database transaction. Tickets never convey access rights.
 */
@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class VerificationDrafts {
    private static final String CURRENT="verified_draft", HISTORY="draft_history";
    private static final String REFERENCES="draft_references", TICKET="draft_export";
    private static final String[] SELECTED={"claimId","claimRev","decisionRev","sentenceId","sentenceRev"};
    private final ResearchStore store;
    private final VerificationScopes scopes;
    private final FrozenSources sources;

    public VerificationDrafts(ResearchStore store, VerificationScopes scopes, FrozenSources sources){
        this.store=store;
        this.scopes=scopes;
        this.sources=sources;
    }

    private static String newId(){ return UUID.randomUUID().toString(); }
    private static String historyId(String id,int rev){ return VerificationEngine.key("draft",id,Integer.toString(rev)); }
    private static String id(Map<String,Object> data,String field){
        String value=required(data,field);
        if(value.codePointCount(0,value.length())>128)throw invalid("标识过长");
        return value;
    }
    private static String text(Map<String,Object> data,String field,int limit){
        String value=required(data,field);
        if(value.codePointCount(0,value.length())>limit)throw invalid(field+" 最长 "+limit+" 字");
        return value;
    }
    private static VerificationProblem conflict(int current){
        return new VerificationProblem(409,"REV_CONFLICT","修订或依据已变化，请保留本地修改并刷新复核",Map.of("currentRev",current));
    }
    private static Map<String,Object> fresh(String body){
        var row=new LinkedHashMap<String,Object>();
        row.put("lineId",newId());
        row.put("lineRev",1);
        row.put("text",body);
        row.put("status","UNVERIFIED");
        row.put("evidenceIds",List.of());
        return row;
    }

    public List<Map<String,Object>> list(String project,String scope) {
        return store.list(project,CURRENT).stream().filter(d->scope==null || scope.equals(d.get("scopeId")))
                .map(d->Map.of("draftId",d.get("id"),"title",d.get("title"),
                        "draftRev",d.get("revision"),"scopeId",d.get("scopeId"),
                        "updatedAt",d.get("updatedAt"),"createdAt",d.get("createdAt"),
                        "runId",Objects.toString(d.get("runId"),""))).toList();
    }

    public Map<String,Object> create(int owner,String project,String key,Map<String,Object> input){
        return scopes.once(owner,project,"drafts",key,input,()->{
            only(input,"scopeId","title","idea","abstract","body");
            var scope=id(input,"scopeId");
            var draft=new LinkedHashMap<String,Object>();
            draft.put("title",required(input,"title").strip());
            bindScope(project,scope,draft,false);
            var lines=new ArrayList<Map<String,Object>>();
            if(input.containsKey("idea"))lines.add(fresh("研究想法　"+text(input,"idea",6000)));
            if(input.containsKey("abstract"))lines.add(fresh("摘要　"+text(input,"abstract",3000)));
            if(input.containsKey("body"))lines.add(fresh(required(input,"body")));
            draft.put("lines",lines);
            draft.put("lastInsertion",List.of());
            return commit(project,draft,List.of(),List.of());
        });
    }

    private Map<String,Object> current(String project,String id,Map<String,Object> input){
        var draft=store.get(project,CURRENT,id);
        int rev=positive(draft,"revision");
        if(rev!=positive(input,"draftRev"))throw conflict(rev);
        return draft;
    }

    private DraftProof refresh(String project,Map<String,Object> draft){
        var proof=new DraftProof(store,sources,project,draft);
        for(var line:rows(draft,"lines"))proof.recheck(line);
        return proof;
    }

    private static List<Map<String,Object>> references(Map<String,Object> draft){
        return DraftExport.bibliography(rows(draft,"lines"));
    }

    private static Map<String,Object> view(Map<String,Object> draft,boolean details,int latest){
        var lines=new ArrayList<Map<String,Object>>();
        var disabled=new LinkedHashSet<>(stringList(draft.get("invalidatedLineIds")));
        for(var line:rows(draft,"lines")){
            var stored=new LinkedHashMap<>(line);
            stored.keySet().retainAll(Set.of("lineId","lineRev","text","kind","status","evidenceIds","figure"));
            if("INVALIDATED".equals(line.get("status")))disabled.add(required(line,"lineId"));
            lines.add(stored);
        }
        var refs=references(draft);
        var result=new LinkedHashMap<String,Object>();
        result.put("draftId",draft.get("id"));
        result.put("draftRev",draft.get("revision"));
        result.put("scopeId",draft.get("scopeId"));
        result.put("lines",lines);
        result.put("insertedLineIds",draft.get("insertedLineIds"));
        result.put("invalidatedLineIds",List.copyOf(disabled));
        result.put("referenceIds",refs.stream().map(r->r.get("workId")).toList());
        if(details){
            result.put("title",draft.get("title"));
            if(draft.containsKey("copyOf"))result.put("copyOf",draft.get("copyOf"));
            result.put("references",refs);
            result.put("revisions",IntStream.rangeClosed(1,latest).boxed().toList());
            result.put("lastInsertion",draft.get("lastInsertion"));
            result.put("reviewIssues",rows(draft,"lines").stream()
                    .filter(line->!"VERIFIED".equals(line.get("status")))
                    .map(DraftProof::reviewIssue).toList());
        }
        return result;
    }

    public Map<String,Object> read(int owner,String project,String id,Integer rev,boolean details){
        store.lockProject(project,owner);
        var draft=store.get(project,CURRENT,id);
        int latest=positive(draft,"revision");
        if(rev==null) refresh(project,draft);
        else draft=map(store.get(project,HISTORY,historyId(id,rev)),"snapshot");
        var result=view(draft,details,latest);
        if(details && rev==null)result.put("undoPreview",undoPreview(project,draft));
        return result;
    }

    private Map<String,Object> commit(String project,Map<String,Object> draft,List<String> added,List<String> invalidated){
        draft.put("insertedLineIds",added);
        draft.put("invalidatedLineIds",invalidated);
        var saved=store.put(project,CURRENT,(String)draft.get("id"),draft);
        String id=required(saved,"id");
        int rev=positive(saved,"revision");
        var history=historyId(id,rev);
        if(store.find(project,HISTORY,history)!=null)throw conflict(rev);
        store.put(project,HISTORY,history,Map.of("snapshot",saved));
        store.put(project,REFERENCES,VerificationEngine.key(history,"bibliography"),
                Map.of("draftId",id,"draftRev",rev,"entries",references(saved)));
        return view(saved,false,rev);
    }

    /** Only the question service can supply these server-reconstructed sentences. */
    Map<String,Object> insertQuestions(String project,Map<String,Object> draft,List<Map<String,Object>> facts,int index) {
        if(!draft.containsKey("id")) {
            // Keep an empty initial revision so the normal undo/history path can reverse this insertion.
            String id=required(commit(project,draft,List.of(),List.of()),"draftId");
            draft=store.get(project,CURRENT,id);
        }
        refresh(project,draft);
        var lines=new ArrayList<>(rows(draft,"lines"));
        var added=new ArrayList<String>();
        for(var fact:facts) {
            var line=new LinkedHashMap<>(fact);
            String id=newId();
            line.put("lineId",id);line.put("lineRev",1);
            lines.add(index++,line);added.add(id);
        }
        draft.put("lines",lines);
        draft.put("lastInsertion",added);
        draft.put("lastInsertionRev",positive(draft,"revision")+1);
        return commit(project,draft,added,List.of());
    }

    private static void checkSelection(Map<String,Object> selected){
        only(selected,SELECTED);
        id(selected,"claimId");
        id(selected,"sentenceId");
        positive(selected,"claimRev");
        positive(selected,"decisionRev");
        positive(selected,"sentenceRev");
    }

    public Map<String,Object> insert(int owner,String project,String id,String key,Map<String,Object> input){
        return scopes.once(owner,project,"drafts/"+id+"/insert",key,input,()->{
            only(input,"draftRev","runId","scopeId","artifactRev","afterLineId","selected");
            var draft=current(project,id,input);
            var selected=rows(input,"selected");
            if(selected.isEmpty())throw invalid("请选择终检通过的句子");
            var lines=new ArrayList<>(rows(draft,"lines"));
            int index=lines.size();
            if(input.containsKey("afterLineId")){
                String after=id(input,"afterLineId");
                var ids=lines.stream().map(l->l.get("lineId")).toList();
                index=ids.indexOf(after)+1;
                if(index==0)throw conflict(positive(draft,"revision"));
            }
            var proof=refresh(project,draft);
            boolean sameScope=id(input,"scopeId").equals(draft.get("scopeId"))
                    && id(input,"runId").equals(draft.get("runId"));
            boolean sameRev=positive(input,"artifactRev")==proof.revision();
            boolean active=sameScope && sameRev && proof.currentScope(scopes);
            var used=new HashSet<Object>();
            for(var line:lines)if(line.containsKey("selected"))used.add(map(line,"selected").get("sentenceId"));
            var rejected=new ArrayList<Map<String,Object>>();
            var added=new ArrayList<String>();
            for(var choice:selected){
            var expected=new LinkedHashMap<>(choice);
            String target=null;
            int targetRevision=0;
            if(choice.containsKey("replaceLineId") || choice.containsKey("replaceLineRev")){
                target=id(choice,"replaceLineId");
                targetRevision=positive(choice,"replaceLineRev");
                expected.remove("replaceLineId");
                expected.remove("replaceLineRev");
            }
            checkSelection(expected);
                String sentence=required(choice,"sentenceId");
            var item=active?proof.resolve(expected):null;
                String reason=!sameScope?"OUT_OF_SCOPE":!sameRev?"ARTIFACT_CHANGED":!active?"SOURCE_INVALID":
                        item==null?"NOT_VERIFIED":!used.add(sentence)?"DUPLICATE":null;
            int position=-1;
            if(reason==null && target!=null){
                position=lines.stream().map(l->l.get("lineId")).toList().indexOf(target);
                if(position<0 || positive(lines.get(position),"lineRev")!=targetRevision)
                    throw conflict(positive(draft,"revision"));
                var existing=lines.get(position);
                if(existing.containsKey("figure") || !Set.of("UNVERIFIED","INVALIDATED").contains(existing.get("status"))
                        || !item.get("text").equals(existing.get("text")))reason="REPLACEMENT_MISMATCH";
            }
                if(reason!=null){
                    rejected.add(Map.of("id",sentence,"reasonCodes",List.of(reason)));
                    continue;
                }
            var lineId=target==null?newId():target;
                item.put("lineId",lineId);
            item.put("lineRev",targetRevision+1);
            if(target!=null && lines.get(position).containsKey("kind"))item.put("kind",lines.get(position).get("kind"));
            if(target==null)lines.add(index++,item);
            else lines.set(position,item);
                added.add(lineId);
            }
            if(!rejected.isEmpty())throw new VerificationProblem(422,"NOT_ADOPTABLE",
                    "所选句子已失效或重复，本次未写入",Map.of("invalidItems",rejected));
            draft.put("lines",lines);
            draft.put("lastInsertion",added);
        draft.put("lastInsertionRev",positive(draft,"revision")+1);
            return commit(project,draft,added,List.of());
        });
    }

    public Map<String,Object> insertChart(int owner,String project,String id,String key,Map<String,Object> input) {
        return scopes.once(owner,project,"drafts/"+id+"/insert-chart",key,input,()->{
            only(input,"draftRev","chartId","chartRev","caption","afterLineId","confirmed");
            if(!Boolean.TRUE.equals(input.get("confirmed")))throw invalid("请先预览并确认图形与图注");
            var draft=current(project,id,input);
            refresh(project,draft);
            String chartId=id(input,"chartId");
            var line=ChartBinding.line(store,sources,project,draft,chartId,positive(input,"chartRev"));
            if(!required(input,"caption").equals(line.get("text")))throw invalid("图注与预览不一致，请重新确认");
            var lines=new ArrayList<>(rows(draft,"lines"));
            if(lines.stream().anyMatch(l->chartId.equals(map(l,"figure").get("chartId"))))
                throw invalid("此图版本已在稿件中");
            int index=lines.size();
            if(input.containsKey("afterLineId")){
                index=lines.stream().map(l->l.get("lineId")).toList().indexOf(id(input,"afterLineId"))+1;
                if(index==0)throw conflict(positive(draft,"revision"));
            }
            String lineId=newId();
            line.put("lineId",lineId);line.put("lineRev",1);
            lines.add(index,line);
            draft.put("lines",lines);
            draft.put("lastInsertion",List.of(lineId));
            draft.put("lastInsertionRev",positive(draft,"revision")+1);
            return commit(project,draft,List.of(lineId),List.of());
        });
    }

    public Map<String,Object> save(int owner,String project,String id,Map<String,Object> input){
        store.lockProject(project,owner);
        only(input,"draftRev","lines");
        var draft=current(project,id,input);
        var changed=editLines(draft,input);
        // Older snapshots only retained lastInsertion until the first subsequent save.
        if(!stringList(draft.get("lastInsertion")).isEmpty())
            draft.putIfAbsent("lastInsertionRev",positive(draft,"revision"));
        refresh(project,draft);
        return commit(project,draft,List.of(),changed);
    }

    /** Only the supplied source revision identifies which changes a conflicting local edit made.
     * No server proof, revision metadata or undo record can be supplied by the caller. */
    public Map<String,Object> copy(int owner,String project,String id,String key,Map<String,Object> input){
        return scopes.once(owner,project,"drafts/"+id+"/copy",key,input,()->{
            only(input,"draftRev","title","scopeId","lines");
            int rev=positive(input,"draftRev");
            var original=store.get(project,CURRENT,id);
            if(rev>positive(original,"revision"))throw new ResponseStatusException(NOT_FOUND);
            var source=map(store.get(project,HISTORY,historyId(id,rev)),"snapshot");
            if(!id.equals(source.get("id")) || !Objects.equals(rev,source.get("revision")))throw stale();
            String priorScope=required(source,"scopeId");
            String scope=input.containsKey("scopeId")?id(input,"scopeId"):priorScope;
            boolean switched=!scope.equals(priorScope);
            var draft=new LinkedHashMap<String,Object>();
            if(switched)bindScope(project,scope,draft,true);
            else copyBinding(source,draft);
            String title=required(source,"title");
            draft.put("title",input.containsKey("title")?text(input,"title",200).strip():title+" · 副本");
            draft.put("copyOf",Map.of("draftId",id,"draftRev",rev,"scopeId",priorScope,"title",title));
            draft.put("lastInsertion",List.of());
            if(input.containsKey("lines"))editLines(source,input);
            var lines=rows(source,"lines");
            for(var line:lines){
                line.put("lineId",newId());
                line.put("lineRev",1);
                if(switched && "VERIFIED".equals(line.get("status"))){
                    line.put("scopeChanged",true);
                    DraftProof.invalidate(line);
                }
            }
            draft.put("lines",lines);
            refresh(project,draft);
            var invalidated=lines.stream().filter(line->"INVALIDATED".equals(line.get("status")))
                    .map(line->required(line,"lineId")).toList();
            return commit(project,draft,List.of(),invalidated);
        });
    }

    private static void copyBinding(Map<String,Object> source,Map<String,Object> target) {
        for(String key:List.of("scopeId","runId","planId","questionVersions"))
            if(source.containsKey(key))target.put(key,source.get(key));
    }

    private void bindScope(String project,String scope,Map<String,Object> draft,boolean allowQuestion) {
        var plan=store.list(project,"verification_plan").stream()
                .filter(p->scope.equals(p.get("scopeId")) && map(p,"receipt").containsKey("runId"))
                .findFirst();
        if(plan.isPresent()){
            draft.put("scopeId",scope);
            draft.put("planId",plan.get().get("id"));
            draft.put("runId",map(plan.get(),"receipt").get("runId"));
        } else if(allowQuestion){
            var question=store.list(project,CURRENT).stream()
                    .filter(d->scope.equals(d.get("scopeId")) && d.containsKey("questionVersions"))
                    .findFirst().orElseThrow(()->new ResponseStatusException(NOT_FOUND));
            copyBinding(question,draft);
        } else throw new ResponseStatusException(NOT_FOUND);
    }

    private static List<String> editLines(Map<String,Object> draft,Map<String,Object> input) {
        var previous=byId(draft);
        var changed=new ArrayList<String>();
        var lines=new ArrayList<Map<String,Object>>();
        for(var next:rows(input,"lines")){
            only(next,"lineId","lineRev","text","kind");
            String value=required(next,"text");
            String kind=next.containsKey("kind")?required(next,"kind"):null;
            if(kind!=null && !Set.of("BODY","CAPTION").contains(kind))throw invalid("行类型只能是正文或图注");
            if(!next.containsKey("lineId") && !next.containsKey("lineRev")){
                var added=fresh(value);
                if(kind!=null)added.put("kind",kind);
                lines.add(added);
                continue;
            }
            String lineId=id(next,"lineId");
            var row=previous.remove(lineId);
            if(row==null)throw invalid("句子编号不存在或重复");
            int rev=positive(row,"lineRev");
            if(positive(next,"lineRev")!=rev)throw conflict(positive(draft,"revision"));
            boolean wordingChanged=!value.equals(row.get("text"));
            boolean kindChanged=kind!=null && !kind.equals(row.getOrDefault("kind","BODY"));
            if(kindChanged && row.containsKey("figure"))throw invalid("带图的图注不可改为正文，请移除后另建正文");
            if(wordingChanged && "VERIFIED".equals(row.get("status"))){
                DraftProof.invalidate(row);
                changed.add(lineId);
            }
            if(wordingChanged)row.put("text",value);
            if(kindChanged)row.put("kind",kind);
            if(wordingChanged || kindChanged)row.put("lineRev",rev+1);
            lines.add(row);
        }
        draft.put("lines",lines);
        return changed;
    }

    private record UndoItem(String id,String action,String originalText,String text,Map<String,Object> before) {
        boolean reversible(){return action.equals("REMOVE") || action.equals("RESTORE");}
        Map<String,Object> preview(){
            return Map.of("lineId",id,"action",action,"originalText",originalText,"text",text);
        }
    }

    private static Map<String,Map<String,Object>> byId(Map<String,Object> draft){
        var result=new LinkedHashMap<String,Map<String,Object>>();
        for(var row:rows(draft,"lines"))result.put(required(row,"lineId"),row);
        return result;
    }

    /** Derive the inverse operation from immutable server history, never from submitted text. */
    private List<UndoItem> undoItems(String project,Map<String,Object> draft) {
        var ids=stringList(draft.get("lastInsertion"));
        if(ids.isEmpty())return List.of();
        String id=required(draft,"id");
        int current=positive(draft,"revision");
        int revision=draft.containsKey("lastInsertionRev")?positive(draft,"lastInsertionRev"):current;
        if(revision<2 || revision>current)throw conflict(current);
        var inserted=map(store.get(project,HISTORY,historyId(id,revision)),"snapshot");
        if(!ids.equals(stringList(inserted.get("insertedLineIds"))))throw conflict(current);
        var previous=byId(map(store.get(project,HISTORY,historyId(id,revision-1)),"snapshot"));
        var initial=byId(inserted);
        var latest=byId(draft);
        var items=new ArrayList<UndoItem>();
        for(String key:ids){
            var atInsertion=initial.get(key);
            if(atInsertion==null)throw conflict(current);
            var now=latest.get(key);
            var before=previous.get(key);
            String action;
            if(now==null)action="ALREADY_REMOVED";
            else if(!now.get("lineRev").equals(atInsertion.get("lineRev"))
                    || !now.get("text").equals(atInsertion.get("text")))action="KEEP_EDIT";
            else action=before==null?"REMOVE":"RESTORE";
            items.add(new UndoItem(key,action,required(atInsertion,"text"),now==null?"":required(now,"text"),before));
        }
        return items;
    }

    private Map<String,Object> undoPreview(String project,Map<String,Object> draft) {
        var items=undoItems(project,draft);
        return Map.of("canUndo",items.stream().anyMatch(UndoItem::reversible),
                "changedSinceInsert",draft.containsKey("lastInsertionRev")
                        && positive(draft,"lastInsertionRev")<positive(draft,"revision"),
                "items",items.stream().map(UndoItem::preview).toList());
    }

    public Map<String,Object> undo(int owner,String project,String id,String key,Map<String,Object> input) {
        return scopes.once(owner,project,"drafts/"+id+"/undo",key,input,()->{
            only(input,"draftRev","confirmed");
            if(!Boolean.TRUE.equals(input.get("confirmed")))throw invalid("请先确认撤销差异");
            var draft=current(project,id,input);
            var actions=new HashMap<String,UndoItem>();
            for(var item:undoItems(project,draft))if(item.reversible())actions.put(item.id(),item);
            if(actions.isEmpty())throw invalid("没有可撤销的写入，已保留手改");
            var lines=new ArrayList<Map<String,Object>>();
            for(var row:rows(draft,"lines")){
                var action=actions.get(row.get("lineId"));
                if(action==null)lines.add(row);
                else if(action.action().equals("RESTORE")){
                    var restored=new LinkedHashMap<>(action.before());
                    if("VERIFIED".equals(restored.get("status")))throw conflict(positive(draft,"revision"));
                    restored.put("lineRev",positive(row,"lineRev")+1);
                    lines.add(restored);
                }
            }
            draft.put("lines",lines);
            draft.put("lastInsertion",List.of());
            draft.remove("lastInsertionRev");
            refresh(project,draft);
            return commit(project,draft,List.of(),List.of());
        });
    }

    private String fingerprint(Map<String,Object> draft,String mode){
        return sources.digest(List.of(mode,draft.get("scopeId"),draft.get("title"),draft.get("lines")));
    }

    public Map<String,Object> preflight(int owner,String project,String id,String key,Map<String,Object> input){
        return scopes.once(owner,project,"drafts/"+id+"/preflight",key,input,()->{
            only(input,"draftRev","mode");
            var draft=current(project,id,input);
            int rev=positive(draft,"revision");
            String mode=required(input,"mode");
            if(!Set.of("WORK","VERIFIED").contains(mode))throw invalid("请选择工作稿或核验稿");
            refresh(project,draft);
            var result=new LinkedHashMap<>(DraftExport.preview(rows(draft,"lines"),mode));
            result.put("draftRev",rev);
            result.put("mode",mode);
            if(Boolean.TRUE.equals(result.get("downloadable"))){
                var token=store.put(project,TICKET,null,Map.of("owner",owner,"draftId",id,"draftRev",rev,
                        "mode",mode,"fingerprint",fingerprint(draft,mode)));
                result.put("ticket",token.get("id"));
            }
            return result;
        });
    }

    public record Download(String filename,String text){}

    public Download download(int owner,String project,String id,String ticket){
        store.lockProject(project,owner);
        var permission=store.get(project,TICKET,ticket);
        if(!id.equals(permission.get("draftId")) || !Objects.equals(owner,permission.get("owner")))
            throw new ResponseStatusException(NOT_FOUND);
        var draft=current(project,id,permission);
        String mode=required(permission,"mode");
        refresh(project,draft);
        int rev=positive(draft,"revision");
        if(!fingerprint(draft,mode).equals(permission.get("fingerprint")))throw conflict(rev);
        var markdown=DraftExport.markdown(required(draft,"title"),required(draft,"scopeId"),rows(draft,"lines"),mode,
                figure->ChartBinding.inline(store,project,figure));
        return new Download("research-"+mode.toLowerCase(Locale.ROOT)+"-v"+rev+".md",markdown);
    }
}
