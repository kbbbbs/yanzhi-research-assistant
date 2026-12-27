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
    static final String RULES="V1.1-local-5";
    static boolean readableRules(Object value) {
        return RULES.equals(value) || "V1.1-local-4".equals(value) || "V1.1-local-3".equals(value) || "V1.1-local-2".equals(value) || "V1.1-local-1".equals(value);
    }
    private static final String SLICE="verification_slice", REVIEW="verification_review";
    static final String EVIDENCE="verification_evidence";
    private static final List<String> TOOLS=List.of("prepare","select","retrieve","check","decide","finalize");
    private final ResearchStore store;
    private final FrozenSources sources;
    private SupplementSearch supplement;

    void enableSupplement(SupplementSearch worker) { supplement=worker; }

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
                                   Map<String,Object> doc,Source source,Map<String,Map<String,Object>> pending) {}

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
        if(existing==null)ctx.pending().putIfAbsent(id,Map.of("runId",ctx.run(),"payload",data));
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

    // A published task is the commit point for both stages. Unfinished retries
    // cannot replace that pair. The first pair keeps the original storage keys.
    static int reviewRevision(Map<String,Object> task) {
        return task!=null && map(task,"result").get("reviewRev") instanceof Number n ? n.intValue() : 1;
    }

    static String reviewKey(String scope,String stage,String rules,int rev) {
        return rev==1?key(scope,stage,rules):key(scope,stage,rules,Integer.toString(rev));
    }

    static boolean hasUsableInitial(ResearchStore store, Map<String,Object> task) {
        if(!VerificationScopes.TASK.equals(task.get("type"))
                || !(map(task,"input").get("scopeId") instanceof String scope))return false;
        var snapshot=store.find(required(task,"projectId"),REVIEW,reviewKey(scope,"INITIAL",RULES,reviewRevision(task)));
        return snapshot!=null && rows(snapshot,"decisions").stream().anyMatch(d ->
                !"PENDING".equals(d.get("verdict")) && d.get("checkedCount") instanceof Number n
                        && n.intValue()>0 && !stringList(d.get("evidenceIds")).isEmpty());
    }

    private record Review(int attempt,int revision,List<String> missing,int previousRevision,Set<String> retainedClaims) {}

    private List<Map<String,Object>> judge(ResearchTasks.TaskContext ctx,Map<String,Object> plan,String stage,List<Map<String,Object>> claims,
                                           List<List<Map<String,Object>>> checked,List<Map<String,Object>> dates,
                                           List<Map<String,Object>> traces,Review review,Map<String,Map<String,Object>> retained) {
        String project=ctx.projectId(),scope=required(plan,"scopeId");
        String id=reviewKey(scope,stage,RULES,review.revision());
        var previous=store.find(project,REVIEW,id);
        if(previous!=null)return rows(previous,"decisions");
        var decisions=new ArrayList<Map<String,Object>>();
        var history="FINAL".equals(stage)?new EvidenceHistory(store,sources,ctx,plan,review.revision()):null;
        // Retry an unchanged scope without reissuing an independent claim or its sentence.
        // Expanded scopes always require scope-bound evidence to be issued anew.
        var prior=review.retainedClaims().isEmpty()?null:store.find(project,REVIEW,
                reviewKey(scope,stage,RULES,review.previousRevision()));
        for(int i=0;i<claims.size();i++){
            if(prior!=null && review.retainedClaims().contains(claims.get(i).get("id"))){
                var old=rows(prior,"decisions").get(i);
                if(!Objects.equals(old.get("claimId"),claims.get(i).get("id")))throw stale();
                decisions.add(old);
                continue;
            }
            var decision=VerificationVerdicts.decide(scope,claims.get(i),checked.get(i),stage,retained.get(claims.get(i).get("id")));
            decision.put("decisionRev",2*review.revision()-("INITIAL".equals(stage)?1:0));
            if(history!=null)history.freeze(decision);
            decisions.add(decision);
        }
        var snapshot=new LinkedHashMap<String,Object>();
        snapshot.put("scopeId",scope);
        snapshot.put("stage",stage);
        snapshot.put("rules",RULES);
        snapshot.put("checkedAt",Instant.now().toString());
        snapshot.put("attempt",review.attempt());
        snapshot.put("reviewRev",review.revision());
        snapshot.put("missingVersionIds",review.missing());
        snapshot.put("decisions",decisions);
        if("INITIAL".equals(stage) || !traces.isEmpty()){
            snapshot.put("originDates",dates);
            snapshot.put("traces",traces);
        }
        store.put(project,REVIEW,id,snapshot);
        return decisions;
    }

    private static Map<String,Object> unavailable(String vid,Source source,Map<String,Object> claim) {
        boolean origin=rows(claim,"origins").stream().anyMatch(o->vid.equals(o.get("versionId")));
        var trace=Map.of("claimId",required(claim,"id"),"versionId",vid,"reason","BATCH_FAILED",
                "mode","EXCLUDED","targetHits",0,"counterHits",0,"targetBlocks",List.of(),"counterBlocks",List.of());
        return Map.of("versionId",vid,"workId",source.work(),"checked",false,"reason","BATCH_FAILED",
                "originUnavailable",origin,"evidenceIds",List.of(),"signals",List.of(),"trace",trace);
    }

    // A timed-out read can be localized only if the frozen manifest proves that
    // this version consists of one known readable page. A failed parse is different:
    // its repaired content requires a new fingerprint and fresh consent.
    private static boolean singlePage(Map<String,Object> plan,String vid){
        return rows(plan,"preparation").stream().anyMatch(p->vid.equals(p.get("versionId"))
                && "READY".equals(p.get("status")) && Boolean.TRUE.equals(p.get("pageStatusKnown"))
                && List.of(1).equals(p.get("readablePages")) && List.of().equals(p.get("missingPages")));
    }

    private static Map<String,Object> timedOut(String vid,Source source,Map<String,Object> claim){
        var targets=stringList(map(claim,"conditions").get("versionIds"));
        boolean origin=rows(claim,"origins").stream().anyMatch(o->vid.equals(o.get("versionId")));
        boolean needed=origin || targets.isEmpty() || targets.contains(vid);
        String reason=needed?"PAGE_TIMEOUT":"NOT_TARGET";
        var trace=Map.of("claimId",required(claim,"id"),"versionId",vid,"reason",reason,
                "mode","EXCLUDED","targetHits",0,"counterHits",0,"targetBlocks",List.of(),"counterBlocks",List.of());
        return Map.of("versionId",vid,"workId",source.work(),"checked",!needed,"reason",reason,
                "originUnavailable",origin,"evidenceIds",List.of(),"signals",List.of(),"trace",trace);
    }

    private static boolean timeout(Map<String,Object> item){return "PAGE_TIMEOUT".equals(item.get("reason"));}

    private record Batch(int reused,int retryChecks,List<String> missing) {}

    /** Process one body at a time. Stage only findings and excerpts until the
     * entire read succeeds. A write interruption still leaves reusable slices. */
    private Batch inspectBatch(ResearchTasks.TaskContext ctx,Map<String,Object> plan,Selection selection,
                               List<Map<String,Object>> pins,List<Map<String,Object>> claims,
                               List<List<Map<String,Object>>> checked,int attempt) {
        String project=ctx.projectId(), scope=required(plan,"scopeId");
        var saved=new LinkedHashMap<String,List<Map<String,Object>>>();
        var fresh=new LinkedHashMap<String,List<Map<String,Object>>>();
        var evidence=new LinkedHashMap<String,Map<String,Object>>();
        int reused=0, retryChecks=0;
        boolean failed=false;
        for(var pin:pins) {
            if(ctx.cancelled())throw new java.util.concurrent.CancellationException();
            String vid=required(pin,"versionId");
            var slice=store.find(project,SLICE,key(scope,vid,RULES));
            if(slice!=null){
                if(!scope.equals(slice.get("scopeId")) || !vid.equals(slice.get("versionId")))throw stale();
                var items=rows(slice,"findings");
                if(items.size()!=claims.size())throw stale();
                saved.put(vid,items);
                if(items.stream().noneMatch(r->"PAGE_FAILED".equals(r.get("reason")) || timeout(r))){
                    reused++;
                    continue;
                }
            }
            if(failed)continue;
            Map<String,Object> doc;
            try {
                doc=sources.pinned(project,plan,pin);
            } catch(org.springframework.dao.TransientDataAccessException temporary) {
                // Never downgrade permission, scope, cancellation or write errors.
                if((temporary instanceof org.springframework.dao.QueryTimeoutException
                        || temporary instanceof org.springframework.dao.PessimisticLockingFailureException)
                        && singlePage(plan,vid)){
                    if(slice==null)fresh.put(vid,claims.stream().map(c->timedOut(vid,selection.sources().get(vid),c)).toList());
                    else if(saved.get(vid).stream().noneMatch(VerificationEngine::timeout))throw temporary;
                    continue;
                }
                if(slice!=null)throw temporary;
                failed=true;
                continue;
            }
            var availability=Availability.forPaper(doc);
            var items=slice==null?new ArrayList<Map<String,Object>>():new ArrayList<>(saved.get(vid));
            boolean recovered=false;
            for(int i=0;i<claims.size();i++){
                var old=slice==null?null:saved.get(vid).get(i);
                if(old!=null && !"PAGE_FAILED".equals(old.get("reason")) && !timeout(old))continue;
                if(ctx.cancelled())throw new java.util.concurrent.CancellationException();
                var context=new EvidenceContext(project,ctx.taskId(),scope,claims.get(i),doc,selection.sources().get(vid),evidence);
                var finding=inspect(context,selection,i,availability);
                if(old==null)items.add(finding);
                else {
                    if(timeout(old)){
                        items.set(i,finding);
                        recovered=true;
                    } else if(!sources.digest(old).equals(sources.digest(finding)))throw stale();
                    retryChecks++;
                }
            }
            if(slice==null || recovered)fresh.put(vid,items);
        }
        if(!failed){
            evidence.forEach((id,data)->store.put(project,EVIDENCE,id,data));
            fresh.forEach((vid,items)->store.put(project,SLICE,key(scope,vid,RULES),
                    Map.of("scopeId",scope,"versionId",vid,"attempt",attempt,"findings",items,
                            "checkedAt",Instant.now().toString(),"rules",RULES)));
            saved.putAll(fresh);
        }
        var missing=new ArrayList<String>();
        for(var pin:pins){
            String vid=required(pin,"versionId");
            var items=saved.get(vid);
            if(items==null || items.stream().anyMatch(VerificationEngine::timeout))missing.add(vid);
            for(int i=0;i<claims.size();i++)
                checked.get(i).add(items==null?unavailable(vid,selection.sources().get(vid),claims.get(i)):items.get(i));
        }
        return new Batch(reused,retryChecks,missing);
    }

    Map<String,Object> run(ResearchTasks.TaskContext ctx,Map<String,Object> plan,Runnable revalidate) {
        if(!RULES.equals(plan.get("rules")) || !steps().equals(plan.get("steps")))
            throw new ResearchInputRequired("计划规则已更新，请重新预览并确认。");
        String project=ctx.projectId(), scope=required(plan,"scopeId");
        var claims=rows(plan,"claimSnapshots");
        var pins=rows(plan,"versions");
        var batches=FrozenSources.batches(pins);
        var task=store.get(project,"task",ctx.taskId());
        int attempt=((Number)task.get("attempts")).intValue();
        ctx.step("s1","本地核验准备完成","SUCCEEDED",10);
        var selection=select(project,plan,claims);
        ctx.step("s2","已按原句核对研究归属和公开时间","SUCCEEDED",20);
        var checked=new ArrayList<List<Map<String,Object>>>();
        for(int i=0;i<claims.size();i++)checked.add(new ArrayList<>());
        int index=0,reused=0,retryChecks=0;
        var missing=new ArrayList<String>();
        for(var batch:batches){
            ctx.checkpoint("正在检查第 "+batch.get("batch")+" 批选文",20+index*48/pins.size());
            int end=index+stringList(batch.get("versionIds")).size();
            var result=inspectBatch(ctx,plan,selection,pins.subList(index,end),claims,checked,attempt);
            reused+=result.reused();
            retryChecks+=result.retryChecks();
            missing.addAll(result.missing());
            index=end;
        }
        boolean pagesMissing=checked.stream().flatMap(Collection::stream)
                .anyMatch(r->"PAGE_FAILED".equals(r.get("reason")));
        boolean partial=pagesMissing || !missing.isEmpty();
        String detail="已读取 "+(index-missing.size())+"/"+index+" 个版本，其中复用 "+reused+" 份已完成记录";
        if(!missing.isEmpty())detail+="。读取暂时失败，"+missing.size()+" 份未核，可重试补核";
        if(pagesMissing)detail+="。关键页不可用，请修复后重新确认解析版本";
        if(retryChecks>0)detail+="。重查 "+retryChecks+" 项缺页记录";
        ctx.step("s3",detail,"SUCCEEDED",70,Map.of("inputIds",pins.stream().map(p->p.get("versionId")).toList(),
                "checkedCount",index-missing.size(),"totalCount",index,"hits",checked.stream().flatMap(Collection::stream)
                .flatMap(r->stringList(r.get("evidenceIds")).stream()).distinct().count()));
        revalidate.run();
        // Reading order is distinct from manifest and recovery order. Preserve every checked row.
        var traces=checked.stream().flatMap(Collection::stream)
                .<Map<String,Object>>map(row->new LinkedHashMap<>(map(row,"trace"))).toList();
        ReadingPriorities.annotate(selection.cues(),selection.origins(),traces);
        int rev=reviewRevision(task);
        var previous=store.find(project,REVIEW,reviewKey(scope,"INITIAL",RULES,rev));
        if(previous!=null && !missing.equals(previous.getOrDefault("missingVersionIds",List.of())))rev=attempt;
        var independent=new LinkedHashSet<String>();
        var affected=new LinkedHashSet<String>();
        if(previous!=null && rev!=reviewRevision(task)){
            var prior=rows(previous,"decisions");
            // Changes to the missing set can be batch-wide. Retain only complete
            // claims that were already outside each unavailable target.
            if(prior.stream().flatMap(d->rows(d,"checks").stream()).anyMatch(VerificationEngine::timeout)){
                for(int i=0;i<prior.size();i++){
                    var before=prior.get(i);
                    var id=required(before,"claimId");
                    if("FULL".equals(before.get("coverage")) && checked.get(i).stream().allMatch(r->Boolean.TRUE.equals(r.get("checked"))))
                        independent.add(id);
                    else affected.add(id);
                }
            }
        }
        var review=new Review(attempt,rev,List.copyOf(missing),reviewRevision(task),independent);
        var initial=judge(ctx,plan,"INITIAL",claims,checked,selection.starts(),traces,review,Map.of());
        ctx.step("s4","初核完成，尚无可采用句","SUCCEEDED",80);
        if(partial && initial.stream().allMatch(d->"PENDING".equals(d.get("verdict"))))
            throw new IllegalStateException(missing.isEmpty()?"关键页不可用，暂无可交付判断。请补识别后重新确认范围"
                    :"部分批次读取失败，暂无独立判断。请重试补核");
        var gaps=initial.stream().filter(d->"INSUFFICIENT".equals(d.get("verdict")))
                .map(d->required(d,"claimId")).toList();
        boolean granted=Boolean.TRUE.equals(map(plan,"grants").get("externalSearch"));
        revalidate.run();
        // Verify every evidence link before publishing. Stale or missing data cannot be promoted.
        for(var decision:initial)for(var id:stringList(decision.get("evidenceIds"))){
            var entry=store.get(project,EVIDENCE,id);
            if(!ctx.taskId().equals(entry.get("runId")) || !scope.equals(map(entry,"payload").get("scopeId")))throw stale();
        }
        Map<String,Object> receipt=Map.of();
        boolean abandoned="ABANDONED".equals(map(task,"supplement").get("reason"));
        if(abandoned)receipt=map(task,"supplement");
        else if(granted && plan.containsKey("supplementClaims") && !partial) {
            if(supplement==null)throw new ResearchInputRequired("补检服务暂不可用，请重新确认计划");
            var targets=stringList(plan.get("supplementClaims"));
            for(String gap:gaps)if(targets.contains(gap))
                ctx.decision("s5",Map.of("branch","SEARCH","claimId",gap,"scopeId",scope,"reason","GAP_APPROVED"));
            ctx.step("s5","核对证据缺口、授权与剩余额度","RUNNING",82);
            receipt=supplement.collect(ctx,plan,gaps);
            ctx.current();
            revalidate.run();
            if(!rows(receipt,"added").isEmpty())
                return expand(ctx,plan,selection,claims,initial,receipt,review,revalidate);
            partial=Boolean.TRUE.equals(receipt.get("partial"));
        }
        int requests=((Number)map(receipt,"budget").getOrDefault("requests",0)).intValue();
        String reason=Objects.toString(receipt.get("reason"),gaps.isEmpty()?"NO_GAP":
                !granted?"NO_GRANT":partial?"INCOMPLETE":"SEARCH_NOT_CONNECTED");
        ctx.decision("s5",Map.of("branch",requests>0?"STOP":"SKIP","scopeId",scope,"hits",gaps.size(),"reason",reason));
        ctx.step("s5",abandoned?"已放弃补查，未重发请求，保留原范围":
                requests>0?"未取得可用新增版本，保留原范围":gaps.isEmpty()?"本次没有证据缺口，跳过补查":
                !granted?"未授权外查，保留原范围":"未满足补检条件，保留原范围",requests>0 && !abandoned?"SUCCEEDED":"SKIPPED",85);
        var finalDecisions=judge(ctx,plan,"FINAL",claims,checked,selection.starts(),List.of(),review,Map.of());
        revalidate.run();
        ctx.step("s6",!missing.isEmpty()?"独立项已终检，未读批次可重试补核":
                pagesMissing?"独立项已终检，缺页项须补识别后重新确认":"终检完成，已保留原句、反证和未核原因","SUCCEEDED",99,
                Map.of("outputIds",finalDecisions.stream().map(d->d.get("claimId")).toList(),
                       "hits",finalDecisions.stream().filter(d->Boolean.TRUE.equals(d.get("adoptable"))).count()));
        var result=new LinkedHashMap<String,Object>(Map.of("scopeId",scope,"stage","COMPLETE","externalCalls",requests,"batches",batches,
                "rules",RULES,"reusedVersions",reused,"retryChecks",retryChecks,
                "status",partial?"PARTIAL":"SUCCEEDED","reviewRev",rev,"missingVersionIds",missing));
        if(!affected.isEmpty()){
            result.put("recheckedClaimIds",List.copyOf(affected));
            result.put("retainedClaimIds",List.copyOf(independent));
        }
        if(!receipt.isEmpty())result.put("supplement",receipt);
        return result;
    }

    private Map<String,Object> expand(ResearchTasks.TaskContext ctx,Map<String,Object> base,Selection old,
                                      List<Map<String,Object>> claims,List<Map<String,Object>> initial,
                                      Map<String,Object> receipt,Review review,Runnable revalidate) {
        String project=ctx.projectId();
        var expansion=new SupplementScope(store,sources,ctx,base,rows(receipt,"added"));
        var plan=expansion.plan;
        var scope=required(plan,"scopeId");
        var pins=rows(plan,"versions");
        var selected=select(project,plan,claims);
        // A newly linked version may change the effective work, date or ambiguity of a prior one.
        // In that case all old slices depend on the changed chronology and must be checked again.
        boolean stable=old.starts().equals(selected.starts()) && old.sources().entrySet().stream()
                .allMatch(e->e.getValue().equals(selected.sources().get(e.getKey()))
                    && old.ambiguous().contains(e.getKey())==selected.ambiguous().contains(e.getKey()));
        if(stable)for(String id:old.sources().keySet())expansion.reuse(id);
        ctx.step("s5","已冻结新增版本，正在逐条筛查命题","SUCCEEDED",88,
                Map.of("scopeId",scope,"outputIds",rows(receipt,"added").stream().map(p->p.get("versionId")).toList()));
        var checked=new ArrayList<List<Map<String,Object>>>();
        for(int i=0;i<claims.size();i++)checked.add(new ArrayList<>());
        var batches=new ArrayList<>(FrozenSources.batches(rows(base,"versions")));
        var addedIds=rows(receipt,"added").stream().map(v->v.get("versionId")).toList();
        batches.add(Map.of("batch",batches.size()+1,"versionIds",addedIds));
        int reused=0,start=0;
        for(var group:batches) {
            int end=start+stringList(group.get("versionIds")).size();
            var batch=inspectBatch(ctx,plan,selected,pins.subList(start,end),
                    claims,checked,review.attempt());
            if(!batch.missing().isEmpty())throw new IllegalStateException("新增范围读取失败，请重试补核");
            reused+=batch.reused();
            start=end;
        }
        var retained=new LinkedHashMap<String,Map<String,Object>>();
        var rechecked=new ArrayList<String>();
        var ids=new ArrayList<String>();
        boolean partial=Boolean.TRUE.equals(receipt.get("partial"));
        for(int i=0;i<claims.size();i++) {
            String claim=required(claims.get(i),"id");
            ids.add(claim);
            boolean changed=!stable;
            for(var row:checked.get(i)){
                if(!Boolean.TRUE.equals(row.get("checked")))changed=true;
                if("PAGE_FAILED".equals(row.get("reason")))partial=true;
                if(!old.sources().containsKey(row.get("versionId")) &&
                        (!stringList(row.get("signals")).isEmpty() || "NO_BASELINE".equals(row.get("reason"))))changed=true;
                for(String id:stringList(row.get("evidenceIds"))){
                    var record=store.get(project,EVIDENCE,id);
                    if(!ctx.taskId().equals(record.get("runId")) || !scope.equals(map(record,"payload").get("scopeId")))throw stale();
                }
            }
            if(changed)rechecked.add(claim);
            else retained.put(claim,initial.get(i));
            ctx.decision("s6",Map.of("branch",changed?"RECHECK":"RETAIN","claimId",claim,"scopeId",scope,
                    "reason",changed?"NEW_EVIDENCE":"NO_CHANGE"));
        }
        var traces=checked.stream().flatMap(Collection::stream)
                .<Map<String,Object>>map(row->new LinkedHashMap<>(map(row,"trace"))).toList();
        ReadingPriorities.annotate(selected.cues(),selected.origins(),traces);
        ctx.current();
        var finals=judge(ctx,plan,"FINAL",claims,checked,selected.starts(),traces,review,retained);
        revalidate.run();
        sources.freeze(project,pins,map(plan,"fingerprints"));
        ctx.step("s6","已筛查 "+ids.size()+" 条命题，重核 "+rechecked.size()+" 条，保留 "+retained.size()+" 条",
                "SUCCEEDED",99,Map.of("scopeId",scope,"outputIds",ids,"hits",finals.stream()
                        .filter(d->Boolean.TRUE.equals(d.get("adoptable"))).count()));
        var result=new LinkedHashMap<String,Object>();
        result.put("scopeId",scope);
        result.put("expandedPlanId",plan.get("id"));
        result.put("stage","COMPLETE");
        result.put("rules",RULES);
        result.put("status",partial?"PARTIAL":"SUCCEEDED");
        result.put("batches",batches);
        result.put("reviewRev",review.revision());
        result.put("reusedVersions",reused);
        result.put("missingVersionIds",List.of());
        result.put("screenedClaimIds",ids);
        result.put("recheckedClaimIds",rechecked);
        result.put("retainedClaimIds",List.copyOf(retained.keySet()));
        result.put("externalCalls",map(receipt,"budget").get("requests"));
        result.put("supplement",receipt);
        return result;
    }

    static boolean published(Map<String,Object> task) {
        return "SUCCEEDED".equals(task.get("status")) || "PARTIAL".equals(task.get("status"));
    }

    /** A run view and a subsequent draft insert must use the same provenance check. */
    static Map<String,Object> checkedExcerpt(ResearchStore store,FrozenSources sources,String project,
                                             String run,String scope,String claimId,String id) {
        return checkedExcerpt(store.find(project,EVIDENCE,id),sources,run,scope,claimId,id);
    }

    static Map<String,Object> checkedExcerpt(Map<String,Object> record,FrozenSources sources,
                                             String run,String scope,String claimId,String id) {
        if(record==null || !run.equals(record.get("runId")))throw stale();
        var evidence=new LinkedHashMap<>(map(record,"payload"));
        if(!scope.equals(evidence.get("scopeId")) || !id.equals(evidence.remove("evidenceId"))
                || !id.equals(key(scope,claimId,sources.digest(evidence))))throw stale();
        evidence.put("evidenceId",id);
        return evidence;
    }

    private boolean validEvidence(String project,String run,String scope,Map<String,Object> decision) {
        if(!(decision.get("evidenceIds") instanceof List<?> ids) || ids.isEmpty())return false;
        try {
            String claim=required(decision,"claimId");
            for(Object value:ids) {
                if(!(value instanceof String id) || id.isBlank())return false;
                checkedExcerpt(store,sources,project,run,scope,claim,id);
            }
            return true;
        } catch(VerificationProblem | org.springframework.dao.TransientDataAccessException unavailable) {
            return false;
        }
    }

    // Fail closed in this projection only. Do not overwrite the frozen review or other claims.
    private static void hideUnverified(Map<String,Object> row) {
        row.put("adoptable",false);
        row.put("verdict","PENDING");
        row.put("reasonCodes",List.of("SOURCE_INVALID"));
        row.put("gaps",List.of("证据编号或原文无法核对，请重新核验"));
        row.keySet().removeAll(Set.of("sentence","sentenceRev","sentenceId","evidenceChanges","previousEvidenceChanges"));
        row.put("comparisonUnavailable",true);
        row.put("evidenceIds",List.of());
        row.put("checks",rows(row,"checks").stream().map(check->{
            var copy=new LinkedHashMap<>(check);
            copy.put("evidenceIds",List.of());
            return copy;
        }).toList());
    }

    void populate(String project,Map<String,Object> plan,Map<String,Object> task,Map<String,Object> view,
                  boolean scopeValid) {
        var scope=required(plan,"scopeId");
        String rules=required(plan,"rules");
        int rev=reviewRevision(task);
        String original=plan.containsKey("initialScopeId")?required(plan,"initialScopeId"):scope;
        var initial=store.find(project,REVIEW,reviewKey(original,"INITIAL",rules,rev));
        boolean published=published(task);
        boolean previousPartial="PARTIAL".equals(map(task,"result").get("status"));
        var complete=published || previousPartial?store.find(project,REVIEW,reviewKey(scope,"FINAL",rules,rev)):null;
        view.put("scopeValid",scopeValid);
        view.put("timeline",task.getOrDefault("timeline",List.of()));
        view.put("steps",plan.get("steps"));
        view.put("rules",plan.get("rules"));
        if(initial==null)return;
        view.put("missingVersionIds",initial.getOrDefault("missingVersionIds",List.of()));
        // No task result is published if every claim is still pending.
        if(!stringList(view.get("missingVersionIds")).isEmpty() && rows(view,"batches").isEmpty())
            view.put("batches",FrozenSources.batches(rows(plan,"versions")));
        var decisions=new ArrayList<>(rows(initial,"decisions"));
        view.put("originDates",initial.get("originDates"));
        view.put("traces",initial.get("traces"));
        view.put("initialAt",initial.get("checkedAt"));
        if(complete!=null) {
            if(!original.equals(scope)){
                view.put("initialTraces",initial.get("traces"));
                view.put("originDates",complete.get("originDates"));
                view.put("traces",complete.get("traces"));
                view.put("missingVersionIds",complete.get("missingVersionIds"));
            }
            view.put("artifactRev",complete.getOrDefault("reviewRev",complete.get("revision")));
            var finals=new ArrayList<Map<String,Object>>();
            for(var finalDecision:rows(complete,"decisions")) {
                var d=new LinkedHashMap<>(finalDecision);
                if(!scopeValid || !published)d.put("adoptable",false);
                else if(Boolean.TRUE.equals(d.get("adoptable"))
                        && !validEvidence(project,required(task,"id"),scope,d))hideUnverified(d);
                finals.add(d);
            }
            decisions.addAll(finals);
            view.put("summary",VerificationVerdicts.summary(finals));
            view.put("finalAt",complete.get("checkedAt"));
            view.put("reusedVersions",map(task,"result").getOrDefault("reusedVersions",0));
            view.put("retryChecks",map(task,"result").getOrDefault("retryChecks",0));
        } else view.put("stage","INITIAL");
        view.put("decisions",decisions);
    }
}
