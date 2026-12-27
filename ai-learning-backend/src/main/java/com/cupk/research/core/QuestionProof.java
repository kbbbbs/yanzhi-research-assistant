package com.cupk.research.core;

import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static com.cupk.research.core.ResearchOperations.*;
import static com.cupk.research.core.VerificationProblem.*;

/** Resolve the server's final decision, never the stream preview or the caller's wording. */
final class QuestionProof {
    private final ResearchStore store;
    private final FrozenSources sources;
    private final String project,scope;
    private final Map<String,Object> plan;
    private final Set<String> questionVersions;
    private final Map<String,Map<String,Object>> tasks=new HashMap<>();
    private final Map<String,Map<String,Object>> papers=new HashMap<>();

    QuestionProof(ResearchStore store,FrozenSources sources,String project,Map<String,Object> draft) {
        this.store=store;this.sources=sources;this.project=project;this.scope=required(draft,"scopeId");
        questionVersions=new HashSet<>(stringList(draft.get("questionVersions")));
        plan=draft.containsKey("planId")?store.find(project,"verification_plan",required(draft,"planId")):null;
    }

    static VerificationProblem denied() {
        return new VerificationProblem(422,"NOT_ADOPTABLE","所选句子未通过终检、缺少原文定位、超出草稿范围或已写入。请检查选择。");
    }

    static VerificationProblem changed() {
        return new VerificationProblem(409,"REV_CONFLICT","回答或原文版本已变化，请保留选择并重新核对出处。");
    }

    static void checkTask(Map<String,Object> task,int revision,boolean saving) {
        if(!Objects.equals(revision,task.get("revision")))throw changed();
        String status=Objects.toString(task.get("status"),"");
        var result=map(task,"result");
        String answer=Objects.toString(result.get("status"),"");
        if(saving && "NO_EVIDENCE".equals(answer) && failedGeneration(result))throw denied();
        if(!"ask".equals(task.get("type")) || !(
                "SUCCEEDED".equals(status) && ("ANSWERED".equals(answer) || saving && "NO_EVIDENCE".equals(answer))
                || "PARTIAL".equals(status) && "PARTIAL".equals(answer)))throw denied();
    }

    // Older successful tasks could contain a timeout instead of a completed refusal.
    // Look only at the last attempt so a corrected response is still usable.
    private static boolean failedGeneration(Map<String,Object> result) {
        var attempts=result.containsKey("generationAttempts")
                ? rows(result,"generationAttempts") : List.<Map<String,Object>>of();
        var checks=rows(result,"claimChecks");
        if(!attempts.isEmpty()) {
            var last=attempts.getLast();
            if(Set.of("TIMED_OUT","FAILED","INVALID_RESPONSE","SOURCE_CHANGED")
                    .contains(Objects.toString(last.get("status"),"")))return true;
            if(!checks.isEmpty() && !Objects.equals(last.get("attempt"),checks.getLast().get("attempt")))
                return false;
        }
        if (!checks.isEmpty()) {
            Object attempt=attempts.isEmpty()?checks.getLast().get("attempt"):attempts.getLast().get("attempt");
            if(checks.stream().anyMatch(c -> Objects.equals(c.get("attempt"),attempt)
                    && ResearchModel.isAnswerTemplate(c.get("text"),c.get("submittedQuote"))))return true;
        }
        return !checks.isEmpty() && Set.of("GENERATION_TIMEOUT","GENERATION_FAILED","BUDGET_EXHAUSTED",
                "INVALID_JSON","INVALID_SCHEMA","SOURCE_CHANGED").contains(Objects.toString(checks.getLast().get("code"),""));
    }

    static Map<String,Object> selection(String taskId,int taskRev,Map<String,Object> ref) {
        only(ref,"attempt","claimIndex");
        int attempt=positive(ref,"attempt"),index=positive(ref,"claimIndex");
        String sentence=VerificationEngine.key("question-fact",taskId,Integer.toString(taskRev),
                Integer.toString(attempt),Integer.toString(index));
        return Map.of("questionTaskId",taskId,"taskRev",taskRev,"attempt",attempt,
                "claimIndex",index,"sentenceId",sentence);
    }

    private Map<String,Object> paper(String version) {
        return papers.computeIfAbsent(version,id->{
            if(plan!=null) {
                if(!scope.equals(plan.get("scopeId")))throw changed();
                var pin=rows(plan,"versions").stream().filter(v->id.equals(v.get("versionId")))
                        .findFirst().orElseThrow(QuestionProof::denied);
                return sources.pinned(project,plan,pin);
            }
            if(!questionVersions.contains(id))throw denied();
            var doc=store.lockPaper(project,id);
            if(Boolean.TRUE.equals(doc.get("archived")) || !Set.of("READY","PARTIAL").contains(doc.getOrDefault("status","")))
                throw changed();
            return doc;
        });
    }

    Map<String,Object> resolve(Map<String,Object> selected) {
        String taskId=required(selected,"questionTaskId");
        int rev=positive(selected,"taskRev");
        var task=tasks.computeIfAbsent(taskId,id->store.get(project,"task",id));
        checkTask(task,rev,false);
        var result=map(task,"result");
        var matches=rows(result,"claimChecks").stream()
                .filter(row->selected.get("attempt").equals(row.get("attempt"))
                        && selected.get("claimIndex").equals(row.get("claimIndex"))).toList();
        if(matches.size()!=1)throw denied();
        var check=matches.getFirst();
        if(!Boolean.TRUE.equals(check.get("accepted")) || !"ACCEPTED".equals(check.get("code"))
                || !Boolean.TRUE.equals(check.get("adoptable")) || map(check,"anchor").isEmpty())throw denied();
        var citations=rows(result,"citations");
        int number=positive(check,"citation");
        if(number>citations.size())throw denied();
        var citation=citations.get(number-1);
        String version=required(check,"paperId");
        if(!stringList(map(task,"input").get("paperIds")).contains(version)
                || !Objects.equals(number,citation.get("label")))throw denied();
        for(String key:List.of("paperId","id","parseRevision","indexVersion","documentVersion"))
            if(check.get(key)==null || !Objects.equals(check.get(key),citation.get(key)))throw denied();

        var paper=paper(version);
        for(String key:List.of("documentVersion","parseRevision","indexVersion","sourceVersion","sha256","workId","workRev"))
            if(citation.containsKey(key) && !Objects.equals(citation.get(key),paper.getOrDefault(key,
                    "workId".equals(key)?version:"workRev".equals(key)?1:"")))throw changed();

        // Chunk offsets are UTF-16. Reader anchors refer to Unicode code points in the original block.
        String text=required(citation,"text"),quote=required(check,"quote");
        int start=nonnegative(check,"quoteStart"),end=positive(check,"quoteEnd");
        if(start>=end || end>text.length() || !quote.equals(text.substring(start,end)))throw denied();
        var anchor=map(check,"anchor");
        var blocks=stringList(citation.get("sourceBlockIds"));
        if(!version.equals(anchor.get("versionId")) || !Objects.equals(citation.get("parseRevision"),anchor.get("parseRev"))
                || !Objects.equals(citation.get("blockId"),anchor.get("blockId")) && !blocks.contains(anchor.get("blockId")))
            throw denied();
        var location=Map.<String,Object>of("versionId",version,"parseRev",positive(anchor,"parseRev"),
                "blockId",required(anchor,"blockId"),"page",positive(anchor,"page"),
                "start",nonnegative(anchor,"start"),"end",positive(anchor,"end"));
        try {
            if(!quote.equals(sources.excerpt(paper,location).get("quote")))throw changed();
        } catch(VerificationProblem missing) {throw changed();}
        String evidence=VerificationEngine.key("question-source",required(selected,"sentenceId"),version,required(citation,"id"));
        var src=new LinkedHashMap<String,Object>();
        src.put("evidenceId",evidence);src.put("anchor",location);src.put("quote",quote);
        src.put("direction","FOR");src.put("scopeId",scope);src.put("paperId",version);
        src.put("page",location.get("page"));src.put("workId",paper.getOrDefault("workId",version));
        src.put("indexVersion",required(paper,"indexVersion"));src.put("sha256",required(paper,"sha256"));
        src.put("workRev",paper.getOrDefault("workRev",1));
        for(String key:List.of("title","filename","sourceVersion","documentVersion","year","author"))
            if(paper.get(key)!=null)src.put(key,paper.get(key));
        return Map.of("text",required(check,"text"),"status","VERIFIED","selected",selected,
                "evidenceIds",List.of(evidence),"sources",List.of(src));
    }

    boolean stillVerified(Map<String,Object> line,Map<String,Object> selection) {
        try {
            return line.entrySet().containsAll(resolve(selection).entrySet());
        } catch(VerificationProblem | ResponseStatusException lost) {
            return false;
        }
    }
}
