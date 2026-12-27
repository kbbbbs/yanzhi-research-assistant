package com.cupk.research.core;

import java.util.*;

import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.ResearchOperations.stringList;
import static com.cupk.research.core.VerificationProblem.*;

/** Freeze transitions with the final review. Old reviews are never amended on read. */
final class EvidenceHistory {
    private final ResearchStore store;
    private final FrozenSources sources;
    private final String project, run, scope;
    private final Baseline initial, previous;

    private record Baseline(String run, String scope, String stage, List<Map<String,Object>> decisions) {
        Map<String,Object> match(Map<String,Object> next) {
            return decisions.stream().filter(d -> stage.equals(d.get("stage"))
                    && Objects.equals(d.get("claimId"),next.get("claimId"))
                    && Objects.equals(d.get("claimRev"),next.get("claimRev"))).findFirst().orElse(null);
        }
    }

    EvidenceHistory(ResearchStore store, FrozenSources sources, ResearchTasks.TaskContext ctx,
                    Map<String,Object> plan, int revision) {
        this.store=store;
        this.sources=sources;
        project=ctx.projectId();
        run=ctx.taskId();
        scope=required(plan,"scopeId");
        String original=Objects.toString(plan.get("initialScopeId"),scope);
        initial=load(run,original,"INITIAL",VerificationEngine.RULES,revision);
        previous=plan.get("parentRunId") instanceof String id ? parent(id) : null;
    }

    private Baseline load(String id,String scopeId,String stage,String rules,int rev) {
        var key=VerificationEngine.reviewKey(scopeId,stage,rules,rev);
        var data=store.find(project,"verification_review",key);
        if(data==null || !scopeId.equals(data.get("scopeId")) || !stage.equals(data.get("stage"))
                || !rules.equals(data.get("rules")))return null;
        return new Baseline(id,scopeId,stage,rows(data,"decisions"));
    }

    private Baseline parent(String id) {
        var task=store.find(project,"task",id);
        if(task==null || !VerificationEngine.published(task))return null;
        var result=map(task,"result");
        if(!"COMPLETE".equals(result.get("stage")) || !(result.get("scopeId") instanceof String prior)
                || !(result.get("rules") instanceof String rules) || !VerificationEngine.readableRules(rules))return null;
        return load(id,prior,"FINAL",rules,VerificationEngine.reviewRevision(task));
    }

    void freeze(Map<String,Object> decision) {
        if(initial!=null)compare(initial,decision,"evidenceChanges");
        // An unavailable old excerpt cannot be evidence of withdrawal and must
        // not prevent a fresh verification against a valid current selection.
        if(previous!=null)try {
            compare(previous,decision,"previousEvidenceChanges");
        } catch(VerificationProblem invalidPrevious) {
            decision.put("previousComparisonUnavailable",true);
        }
    }

    private void compare(Baseline from,Map<String,Object> next,String field) {
        var old=from.match(next);
        if(old==null || !(old.get("decisionRev") instanceof Number)
                || !(old.get("evidenceIds") instanceof List<?>) || !(old.get("checks") instanceof List<?>)
                || !Objects.equals(old.get("totalCount"),rows(old,"checks").size()))return;
        var prior=stringList(old.get("evidenceIds"));
        var current=stringList(next.get("evidenceIds"));
        var items=new ArrayList<Map<String,Object>>();
        int kept=prior.size();
        if(!scope.equals(from.scope()) || !prior.equals(current)){
            String claim=required(next,"claimId");
            var before=excerpts(from.run(),from.scope(),claim,prior);
            var after=excerpts(run,scope,claim,current);
            kept=0;
            for(var entry:after.entrySet()){
                if(before.containsKey(entry.getKey()))kept++;
                else items.add(change("ADDED",entry,old,before));
            }
            for(var entry:before.entrySet())
                if(!after.containsKey(entry.getKey()))items.add(change("WITHDRAWN",entry,next,after));
        }
        next.put(field,Map.of("fromRunId",from.run(),"fromScopeId",from.scope(),"fromStage",from.stage(),
                "fromDecisionRev",old.get("decisionRev"),"toScopeId",scope,"kept",kept,"items",items));
    }

    // Only the scope and its derived ID change when an excerpt is copied into S1.
    private Map<Map<String,Object>,String> excerpts(String owner,String selection,String claim,List<String> ids){
        var result=new LinkedHashMap<Map<String,Object>,String>();
        for(String id:ids){
            var payload=VerificationEngine.checkedExcerpt(store,sources,project,owner,selection,claim,id);
            payload.remove("scopeId");
            payload.remove("evidenceId");
            if(result.put(payload,id)!=null)throw stale();
        }
        return result;
    }

    private static Map<String,Object> change(String type,Map.Entry<Map<String,Object>,String> entry,
                                              Map<String,Object> other,Map<Map<String,Object>,String> peers) {
        var data=entry.getKey();
        var anchor=map(data,"anchor");
        String version=required(anchor,"versionId");
        var check=rows(other,"checks").stream().filter(r -> version.equals(r.get("versionId"))).findFirst();
        String reason;
        if(check.isEmpty())reason="ADDED".equals(type)?"VERSION_ADDED":"VERSION_REMOVED";
        else {
            var same=peers.keySet().stream().filter(p -> anchor.equals(p.get("anchor"))).toList();
            if(same.size()==1){
                var peer=same.getFirst();
                reason=!Objects.equals(data.get("direction"),peer.get("direction"))?"DIRECTION_CHANGED":
                    !Objects.equals(data.get("conditions"),peer.get("conditions"))?"CONDITIONS_CHANGED":
                    !Objects.equals(data.get("role"),peer.get("role"))?"ROLE_CHANGED":
                    !Objects.equals(data.get("quote"),peer.get("quote"))?"QUOTE_CHANGED":"SOURCE_METADATA_CHANGED";
            } else {
                // Describe known exclusion gates only. A version-level verdict
                // is never attributed to an individual excerpt as its cause.
                String gate=Objects.toString(check.get().get("reason"),"");
                reason=switch(gate){
                    case "PRIOR","SAME_WORK","NOT_TARGET","BATCH_FAILED","PAGE_TIMEOUT" -> gate;
                    default -> "ADDED".equals(type)?"INCLUDED_ON_RECHECK":"ABSENT_ON_RECHECK";
                };
            }
        }
        return Map.of("type",type,"versionId",version,"evidenceId",entry.getValue(),"reason",reason);
    }
}
