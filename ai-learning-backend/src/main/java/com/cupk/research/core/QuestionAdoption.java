package com.cupk.research.core;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static com.cupk.research.core.ResearchOperations.*;
import static com.cupk.research.core.VerificationProblem.*;
import static org.springframework.http.HttpStatus.NOT_FOUND;

/** P07.07. Preview never modifies a manuscript. Confirmation re-resolves every fact under the project lock. */
@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class QuestionAdoption {
    private static final String PREVIEW="question_preview", NOTE="question_note";
    private final ResearchStore store;
    private final VerificationScopes scopes;
    private final FrozenSources sources;
    private final VerificationDrafts drafts;

    public QuestionAdoption(ResearchStore store,VerificationScopes scopes,FrozenSources sources,VerificationDrafts drafts) {
        this.store=store;this.scopes=scopes;this.sources=sources;this.drafts=drafts;
    }

    private Map<String,Object> answer(int owner,String project,String id,int rev,boolean saving) {
        var task=store.get(project,"task",id);
        if(!Objects.equals(task.get("ownerId"),owner))throw new ResponseStatusException(NOT_FOUND);
        QuestionProof.checkTask(task,rev,saving);
        return task;
    }

    private static VerificationProblem conflict(int rev) {
        return new VerificationProblem(409,"REV_CONFLICT","目标草稿或插入位置已更新，请重新预览。",Map.of("currentRev",rev));
    }

    private Map<String,Object> target(String project,Map<String,Object> task,Map<String,Object> request) {
        String id=required(request,"draftId");
        int revision=nonnegative(request,"draftRev");
        if("NEW".equals(id)) {
            if(revision!=0 || request.containsKey("afterLineId"))throw invalid("新草稿请使用初始版本并省略插入位置");
            String title=request.containsKey("title")?required(request,"title").strip():"问答草稿";
            if(title.codePointCount(0,title.length())>200)throw invalid("草稿标题最长 200 字");
            var versions=stringList(map(task,"input").get("paperIds"));
            var scopeId=VerificationEngine.key("question-scope",required(task,"id"),task.get("revision").toString());
            return new LinkedHashMap<>(Map.of("title",title,"scopeId",scopeId,"runId",task.get("id"),
                    "questionVersions",versions,"lines",List.of(),"lastInsertion",List.of()));
        }
        var draft=store.get(project,"verified_draft",id);
        if(revision!=positive(draft,"revision"))throw conflict(positive(draft,"revision"));
        return draft;
    }

    private record Insertion(Map<String,Object> draft,List<Map<String,Object>> lines,int position) {}

    private Insertion resolve(int owner,String project,String taskId,Map<String,Object> input) {
        only(input,"taskRev","draftId","draftRev","selected","afterLineId","title");
        int taskRev=positive(input,"taskRev");
        var task=answer(owner,project,taskId,taskRev,false);
        var draft=target(project,task,input);
        var existing=rows(draft,"lines");
        int position=existing.size();
        if(input.containsKey("afterLineId")) {
            position=existing.stream().map(row->row.get("lineId")).toList().indexOf(required(input,"afterLineId"))+1;
            if(position==0)throw conflict(positive(draft,"revision"));
        }
        var used=new HashSet<Object>();
        for(var line:existing)used.add(map(line,"selected").get("sentenceId"));
        var proof=new QuestionProof(store,sources,project,draft);
        var lines=new ArrayList<Map<String,Object>>();
        for(var choice:rows(input,"selected")) {
            var selection=QuestionProof.selection(taskId,taskRev,choice);
            if(!used.add(selection.get("sentenceId")))throw QuestionProof.denied();
            lines.add(proof.resolve(selection));
        }
        if(lines.isEmpty())throw QuestionProof.denied();
        return new Insertion(draft,lines,position);
    }

    public Map<String,Object> preview(int owner,String project,String taskId,Map<String,Object> input) {
        store.lockProject(project,owner);
        var plan=resolve(owner,project,taskId,input);
        var ticket=store.put(project,PREVIEW,null,Map.of("owner",owner,"taskId",taskId,
                "request",input,"digest",sources.digest(plan.lines())));
        return Map.of("previewId",ticket.get("id"),"taskId",taskId,"taskRev",input.get("taskRev"),
                "draftId",input.get("draftId"),"draftRev",input.get("draftRev"),"title",plan.draft().get("title"),
                "scopeId",plan.draft().get("scopeId"),"lines",plan.lines(),"position",plan.position());
    }

    public Map<String,Object> apply(int owner,String project,String taskId,String key,Map<String,Object> input) {
        return scopes.once(owner,project,"questions/"+taskId+"/apply",key,input,()->{
            only(input,"previewId");
            String id=required(input,"previewId");
            var ticket=store.get(project,PREVIEW,id);
            if(!taskId.equals(ticket.get("taskId")) || !Objects.equals(owner,ticket.get("owner")))
                throw new ResponseStatusException(NOT_FOUND);
            if(ticket.containsKey("appliedDraftId"))
                throw new VerificationProblem(409,"ALREADY_APPLIED","此预览已经写入，请打开目标草稿。");
            var plan=resolve(owner,project,taskId,map(ticket,"request"));
            if(!sources.digest(plan.lines()).equals(ticket.get("digest")))throw QuestionProof.changed();
            var result=drafts.insertQuestions(project,plan.draft(),plan.lines(),plan.position());
            ticket.put("appliedDraftId",result.get("draftId"));
            store.put(project,PREVIEW,id,ticket);
            return result;
        });
    }

    public Map<String,Object> save(int owner,String project,String taskId,String key,Map<String,Object> input) {
        return scopes.once(owner,project,"questions/"+taskId+"/save",key,input,()->{
            only(input,"taskRev");
            int revision=positive(input,"taskRev");
            var task=answer(owner,project,taskId,revision,true);
            var result=map(task,"result");
            var reasons=new LinkedHashSet<String>();
            for(var check:rows(result,"claimChecks")) {
                if(!Boolean.TRUE.equals(check.get("accepted"))) {
                    String reason=Objects.toString(check.get("message"),"").strip();
                    if(!reason.isEmpty())reasons.add(reason);
                } else if(map(check,"anchor").isEmpty() || !Boolean.TRUE.equals(check.get("adoptable")))
                    reasons.add("原句缺少可采用的唯一出处。");
            }
            if(reasons.isEmpty() && "ANSWERED".equals(result.get("status")))throw invalid("本次回答没有未解项");
            if(reasons.isEmpty())reasons.add("所选资料仍有未通过原文核对的内容。");
            String note=VerificationEngine.key(NOTE,taskId,Integer.toString(revision));
            var old=store.find(project,NOTE,note);
            if(old!=null)return old;
            var source=map(task,"input");
            return store.put(project,NOTE,note,Map.of("question",required(source,"question"),"reasons",List.copyOf(reasons),
                    "taskId",taskId,"taskRev",revision,"paperIds",stringList(source.get("paperIds")),
                    "missingPaperIds",stringList(result.get("missingPaperIds"))));
        });
    }

    public List<Map<String,Object>> list(int owner,String project) {
        store.requireProject(project,owner);
        return store.list(project,NOTE);
    }
}
