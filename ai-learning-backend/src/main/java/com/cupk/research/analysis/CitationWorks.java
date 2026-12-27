package com.cupk.research.analysis;

import com.cupk.research.core.ResearchChronology;
import com.cupk.research.documents.ScholarlyStructureParser;
import java.util.*;
import java.util.regex.Pattern;
import static com.cupk.research.analysis.CitationGraph.*;

/** Resolve research identity separately from reference matching. A title is never a version merge key. */
final class CitationWorks {
    private CitationWorks() {}
    record Work(String id,List<Map<String,Object>> versions) {
        Map<String,Object> node() {
            var entries=new ArrayList<Map<String,Object>>();
            var dates=new ArrayList<Map<String,Object>>();
            for(var paper:versions) {
                var date=ResearchChronology.date(paper);
                dates.add(date);
                var entry=new LinkedHashMap<String,Object>();
                entry.put("versionId",paper.get("id"));
                entry.put("parseRev",paper.getOrDefault("parseRevision",1));
                entry.put("workId",paper.getOrDefault("workId",paper.get("id")));
                entry.put("workRev",paper.getOrDefault("workRev",1));
                entry.put("indexRev",text(paper,"indexVersion"));
                entry.put("label",ScholarlyStructureParser.printedTitle(text(paper,"title")));
                for(String key:List.of("documentVersion","sourceVersion","sha256","doi","arxivId","filename"))
                    if(paper.containsKey(key))entry.put(key,paper.get(key));
                String type=metadata(paper,"documentType");
                if(type.isBlank())type=metadata(paper,"type");
                entry.put("type",type.isBlank()?"UNKNOWN":type);
                putDate(entry,date);
                entries.add(entry);
            }
            var node=new LinkedHashMap<String,Object>();
            node.put("id",id);node.put("workId",id);
            node.put("versions",entries);
            node.put("label",entries.getFirst().get("label"));
            node.put("type",entries.getFirst().get("type"));
            putDate(node,ResearchChronology.earliest(dates));
            return node;
        }
    }
    private static void putDate(Map<String,Object> record,Map<String,Object> date) {
        String published=text(date,"reportedDate");
        record.put("date",date);
        record.put("published",published.matches("\\d{4}(-\\d\\d){0,2}")?published:"");
        record.put("year",text(date,"start").isEmpty()?"":text(date,"start").substring(0,4));
    }

    static String metadata(Map<String,Object> paper,String key) {
        String value=text(paper,key);
        if(value.isBlank() && paper.get("metadata") instanceof Map<?,?> metadata)
            value=Objects.toString(metadata.get(key),"");
        return value;
    }

    private static boolean incompatible(Map<String,Object> a,Map<String,Object> b) {
        if(ResearchChronology.sameWork(a,b))return false;
        if(("INDEPENDENT".equals(a.get("duplicateDecision")) && text(a,"matchedVersionId").equals(b.get("id")))
                || ("INDEPENDENT".equals(b.get("duplicateDecision")) && text(b,"matchedVersionId").equals(a.get("id"))))return true;
        var aid=ResearchChronology.identifiers(a);
        var bid=ResearchChronology.identifiers(b);
        for(var key:aid.keySet())if(bid.containsKey(key) && !aid.get(key).equals(bid.get(key)))return true;
        return confirmed(a) && confirmed(b) && !text(a,"workId").equals(text(b,"workId"));
    }
    private static boolean confirmed(Map<String,Object> paper) {
        String id=text(paper,"workId");
        return !id.isEmpty() && (!id.equals(paper.get("id")) ||
                paper.get("workRev") instanceof Number number && number.intValue()>1);
    }
    private static String id(Map<String,Object> paper) {
        return text(paper,"workId").isBlank()?text(paper,"id"):text(paper,"workId");
    }

    static List<Work> group(List<Map<String,Object>> papers) {
        var seen=new HashSet<String>();
        var groups=new ArrayList<List<Map<String,Object>>>();
        for(var original:papers) {
            if(text(original,"id").isBlank() || !seen.add(text(original,"id")))
                throw new IllegalArgumentException("论文ID缺失或重复");
            var paper=original;
            if(text(paper,"workId").isBlank()) {
                paper=new LinkedHashMap<>(original);
                paper.put("workId",paper.get("id"));
            }
            var added=paper;
            var next=new ArrayList<Map<String,Object>>();
            next.add(paper);
            for(var iterator=groups.iterator();iterator.hasNext();) {
                var group=iterator.next();
                if(group.stream().anyMatch(old->ResearchChronology.sameWork(added,old))) {
                    next.addAll(group);iterator.remove();
                }
            }
            groups.add(next);
        }
        var works=new ArrayList<Work>();
        for(var group:groups) {
            group.sort(Comparator.comparing(p->text(p,"id")));
            if(group.size()>1 && group.stream().anyMatch(a->group.stream().anyMatch(b->incompatible(a,b)))) {
                // Conflicting transitive identifiers cannot override a confirmed separation.
                var explicit=new TreeMap<String,List<Map<String,Object>>>();
                for(var paper:group)explicit.computeIfAbsent(id(paper),k->new ArrayList<>()).add(paper);
                explicit.forEach((key,versions)->works.add(new Work(key,versions)));
            } else {
                var key=group.stream().map(CitationWorks::id).min(String::compareTo).orElseThrow();
                works.add(new Work(key,group));
            }
        }
        works.sort(Comparator.comparing(Work::id));
        return works;
    }

    private static final Pattern ARXIV_VERSION=Pattern.compile("(?i)(?<![\\d.])(\\d{4}\\.\\d{4,5}v\\d+)\\b");
    static String version(Map<String,Object> row) {
        for(String key:List.of("sourceVersion","arxivId","raw")) {
            var m=ARXIV_VERSION.matcher(metadata(row,key));
            if(m.find())return m.group(1).toLowerCase(Locale.ROOT);
        }
        return "";
    }
}
