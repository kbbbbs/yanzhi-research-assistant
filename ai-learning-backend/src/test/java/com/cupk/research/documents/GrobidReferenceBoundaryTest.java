package com.cupk.research.documents;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class GrobidReferenceBoundaryTest {
    @Test void actualFinalReferenceSeparatesBiographyAndRejectsFourSpuriousBibliographyEntries() throws Exception {
        Map<String,Object> fixture;
        try(var input=getClass().getResourceAsStream("/research/tgrs-biography-reference.json")) {
            fixture=new ObjectMapper().readValue(input,new TypeReference<>() { });
        }
        var last=(Map<String,Object>)fixture.get("reference");
        String originalRaw=last.get("raw").toString();
        var refs=new ArrayList<Map<String,Object>>();refs.add(last);refs.addAll(rows(fixture,"followingReferences"));
        var fallback=Map.<String,Object>of("blocks",List.of(),"sections",List.of(),"references",List.of());
        var actual=GrobidStructureMerger.merge("source",3,fallback,
                List.of(Map.of("page",18,"width",612,"height",792)),Map.of("references",refs));
        var clean=rows(actual,"references");
        assertEquals(1,clean.size());
        assertEquals("b35",clean.getFirst().get("id"));
        assertEquals("10.1190/geo2021-0450.1",clean.getFirst().get("doi"));
        assertFalse(clean.getFirst().get("raw").toString().contains("received"));
        assertFalse(clean.getFirst().get("title").toString().contains("received"));
        var biographies=rows(actual,"blocks").stream().filter(block->"biography".equals(block.get("type"))).toList();
        assertEquals(5,biographies.size());
        assertTrue(biographies.stream().anyMatch(block->block.get("text").toString().startsWith("Yuhang Sun received")));
        assertTrue(biographies.stream().allMatch(block->Integer.valueOf(18).equals(block.get("page"))));
        assertTrue(clean.getFirst().get("raw").toString().endsWith("10.1190/geo2021-0450.1."));
        assertEquals("PAGE_ONLY",clean.getFirst().get("coordinateCoverage"));
        assertFalse(clean.getFirst().containsKey("bbox"));
        assertEquals(originalRaw,last.get("raw"));
    }
    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> rows(Map<String,Object> value,String key) {
        return (List<Map<String,Object>>)value.getOrDefault(key,List.of());
    }
}
