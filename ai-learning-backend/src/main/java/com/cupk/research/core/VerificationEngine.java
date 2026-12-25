package com.cupk.research.core;

import com.cupk.research.analysis.ReadingPriorities;

import java.time.Instant;
import java.util.*;
import java.nio.charset.StandardCharsets;

import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.ResearchOperations.stringList;
import static com.cupk.research.core.VerificationProblem.*;

/**
 * The plan is a server-generated, closed local workflow. The paper bodies never
 * leave this process. A completed version is the durable unit of recovery.
 */
final class VerificationEngine {
    static final String RULES="V1.1-local-4";
    static boolean readableRules(Object value) {
        return RULES.equals(value) || "V1.1-local-3".equals(value) || "V1.1-local-2".equals(value) || "V1.1-local-1".equals(value);
    }
    private static final String SLICE="verification_slice", REVIEW="verification_review";
    static final String EVIDENCE="verification_evidence";
    private static final List<String> TOOLS=List.of("prepare","select","retrieve","check","decide","finalize");
    private final ResearchStore store;
    private final FrozenSources sources;

    VerificationEngine(ResearchStore store,FrozenSources sources) {
        this.store=store;
        this.sources=sources;
    }

    static String key(String... parts) {
        return UUID.nameUUIDFromBytes(String.join("/",parts).getBytes(StandardCharsets.UTF_8)).toString();
    }

    static List<Map<String,Object>> steps(){
        var result=new ArrayList<Map<String,Object>>();
        for(int i=0;i<TOOLS.size();i++){
            result.add(Map.of("stepId","s"+(i+1),"tool",TOOLS.get(i),
                    "dependsOn",i==0?List.of():List.of("s"+i),
                    "inputs",i==0?List.of("versions","claims"):List.of("s"+i+".output"),
                    "when",i==4?"AFTER_INITIAL":"ALWAYS","onFailure",i==0?"STOP":"BLOCK_DEPENDENTS"));
        }
        return result;
    }

    private record Source(Map<String,Object> identity,Map<String,Object> date,String work,
                          Map<String,List<Map<String,Object>>> locations) {}
    private record Selection(Map<String,Source> sources,List<Map<String,Object>> starts,Set<String> ambiguous,
                             Map<String,ReadingPriorities.Origin> cues,Map<String,Set<String>> origins) {}

    /** Connected identifiers are resolved before dating any claim. A bridge cannot
     * silently overrule an explicit separation or contradictory identifiers. */
    private Set<String> reconcile(Map<String,Source> selected) {
        var groups=new ArrayList<List<String>>();
        var ambiguous=new HashSet<String>();
        for(String id:new TreeSet<>(selected.keySet())){
            var current=selected.get(id);
            var merged=new ArrayList<String>();
            merged.add(id);
            for(var iter=groups.iterator();iter.hasNext();){
                var group=iter.next();
                if(group.stream().anyMatch(item->ResearchChronology.sameWork(
                        current.identity(),selected.get(item).identity()))){
                    merged.addAll(group);
                    iter.remove();
                }
            }
            groups.add(merged);
        }
        for(var group:groups) {
            if(group.size()==1)continue;
            boolean invalid=false;
            for(int i=0;i<group.size();i++)for(int k=i+1;k<group.size();k++)
                if(ResearchChronology.incompatibleGroup(selected.get(group.get(i)).identity(),
                        selected.get(group.get(k)).identity()))invalid=true;
            if(invalid){ ambiguous.addAll(group); continue; }
            String work=group.stream().map(selected::get).map(Source::work).min(String::compareTo).orElseThrow();
            for(String id:group){
                var source=selected.get(id);
                selected.put(id,new Source(source.identity(),source.date(),work,source.locations()));
            }
        }
        return ambiguous;
    }

    private static String precision(Map<String,Object> record){
        if(!record.containsKey("start") || !record.containsKey("end"))return "UNKNOWN";
        var first=java.time.LocalDate.parse(record.get("start").toString());
        var last=java.time.LocalDate.parse(record.get("end").toString());
        if(first.equals(last))return "DAY";
        if(first.getDayOfYear()==1 && last.equals(first.plusYears(1).minusDays(1)))return "YEAR";
        if(first.getDayOfMonth()==1 && last.equals(first.plusMonths(1).minusDays(1)))return "MONTH";
        return "INTERVAL";
    }

    // Retain identity metadata only. A hundred PDF bodies need not be resident at once.
    private Selection select(String project,Map<String,Object> plan,List<Map<String,Object>> claims) {
        Map<String,Source> selected=new LinkedHashMap<>();
        var links=new HashMap<String,List<ReadingPriorities.Link>>();
        for(var pin:rows(plan,"versions")) {
            String id=required(pin,"versionId");
            var doc=sources.pinned(project,plan,pin);
            var identity=new LinkedHashMap<String,Object>();
            for(String f:List.of("id","title","doi","arxivId","metadata","workId","workRev","sha256",
                    "duplicateDecision","matchedVersionId","sourceVersion"))
                if(doc.containsKey(f))identity.put(f,doc.get(f));
            links.put(id,ReadingPriorities.references(doc));
            var matches=new HashMap<String,List<Map<String,Object>>>();
            for(var c:claims){
                String cid=required(c,"id");
                var anchors=new ArrayList<Map<String,Object>>();
                var origins=rows(c,"origins");
                for(var origin:origins)if(id.equals(origin.get("versionId"))){
                    var anchor=new LinkedHashMap<>(origin);
                    anchor.remove("fingerprint");
                    anchors.add(anchor);
                }
                if(anchors.isEmpty())for(var origin:origins){
                    ResearchChronology.locateOrigin(doc,required(origin,"quote")).ifPresent(a->{
                        if(!anchors.contains(a))anchors.add(a);
                    });
                }
                if(!anchors.isEmpty())matches.put(cid,anchors);
            }
            String work=required(pin,"workId");
            selected.put(id,new Source(identity,ResearchChronology.date(doc),work,matches));
        }
        var ambiguous=reconcile(selected);
        var starts=new ArrayList<Map<String,Object>>();
        for(var claim:claims){
            String cid=required(claim,"id");
            var dates=new ArrayList<Map<String,Object>>();
            var dateVersions=new ArrayList<String>();
            var locations=new ArrayList<Map<String,Object>>();
            for(var entry:selected.entrySet()) {
                var s=entry.getValue();
                if(s.locations().containsKey(cid) && isOriginWork(s,claim,selected) && !s.date().isEmpty()) {
                    dates.add(s.date());
                    dateVersions.add(entry.getKey());
                    for(var anchor:s.locations().get(cid)){
                        var location=new LinkedHashMap<>(anchor);
                        location.put("date",s.date());
                        locations.add(location);
                    }
                }
            }
            var start=new LinkedHashMap<>(ResearchChronology.earliest(dates));
            start.put("claimId",cid);
            start.put("versionIds",dateVersions);
            start.put("locations",locations);
            start.put("precision",precision(start));
            for(String k:List.of("scopeConfirmedBy","scopeConfirmedAt"))
                if(plan.containsKey(k))start.put(k,plan.get(k));
            starts.add(start);
        }
        var cues=new LinkedHashMap<String,ReadingPriorities.Origin>();
        selected.forEach((id,source)->{
            var identifiers=new LinkedHashMap<>(source.identity());
            identifiers.putAll(ResearchChronology.identifiers(source.identity()));
            cues.put(id,ReadingPriorities.entry(source.work(),identifiers,links.get(id),
                    Objects.toString(source.date().get("start"),"")));
        });
        var origins=new HashMap<String,Set<String>>();
        for(var claim:claims){
            var works=new HashSet<String>();
            for(var anchor:rows(claim,"origins"))works.add(selected.get(required(anchor,"versionId")).work());
            origins.put(required(claim,"id"),works);
        }
        return new Selection(selected,starts,ambiguous,cues,origins);
    }

    private boolean isOriginWork(Source candidate, Map<String,Object> claim, Map<String,Source> sources) {
        return rows(claim,"origins").stream().anyMatch(a->candidate.work().equals(sources.get(a.get("versionId")).work()));
    }

    private record EvidenceContext(String project,String run,String scope,Map<String,Object> claim,
                                   Map<String,Object> doc,Source source) {}

    private String evidence(EvidenceContext ctx,Map<String,Object> anchor,String quote,String role,
                            String direction,Map<String,Object> conditions) {
        var actual=sources.excerpt(ctx.doc(),anchor);
        if(!quote.equals(actual.get("quote")))throw invalid("证据摘录与冻结的原文不一致");
        var data=new LinkedHashMap<String,Object>();
        data.put("scopeId",ctx.scope());
        data.put("workId",ctx.doc().getOrDefault("workId",ctx.doc().get("id")));
        data.put("quote",quote);
        data.put("role",role);
        data.put("direction",direction);
        data.put("anchor",anchor);
        for(String f:List.of("dateBasis","reportedDate")) {
            if(ctx.source().date().containsKey(f))data.put(f,ctx.source().date().get(f));
        }
        if(!conditions.isEmpty())data.put("conditions",conditions);
        String id=key(ctx.scope(),required(ctx.claim(),"id"),sources.digest(data));
        data.put("evidenceId",id);
        var existing=store.find(ctx.project(),EVIDENCE,id);
        if(existing==null)store.put(ctx.project(),EVIDENCE,id,Map.of("runId",ctx.run(),"payload",data));
        else if(!data.equals(existing.get("payload")))throw stale();
        return id;
    }

    /** Missing pages do not negate an observed existence example. Conversely,
     * an unlocated result, or a fragment on a failed page, proves nothing. */
    private record Availability(boolean incomplete, Set<Integer> readable) {
        static Availability forPaper(Map<String,Object> paper) {
            var good=new HashSet<Integer>();
            var failed=new HashSet<Integer>();
            var listed=new HashSet<Integer>();
            int count=paper.get("pageCount") instanceof Number n ? n.intValue() : 0;
            boolean incomplete="PARTIAL".equals(paper.get("status"))
                    || paper.get("failedPages") instanceof Number n && n.intValue()>0;
            if(paper.get("pages") instanceof List<?> pages)for(var entry:pages) {
                if(!(entry instanceof Map<?,?> p) || !(p.get("page") instanceof Number page))continue;
                if(page.intValue()<1 || count>0 && page.intValue()>count)continue;
                listed.add(page.intValue());
                var state=Objects.toString(p.get("status"),"");
                if(Set.of("READY","TEXT_READY","OCR_READY").contains(state) && p.get("error")==null)
                    good.add(page.intValue());
                else if(!state.equals("BLANK"))failed.add(page.intValue());
            }
            good.removeAll(failed);
            // A parser may omit a timed-out page entirely. A confirmed blank
            // page is listed and is not a retrieval failure.
            return new Availability(incomplete || !failed.isEmpty() || listed.size()<count,good);
        }
        boolean covers(Map<String,Object> anchor) {
            return anchor.get("page") instanceof Number n && readable.contains(n.intValue());
        }
        boolean readableFinding(Map<String,Object> finding) {
            if(!covers(map(finding,"anchor")))return false;
            return !finding.containsKey("evidenceParts") ||
                    rows(finding,"evidenceParts").stream().allMatch(p->covers(map(p,"anchor")));
        }
        boolean supports(Map<String,Object> finding) {
            return "FOR".equals(finding.get("signal")) && readableFinding(finding);
        }
    }

    private Map<String,Object> inspect(EvidenceContext ctx,Selection selection,int index,Availability availability) {
        var claim=ctx.claim();
        var paper=ctx.doc();
        var source=ctx.source();
        String vid=required(paper,"id"), cid=required(claim,"id");
        var conditions=map(claim,"conditions");
        var targets=stringList(conditions.get("versionIds"));
        String type=required(claim,"claimType");
        boolean relation=type.equals("RELATION");
        boolean observation=type.equals("VALUE");
        boolean needsDate=!observation && !relation;
        boolean target=targets.isEmpty() || (relation?targets.getFirst().equals(vid):targets.contains(vid));
        boolean origin=false, originUnavailable=false;
        var ids=new LinkedHashSet<String>();
        for(var o:rows(claim,"origins")){
            if(!vid.equals(o.get("versionId")))continue;
            origin=true;
            if(availability.incomplete() && !availability.covers(o)){
                originUnavailable=true;
                continue;
            }
            var anchor=new LinkedHashMap<>(o);
            anchor.remove("fingerprint");
            anchor.remove("quote");
            ids.add(evidence(ctx,anchor,required(o,"quote"),"ORIGIN","CONTEXT",Map.of()));
        }
        boolean same=isOriginWork(source,claim,selection.sources());
        boolean identityConflict=selection.ambiguous().contains(vid) || rows(claim,"origins").stream().anyMatch(o->
                ResearchChronology.conflictingIdentity(source.identity(),selection.sources().get(o.get("versionId")).identity()));
        String dateRelation=origin?"ORIGIN":same?"SAME_WORK":
                ResearchChronology.compare(selection.starts().get(index),source.date());
        boolean prior="PRIOR".equals(dateRelation);
        boolean eligible=target && (!needsDate || (!same && !prior));
        var trace=new LinkedHashMap<String,Object>();
        trace.put("claimId",cid);
        trace.put("versionId",vid);
        trace.put("dateRelation",dateRelation);
        trace.put("targetHits",0);
        trace.put("counterHits",0);
        trace.put("targetBlocks",List.of());
        trace.put("counterBlocks",List.of());
        trace.put("mode","EXCLUDED");
        for(String f:List.of("dateBasis","reportedDate"))if(source.date().containsKey(f))trace.put(f,source.date().get(f));
        var signals=new LinkedHashSet<String>();
        var observations=new LinkedHashSet<String>();
        var comparisons=new ArrayList<Map<String,Object>>();
        boolean checked=true, later=false;
        String reason=origin?"ORIGIN":same?"SAME_WORK":!target?"NOT_TARGET":prior?"PRIOR":"NO_DIRECT";
        if(originUnavailable) {
            checked=false;
            reason="PAGE_FAILED";
        } else if(eligible) {
            if(relation && targets.size()==2){
                var other=selection.sources().get(targets.get(1)).identity();
                paper=new LinkedHashMap<>(paper);
                if(other.containsKey("doi"))paper.put("relationTargetDoi",other.get("doi"));
                if(other.containsKey("title"))paper.put("relationTargetTitle",other.get("title"));
            }
            trace.putAll(VerificationSearch.trace(claim,paper));
            var candidates=LocalEvidence.find(claim,paper);
            boolean hasResult=candidates.stream().anyMatch(c->!"CONTEXT".equals(c.get("signal")));
            boolean uncertain=needsDate && dateRelation.equals("UNCERTAIN") && hasResult;
            boolean narrowed=availability.incomplete() && type.equals("EXISTS")
                    && "ANY".equals(claim.get("quantifier")) && candidates.stream().anyMatch(availability::supports);
            boolean incomplete=availability.incomplete() && !narrowed;
            boolean disputed=identityConflict && hasResult && needsDate;
            checked=!uncertain && !incomplete && !disputed;
            var exclusions=new LinkedHashSet<String>();
            for(var finding:candidates) {
                if(availability.incomplete() && !availability.readableFinding(finding))continue;
                if(narrowed && !"FOR".equals(finding.get("signal")))continue;
                String signal=required(finding,"signal");
                String direction=checked && Set.of("FOR","AGAINST").contains(signal)?signal:"CONTEXT";
                var actual=map(finding,"conditions");
                var anchor=map(finding,"anchor");
                ids.add(evidence(ctx,anchor,required(finding,"quote"),required(finding,"role"),direction,actual));
                if(finding.containsKey("evidenceParts"))for(var part:rows(finding,"evidenceParts"))
                    ids.add(evidence(ctx,map(part,"anchor"),required(part,"quote"),required(part,"role"),direction,actual));
                if(!checked)continue;
                signals.add(signal);
                if("CONTEXT".equals(signal))exclusions.add(required(finding,"reason"));
                if("FOR".equals(signal)) {
                    String sentence=Objects.toString(finding.get("observation"),"");
                    if(sentence.isBlank() && relation)sentence=switch(required(conditions,"relationType")){
                        case "CITES" -> "指定论文的书目中列出了目标文献。";
                        case "ADOPTS" -> "指定论文明确说明采用了目标文献的方法。";
                        default -> "指定论文明确回应了目标文献提出的问题。";
                    };
                    if(!sentence.isBlank())observations.add(sentence);
                }
                if(!"CONTEXT".equals(signal))comparisons.add(actual);
            }
            trace.put("excludedReasons",List.copyOf(exclusions));
            later=checked && "LATER".equals(dateRelation) && hasResult;
            if(incomplete)reason="PAGE_FAILED";
            else if(disputed)reason="IDENTITY_UNCERTAIN";
            else if(uncertain)reason="DATE_UNKNOWN";
            else if(signals.contains("INCOMPARABLE"))reason="CONDITION_MISMATCH";
            else if(signals.contains("AGAINST"))reason="DIRECT_COUNTER";
            else if(signals.contains("FOR"))reason="DIRECT_SUPPORT";
            else reason=exclusions.isEmpty()?"NO_DIRECT":exclusions.getFirst();
        }
        trace.put("reason",reason);
        var row=new LinkedHashMap<String,Object>();
        row.put("versionId",vid);
        row.put("workId",source.work());
        row.put("signals",List.copyOf(signals));
        row.put("reason",reason);
        row.put("observations",List.copyOf(observations));
        row.put("evidenceIds",List.copyOf(ids));
        row.put("checked",checked);
        if(originUnavailable)row.put("originUnavailable",true);
        row.put("later",later);
        row.put("comparisons",comparisons);
        row.put("trace",trace);
        return row;
    }

    private List<Map<String,Object>> judge(String project,String scope,String stage,List<Map<String,Object>> claims,
                                           List<List<Map<String,Object>>> checked,List<Map<String,Object>> dates,
                                           List<Map<String,Object>> traces,int attempt) {
        String id=key(scope,stage,RULES);
        var previous=store.find(project,REVIEW,id);
        if(previous!=null)return rows(previous,"decisions");
        var decisions=new ArrayList<Map<String,Object>>();
        for(int i=0;i<claims.size();i++)
            decisions.add(VerificationVerdicts.decide(scope,claims.get(i),checked.get(i),stage));
        var snapshot=new LinkedHashMap<String,Object>();
        snapshot.put("scopeId",scope);
        snapshot.put("stage",stage);
        snapshot.put("rules",RULES);
        snapshot.put("checkedAt",Instant.now().toString());
        snapshot.put("attempt",attempt);
        snapshot.put("decisions",decisions);
        if("INITIAL".equals(stage)){
            snapshot.put("originDates",dates);
            snapshot.put("traces",traces);
        }
        store.put(project,REVIEW,id,snapshot);
        return decisions;
    }

    Map<String,Object> run(ResearchTasks.TaskContext ctx,Map<String,Object> plan,Runnable revalidate) {
        if(!RULES.equals(plan.get("rules")) || !steps().equals(plan.get("steps")))
            throw new ResearchInputRequired("计划规则已更新，请重新预览并确认。");
        String project=ctx.projectId(), scope=required(plan,"scopeId");
        var claims=rows(plan,"claimSnapshots");
        var pins=rows(plan,"versions");
        var batches=FrozenSources.batches(pins);
        int attempt=((Number)store.get(project,"task",ctx.taskId()).get("attempts")).intValue();
        ctx.step("s1","本地核验准备完成","SUCCEEDED",10);
        var selection=select(project,plan,claims);
        ctx.step("s2","已按原句核对研究归属和公开时间","SUCCEEDED",20);
        var checked=new ArrayList<List<Map<String,Object>>>();
        for(int i=0;i<claims.size();i++)checked.add(new ArrayList<>());
        int index=0, reused=0, retryChecks=0;
        for(var pin:pins) {
            String vid=required(pin,"versionId");
            if(index%30==0)ctx.checkpoint("正在检查第 "+(index/30+1)+" 批选文",20+index*48/pins.size());
            if(ctx.cancelled())throw new java.util.concurrent.CancellationException();
            var doc=sources.pinned(project,plan,pin);
            var availability=Availability.forPaper(doc);
            String sliceId=key(scope,vid,RULES);
            var slice=store.find(project,SLICE,sliceId);
            List<Map<String,Object>> items;
            if(slice!=null){
                if(!scope.equals(slice.get("scopeId")) || !vid.equals(slice.get("versionId")))throw stale();
                items=rows(slice,"findings");
                if(items.size()!=claims.size())throw stale();
                // A frozen retry must never replace an earlier partial publication.
                // Recheck only the failed pairs and reject any changed observation.
                boolean complete=true;
                for(int i=0;i<items.size();i++){
                    var old=items.get(i);
                    if(!"PAGE_FAILED".equals(old.get("reason")))continue;
                    if(ctx.cancelled())throw new java.util.concurrent.CancellationException();
                    var context=new EvidenceContext(project,ctx.taskId(),scope,claims.get(i),doc,selection.sources().get(vid));
                    var fresh=inspect(context,selection,i,availability);
                    if(!sources.digest(old).equals(sources.digest(fresh)))throw stale();
                    retryChecks++;
                    complete=false;
                }
                if(complete)reused++;
            } else {
                items=new ArrayList<>();
                for(int i=0;i<claims.size();i++) {
                    var context=new EvidenceContext(project,ctx.taskId(),scope,claims.get(i),doc,selection.sources().get(vid));
                    items.add(inspect(context,selection,i,availability));
                }
                store.put(project,SLICE,sliceId,Map.of("scopeId",scope,"versionId",vid,"attempt",attempt,
                        "findings",items,"checkedAt",Instant.now().toString(),"rules",RULES));
            }
            for(int i=0;i<items.size();i++)checked.get(i).add(items.get(i));
            index++;
        }
        boolean partial=checked.stream().flatMap(Collection::stream)
                .anyMatch(r->"PAGE_FAILED".equals(r.get("reason")));
        String detail="逐份检查 "+index+" 个版本，其中复用 "+reused+" 份已完成记录";
        if(partial)detail+="。关键页不可用，请修复后重新确认解析版本";
        if(retryChecks>0)detail+="。重查 "+retryChecks+" 项缺页记录";
        ctx.step("s3",detail,"SUCCEEDED",70);
        revalidate.run();
        // Reading order is distinct from manifest and recovery order. Preserve every checked row.
        var traces=checked.stream().flatMap(Collection::stream)
                .<Map<String,Object>>map(row->new LinkedHashMap<>(map(row,"trace"))).toList();
        ReadingPriorities.annotate(selection.cues(),selection.origins(),traces);
        var initial=judge(project,scope,"INITIAL",claims,checked,selection.starts(),traces,attempt);
        ctx.step("s4","初核完成，尚无可采用句","SUCCEEDED",80);
        if(partial && initial.stream().allMatch(d->"PENDING".equals(d.get("verdict"))))
            throw new IllegalStateException("关键页不可用，暂无可交付判断。请补识别后重新确认范围");
        long gaps=initial.stream().filter(d->!"SUPPORTED".equals(d.get("verdict"))).count();
        ctx.step("s5",gaps==0?"本次没有证据缺口，跳过补查":"存在 "+gaps+" 项未获支持，未授权外查，保留原范围",
                "SKIPPED",85);
        revalidate.run();
        // Verify every evidence link before publishing. Stale or missing data cannot be promoted.
        for(var decision:initial)for(var id:stringList(decision.get("evidenceIds"))){
            var entry=store.get(project,EVIDENCE,id);
            if(!ctx.taskId().equals(entry.get("runId")) || !scope.equals(map(entry,"payload").get("scopeId")))throw stale();
        }
        judge(project,scope,"FINAL",claims,checked,selection.starts(),traces,attempt);
        revalidate.run();
        ctx.step("s6",partial?"独立项已终检，缺页项须补识别后重新确认":"终检完成，已保留原句、反证和未核原因","SUCCEEDED",99);
        return Map.of("scopeId",scope,"stage","COMPLETE","externalCalls",0,"batches",batches,
                "rules",RULES,"reusedVersions",reused,"retryChecks",retryChecks,
                "status",partial?"PARTIAL":"SUCCEEDED");
    }

    static boolean published(Map<String,Object> task) {
        return "SUCCEEDED".equals(task.get("status")) || "PARTIAL".equals(task.get("status"));
    }

    void populate(String project,Map<String,Object> plan,Map<String,Object> task,Map<String,Object> view,
                  boolean scopeValid) {
        var scope=required(plan,"scopeId");
        String rules=required(plan,"rules");
        var initial=store.find(project,REVIEW,key(scope,"INITIAL",rules));
        boolean published=published(task);
        boolean previousPartial="PARTIAL".equals(map(task,"result").get("status"));
        var complete=published || previousPartial?store.find(project,REVIEW,key(scope,"FINAL",rules)):null;
        view.put("scopeValid",scopeValid);
        view.put("timeline",task.getOrDefault("timeline",List.of()));
        view.put("steps",plan.get("steps"));
        view.put("rules",plan.get("rules"));
        if(initial==null)return;
        var decisions=new ArrayList<>(rows(initial,"decisions"));
        view.put("originDates",initial.get("originDates"));
        view.put("traces",initial.get("traces"));
        view.put("initialAt",initial.get("checkedAt"));
        if(complete!=null) {
            view.put("artifactRev",complete.get("revision"));
            var finals=rows(complete,"decisions");
            for(var finalDecision:finals) {
                var d=new LinkedHashMap<>(finalDecision);
                if(!scopeValid || !published)d.put("adoptable",false);
                decisions.add(d);
            }
            view.put("summary",VerificationVerdicts.summary(finals));
            view.put("finalAt",complete.get("checkedAt"));
            view.put("reusedVersions",map(task,"result").getOrDefault("reusedVersions",0));
            view.put("retryChecks",map(task,"result").getOrDefault("retryChecks",0));
        } else view.put("stage","INITIAL");
        view.put("decisions",decisions);
    }
}
