package com.cupk.research.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.util.*;

import static com.cupk.research.core.VerificationProblem.*;

/** Materialize only the requested version. Neither the project corpus nor the remote providers are inputs. */
@Component
final class FrozenSources {
    private final ResearchStore store;
    private final ObjectMapper canonical;

    FrozenSources(ResearchStore store, ObjectMapper json) {
        this.store = store;
        this.canonical = json.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    }

    String digest(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.writeValueAsBytes(value)));
        } catch (Exception e) {
            throw new IllegalStateException("无法序列化核验依据", e);
        }
    }

    private Map<String,Object> current(String project, String id, boolean frozen) {
        var p = org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                ? store.lockPaper(project,id) : store.get(project, "paper", id);
        if (Boolean.TRUE.equals(p.get("archived")) || !Set.of("READY","PARTIAL").contains(p.getOrDefault("status",""))
                || !(p.get("blocks") instanceof List<?> blocks) || blocks.isEmpty()
                || !(p.get("indexVersion") instanceof String index) || index.isBlank()
                || !(p.get("sha256") instanceof String sha) || !sha.matches("[a-f0-9]{64}")) {
            if (frozen) throw stale();
            throw invalid("所选文件已归档或缺少可读原文、有效索引，请重新选文");
        }
        return p;
    }

    private Map<String,Object> pin(Map<String,Object> p) {
        return Map.of("workId",p.getOrDefault("workId",p.get("id")), "workRev",p.getOrDefault("workRev",1),
                "versionId",p.get("id"), "parseRev",positive(p,"parseRevision"),
                "indexRev",p.get("indexVersion"), "sha256",p.get("sha256"));
    }

    // Index rebuild counts and preferred reading version are not part of scholarly identity.
    private String fingerprint(Map<String,Object> p) {
        var relevant = new TreeMap<String,Object>();
        for (String k : List.of("documentVersion","sourceVersion","status","pageCount","pages","failedPages","blocks","tables",
                "references","citationMarkers","sourceVersionEvidence","year","published","metadata","doi","arxivId","textFingerprint","title",
                "publicationDate","dateBasis","dateSource","publishedAt")) {
            if (p.containsKey(k)) relevant.put(k,p.get(k));
        }
        // A preference update may reverse the comparison pair without changing
        // membership. Only a declared separation affects scholarly identity here.
        if ("INDEPENDENT".equals(p.get("duplicateDecision")))
            relevant.put("independentFrom",p.get("matchedVersionId"));
        return digest(relevant);
    }

    record Manifest(List<Map<String,Object>> versions, Map<String,String> fingerprints,
                    List<Map<String,Object>> preparation) {}

    /** Preserve the availability known at confirmation without retaining parser exceptions or file paths. */
    private Map<String,Object> coverage(Map<String,Object> paper) {
        var pages=new TreeMap<Integer,String>();
        if (paper.get("pages") instanceof List<?> rows) {
            for (Object entry:rows) {
                if (!(entry instanceof Map<?,?> row) || !(row.get("page") instanceof Number n) || n.intValue()<1) continue;
                var status=Objects.toString(row.get("status"),"");
                String reason=switch (status) {
                    case "FAILED" -> "PAGE_FAILED";
                    case "BLANK" -> "BLANK";
                    case "READY","TEXT_READY","OCR_READY" -> row.get("error")==null ? "" : "NEEDS_REVIEW";
                    default -> "UNKNOWN";
                };
                pages.put(n.intValue(),reason);
            }
        }
        int count=paper.get("pageCount") instanceof Number number ? number.intValue() : 0;
        for(int i=1;i<=Math.min(count,1000);i++) pages.putIfAbsent(i,"UNKNOWN");
        var readable=new ArrayList<Integer>();
        var missing=new ArrayList<Map<String,Object>>();
        pages.forEach((page,reason)->{
            if (reason.isEmpty()) readable.add(page);
            else missing.add(Map.of("page",page,"reason",reason));
        });
        return Map.of("versionId",paper.get("id"),"title",Objects.toString(paper.get("title"),"未命名文献"),
                "status",paper.get("status"),"readablePages",readable,"missingPages",missing,
                "pageStatusKnown",!pages.isEmpty() && !pages.containsValue("UNKNOWN"));
    }

    record Current(Map<String,Object> pin,String fingerprint,String title) {}
    Current inspect(String project,String id) {
        var paper=current(project,id,false);
        return new Current(pin(paper),fingerprint(paper),Objects.toString(paper.get("title"),id));
    }

    Manifest freeze(String project, List<Map<String,Object>> requested, Map<String,Object> previous) {
        if (requested.isEmpty() || requested.size() > 100) throw invalid("请选择 1–100 份文献版本");
        var pins = new ArrayList<Map<String,Object>>();
        var preparation = new ArrayList<Map<String,Object>>();
        var digests = new LinkedHashMap<String,String>();
        for (var input : requested) {
            String id = required(input,"versionId");
            if (digests.containsKey(id)) throw invalid("同一版本不能重复选择");
            var paper = current(project,id,previous != null);
            var actual = pin(paper);
            if (!input.keySet().equals(actual.keySet())) throw invalid("版本字段不完整");
            if (!input.equals(actual)) throw stale();
            String fingerprint = fingerprint(paper);
            if (previous != null && !fingerprint.equals(previous.get(id))) throw stale();
            digests.put(id,fingerprint);
            pins.add(actual);
            preparation.add(coverage(paper));
        }
        return new Manifest(pins,digests,preparation);
    }

    Map<String,Object> resolve(String project, Map<String,Object> anchor) {
        only(anchor,"versionId","parseRev","blockId","start","end","page");
        String id = required(anchor,"versionId");
        var paper = current(project,id,false);
        var result=excerpt(paper,anchor);
        result.put("fingerprint",fingerprint(paper));
        return result;
    }

    Map<String,Object> pinned(String project, Map<String,Object> plan, Map<String,Object> expected) {
        String id=required(expected,"versionId");
        var paper=current(project,id,true);
        if(!pin(paper).equals(expected) || !fingerprint(paper).equals(ResearchOperations.map(plan,"fingerprints").get(id)))
            throw stale();
        return paper;
    }

    Map<String,Object> excerpt(Map<String,Object> paper, Map<String,Object> anchor) {
        if(!Objects.equals(required(anchor,"versionId"),paper.get("id")))throw stale();
        if (!Objects.equals(positive(anchor,"parseRev"),paper.get("parseRevision"))) throw stale();
        String blockId = required(anchor,"blockId");
        var blocks = rows(paper,"blocks").stream().filter(b -> blockId.equals(b.get("id"))).toList();
        if (blocks.size()!=1) throw invalid("原文块不存在或位置不唯一");
        var block = blocks.getFirst();
        if (anchor.containsKey("page") && !Objects.equals(positive(anchor,"page"),block.get("page")))
            throw invalid("原文页码不匹配");
        String raw = required(block,"text");
        int start = nonnegative(anchor,"start"), end = positive(anchor,"end");
        if (start >= end || end > raw.codePointCount(0,raw.length())) throw invalid("原句位置超出文本范围");
        String quote = raw.substring(raw.offsetByCodePoints(0,start),raw.offsetByCodePoints(0,end));
        if (quote.isBlank()) throw invalid("请选取非空原句");
        var result = new LinkedHashMap<>(anchor);
        if (block.containsKey("page")) result.put("page",block.get("page"));
        result.put("quote",quote);
        return result;
    }

    static List<Map<String,Object>> batches(List<Map<String,Object>> pins) {
        var result = new ArrayList<Map<String,Object>>();
        for (int i=0; i<pins.size(); i+=30) {
            var ids=pins.subList(i,Math.min(pins.size(),i+30)).stream().map(p->p.get("versionId")).toList();
            result.add(Map.of("batch",result.size()+1,"versionIds",ids));
        }
        return result;
    }
}
