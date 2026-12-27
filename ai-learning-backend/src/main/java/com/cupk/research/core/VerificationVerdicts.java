package com.cupk.research.core;

import java.util.*;

import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.ResearchOperations.stringList;

/** E10–E12. Count versions for coverage and works for scholarly independence. */
final class VerificationVerdicts {
    private VerificationVerdicts() {}

    private record Outcome(String verdict,String reason) {}
    private static final Map<String,String> GAPS=Map.ofEntries(
            Map.entry("CONDITION_UNKNOWN","核对缺失的比较条件、单位或实验设置"),
            Map.entry("DATE_UNKNOWN","核对原始问题和实验的公开时间"),
            Map.entry("SOURCE_INVALID","补齐原始来源并核对原文位置"),
            Map.entry("PAGE_FAILED","检查缺页与文字识别结果"),
            Map.entry("PAGE_TIMEOUT","关键页读取超时，重试时仅补核受影响的命题"),
            Map.entry("BATCH_FAILED","批次读取暂时失败，请重试补核未读版本"),
            Map.entry("IDENTITY_UNCERTAIN","确认候选与原论文的研究归属"),
            Map.entry("VERSION_DISAGREEMENT","核对同一研究不同版本的结果变化"),
            Map.entry("NO_DIRECT","补充能够直接核对命题的原文或实验结果"),
            Map.entry("NO_BASELINE","补充同条件下的基线记录"),
            Map.entry("CONDITION_MISMATCH","分别报告各自条件，补充同条件对照"),
            Map.entry("BOTH_DIRECTIONS","并列正反证据，核对重复实验和控制条件"),
            Map.entry("TARGET_INCOMPLETE","核对每一份指定的文献版本"),
            Map.entry("DIRECT_COUNTER","检查反证，必要时另拟命题再核验"));

    static Map<String,Object> decide(String scopeId,Map<String,Object> claim,List<Map<String,Object>> rows,String stage) {
        return decide(scopeId,claim,rows,stage,null);
    }

    // A neutral new row still contributes to coverage. Reissue the sentence and
    // its scope-bound ID only after verifying all evidence in the expanded scope.
    static Map<String,Object> decide(String scopeId,Map<String,Object> claim,List<Map<String,Object>> rows,
                                     String stage,Map<String,Object> retained) {
        var checks=new ArrayList<Map<String,Object>>();
        var evidence=new LinkedHashSet<String>();
        var supporters=new LinkedHashSet<String>();
        var opponents=new LinkedHashSet<String>();
        var confirmed=new HashSet<String>();
        var later=new HashSet<String>();
        var observations=new LinkedHashSet<String>();
        var blockers=new LinkedHashSet<String>();
        var reasons=new LinkedHashSet<String>();
        int checked=0;
        boolean mismatch=false, baselineMissing=false, invalid=false;
        String missingOrigin=null;
        for (var row:rows) {
            String id=row.get("versionId").toString(), work=row.get("workId").toString();
            var signals=stringList(row.get("signals"));
            var ids=stringList(row.get("evidenceIds"));
            var reason=row.get("reason").toString();
            boolean direct=signals.contains("FOR") || signals.contains("AGAINST");
            boolean valid=!direct || !ids.isEmpty();
            boolean complete=valid && Boolean.TRUE.equals(row.get("checked"));
            if(Boolean.TRUE.equals(row.get("originUnavailable")))missingOrigin=reason;
            if (!valid) { invalid=true; reason="SOURCE_INVALID"; }
            checks.add(Map.of("versionId",id,"checked",complete,"reason",reason,"evidenceIds",ids));
            evidence.addAll(ids);
            if(!complete) { blockers.add(reason); continue; }
            checked++;
            if(Boolean.TRUE.equals(row.get("later")))later.add(work);
            baselineMissing|="NO_BASELINE".equals(reason);
            mismatch|=signals.contains("INCOMPARABLE");
            if(signals.contains("FOR")){
                supporters.add(work);
                confirmed.add(id);
                observations.addAll(stringList(row.get("observations")));
            }
            if(signals.contains("AGAINST"))opponents.add(work);
        }

        // Only control variables constrain comparison. The outcome direction is
        // deliberately not a control: opposing results can be real counterevidence.
        if(Set.of("EFFECT","EFFICIENCY").contains(claim.get("claimType"))) {
            var actual=rows.stream().filter(r->Boolean.TRUE.equals(r.get("checked")) && r.containsKey("comparisons"))
                    .flatMap(r->VerificationProblem.rows(r,"comparisons").stream()).toList();
            if(actual.size()>1)for(String key:List.of("dataset","split","configuration","unit","metric","environment","workload")){
                var values=new HashSet<String>();
                int missing=0;
                for(var observed:actual){
                    String value=Objects.toString(observed.get(key),"").strip();
                    if(value.isBlank())missing++;
                    else values.add(value);
                }
                if(values.size()>1)mismatch=true;
                if(missing>0 && missing<actual.size())blockers.add("CONDITION_UNKNOWN");
            }
        }
        boolean exists="EXISTS".equals(claim.get("claimType"));
        String quantifier=claim.get("quantifier").toString();
        boolean universal="ALL".equals(quantifier);
        var targets=stringList(map(claim,"conditions").get("versionIds"));
        if("RELATION".equals(claim.get("claimType")) && targets.size()==2)
            targets=List.of(targets.getFirst()); // target #2 is cited, not a reciprocal requirement
        boolean mustCover=universal || "NAMED".equals(quantifier);
        boolean sufficient=!supporters.isEmpty() && (!mustCover || (!targets.isEmpty() && confirmed.containsAll(targets)));
        boolean anyExample=exists && "ANY".equals(quantifier) && sufficient;
        boolean versionConflict=!Collections.disjoint(supporters,opponents);
        Outcome outcome;
        if(invalid) outcome=new Outcome("PENDING","SOURCE_INVALID");
        else if(retained!=null && checked==rows.size())
            outcome=new Outcome(retained.get("verdict").toString(),stringList(retained.get("reasonCodes")).getFirst());
        else if(missingOrigin!=null) outcome=new Outcome("PENDING",missingOrigin);
        else if(universal && !opponents.isEmpty()) outcome=new Outcome("REFUTED","DIRECT_COUNTER");
        else if(!blockers.isEmpty() && !anyExample) outcome=new Outcome("PENDING",blockers.getFirst());
        else if(versionConflict && !anyExample) outcome=new Outcome("PENDING","VERSION_DISAGREEMENT");
        else if(mismatch && !anyExample) outcome=new Outcome("INCOMPARABLE","CONDITION_MISMATCH");
        else if(!opponents.isEmpty() && !supporters.isEmpty() && !anyExample)
            outcome=new Outcome("CONFLICT","BOTH_DIRECTIONS");
        else if(!opponents.isEmpty() && !anyExample) outcome=new Outcome("REFUTED","DIRECT_COUNTER");
        else if(sufficient) outcome=new Outcome("SUPPORTED","DIRECT_SUPPORT");
        else outcome=new Outcome("INSUFFICIENT",baselineMissing?"NO_BASELINE":
                    mustCover && !confirmed.isEmpty()?"TARGET_INCOMPLETE":"NO_DIRECT");

        reasons.add(outcome.reason());
        reasons.addAll(blockers);
        var decision=new LinkedHashMap<String,Object>();
        decision.put("claimId",claim.get("id"));
        decision.put("claimRev",claim.get("revision"));
        decision.put("stage",stage);
        decision.put("decisionRev",stage.equals("INITIAL")?1:2);
        decision.put("checks",checks);
        decision.put("verdict",outcome.verdict());
        decision.put("coverage",checked==rows.size()?"FULL":checked==0?"NONE":"PARTIAL");
        decision.put("checkedCount",checked);
        decision.put("totalCount",rows.size());
        decision.put("laterWorkCount",later.size());
        decision.put("reasonCodes",List.copyOf(reasons));
        decision.put("evidenceIds",List.copyOf(evidence));
        decision.put("gaps",reasons.stream().map(GAPS::get).filter(Objects::nonNull).distinct().toList());
        boolean adoptable=stage.equals("FINAL") && "SUPPORTED".equals(outcome.verdict())
                && !observations.isEmpty() && !evidence.isEmpty();
        decision.put("adoptable",adoptable);
        if(adoptable){
            // Never repeat the user question as a proven assertion. Use only verified observations.
            decision.put("sentence", "在本次选定的资料中，"+(anyExample?observations.getFirst():String.join(" ",observations)));
            decision.put("sentenceId",VerificationEngine.key(scopeId,claim.get("id").toString(),"sentence"));
            decision.put("sentenceRev",1);
        }
        return decision;
    }

    static Map<String,Object> summary(List<Map<String,Object>> decisions){
        var distribution=new LinkedHashMap<String,Integer>();
        for(var d:decisions)distribution.merge(d.get("verdict").toString(),1,Integer::sum);
        int count=distribution.getOrDefault("SUPPORTED",0);
        String label=distribution.size()==1?distribution.sequencedKeySet().getFirst():count>0?"PARTIAL":
                List.of("PENDING","CONFLICT","INCOMPARABLE","REFUTED","INSUFFICIENT").stream()
                    .filter(distribution::containsKey).findFirst().orElse("PENDING");
        return Map.of("verdict",label,"supported",count,"total",decisions.size(),"distribution",distribution);
    }
}
