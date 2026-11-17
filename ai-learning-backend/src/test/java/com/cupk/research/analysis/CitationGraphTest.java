package com.cupk.research.analysis;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class CitationGraphTest {
    @Test void ranksCitedFoundationAndPreservesEvidence() {
        var papers = List.of(
            Map.<String,Object>of("id", "a", "title", "Foundation", "doi", "10.1000/foundation", "references", List.of()),
            Map.<String,Object>of("id", "b", "title", "Follow up", "references", List.of(Map.of("id", "r1", "doi", "https://doi.org/10.1000/FOUNDATION", "raw", "Foundation"))),
            Map.<String,Object>of("id", "c", "title", "Another", "references", List.of(Map.of("id", "r2", "title", "Foundation", "raw", "Foundation"))));
        var graph = CitationGraph.build(papers);
        assertEquals(2, ((List<?>) graph.get("edges")).size());
        var nodes = (List<Map<String,Object>>) graph.get("nodes");
        var foundation = nodes.stream().filter(n -> n.get("id").equals("a")).findFirst().orElseThrow();
        assertEquals(2, foundation.get("inDegree"));
        assertTrue((double) foundation.get("rank") > nodes.stream().filter(n -> n.get("id").equals("b")).mapToDouble(n -> (double)n.get("rank")).findFirst().orElseThrow());
        assertEquals(1.0, nodes.stream().mapToDouble(n -> (double)n.get("rank")).sum(), 1e-8);
    }

    @Test void titleSimilarityNeverInventsEdgesAndAmbiguousIdentityIsRejected() {
        var papers = List.of(
            Map.<String,Object>of("id", "a", "title", "Graph networks for science"),
            Map.<String,Object>of("id", "b", "title", "Graph networks for science improved", "references", List.of(Map.of("title", "Graph networks", "raw", "Graph networks"))));
        assertTrue(((List<?>) CitationGraph.build(papers).get("edges")).isEmpty());
    }

    @Test void computesDirectedBetweennessForBridge() {
        var papers = List.of(
            Map.<String,Object>of("id", "a", "title", "A", "doi", "10.1/a", "references", List.of(Map.of("doi", "10.1/b", "raw", "B"))),
            Map.<String,Object>of("id", "b", "title", "B", "doi", "10.1/b", "references", List.of(Map.of("doi", "10.1/c", "raw", "C"))),
            Map.<String,Object>of("id", "c", "title", "C", "doi", "10.1/c"));
        var nodes = (List<Map<String,Object>>) CitationGraph.build(papers).get("nodes");
        var bridge = nodes.stream().filter(n -> n.get("id").equals("b")).findFirst().orElseThrow();
        assertTrue((double) bridge.get("betweenness") > 0);
    }

    @Test void exactPrintedTitleMatchesButConflictingDoiDoesNot() {
        var papers = List.of(
            Map.<String,Object>of("id", "a", "title", "Graph networks for scientific discovery", "doi", "10.1/a"),
            Map.<String,Object>of("id", "b", "title", "Follow up", "references", List.of(Map.of("raw", "Smith. Graph networks for scientific discovery. 2020."))),
            Map.<String,Object>of("id", "c", "title", "Different", "references", List.of(Map.of("doi", "10.1/conflicting", "title", "Graph networks for scientific discovery", "raw", "Graph networks for scientific discovery"))));
        assertEquals(1, ((List<?>)CitationGraph.build(papers).get("edges")).size());
    }
}
