package com.cupk.research.analysis;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReferencePriorityTest {
    @Test void eachMarkerUsesItsOwnSentenceAndKeepsWeakEdges() {
        var refs=new ArrayList<Map<String,Object>>();
        var corpus=new ArrayList<Map<String,Object>>();
        for(int i=1;i<=4;i++) {
            refs.add(Map.of("id","r"+i,"label",""+i,"doi","10.1000/r"+i,"raw","Paper "+i));
            corpus.add(Map.of("id","target"+i,"doi","10.1000/r"+i,"title","Target "+i));
        }
        var paper=Map.<String,Object>of("id","origin","title","Source","references",refs,
                "blocks",List.of(Map.of("id","b","page",3,"text","相关工作见 [1]。我们与基线 [2] 比较。我们采用 [3] 的方法。")),
                "citationMarkers",List.of(Map.of("blockId","b","label","1"),Map.of("blockId","b","label","2"),Map.of("blockId","b","label","3")));
        corpus.add(paper);
        var ranked=CitationRelevance.rank(paper);
        assertEquals(List.of("r3","r2","r1","r4"),ranked.stream().map(r->r.get("id")).toList());
        assertEquals(List.of("METHOD_DEPENDENCY","EXPERIMENTAL_COMPARISON","BACKGROUND","UNKNOWN"),
                ranked.stream().map(r->r.get("category")).toList());
        assertEquals("相关工作见 [1]。",CitationGraph.maps(ranked.get(2).get("contextEvidence")).getFirst().get("text"));
        assertTrue(ranked.getLast().get("reason").toString().contains("书目"));
        assertEquals(4,CitationGraph.maps(CitationGraph.build(corpus).get("edges")).size());
    }

    @Test void absentMarkerCannotBorrowTheMethodFromItsBlock() {
        var ranked=CitationRelevance.rank(Map.of("references",List.of(Map.of("id","r1","label","1")),
                "blocks",List.of(Map.of("id","b","text","We use [2].")),
                "citationMarkers",List.of(Map.of("blockId","b","referenceId","r1","text","[1]"))));
        assertEquals("UNKNOWN",ranked.getFirst().get("category"));
        assertEquals(List.of(),ranked.getFirst().get("contextEvidence"));
    }
}
