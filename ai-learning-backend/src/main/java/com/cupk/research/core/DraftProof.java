package com.cupk.research.core;

import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.ResearchOperations.stringList;
import static com.cupk.research.core.VerificationProblem.*;

/** Reconstruct a sentence exclusively from its published decision and pinned excerpts.
 * Created per locked request. A missing dependency invalidates only the affected line. */
final class DraftProof {
    private final ResearchStore store;
    private final FrozenSources sources;
    private final String project,run,scope;
    private final Map<String,Object> plan;
    private final Map<String,Map<String,Object>> pins=new HashMap<>();
    private final Map<String,Map<String,Object>> claims=new HashMap<>();
    private final Map<String,Map<String,Object>> decisions=new HashMap<>();
    private final Map<String,List<String>> dateSources=new HashMap<>();
    private final int artifactRev;
    private final Map<String,Object> draft;
    private QuestionProof questionProof;
    private final boolean published;

    DraftProof(ResearchStore store,FrozenSources sources,String project,Map<String,Object> draft) {
        this(store,sources,project,draft,0);
    }

    private DraftProof(ResearchStore store,FrozenSources sources,String project,Map<String,Object> draft,int historicalRev) {
        this.draft=draft;
        this.store=store;
        this.sources=sources;
        this.project=project;
        run=required(draft,"runId");
        scope=required(draft,"scopeId");
        if(draft.containsKey("questionVersions") && !draft.containsKey("planId")) {
            plan=null;published=false;artifactRev=0;
            return;
        }
        plan=store.find(project,"verification_plan",required(draft,"planId"));
        var task=store.find(project,"task",run);
        published=task!=null && VerificationEngine.published(task);
        // A retry does not retract the previously published independent sentences.
        // They must still reproduce exactly, and no new adoption is possible here.
        boolean retryingPartial=task!=null && Set.of("QUEUED","RUNNING","FAILED","CANCELLED").contains(task.get("status"))
                && "PARTIAL".equals(map(task,"result").get("status"))
                && scope.equals(map(task,"result").get("scopeId"))
                && VerificationEngine.RULES.equals(map(task,"result").get("rules"));
        int rev=historicalRev==0?VerificationEngine.reviewRevision(task):historicalRev;
        var result=store.find(project,"verification_review",VerificationEngine.reviewKey(scope,"FINAL",VerificationEngine.RULES,rev));
        var initial=plan!=null && plan.containsKey("initialScopeId")?result:
                store.find(project,"verification_review",VerificationEngine.reviewKey(scope,"INITIAL",VerificationEngine.RULES,rev));
        if(plan==null || task==null || initial==null || result==null || !"FINAL".equals(result.get("stage"))
                || !scope.equals(result.get("scopeId")) || !scope.equals(plan.get("scopeId"))
                || !VerificationEngine.RULES.equals(plan.get("rules"))
                || !run.equals(map(plan,"receipt").get("runId")) || !(published || retryingPartial)
                || !VerificationScopes.TASK.equals(task.get("type"))
                || !scope.equals(map(task,"result").get("scopeId"))
                || !plan.getOrDefault("initialScopeId",scope).equals(map(task,"input").get("scopeId"))
                || !plan.get("planId").equals(map(task,"input").get("planId"))
                || !plan.get("id").equals(map(task,"result").getOrDefault("expandedPlanId",plan.get("planId")))) {
            artifactRev=0;
            return;
        }
        artifactRev=result.containsKey("reviewRev")?positive(result,"reviewRev"):positive(result,"revision");
        for(var d:rows(initial,"originDates"))
            dateSources.put(required(d,"claimId"),stringList(d.get("versionIds")));
        for(var p:rows(plan,"versions"))pins.put(required(p,"versionId"),p);
        for(var c:rows(plan,"claimSnapshots"))claims.put(required(c,"id"),c);
        for(var d:rows(result,"decisions"))decisions.put(required(d,"claimId"),d);
    }

    int revision() { return artifactRev; }

    /** Validate an entire scope on adoption. Existing sentences retain their own dependency set. */
    boolean currentScope(VerificationScopes scopes) {
        if(artifactRev==0 || !published)return false;
        try {
            // Exactly the same claim and document checks as the run view.
            scopes.revalidate(project,plan);
            return true;
        } catch(VerificationProblem | ResponseStatusException e) {return false;}
    }

    private Map<String,Object> paper(String id) {
        if(!pins.containsKey(id))throw stale();
        return sources.pinned(project,plan,pins.get(id));
    }

    private Map<String,Object> excerpt(String id,String claimId) {
        return VerificationEngine.checkedExcerpt(store,sources,project,run,scope,claimId,id);
    }

    private static final java.util.regex.Pattern TITLE = java.util.regex.Pattern.compile(
            "(?iu)^(?:题名|标题|title)(?:\\h*[:：]\\h*|\\h+)(.+)$");
    private static final java.util.regex.Pattern AUTHORS = java.util.regex.Pattern.compile(
            "(?iu)(?:^|(?<=\\h)(?=作者))(?:作者|authors?)(?:\\h*[:：]\\h*|\\h+)(.{1,280}?)(?=\\h+(?:年份|版本|year|version|日期|单位|摘要)(?:\\h|[:：])|$)");
    private static final java.util.regex.Pattern BODY = java.util.regex.Pattern.compile(
            "(?iu)^(?:摘要|引言|正文|参考文献|abstract|introduction|references)(?:\\h|[:：]|$)");

    /** Some text extracts have a labelled byline but no structured author field.
     * Do not infer authors from the body, citations or PDF application metadata. */
    private static void readByline(Map<String,Object> src,Map<String,Object> evidence){
        String title=Objects.toString(evidence.get("title"),"").strip();
        var named=TITLE.matcher(title);
        if(named.matches())evidence.put("title",named.group(1).strip());
        if(!Objects.toString(evidence.get("author"),"").isBlank())return;
        int remaining=10;
        for(var block:rows(src,"blocks")){
            if(block.get("page") instanceof Number n && n.intValue()>1)break;
            for(String header:Objects.toString(block.get("text"),"").split("\\R",11)){
                String line=header.strip();
                if(line.isEmpty())continue;
                if(--remaining<0 || line.length()>500 || BODY.matcher(line).find())return;
                var author=AUTHORS.matcher(line);
                if(author.find()){
                    evidence.put("author",author.group(1).strip());
                    return;
                }
            }
        }
    }

    private void locate(Map<String,Object> evidence) {
        var anchor=map(evidence,"anchor");
        var src=paper(required(anchor,"versionId"));
        if(!required(evidence,"quote").equals(sources.excerpt(src,anchor).get("quote")))throw stale();
        var meta=map(src,"metadata");
        for(String field:List.of("title","filename","author","year")){
            Object value=meta.getOrDefault(field,src.get(field));
            if(value==null && field.equals("author"))value=meta.getOrDefault("authors",src.get("authors"));
            if(value instanceof List<?> authors)value=String.join("、",authors.stream().map(Object::toString).toList());
            if(value!=null)evidence.put(field,value.toString());
        }
        readByline(src,evidence);
        if(!evidence.containsKey("year") && evidence.containsKey("reportedDate"))
            evidence.put("year",evidence.get("reportedDate").toString());
    }

    private String citedWork(String claimId,Map<String,Object> evidence) {
        // Use the reconciled work from the frozen finding, including pre-existing
        // runs whose evidence payload still contains the uploaded version's ID.
        String version=required(map(evidence,"anchor"),"versionId");
        var slice=store.get(project,"verification_slice",VerificationEngine.key(scope,version,VerificationEngine.RULES));
        if(!scope.equals(slice.get("scopeId")) || !version.equals(slice.get("versionId")))throw stale();
        for(var finding:rows(slice,"findings")){
            if(claimId.equals(map(finding,"trace").get("claimId"))
                    && stringList(finding.get("evidenceIds")).contains(evidence.get("evidenceId")))
                return required(finding,"workId");
        }
        throw stale();
    }

    /** A successful ANY/EXISTS sentence uses its first qualifying observation. Do
     * not cite unrelated experiments, the proposed question or counterexamples. */
    Map<String,Object> resolve(Map<String,Object> expected) {
        return published?reconstruct(expected):null;
    }

    private Map<String,Object> reconstruct(Map<String,Object> expected) {
        try {
            var cid=required(expected,"claimId");
            var decision=decisions.get(cid);
            var claim=claims.get(cid);
            if(claim==null || decision==null || !"FINAL".equals(decision.get("stage"))
                    || !"SUPPORTED".equals(decision.get("verdict")) || !Boolean.TRUE.equals(decision.get("adoptable"))
                    || !decision.entrySet().containsAll(expected.entrySet())
                    || !claim.get("revision").equals(expected.get("claimRev"))
                    || !expected.get("claimRev").equals(store.get(project,"verification_claim",cid).get("revision")))
                return null;
            boolean any="EXISTS".equals(claim.get("claimType")) && "ANY".equals(claim.get("quantifier"));
            var direct=new ArrayList<Map<String,Object>>();
            var origins=new HashSet<String>();
            String first=null;
            for(String id:stringList(decision.get("evidenceIds"))){
                var evidence=excerpt(id,cid);
                var anchor=map(evidence,"anchor");
                String version=required(anchor,"versionId");
                if("ORIGIN".equals(evidence.get("role"))){
                    locate(evidence);
                    origins.add(version);
                } else if("FOR".equals(evidence.get("direction"))){
                    if(first==null)first=version;
                    if(any && !first.equals(version))continue;
                    locate(evidence);
                    evidence.put("workId",citedWork(cid,evidence));
                    direct.add(evidence);
                }
            }
            if(direct.isEmpty() || origins.isEmpty() || rows(claim,"origins").stream()
                    .anyMatch(o->!origins.contains(o.get("versionId"))))return null;
            // An earlier edition containing the same passage can establish a
            // different start date than the edition selected as the quotation.
            if(!Set.of("RELATION","VALUE").contains(claim.get("claimType"))){
                if(!dateSources.containsKey(cid))return null;
                for(String version:dateSources.get(cid))paper(version);
            }
            // A relation also depends on the identity of the cited version.
            for(String id:stringList(map(claim,"conditions").get("versionIds")))paper(id);
            var verified=new LinkedHashMap<String,Object>();
            verified.put("text",required(decision,"sentence"));
            verified.put("status","VERIFIED");
            verified.put("selected",expected);
            verified.put("artifactRev",artifactRev);
            verified.put("sources",direct);
            verified.put("evidenceIds",direct.stream().map(e->e.get("evidenceId")).toList());
            return verified;
        } catch(VerificationProblem | ResponseStatusException lost) {return null;}
    }

    void recheck(Map<String,Object> line) {
        if(!"VERIFIED".equals(line.get("status")))return;
        var selected=map(line,"selected");
        if(selected.containsKey("chartId")){
            try {
                var actual=ChartBinding.line(store,sources,project,draft,required(selected,"chartId"),positive(selected,"chartRev"));
                if(line.entrySet().containsAll(actual.entrySet()))return;
            } catch(VerificationProblem | ResponseStatusException stale) {
                // Preserve the original version for history, but remove its citation from current exports.
            }
            line.put("sourceInvalid",true);
            invalidate(line);
            return;
        }
        if(selected.containsKey("questionTaskId")) {
            if(questionProof==null)questionProof=new QuestionProof(store,sources,project,draft);
            if(!questionProof.stillVerified(line,selected)) {
                line.put("sourceInvalid",true);
                invalidate(line);
            }
            return;
        }
        var proof=this;
        // A recovered batch may add earlier evidence. Keep a previously adopted
        // sentence bound to its own published proof while the claim remains supported.
        if(line.get("artifactRev") instanceof Number n && n.intValue()>0 && n.intValue()<artifactRev
                && Boolean.TRUE.equals(decisions.getOrDefault(selected.get("claimId"),Map.of()).get("adoptable"))){
            proof=new DraftProof(store,sources,project,Map.of("runId",run,"scopeId",scope,"planId",plan.get("id")),n.intValue());
        }
        var updated=proof.reconstruct(selected);
        if(updated==null || !line.entrySet().containsAll(updated.entrySet())){
            line.put("sourceInvalid",true);
            invalidate(line);
        }
    }

    static void invalidate(Map<String,Object> line){
        // Retain the published wording for comparison, never an active citation.
        line.putIfAbsent("originalText",line.get("text"));
        line.put("status","INVALIDATED");
        line.put("evidenceIds",List.of());
        line.remove("sources");
        line.remove("selected");
        line.remove("artifactRev");
    }

    private static final java.util.regex.Pattern NUMBER=java.util.regex.Pattern.compile(
            "[+−-]?\\d+(?:[.,]\\d+)?(?:[eE][+−-]?\\d+)?");
    private static final java.util.regex.Pattern MODALITIES=java.util.regex.Pattern.compile(
            "(?:三种|三类|三个|3种|3个|多|全|所有|全部|各|跨)模态|all three modalities",java.util.regex.Pattern.CASE_INSENSITIVE);

    /** Explain conservative blocks, never upgrade a claim from lexical similarities. */
    static Map<String,Object> reviewIssue(Map<String,Object> line) {
        var reasons=new LinkedHashMap<String,String>();
        String original=Objects.toString(line.get("originalText"),"");
        String text=required(line,"text");
        if(Boolean.TRUE.equals(line.get("scopeChanged")))reasons.put("SCOPE_CHANGED","已更换核验范围，请按新范围重新核查。");
        if(Boolean.TRUE.equals(line.get("sourceInvalid")))reasons.put("SOURCE_INVALID","引用依据或修订已失效，请重新核验。");
        if(original.isBlank()) {
            reasons.put("NO_VERIFIED_SOURCE","尚未绑定可采用的终检依据。");
        } else if(original.equals(text)) {
            if(reasons.isEmpty())reasons.put("RECONFIRM","已恢复原句，请重新预览并确认终检依据。");
        } else {
            if(original.contains("图像") || original.toLowerCase(Locale.ROOT).contains("image")){
                boolean expanded=MODALITIES.matcher(text).find();
                for(var name:List.of("音频","视频")){
                    String english=name.equals("音频")?"audio":"video";
                    if(!original.contains(name) && !original.toLowerCase(Locale.ROOT).contains(english)
                            && (expanded || text.contains(name) || text.toLowerCase(Locale.ROOT).contains(english)))
                        reasons.put("MISSING_"+english.toUpperCase(Locale.ROOT),"原句未覆盖"+name+"，需另核"+name+"实证。");
                }
            }
            if(!numbers(original).equals(numbers(text)))
                reasons.put("VALUE_CHANGED","数值已改变，须核对原表行列、方法配置和单位。");
            if(text.matches("(?is).*(?:配置|层|批量|批次|数据集|batch|layers?|bits/dim|表\\s*\\d+).*"))
                reasons.put("CHECK_CONFIGURATION","需重新核对数据集、配置与指标条件。");
            if(reasons.isEmpty())reasons.put("TEXT_CHANGED","表述已改变，请核对原句、方法和适用范围。");
        }
        return Map.of("lineId",required(line,"lineId"),"originalText",original,
                "reasonCodes",List.copyOf(reasons.keySet()),"message",String.join("",reasons.values()));
    }

    private static List<String> numbers(String text){
        return NUMBER.matcher(text).results().map(java.util.regex.MatchResult::group).toList();
    }
}
