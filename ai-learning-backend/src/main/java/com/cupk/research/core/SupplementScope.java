package com.cupk.research.core;

import java.util.*;
import static com.cupk.research.core.ResearchOperations.*;
import static com.cupk.research.core.VerificationProblem.*;
import static com.cupk.research.core.VerificationEngine.key;

/** Append-only, run-owned S1. The confirmed plan and all S0 excerpts remain addressable. */
final class SupplementScope {
    private final ResearchStore store;
    private final FrozenSources sources;
    private final ResearchTasks.TaskContext ctx;
    private final String project,original,scope;
    final Map<String,Object> plan;

    SupplementScope(ResearchStore store,FrozenSources sources,ResearchTasks.TaskContext ctx,
                    Map<String,Object> base,List<Map<String,Object>> additions) {
        this.store=store;
        this.sources=sources;
        this.ctx=ctx;
        project=ctx.projectId();
        original=required(base,"scopeId");
        scope=key(original,ctx.taskId(),"S1");
        String id=key(scope,"manifest");
        var requested=new ArrayList<>(rows(base,"versions"));
        requested.addAll(additions);
        var previous=store.find(project,"verification_plan",id);
        if(previous!=null) {
            if(!requested.equals(previous.get("versions")) || !scope.equals(previous.get("scopeId"))
                    || !ctx.taskId().equals(map(previous,"receipt").get("runId")))throw stale();
            sources.freeze(project,requested,map(previous,"fingerprints"));
            plan=previous;
            return;
        }
        var frozen=sources.freeze(project,requested,null);
        if(!frozen.fingerprints().entrySet().containsAll(map(base,"fingerprints").entrySet()))throw stale();
        var next=new LinkedHashMap<>(base);
        next.put("initialScopeId",original);
        next.put("initialVersions",base.get("versions"));
        next.put("scopeId",scope);
        next.put("versions",frozen.versions());
        next.put("fingerprints",frozen.fingerprints());
        next.put("preparation",frozen.preparation());
        ctx.current();
        plan=store.put(project,"verification_plan",id,next);
    }

    // Re-key validated excerpts for S1. No evidence URL for one scope can stand in for another.
    private String copyEvidence(String claim,String id,String version) {
        var record=store.get(project,VerificationEngine.EVIDENCE,id);
        var data=new LinkedHashMap<>(map(record,"payload"));
        if(!ctx.taskId().equals(record.get("runId")) || !original.equals(data.get("scopeId"))
                || !version.equals(map(data,"anchor").get("versionId"))
                || !id.equals(data.remove("evidenceId")) || !id.equals(key(original,claim,sources.digest(data))))throw stale();
        data.put("scopeId",scope);
        String nextId=key(scope,claim,sources.digest(data));
        data.put("evidenceId",nextId);
        var saved=store.find(project,VerificationEngine.EVIDENCE,nextId);
        if(saved==null)store.put(project,VerificationEngine.EVIDENCE,nextId,Map.of("runId",ctx.taskId(),"payload",data));
        else if(!ctx.taskId().equals(saved.get("runId")) || !data.equals(saved.get("payload")))throw stale();
        return nextId;
    }

    void reuse(String version) {
        ctx.current();
        String rules=VerificationEngine.RULES;
        String id=key(scope,version,rules);
        if(store.find(project,"verification_slice",id)!=null)return;
        var prior=store.get(project,"verification_slice",key(original,version,rules));
        if(!original.equals(prior.get("scopeId")) || !version.equals(prior.get("versionId")))throw stale();
        var findings=new ArrayList<Map<String,Object>>();
        for(var row:rows(prior,"findings")){
            var copy=new LinkedHashMap<>(row);
            String claim=required(map(row,"trace"),"claimId");
            copy.put("evidenceIds",stringList(row.get("evidenceIds")).stream()
                    .map(e->copyEvidence(claim,e,version)).toList());
            findings.add(copy);
        }
        store.put(project,"verification_slice",id,Map.of("scopeId",scope,"versionId",version,"rules",rules,
                "attempt",ctx.attempt(),"findings",findings,"checkedAt",prior.get("checkedAt"),"reusedFrom",original));
    }
}
