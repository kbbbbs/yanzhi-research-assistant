package com.cupk.research.analysis;

import java.util.*;

/** Reading cues for the selected corpus only. They never create evidence or remove a file. */
public final class ReadingPriorities {
    private ReadingPriorities() {}
    public record Link(List<String> keys,boolean contextual,String referenceId) {}
    public record Origin(String work, List<String> keys,List<Link> references,String date) {}
    private record Edge(String work,boolean contextual,String referenceId) {}

    public static List<Link> references(Map<String,Object> paper) {
        if(!(paper.get("references") instanceof List<?> refs) || refs.isEmpty())return List.of();
        return CitationRelevance.rank(paper).stream().map(ref->new Link(CitationGraph.keys(ref),
                Set.of("METHOD_DEPENDENCY","EXPERIMENTAL_COMPARISON").contains(ref.get("category")),
                Objects.toString(ref.get("id"),""))).filter(ref->!ref.keys().isEmpty()).toList();
    }

    public static Origin entry(String work,Map<String,Object> identity,List<Link> references,String date) {
        return new Origin(work,CitationGraph.keys(identity),references,date);
    }

    private static String unique(List<String> keys,Map<String,Set<String>> index) {
        var strong=keys.stream().filter(k->!k.startsWith("title:")).toList();
        Set<String> choices=new HashSet<>();
        for(String k:strong.isEmpty()?keys:strong){
            Set<String> matches=index.getOrDefault(k,Set.of());
            if(matches.size()>1)return null;
            choices.addAll(matches);
        }
        return choices.size()==1?choices.iterator().next():null;
    }

    private static Map<String,Double> scores(Map<String,Set<String>> graph) {
        var scores=new HashMap<String,Double>();
        var adjacent=new HashMap<String,Set<String>>();
        for(String work:graph.keySet())adjacent.put(work,new TreeSet<>());
        graph.forEach((key,targets)->targets.forEach(t->{adjacent.get(key).add(t);adjacent.get(t).add(key);}));
        var remaining=new TreeSet<>(graph.keySet());
        while(!remaining.isEmpty()){
            var queue=new ArrayDeque<String>();
            queue.add(remaining.pollFirst());
            var members=new ArrayList<String>();
            while(!queue.isEmpty()){
                String work=queue.remove();
                members.add(work);
                for(String near:adjacent.get(work))if(remaining.remove(near))queue.add(near);
            }
            var links=new ArrayList<Set<Integer>>();
            for(String work:members) {
                var out=new TreeSet<Integer>();
                for(String target:graph.get(work))out.add(members.indexOf(target));
                links.add(out);
            }
            double[] ranks=CitationGraph.pageRank(links);
            for(int i=0;i<members.size();i++)scores.put(members.get(i),members.size()==1?0:ranks[i]);
        }
        return scores;
    }

    private static final List<String> TYPES=List.of("METHOD_CITATION","CITATION","TOPIC","UNRESOLVED_DATE","EXCLUDED");

    public static void annotate(Map<String,Origin> versions, Map<String,Set<String>> originalWorks,
                                List<Map<String,Object>> traces) {
        Map<String,Set<String>> byId=new HashMap<>(), graph=new TreeMap<>();
        for(var v:versions.values()){
            graph.putIfAbsent(v.work,new TreeSet<>());
            for(String key:v.keys)byId.computeIfAbsent(key,k->new HashSet<>()).add(v.work);
        }
        var edges=new HashMap<String,List<Edge>>();
        versions.forEach((id,v)->{
            var links=new ArrayList<Edge>();
            for(var ref:v.references){
                String target=unique(ref.keys,byId);
                if(target==null || target.equals(v.work))continue;
                graph.get(v.work).add(target);
                links.add(new Edge(target,ref.contextual,ref.referenceId));
            }
            edges.put(id,links);
        });
        var scores=scores(graph);
        var byClaim=new HashMap<String,List<Map<String,Object>>>();
        for(var trace:traces) {
            String cid=trace.get("claimId").toString(), vid=trace.get("versionId").toString();
            if("EXCLUDED".equals(trace.get("mode"))){
                trace.put("priorityReason","EXCLUDED");
                continue;
            }
            var cited=edges.get(vid).stream().filter(e->originalWorks.get(cid).contains(e.work))
                    .max(Comparator.comparing(Edge::contextual));
            String cue="TOPIC";
            if("UNCERTAIN".equals(trace.get("dateRelation")))cue="UNRESOLVED_DATE";
            else if(cited.isPresent()){
                var link=cited.get();
                cue=link.contextual?"METHOD_CITATION":"CITATION";
                if(!link.referenceId.isEmpty())trace.put("referenceId",link.referenceId);
            }
            trace.put("priorityReason",cue);
            trace.put("componentRank",scores.get(versions.get(vid).work));
            byClaim.computeIfAbsent(cid,k->new ArrayList<>()).add(trace);
        }
        for(var items:byClaim.values()){
            items.sort(Comparator.<Map<String,Object>>comparingInt(t->TYPES.indexOf(t.get("priorityReason")))
                .thenComparing(t->(Double)t.get("componentRank"),Comparator.reverseOrder())
                .thenComparing(t->versions.get(t.get("versionId")).date,Comparator.reverseOrder())
                .thenComparing(t->versions.get(t.get("versionId")).work)
                .thenComparing(t->t.get("versionId").toString()));
            for(int i=0;i<items.size();i++)items.get(i).put("readingOrder",i+1);
        }
    }
}
