package com.cupk.research.analysis;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class CitationRelevanceTest {
    @Test void ranksMethodDependencyWithActualContext() {
        var paper = paper("We adopt the attention mechanism described in [1].", Map.of("referenceId", "r1", "blockId", "b1", "text", "[1]"));
        var ranked = CitationRelevance.rank(paper);
        assertEquals("METHOD_DEPENDENCY", ranked.getFirst().get("category"));
        var evidence = (List<Map<String,Object>>)ranked.getFirst().get("contextEvidence");
        assertEquals(4, evidence.getFirst().get("page"));
        assertEquals("b1", evidence.getFirst().get("blockId"));
        assertTrue(evidence.getFirst().get("text").toString().contains("We adopt"));
        assertTrue(ranked.getFirst().get("reason").toString().contains("规则"));
    }

    @Test void recognizesExperimentalBaselineAndChineseMethod() {
        assertEquals("EXPERIMENTAL_COMPARISON", CitationRelevance.rank(paper("Our model is compared with the baseline in [1].", Map.of("targetReferenceId", "r1", "blockId", "b1"))).getFirst().get("category"));
        assertEquals("METHOD_DEPENDENCY", CitationRelevance.rank(paper("我们采用文献[1]中的优化算法。", Map.of("label", "1", "blockId", "b1"))).getFirst().get("category"));
    }

    @Test void explicitBackgroundIsLowPriority() {
        var item = CitationRelevance.rank(paper("For an overview of related work see [1].", Map.of("label", "1", "blockId", "b1"))).getFirst();
        assertEquals("BACKGROUND", item.get("category"));
        assertEquals(20, item.get("priorityScore"));
    }

    @Test void missingContextAndForgedTargetRemainUnknown() {
        var missing = CitationRelevance.rank(paper("We adopt this method [1].", Map.of("referenceId", "r1", "blockId", "missing"))).getFirst();
        assertEquals("UNKNOWN", missing.get("category"));
        assertTrue(((List<?>)missing.get("contextEvidence")).isEmpty());
        var forged = CitationRelevance.rank(paper("We adopt this method [1].", Map.of("referenceId", "fake", "label", "1", "blockId", "b1"))).getFirst();
        assertEquals("UNKNOWN", forged.get("category"));
        assertTrue(((List<?>)forged.get("contextEvidence")).isEmpty());
    }

    @Test void preservesAllReferencesAndOriginalInput() {
        var original = Map.<String,Object>of("blocks", List.of(Map.of("id", "b1", "page", 4, "text", "We build on [2].")),
                "references", List.of(Map.of("id", "r1", "label", "1", "raw", "First"), Map.of("id", "r2", "label", "2", "raw", "Second")),
                "citationMarkers", List.of(Map.of("label", "2", "blockId", "b1")));
        var ranked = CitationRelevance.rank(original);
        assertEquals(2, ranked.size());
        assertEquals("r2", ranked.getFirst().get("id"));
        assertEquals("UNKNOWN", ranked.get(1).get("category"));
        assertFalse(((Map<?,?>)((List<?>)original.get("references")).getFirst()).containsKey("category"));
    }

    private static Map<String,Object> paper(String text, Map<String,Object> marker) {
        return Map.of("blocks", List.of(Map.of("id", "b1", "page", 4, "text", text)),
                "references", List.of(Map.of("id", "r1", "label", "1", "raw", "Actual reference")),
                "citationMarkers", List.of(marker));
    }
}
