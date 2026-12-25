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
                        "draftRev",d.get("revision"),"scopeId",d.get("scopeId"))).toList();
    }

    public Map<String,Object> create(int owner,String project,String key,Map<String,Object> input){
        return scopes.once(owner,project,"drafts",key,input,()->{
            only(input,"scopeId","title","idea","abstract","body");
            var scope=id(input,"scopeId");
            var plan=store.list(project,"verification_plan").stream()
                    .filter(p->scope.equals(p.get("scopeId")) && map(p,"receipt").containsKey("runId"))
                    .findFirst().orElseThrow(()->new ResponseStatusException(NOT_FOUND));
            var draft=new LinkedHashMap<String,Object>();
            draft.put("title",required(input,"title").strip());
            draft.put("scopeId",scope);
            draft.put("planId",plan.get("id"));
            draft.put("runId",map(plan,"receipt").get("runId"));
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
        var ordered=new LinkedHashMap<String,Map<String,Object>>();
        for(var row:rows(draft,"lines")){
            if(!"VERIFIED".equals(row.get("status")))continue;
            for(var src:rows(row,"sources")){
                String work=required(src,"workId");
                var title=Objects.toString(src.get("title"),"");
                if(title.isBlank())title=Objects.toString(src.get("filename"),work);
                ordered.putIfAbsent(work,Map.of("workId",work,"title",title));
            }
        }
        return List.copyOf(ordered.values());
    }

    private static Map<String,Object> view(Map<String,Object> draft,boolean details,int latest){
        var lines=new ArrayList<Map<String,Object>>();
        var disabled=new LinkedHashSet<>(stringList(draft.get("invalidatedLineIds")));
        for(var line:rows(draft,"lines")){
            var stored=new LinkedHashMap<>(line);
            stored.keySet().retainAll(Set.of("lineId","lineRev","text","status","evidenceIds"));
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
            result.put("references",refs);
            result.put("revisions",IntStream.rangeClosed(1,latest).boxed().toList());
            result.put("lastInsertion",draft.get("lastInsertion"));
        }
        return result;
    }

    public Map<String,Object> read(int owner,String project,String id,Integer rev,boolean details){
        store.lockProject(project,owner);
        var draft=store.get(project,CURRENT,id);
        int latest=positive(draft,"revision");
        if(rev==null) refresh(project,draft);
        else draft=map(store.get(project,HISTORY,historyId(id,rev)),"snapshot");
        return view(draft,details,latest);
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
                checkSelection(choice);
                String sentence=required(choice,"sentenceId");
                var item=active?proof.resolve(choice):null;
                String reason=!sameScope?"OUT_OF_SCOPE":!sameRev?"ARTIFACT_CHANGED":!active?"SOURCE_INVALID":
                        item==null?"NOT_VERIFIED":!used.add(sentence)?"DUPLICATE":null;
                if(reason!=null){
                    rejected.add(Map.of("id",sentence,"reasonCodes",List.of(reason)));
                    continue;
                }
                var lineId=newId();
                item.put("lineId",lineId);
                item.put("lineRev",1);
                lines.add(index++,item);
                added.add(lineId);
            }
            if(!rejected.isEmpty())throw new VerificationProblem(422,"NOT_ADOPTABLE",
                    "所选句子已失效或重复，本次未写入",Map.of("invalidItems",rejected));
            draft.put("lines",lines);
            draft.put("lastInsertion",added);
            return commit(project,draft,added,List.of());
        });
    }

    public Map<String,Object> save(int owner,String project,String id,Map<String,Object> input){
        store.lockProject(project,owner);
        only(input,"draftRev","lines");
        var draft=current(project,id,input);
        var previous=new LinkedHashMap<String,Map<String,Object>>();
        for(var row:rows(draft,"lines"))previous.put(required(row,"lineId"),row);
        var changed=new ArrayList<String>();
        var lines=new ArrayList<Map<String,Object>>();
        for(var next:rows(input,"lines")){
            only(next,"lineId","lineRev","text");
            String value=required(next,"text");
            if(!next.containsKey("lineId") && !next.containsKey("lineRev")){
                lines.add(fresh(value));
                continue;
            }
            String lineId=id(next,"lineId");
            var row=previous.remove(lineId);
            if(row==null)throw invalid("句子编号不存在或重复");
            int rev=positive(row,"lineRev");
            if(positive(next,"lineRev")!=rev)throw conflict(positive(draft,"revision"));
            if(!value.equals(row.get("text"))){
                if("VERIFIED".equals(row.get("status"))){
                    DraftProof.invalidate(row);
                    changed.add(lineId);
                }
                row.put("text",value);
                row.put("lineRev",rev+1);
            }
            lines.add(row);
        }
        draft.put("lines",lines);
        draft.put("lastInsertion",List.of());
        refresh(project,draft);
        return commit(project,draft,List.of(),changed);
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
        var markdown=DraftExport.markdown(required(draft,"title"),required(draft,"scopeId"),rows(draft,"lines"),mode);
        return new Download("research-"+mode.toLowerCase(Locale.ROOT)+"-v"+rev+".md",markdown);
    }
}
