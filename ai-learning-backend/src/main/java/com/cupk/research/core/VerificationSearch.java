package com.cupk.research.core;

import java.util.*;

import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.VerificationProblem.rows;

/** E07. Local-only scope has no authorization to embed a query remotely.
 * Rank both queries for review, but scan the entire text for contrary observations. */
final class VerificationSearch {
    private VerificationSearch() {}
    private static final List<String> NEGATIVE=List.of("没有","未能","无改善","退化","局限","更差","不显著",
            "no improvement","declin","fail","worse","negative","limitation","not significant","degrad");
    private record Hit(String id,int page,int order,int score) {}
    private static final Comparator<Hit> ORDER=Comparator.comparingInt(Hit::score).reversed()
            .thenComparingInt(Hit::page).thenComparingInt(Hit::order).thenComparing(Hit::id);

    private static void add(Map<String,Object> trace,String route,List<Hit> hits) {
        // With only the keyword route enabled, reciprocal-rank fusion preserves this order.
        var ranked=hits.stream().sorted(ORDER).limit(20).toList();
        trace.put(route+"Hits",ranked.size());
        trace.put(route+"Blocks",ranked.stream().limit(8).map(Hit::id).toList());
    }

    static Map<String,Object> trace(Map<String,Object> claim,Map<String,Object> paper) {
        var terms=new LinkedHashSet<String>();
        var conditions=map(claim,"conditions");
        for(String field:List.of("object","method","dataset","baseline","metric","configuration","unit","workType")) {
            String word=Objects.toString(conditions.get(field),"").strip().toLowerCase(Locale.ROOT);
            if(!word.isEmpty())terms.add(word);
        }
        var positive=new ArrayList<Hit>();
        var counter=new ArrayList<Hit>();
        var result=new LinkedHashMap<String,Object>();
        int index=0;
        for(var block:rows(paper,"blocks")) {
            String text=Objects.toString(block.get("text"),"").toLowerCase(Locale.ROOT);
            int score=(int)terms.stream().filter(text::contains).count();
            int order=index++;
            if(score==0 || !(block.get("id") instanceof String id)) continue;
            int page=block.get("page") instanceof Number n?n.intValue():Integer.MAX_VALUE;
            positive.add(new Hit(id,page,order,score));
            int negative=(int)NEGATIVE.stream().filter(text::contains).count();
            counter.add(new Hit(id,page,order,score+negative*4));
        }
        add(result,"target",positive);
        add(result,"counter",counter);
        result.put("mode","KEYWORD_ONLY");
        result.put("degradedReason","NO_EMBEDDING_GRANT");
        result.put("scannedBlocks",index);
        return result;
    }
}
