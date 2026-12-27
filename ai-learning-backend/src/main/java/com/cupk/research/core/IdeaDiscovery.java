package com.cupk.research.core;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.ResearchOperations.stringList;
import static com.cupk.research.core.VerificationProblem.*;

/** Each set of suggestions refers to a fixed, owner-selected set of readable versions. */
@Service
public class IdeaDiscovery {
    private static final String KIND="idea_discovery";
    private final ResearchStore store;
    private final FrozenSources sources;
    private final VerificationScopes verification;

    IdeaDiscovery(ResearchStore store,FrozenSources sources,VerificationScopes verification) {
        this.store=store;
        this.sources=sources;
        this.verification=verification;
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> discover(int owner,String project,Map<String,Object> input) {
        store.lockProject(project,owner);
        only(input,"paperIds");
        if(!(input.get("paperIds") instanceof List<?> ids) || ids.isEmpty() || ids.size()>100 ||
            ids.stream().anyMatch(i->!(i instanceof String s)||s.isBlank()) || new HashSet<>(ids).size()!=ids.size())
            throw invalid("请选择 1–100 份不重复的可读文献版本");
        var pins=new ArrayList<Map<String,Object>>();
        var extractor=new IdeaExtractor(sources);
        for(var id:ids) {
            var p=store.lockPaper(project,id.toString());
            if(Boolean.TRUE.equals(p.get("archived")) || !Set.of("READY","PARTIAL").contains(p.getOrDefault("status",""))
                    || rows(p,"blocks").isEmpty())throw invalid("请选择已有可读原文的在库版本");
            pins.add(Map.of("versionId",id,"workId",p.getOrDefault("workId",id),"workRev",p.getOrDefault("workRev",1),
                "parseRev",positive(p,"parseRevision"),"indexRev",required(p,"indexVersion"),"sha256",required(p,"sha256")));
            extractor.add(p);
        }
        var manifest=sources.freeze(project,pins,null);
        var record=extractor.result();
        record.put("versions",manifest.versions());
        record.put("paperIds",ids);
        record.put("fingerprints",manifest.fingerprints());
        return present(store.put(project,KIND,null,record));
    }

    public List<Map<String,Object>> list(int owner,String project) {
        store.requireProject(project,owner);
        var summaries=new ArrayList<Map<String,Object>>();
        for(var item:store.list(project,KIND)) {
            var summary=new LinkedHashMap<String,Object>();
            for(String key:List.of("id","revision","paperIds","createdAt","updatedAt"))summary.put(key,item.get(key));
            summary.put("groupCount",rows(item,"groups").size());
            summaries.add(summary);
        }
        summaries.sort(Comparator.comparing(m->required(m,"updatedAt"),Comparator.reverseOrder()));
        return summaries;
    }

    public Map<String,Object> read(int owner,String project,String id) {
        store.requireProject(project,owner);
        return present(store.get(project,KIND,id));
    }

    private static Map<String,Object> present(Map<String,Object> item) {
        var result=new LinkedHashMap<>(item);
        result.remove("fingerprints");
        return result;
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> edit(int owner,String project,String id,Map<String,Object> input) {
        store.lockProject(project,owner);
        var record=store.get(project,KIND,id);
        if(!Objects.equals(positive(input,"revision"),record.get("revision")))throw stale();
        String target=required(input,"groupId"),action=required(input,"action");
        if("CORRECT".equals(action))only(input,"revision","groupId","action","question");
        else if("LINK".equals(action))only(input,"revision","groupId","action","runId");
        else only(input,"revision","groupId","action");
        var groups=new ArrayList<>(rows(record,"groups"));
        var current=groups.stream().filter(g->target.equals(g.get("id"))).findFirst().orElseThrow(()->invalid("设想组不存在"));
        var fingerprints=map(record,"fingerprints");
        sources.freeze(project,rows(record,"versions"),fingerprints);
        if("EXCLUDED".equals(current.get("state")) && !"RESTORE".equals(action))throw invalid("请先恢复该设想");
        switch(action) {
            case "CONFIRM" -> current.put("state","CONFIRMED");
            case "EXCLUDE" -> {
                current.put("beforeExclusion",current.get("state"));
                current.put("state","EXCLUDED");
            }
            case "RESTORE" -> {
                if("EXCLUDED".equals(current.get("state")))current.put("state",current.remove("beforeExclusion"));
                else if("COVERED".equals(current.get("category")))reopen(current,current);
                else throw invalid("该设想未归入可恢复列表");
            }
            case "CORRECT" -> {
                String question=required(input,"question").strip();
                if(question.codePointCount(0,question.length())>4000)throw invalid("问题不能超过 4000 个字符");
                current.put("question",question);
                current.put("state","SUGGESTED");
                reopen(current,current);
            }
            case "SPLIT","INDEPENDENT" -> {
                var members=rows(current,"members");
                if(members.size()<2)throw invalid("当前设想只有一条原句");
                int position=groups.indexOf(current);
                groups.remove(position);
                String state="SPLIT".equals(action)?"SUGGESTED":"CONFIRMED";
                for(var member:members) {
                    var single=IdeaExtractor.group(List.of(member),state);
                    reopen(single,current);
                    single.put("previousGroupId",target);
                    groups.add(position++,single);
                }
            }
            case "LINK" -> link(project,current,required(input,"runId"));
            default -> throw invalid("未知的设想操作");
        }
        record.put("groups",groups);
        return present(store.put(project,KIND,id,record));
    }

    private static void reopen(Map<String,Object> next,Map<String,Object> previous) {
        Object parent=previous.getOrDefault("runId",previous.get("parentRunId"));
        if(parent!=null)next.put("parentRunId",parent);
        next.remove("runId");
        next.remove("scopeId");
        next.remove("verdicts");
        next.put("category","OPEN");
        next.put("gaps",IdeaExtractor.gaps(next));
    }

    private static boolean sameQuestion(Map<String,Object> claim,Map<String,Object> group) {
        if(!Objects.equals(claim.get("text"),group.get("question"))
            || !Objects.equals(claim.get("claimType"),group.get("claimType"))
            || !Objects.equals(claim.get("quantifier"),group.get("quantifier"))
            || !map(claim,"conditions").entrySet().containsAll(map(group,"conditions").entrySet()))return false;
        var expected=rows(group,"origins");
        var actual=rows(claim,"origins");
        if(actual.size()!=expected.size())return false;
        for(var origin:expected) {
            if(actual.stream().noneMatch(a->a.entrySet().containsAll(origin.entrySet())))return false;
        }
        return true;
    }

    private void link(String project,Map<String,Object> group,String runId) {
        if(!"CONFIRMED".equals(group.get("state")))throw invalid("请先确认原句与设想");
        var run=verification.snapshot(project,runId);
        if(!Set.of("SUCCEEDED","PARTIAL").contains(run.get("status")) || !Boolean.TRUE.equals(run.get("scopeValid"))
                || Boolean.TRUE.equals(run.get("readOnly")))throw invalid("仅可关联仍有效的终检结果");
        var parent=group.getOrDefault("runId",group.get("parentRunId"));
        if(parent!=null && !runId.equals(group.get("runId")) && !parent.equals(run.get("parentRunId")))
            throw invalid("设想已核验，请从前次执行新建关联核验");
        var claims=rows(run,"origins");
        if(claims.stream().noneMatch(claim->sameQuestion(claim,group)))
            throw invalid("设想与命题或原句不匹配，请从本组重新发起核验");
        // One origin can give rise to several necessary questions. A supported headline
        // cannot close that idea while one of its conditions remains unresolved.
        var anchors=rows(group,"origins");
        var matches=claims.stream().filter(claim->rows(claim,"origins").stream().anyMatch(source->
            anchors.stream().anyMatch(a->source.entrySet().containsAll(a.entrySet())))).toList();
        var decisions=rows(run,"decisions").stream().filter(d->"FINAL".equals(d.get("stage")) &&
            matches.stream().anyMatch(c->Objects.equals(c.get("claimId"),d.get("claimId")) &&
                Objects.equals(c.get("claimRev"),d.get("claimRev")))).toList();
        if(decisions.size()!=matches.size())throw invalid("该组尚未完成终检");
        var verdicts=decisions.stream().map(d->required(d,"verdict")).toList();
        boolean complete=decisions.stream().allMatch(d->"FULL".equals(d.get("coverage")));
        boolean covered="SUCCEEDED".equals(run.get("status")) && complete &&
            decisions.stream().allMatch(d->"SUPPORTED".equals(d.get("verdict")) && Boolean.TRUE.equals(d.get("adoptable")));
        var gaps=new LinkedHashSet<String>();
        for(var d:decisions)gaps.addAll(stringList(d.get("gaps")));
        boolean conflict=verdicts.contains("CONFLICT") || verdicts.contains("SUPPORTED") && verdicts.contains("REFUTED");
        String category=covered?"COVERED":conflict?"CONFLICT":
            !complete || verdicts.contains("PENDING") || "PARTIAL".equals(run.get("status"))?"INCOMPLETE":"OPEN";
        if(!covered) {
            for(var claim:matches) {
                boolean resolved=decisions.stream().anyMatch(d->d.get("claimId").equals(claim.get("claimId")) &&
                    Boolean.TRUE.equals(d.get("adoptable")) && "FULL".equals(d.get("coverage")));
                if(!resolved)gaps.add("待复核问题　"+claim.get("text"));
            }
            gaps.addAll(IdeaExtractor.gaps(group));
        }
        if(run.containsKey("parentRunId"))group.put("parentRunId",run.get("parentRunId"));
        group.put("runId",runId);
        group.put("scopeId",run.get("scopeId"));
        group.put("category",category);
        group.put("verdicts",verdicts);
        group.put("gaps",covered?List.of():List.copyOf(gaps));
    }
}
