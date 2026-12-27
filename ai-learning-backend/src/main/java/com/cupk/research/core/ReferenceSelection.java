package com.cupk.research.core;

import com.cupk.research.analysis.CitationRelevance;
import java.util.*;
import java.util.function.Supplier;
import static com.cupk.research.core.VerificationProblem.*;

/** A citation ID is local to a paper and its parse revision. Never accept acquisition metadata from the browser. */
final class ReferenceSelection {
    private ReferenceSelection() {}

    static List<Map<String,Object>> preview(Map<String,Object> paper) {
        var references=CitationRelevance.rank(paper);
        var counts=new HashMap<String,Integer>();
        for(var row:references) if(row.get("id") instanceof String id)counts.merge(id,1,Integer::sum);
        for(var row:references) {
            row.put("paperId",paper.get("id"));
            row.put("documentVersion",paper.get("documentVersion"));
            row.put("parseRevision",paper.get("parseRevision"));
            row.put("paperRevision",paper.get("revision"));
            boolean valid=row.get("id") instanceof String id && !id.isBlank() && counts.get(id)==1;
            boolean selectable=valid && !Boolean.TRUE.equals(paper.get("archived"))
                    && ("READY".equals(paper.get("status")) || "PARTIAL".equals(paper.get("status")));
            row.put("selectable",selectable);
            if(!selectable)row.put("unavailableReason",valid ? "原件已归档或解析尚未就绪" : "引用标识缺失或重复，请先核对原文");
        }
        return references;
    }

    // Bibliographies often have a printed identifier but no reliably extracted title.
    // Accept only one unambiguous arXiv ID, with a matching parser result. Never use a
    // URL supplied by the PDF as a download target, or submit an entire citation as a query.
    private static final java.util.regex.Pattern PRINTED_ARXIV=java.util.regex.Pattern.compile(
            "(?i)\\barxiv(?:\\s*\\.\\s*org/(?:abs|pdf)/|\\s*:\\s*)(\\d{4}\\.\\d{4,5}(?:v[1-9]\\d*)?)(?![\\w/])");

    static void attachPrintedSource(Map<String,Object> row,Map<String,Object> request) {
        if(!Objects.toString(request.get("pdfUrl"),"").isBlank())return;
        var matcher=PRINTED_ARXIV.matcher(Objects.toString(row.get("raw"),""));
        var ids=new LinkedHashSet<String>();
        while(matcher.find())ids.add(matcher.group(1).toLowerCase(Locale.ROOT));
        String id=Objects.toString(row.get("arxivId"),"").toLowerCase(Locale.ROOT);
        if(ids.size()!=1 || !ids.contains(id)) {
            request.remove("arxivId");
            return;
        }
        request.put("arxivId",id);
        request.put("source","arxiv");
        request.put("url","https://arxiv.org/abs/"+id);
        request.put("pdfUrl","https://arxiv.org/pdf/"+id);
        request.put("title","arXiv:"+id);
    }

    static void checkVersion(Map<String,Object> paper,Map<String,Object> request) {
        for(String field:List.of("documentVersion","parseRevision","paperRevision")) {
            int expected=positive(request,field);
            if(!Objects.equals(expected,paper.get(field.equals("paperRevision")?"revision":field)))
                throw new VerificationProblem(409,"REFERENCE_STALE","原件或解析修订已变化，请重新选择参考文献");
        }
    }

    static List<Map<String,Object>> resolve(Map<String,Object> paper,Map<String,Object> request,
                                            Supplier<List<Map<String,Object>>> candidates) {
        only(request,"paperId","documentVersion","parseRevision","paperRevision","confirmed","maxPapers","referenceIds");
        if(!Boolean.TRUE.equals(request.get("confirmed")))throw invalid("请先确认勾选的参考文献");
        checkVersion(paper,request);
        int limit=request.containsKey("maxPapers")?positive(request,"maxPapers"):5;
        if(limit>20 || !(request.get("referenceIds") instanceof List<?> ids) || ids.isEmpty() || ids.size()>limit)
            throw invalid("请勾选至少 1 篇且不超过本次数量上限的参考文献，最多 20 篇");
        var available=new HashMap<String,Map<String,Object>>();
        for(var item:candidates.get())
            if(Boolean.TRUE.equals(item.get("selectable")))available.put((String)item.get("id"),item);
        var selected=new ArrayList<Map<String,Object>>();
        for(Object key:ids) {
            var reference=key instanceof String id ? available.remove(id) : null;
            if(reference==null)throw invalid("勾选项不属于当前论文、标识重复或不可获取，请重新核对");
            selected.add(reference);
        }
        return selected;
    }
}
