package com.cupk.research.documents;

import java.util.*;

/** Keeps explicitly requested scientific fields represented within the existing per-paper budget. */
final class ScientificEvidenceSelector {
    private ScientificEvidenceSelector() { }

    static List<Map<String,Object>> select(String question,List<Map<String,Object>> ranked,int limit) {
        var facets=new ArrayList<String>();
        String query=question.toLowerCase(Locale.ROOT);
        if(query.matches("(?s).*(?:gpu|hardware|graphics|processor|显卡|硬件|加速卡|图形处理器).*"))
            facets.add("gpu hardware processor accelerator 显卡 硬件");
        if(query.matches("(?s).*(?:adam|optimi[sz]|learning\\s+rate|优化器|学习率).*"))
            facets.add("adam optimizer beta learning rate 优化器 学习率");
        var selected=new LinkedHashMap<String,Map<String,Object>>();
        var lookup=ScientificLookup.parse(question);
        if(lookup!=null)for(var hit:ranked){
            if(selected.size()>=limit)break;
            if(lookup.matches(hit))selected.putIfAbsent(hit.get("id").toString(),hit);
        }
        var factual=ranked.stream().filter(hit->!"reference".equals(hit.get("type"))).toList();
        var texts=factual.stream().map(hit->Objects.toString(hit.get("text"),"")).toList();
        for(String facet:facets) {
            double[] scores=ScientificBm25.scores(facet,texts);
            int best=-1;
            for(int index=0;index<scores.length;index++)
                if(scores[index]>0 && (best<0 || scores[index]>scores[best]))best=index;
            if(best>=0 && selected.size()<limit) {
                var hit=factual.get(best);
                selected.putIfAbsent(hit.get("id").toString(),hit);
            }
        }
        for(var hit:ranked) {
            if(selected.size()>=limit)break;
            selected.putIfAbsent(hit.get("id").toString(),hit);
        }
        var result=new ArrayList<>(selected.values());
        result.sort(Comparator.comparingDouble(hit->-((Number)hit.get("score")).doubleValue()));
        if(lookup!=null)result.sort(Comparator.comparing(hit->!lookup.matches(hit)));
        return result;
    }
}
