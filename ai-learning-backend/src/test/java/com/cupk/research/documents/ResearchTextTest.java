package com.cupk.research.documents;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ResearchTextTest {
    @Test void translationRoundTripRetainsFormulaCodeAndCitations() {
        String source = "The value $\\beta_1=0.9$ in [11].\n```python\nx = 2\n```\n\\[a^2+b^2=c^2\\]";
        var protection = ProtectedTranslation.protect(source);
        assertEquals(source, protection.restore(protection.text()));
        assertThrows(IllegalArgumentException.class, () -> protection.restore("A translation missing placeholders"));
    }

    @Test void reconstructsNumberedHierarchyAndReferences() {
        var parser = new ScholarlyStructureParser();
        var pages = List.of(Map.<String,Object>of("page",1,"text","Attention Is All You Need\nAbstract\nA model uses attention.\n1 Introduction\nText.\n1.1 Encoder\nMore.\n1.1.1 Layer\nFinal.\nReferences\n[11] A. Author. A real paper. 2017. doi:10.1000/test"));
        var structure = parser.fromPages("p1",1,pages);
        var sections = (List<Map<String,Object>>) structure.get("sections");
        assertTrue(sections.stream().anyMatch(s -> Integer.valueOf(3).equals(s.get("level"))));
        var refs = (List<Map<String,Object>>) structure.get("references");
        assertEquals(1,refs.size());
        assertEquals("10.1000/test",refs.getFirst().get("doi"));
    }

    @Test void contentIdentitySurvivesFormattingButDoesNotMergeRelatedPapers() {
        String content = "A transformer encodes token sequences using scaled dot product attention. ".repeat(30);
        assertTrue(ScholarlyStructureParser.overlap(content,content.replace(" ","\n")) > .99);
        assertTrue(ScholarlyStructureParser.overlap(content,"A diffusion model estimates noise using a denoising objective. ".repeat(30)) < .3);
    }
}
