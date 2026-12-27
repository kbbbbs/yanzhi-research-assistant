package com.cupk.research.core;

import com.cupk.research.analysis.CitationGraph;
import com.cupk.research.documents.ReviewEvidence;
import java.util.*;

import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.ResearchOperations.stringList;
import static com.cupk.research.core.VerificationProblem.*;

/** Read-only proposal and confirmation. Neither operation writes a draft or grants adoption. */
final class DraftReview {
    private final ResearchStore store;
    private final FrozenSources sources;
    private final String project;
    private final Map<String,Object> snapshot;
    private final Map<String,Map<String,Object>> versions=new LinkedHashMap<>();
    private final Map<String,List<Map<String,Object>>> evidence=new HashMap<>();
    private final Map<String,List<Map<String,Object>>> verified=new HashMap<>();
    private final Set<String> conflicting=new HashSet<>();
    private final Set<String> incomparable=new HashSet<>();

    DraftReview(ResearchStore store,FrozenSources sources,String project,Map<String,Object> plan,
                Map<String,Object> snapshot) {
        this.store=store;
        this.sources=sources;
        this.project=project;
        this.snapshot=snapshot;
        if(!Boolean.TRUE.equals(snapshot.get("scopeValid")) || !snapshot.containsKey("artifactRev")
                || !Set.of("SUCCEEDED","PARTIAL").contains(snapshot.get("status"))
                || !plan.get("scopeId").equals(snapshot.get("scopeId"))) throw stale();
        for(var pin:rows(plan,"versions"))
            versions.put(required(pin,"versionId"),sources.pinned(project,plan,pin));
        collectEvidence();
    }

    private void collectEvidence() {
        String scope=required(snapshot,"scopeId");
        var proof=new DraftProof(store,sources,project,snapshot);
        for(var decision:rows(snapshot,"decisions")) {
            if(!"FINAL".equals(decision.get("stage"))) continue;
            String verdict=required(decision,"verdict");
            if(!Set.of("SUPPORTED","CONFLICT","INCOMPARABLE","REFUTED").contains(verdict)) continue;
            if(Boolean.TRUE.equals(decision.get("adoptable"))) {
                var fact=proof.resolve(decision);
                if(fact==null)throw stale();
                var links=rows(fact,"sources");
                var version=required(map(links.getFirst(),"anchor"),"versionId");
                verified.computeIfAbsent(version,k->new ArrayList<>()).add(fact);
            }
            for(String id:stringList(decision.get("evidenceIds"))) {
                var record=store.find(project,VerificationEngine.EVIDENCE,id);
                if(record==null || !snapshot.get("runId").equals(record.get("runId")))throw stale();
                var item=new LinkedHashMap<>(map(record,"payload"));
                if(!id.equals(item.remove("evidenceId")) || !scope.equals(item.get("scopeId"))
                        || !id.equals(VerificationEngine.key(scope,required(decision,"claimId"),sources.digest(item))))
                    throw stale();
                if("ORIGIN".equals(item.get("role")))continue;
                var anchor=map(item,"anchor");
                String version=required(anchor,"versionId");
                var paper=versions.get(version);
                if(paper==null || !required(item,"quote").equals(sources.excerpt(paper,anchor).get("quote")))
                    throw stale();
                if("CONFLICT".equals(verdict)) {
                    if(!Set.of("FOR","AGAINST").contains(item.get("direction")))continue;
                    conflicting.add(version);
                }
                if("INCOMPARABLE".equals(verdict))incomparable.add(version);
                var entry=Map.of("anchor",item.get("anchor"),"quote",item.get("quote"),
                        "evidenceId",id,"verdict",verdict,"role",item.get("role"),"direction",item.get("direction"));
                evidence.computeIfAbsent(version,k->new ArrayList<>()).add(entry);
            }
        }
    }

    Map<String,Object> propose(String mode,String idea,String summary,String confirmation) {
        var graph=CitationGraph.build(List.copyOf(versions.values()));
        String topic=!idea.isBlank()?idea:summary;
        if(topic.isBlank())topic=rows(snapshot,"origins").stream().map(c->required(c,"text"))
                .findFirst().orElse("本次选文所涉及的研究问题");
        var grouped=new LinkedHashMap<Integer,List<Map<String,Object>>>();
        var refs=new ArrayList<Map<String,Object>>();
        for(var node:rows(graph,"nodes")) {
            int component=positive(node,"component");
            var papers=grouped.computeIfAbsent(component,k->new ArrayList<>());
            for(var edition:rows(node,"versions")) {
                var entry=describe(node,edition,topic);
                papers.add(entry);
                refs.add(Map.of("workId",entry.get("nodeId"),"versionId",entry.get("versionId"),
                        "title",entry.get("title"),"parseRev",entry.get("parseRev")));
            }
        }
        var parts=new ArrayList<Map<String,Object>>();
        for(var group:grouped.entrySet()) {
            var papers=group.getValue();
            var root=papers.getFirst();
            var isolated="ISOLATED".equals(root.get("role"));
            var title=(isolated?"孤立研究 · ":"引用分量 "+group.getKey()+" · ")+root.get("title");
            var question="结合《"+root.get("title")+"》考察以下问题。"+topic;
            var conflicts=papers.stream().anyMatch(p->conflicting.contains(p.get("versionId")));
            var differences=papers.stream().anyMatch(p->incomparable.contains(p.get("versionId")));
            var disagreements=new ArrayList<String>();
            if(conflicts)disagreements.add("所选范围的终检发现相反证据，存在冲突，请对照两侧原文。");
            if(differences)disagreements.add("终检发现实验条件不可比，不能据此判优。");
            if(disagreements.isEmpty())disagreements.add("当前终检未定位到该分量的直接冲突，仍需核对适用条件。");
            parts.add(Map.of("component",group.getKey(),"title",title,"isolated",isolated,
                    "question",question,"disagreement",String.join("",disagreements),"papers",papers));
        }
        String scope=required(snapshot,"scopeId");
        // Reconstruct the proposal from the current pins on both requests. The id binds
        // the entire proposal and the exact run revision, not a client-supplied list.
        String outlineId=sources.digest(Map.of("project",project,"scopeId",scope,"runId",snapshot.get("runId"),
                "artifactRev",snapshot.get("artifactRev"),"idea",idea,"abstract",summary,"components",parts));
        var result=new LinkedHashMap<String,Object>();
        result.put("mode",mode);
        result.put("scopeId",scope);
        result.put("status","UNVERIFIED");
        result.put("externalCalls",0);
        result.put("outlineId",outlineId);
        result.put("components",parts);
        result.put("references",refs);
        if("REVIEW".equals(mode)) {
            if(!outlineId.equals(confirmation))
                throw new VerificationProblem(409,"OUTLINE_CHANGED","提纲或选文已变化，请重新预览提纲。");
            result.put("body",body(parts));
        }
        return result;
    }

    private Map<String,Object> describe(Map<String,Object> node,Map<String,Object> edition,String topic) {
        String version=required(edition,"versionId");
        var paper=versions.get(version);
        var excerpts=evidence.getOrDefault(version,List.of());
        var details=ReviewEvidence.inspect(paper,topic,excerpts);
        for(var field:details.values()) {
            var actual=sources.excerpt(paper,map(field,"anchor"));
            if(!field.get("quote").equals(actual.get("quote")))throw stale();
        }
        String role=required(node,"role");
        String reason=switch(role) {
            case "FOUNDATION" -> "在本分量内有 "+node.get("inDegree")+" 项研究引用，作为梳理问题的起点。";
            case "DERIVED" -> "引用本分量其他研究，适合追查方法或结果的变化。";
            case "BRIDGE" -> "既引用他文又被引用，适合核对研究间的衔接。";
            default -> "没有可解析的组内引用边，单列核对，不据此推断其他研究支持它。";
        };
        var entry=new LinkedHashMap<String,Object>();
        entry.put("nodeId",node.get("id"));
        entry.put("versionId",version);
        entry.put("parseRev",edition.get("parseRev"));
        var title=Objects.toString(edition.get("label"),"").strip();
        entry.put("title",title.isEmpty()?Objects.toString(paper.get("filename"),version):title);
        entry.put("role",role);
        entry.put("reason",reason);
        entry.put("method",details.getOrDefault("method",Map.of()).getOrDefault("value","未报告"));
        entry.put("limitation",details.getOrDefault("limitations",Map.of()).getOrDefault("value","未报告"));
        entry.put("fields",details);
        var versionTag=Objects.toString(edition.get("sourceVersion"),"").strip();
        if(versionTag.isEmpty() && edition.get("documentVersion") instanceof Number n)versionTag="版本 "+n;
        entry.put("versionLabel",versionTag);
        entry.put("evidence",excerpts);
        var lines=new ArrayList<Map<String,Object>>();
        for(var field:details.entrySet()) {
            boolean method="method".equals(field.getKey());
            lines.add(sentence(entry,method?"METHOD":"LIMITATION",
                    (method?"方法":"局限")+"　"+field.getValue().get("value"),List.of(field.getValue())));
        }
        for(var fact:verified.getOrDefault(version,List.of()))
            lines.add(sentence(entry,"CHECKED",required(fact,"text"),rows(fact,"sources")));
        var seen=new HashSet<String>();
        for(var excerpt:excerpts) {
            if(!"CONFLICT".equals(excerpt.get("verdict")))continue;
            var quote=required(excerpt,"quote");
            if(quote.codePointCount(0,quote.length())<8 || !seen.add(quote))continue;
            lines.add(sentence(entry,"DISPUTED","分歧原文「"+quote+"」",List.of(excerpt)));
            if(seen.size()==2)break;
        }
        entry.put("sentences",lines);
        var primary=excerpts.stream().filter(x->"CONFLICT".equals(x.get("verdict"))).findFirst()
                .or(()->details.values().stream().findFirst()).or(()->excerpts.stream().findFirst());
        entry.put("source",primary.orElse(null));
        return entry;
    }

    private static Map<String,Object> sentence(Map<String,Object> paper,String kind,String text,
                                               List<Map<String,Object>> sources) {
        return Map.of("nodeId",paper.get("nodeId"),"versionId",paper.get("versionId"),
                "kind",kind,"text",text,"sources",sources);
    }

    private static String body(List<Map<String,Object>> parts) {
        var text=new StringBuilder("短综述（待核）");
        for(var group:parts) {
            text.append("\n\n").append(group.get("title")).append("\n")
                    .append(Boolean.TRUE.equals(group.get("isolated"))?"研究问题　":"基石问题　")
                    .append(group.get("question")).append('\n');
            for(var paper:rows(group,"papers")) {
                String label=switch(required(paper,"role")) {
                    case "FOUNDATION" -> "基石研究";
                    case "ISOLATED" -> "独立材料";
                    default -> "衍生证据";
                };
                text.append(label).append("　《").append(paper.get("title")).append("》");
                if(!paper.get("versionLabel").toString().isEmpty())text.append("（").append(paper.get("versionLabel")).append("）");
                text.append(paper.get("reason")).append("方法　").append(paper.get("method"))
                        .append("。局限　").append(paper.get("limitation")).append("。");
                for(var line:rows(paper,"sentences")) {
                    if(Set.of("CHECKED","DISPUTED").contains(line.get("kind")))
                        text.append('\n').append(line.get("text"));
                }
                text.append('\n');
            }
            text.append("分歧　").append(group.get("disagreement"));
        }
        return text.toString();
    }
}
