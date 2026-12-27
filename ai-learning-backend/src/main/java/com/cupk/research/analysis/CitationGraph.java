package com.cupk.research.analysis;

import java.util.*;
import java.util.regex.Pattern;
import com.cupk.research.documents.ScholarlyStructureParser;

/** Directed bibliographic graph. Only explicit reference identity creates an edge. */
public final class CitationGraph {
    private CitationGraph() { }
    private static final Pattern AUTHOR_TITLE_YEAR = Pattern.compile(
            "^[^.。]{1,250}[.。]\\h*([^.。]{1,350})[.。]\\h*(?:18|19|20)\\d{2}[a-z]?[.。]?\\h*$");
    private static final Pattern DOI_PREFIX = Pattern.compile("^(?:https?://(?:dx\\.)?doi\\.org/|doi:\\s*)", Pattern.CASE_INSENSITIVE);

    static String printedReferenceTitle(Map<String,Object> reference) {
        var printed=AUTHOR_TITLE_YEAR.matcher(text(reference,"raw").strip());
        return printed.matches()?printed.group(1).strip():"";
    }

    public static Map<String,Object> build(List<Map<String,Object>> papers) {
        if (papers.size() > 500) throw new IllegalArgumentException("引用图最多包含500篇论文");
        var works=CitationWorks.group(papers);
        var resolver=new Resolver(works);
        var links=new ArrayList<Set<Integer>>();
        var nodes=new ArrayList<Map<String,Object>>();
        for(var work:works) {
            links.add(new TreeSet<>());
            nodes.add(work.node());
        }
        var edges=new LinkedHashMap<Pair,List<Map<String,Object>>>();
        var unresolved=new ArrayList<Map<String,Object>>();
        for(int i=0;i<works.size();i++) for(var paper:works.get(i).versions()) {
            var anchors=new CitationAnchors(paper);
            for(var reference:maps(paper.get("references"))) {
                var hit=resolver.match(reference);
                var item=anchors.citation(reference);
                if(hit.target()<0) {
                    String printed=printedReferenceTitle(reference);
                    if(!printed.isEmpty())item.put("title",printed);
                    String edition=CitationWorks.version(reference);
                    if(!edition.isEmpty())item.put("arxivId",edition);
                    item.put("reason",hit.kind());
                    unresolved.add(item);
                    continue;
                }
                if(i==hit.target())continue;
                links.get(i).add(hit.target());
                item.put("targetVersionIds",hit.versions());
                item.put("match",hit.kind());
                edges.computeIfAbsent(new Pair(i,hit.target()),pair->new ArrayList<>()).add(item);
            }
        }
        var directed=new ArrayList<Map<String,Object>>();
        edges.forEach((pair,items)->{
            var first=items.getFirst();
            directed.add(Map.of("id","cite-"+pair.source()+"-"+pair.target(),
                    "source",works.get(pair.source()).id(),"target",works.get(pair.target()).id(),
                    "relation","CITES","match",first.get("match"),"evidence",first,"citations",items));
        });
        var components=CitationRanking.assign(nodes,links,CitationRanking.LIMIT);
        nodes.sort(Comparator.<Map<String,Object>>comparingInt(n->"ISOLATED".equals(n.get("role"))?1:0)
                .thenComparingInt(n->(int)n.get("component")).thenComparingInt(n->(int)n.get("position")));
        return Map.of("nodes",nodes,"edges",directed,"related",TopicRelations.relate(works,links),
                "fileCount",papers.size(),"workCount",works.size(),"edgeCount",directed.size(),
                "components",components,"unresolvedReferences",unresolved,
                "algorithm",Map.of("pageRankDamping",.85,"pageRankTolerance",CitationRanking.TOLERANCE,
                        "iterationLimit",CitationRanking.LIMIT,"betweenness","directed Brandes, normalized within weak components"));
    }

    private record Pair(int source,int target) {}
    private record Hit(int target,String kind,List<String> versions) {}
    private record Entry(int work,Map<String,Object> paper) {}

    /** Resolve exact identifiers first. Keep a title collision unresolved even if the
     * first matching document is a different edition of the citing paper. */
    private static final class Resolver {
        private final Map<String,List<Entry>> index=new HashMap<>();

        Resolver(List<CitationWorks.Work> works) {
            for(int i=0;i<works.size();i++) for(var version:works.get(i).versions()) {
                var entry=new Entry(i,version);
                for(String key:keys(version)) index.computeIfAbsent(key,k->new ArrayList<>()).add(entry);
            }
        }

        Hit match(Map<String,Object> reference) {
            var candidates=new TreeMap<Integer,Set<String>>();
            String kind="";
            var queries=new LinkedHashSet<>(keys(reference));
            String raw=text(reference,"raw").strip();
            var authorTitleYear=AUTHOR_TITLE_YEAR.matcher(raw);
            if(authorTitleYear.matches()) {
                String exact=normalizedTitle(authorTitleYear.group(1));
                if(exact.length()>=6)queries.add("printed:"+exact);
            }
            // Match complete printed fields only. A title prefix is not a reference identity.
            for(String part:raw.split("[。]|\\.\\s+")) {
                String title=normalizedTitle(part);
                if(title.length()>=16)queries.add("printed:"+title);
            }
            // Each known strong identifier must point at the same work. Filtering each
            // version separately could silently discard a second, contradictory match.
            Set<Integer> strong=null;
            for(String key:queries)if(key.startsWith("doi:") || key.startsWith("arxiv:")) {
                var ids=new HashSet<Integer>();
                for(var entry:index.getOrDefault(key,List.of()))ids.add(entry.work());
                if(ids.isEmpty())continue;
                if(strong==null)strong=ids;
                else strong.retainAll(ids);
                if(strong.isEmpty())return new Hit(-1,"AMBIGUOUS_IDENTITY",List.of());
            }
            String version=CitationWorks.version(reference);
            for(String query:queries) {
                boolean printed=query.startsWith("printed:");
                boolean title=printed || query.startsWith("title:");
                if(title && strong!=null)break;
                String key=printed?"title:"+query.substring("printed:".length()):query;
                for(var entry:index.getOrDefault(key,List.of())) {
                    if(strong!=null && !strong.contains(entry.work()))continue;
                    if(!compatibleStrongIdentity(reference,entry.paper()))continue;
                    if(!version.isEmpty() && !version.equals(CitationWorks.version(entry.paper())))continue;
                    candidates.computeIfAbsent(entry.work(),k->new TreeSet<>()).add(text(entry.paper(),"id"));
                    if(kind.isEmpty())kind=printed?"EXACT_TITLE_IN_REFERENCE":query.substring(0,query.indexOf(':'));
                }
            }
            if(candidates.size()!=1)return new Hit(-1,candidates.isEmpty()?"NOT_IN_SELECTED_CORPUS":"AMBIGUOUS_IDENTITY",List.of());
            return new Hit(candidates.firstKey(),kind,List.copyOf(candidates.firstEntry().getValue()));
        }
    }

    static double[] pageRank(List<Set<Integer>> links) {
        return CitationRanking.pageRank(links);
    }

    static List<String> keys(Map<String,Object> record) {
        var merged = new LinkedHashMap<>(record);
        if (record.get("metadata") instanceof Map<?,?> metadata) metadata.forEach((k,v) -> merged.putIfAbsent(k.toString(), v));
        List<String> keys = new ArrayList<>();
        merged.putAll(com.cupk.research.core.ResearchChronology.identifiers(record));
        String doi = DOI_PREFIX.matcher(text(merged,"doi").strip()).replaceFirst("").toLowerCase(Locale.ROOT).replaceAll("[.,;]+$", "");
        String arxiv = text(merged,"arxivId").replaceAll("(?i)^.*arxiv\\.org/(?:abs|pdf)/", "").replaceAll("(?i)\\.pdf$", "").replaceAll("v\\d+$", "").toLowerCase(Locale.ROOT);
        String title = normalizedTitle(ScholarlyStructureParser.printedTitle(text(merged, "title")));
        if (!doi.isBlank()) keys.add("doi:" + doi);
        if (!arxiv.isBlank()) keys.add("arxiv:" + arxiv);
        if (!title.isBlank()) keys.add("title:" + title);
        return keys;
    }

    private static boolean compatibleStrongIdentity(Map<String,Object> reference, Map<String,Object> paper) {
        var expected = keys(reference).stream().filter(key -> !key.startsWith("title:")).toList();
        var actual = keys(paper).stream().filter(key -> !key.startsWith("title:")).toList();
        for (String key : expected) {
            String type = key.substring(0, key.indexOf(':') + 1);
            if (actual.stream().anyMatch(candidate -> candidate.startsWith(type)) && !actual.contains(key)) return false;
        }
        return true;
    }

    private static String normalizedTitle(String value) {
        // Keep mathematical signs and word boundaries. A+B is not A−B.
        return java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFC)
                .toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Z}]+"," ").strip().replaceFirst("[.。]$","");
    }

    static String text(Map<String,Object> value, String key) { return Objects.toString(value.get(key), ""); }
    @SuppressWarnings("unchecked") static List<Map<String,Object>> maps(Object value) {
        if (!(value instanceof List<?> list)) return List.of();
        return list.stream().filter(Map.class::isInstance).map(item -> (Map<String,Object>) item).toList();
    }
}
