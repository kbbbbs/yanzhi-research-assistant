package com.cupk.research.core;

import java.util.*;

import static com.cupk.research.core.VerificationProblem.*;

/** Only explicit, revision-checked choices change membership. Reading preference is independent. */
public final class WorkVersions {
    private WorkVersions() {}

    public static Map<String,Object> resolve(ResearchStore store, int owner, String project, String id,
                                              Map<String,Object> request) {
        store.lockProject(project,owner);
        return decide(store,project,id,request);
    }

    private static String work(Map<String,Object> paper) {
        return Objects.toString(paper.getOrDefault("workId",paper.get("id")));
    }

    private static String id(Map<String,Object> paper) {
        return paper.get("id").toString();
    }

    private static int revision(Map<String,Object> paper) {
        return ((Number)paper.getOrDefault("workRev",1)).intValue();
    }

    private static Map<String,Object> decide(ResearchStore store, String project, String id, Map<String,Object> request) {
        only(request,"decision","candidateId","expectedRevision","expectedCandidateRevision","preferredVersionId");
        String otherId=required(request,"candidateId"), decision=required(request,"decision");
        if (otherId.equals(id) || !Set.of("KEEP_BOTH","PREFER_EXISTING","PREFER_NEW","INDEPENDENT").contains(decision))
            throw invalid("请选择另一份文献并确认归属");
        var paper=store.lockPaper(project,id);
        var candidate=store.lockPaper(project,otherId);
        if (Boolean.TRUE.equals(paper.get("archived")) || Boolean.TRUE.equals(candidate.get("archived")))
            throw invalid("已归档文献不能修改归属");
        if (!Objects.equals(positive(request,"expectedRevision"),paper.get("revision"))
                || !Objects.equals(positive(request,"expectedCandidateRevision"),candidate.get("revision"))) throw stale();
        String left=work(paper), right=work(candidate);
        boolean independent=decision.equals("INDEPENDENT");
        if (independent && request.containsKey("preferredVersionId")) throw invalid("独立研究无需指定共同首选");
        if (independent && !left.equals(right)) {
            paper.put("duplicateDecision",decision);
            paper.put("matchedVersionId",otherId);
            return store.put(project,"paper",id,paper);
        }
        var group=new LinkedHashMap<String,Map<String,Object>>();
        group.put(id,paper);
        group.put(otherId,candidate);
        for (var row:store.listPaperSummaries(project)) {
            if (group.containsKey(id(row)) || Boolean.TRUE.equals(row.get("archived"))) continue;
            if (work(row).equals(left) || work(row).equals(right)) {
                var member=store.lockPaper(project,id(row));
                if (!Boolean.TRUE.equals(member.get("archived"))) group.put(id(member),member);
            }
        }
        String preferred=decision.equals("PREFER_NEW") ? id : otherId;
        if (request.containsKey("preferredVersionId")) {
            var requested=required(request,"preferredVersionId");
            if (!Set.of(id,otherId).contains(requested) || (!decision.equals("KEEP_BOTH") && !preferred.equals(requested)))
                throw invalid("首选版本与决定不一致");
            preferred=requested;
        }
        boolean membershipChanged = independent || !left.equals(right);
        int nextRev=group.values().stream().mapToInt(WorkVersions::revision).max().orElseThrow() + (membershipChanged?1:0);
        paper.put("duplicateDecision",decision);
        paper.put("matchedVersionId",otherId);
        Map<String,Object> updated=null;
        for (var member:group.values()) {
            boolean detached=independent && id(member).equals(id);
            member.put("workId",detached ? UUID.randomUUID().toString() : right);
            member.put("workRev",nextRev);
            member.put("preferred",detached || preferred.equals(id(member)));
            var saved=store.put(project,"paper",id(member),member);
            if (id(member).equals(id)) updated=saved;
        }
        return updated;
    }
}
