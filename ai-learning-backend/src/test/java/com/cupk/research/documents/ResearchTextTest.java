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
    @Test void sourceTypographyProvidesUnnumberedHeadingLevelsAndTitle() {
        var pages=List.of(Map.<String,Object>of("page",1,"lines",List.of(
                Map.of("text","arXiv:1706.03762v7","fontSize",8),
                Map.of("text","Attention Is All You Need","fontSize",20),
                Map.of("text","Methods","fontSize",16),
                Map.of("text","The body has normal source text.","fontSize",10),
                Map.of("text","Encoder","fontSize",13),
                Map.of("text","This paragraph describes the model.","fontSize",10))));
        var structure=new ScholarlyStructureParser().fromPages("paper",1,pages);
        assertEquals("Attention Is All You Need",structure.get("title"));
        var sections=(List<Map<String,Object>>)structure.get("sections");
        assertTrue(sections.stream().anyMatch(s->"Encoder".equals(s.get("title")) && Integer.valueOf(2).equals(s.get("level"))));
    }
    @Test void developmentGpuQueryRanksTrainedSourceAboveGenericModelAbstract() {
        var scores=ScientificBm25.scores("Which GPUs were used during training?",List.of(
                "Our model is a model for training sequence models. This model is useful.",
                "We trained our models on one machine with eight NVIDIA P100 GPUs.",
                "A reference about recurrent models and training in general."));
        assertTrue(scores[1]>scores[0]);assertTrue(scores[1]>scores[2]);
        assertTrue(ScientificNumbers.covered("使用8块P100 GPU","trained on eight P100 GPUs"));
        assertTrue(ScientificNumbers.covered("使用8块P100 GPU","使用八块P100 GPU"));
        assertFalse(ScientificNumbers.covered("8","0.8"));
    }
}
