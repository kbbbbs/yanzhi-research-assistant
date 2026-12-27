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
    @Test void wordCallbacksMergeIntoSourceLineWithoutCrossingColumnGutter() {
        var page=Map.<String,Object>of("page",1,"lines",List.of(
                // Cover-word coordinates read from the actual 541-page UDL source, normalized by 612x792.
                Map.of("text","Understanding","fontSize",17.215,"bbox",List.of(157.848/612,156.53271/792,282.96662/612,173.74771/792)),
                Map.of("text","Deep","fontSize",17.215,"bbox",List.of(289.425/612,156.53271/792,332.686295/612,173.74771/792)),
                Map.of("text","Learning","fontSize",17.215,"bbox",List.of(339.14195443/612,156.53271/792,413.54518443/612,173.74771/792)),
                Map.of("text","Left","fontSize",10,"bbox",List.of(.10,.30,.17,.315)),
                Map.of("text","column","fontSize",10,"bbox",List.of(.18,.30,.28,.315)),
                Map.of("text","Right","fontSize",10,"bbox",List.of(.58,.30,.66,.315)),
                Map.of("text","column","fontSize",10,"bbox",List.of(.67,.30,.77,.315))));
        var structure=new ScholarlyStructureParser().fromPages("book",1,List.of(page));
        var blocks=(List<Map<String,Object>>)structure.get("blocks");
        assertEquals("Understanding Deep Learning",structure.get("title"));
        assertEquals(3,blocks.size());
        assertEquals("Left column",blocks.get(1).get("text"));
        assertEquals("Right column",blocks.get(2).get("text"));
        assertEquals(List.of(157.848/612,156.53271/792,413.54518443/612,173.74771/792),blocks.getFirst().get("bbox"));
    }
    @Test void adjacentCjkFragmentsDoNotAcquireInventedWordSpaces() {
        var page=Map.<String,Object>of("page",1,"lines",List.of(
                Map.of("text","深度","fontSize",16,"bbox",List.of(.1,.1,.15,.13)),
                Map.of("text","学习","fontSize",16,"bbox",List.of(.155,.1,.205,.13))));
        var structure=new ScholarlyStructureParser().fromPages("book",1,List.of(page));
        assertEquals("深度学习",((List<Map<String,Object>>)structure.get("blocks")).getFirst().get("text"));
    }
    @Test void ocrMarkdownHeadingsIdentifyReferencesAndRetainRawAnchorIdentity() {
        var pages=List.of(
                Map.<String,Object>of("page",1,"method","DEEPSEEK_OCR","text","# Actual paper title\n## Abstract\nOriginal abstract text."),
                Map.<String,Object>of("page",10,"method","DEEPSEEK_OCR","text","## References\n[1] Jimmy Lei Ba. Adam: A Method for Stochastic Optimization.\n[2] A source citation. doi:10.1000/test"));
        var structure=new ScholarlyStructureParser().fromPages("scan",1,pages);
        assertEquals("Actual paper title",structure.get("title"));
        var references=(List<Map<String,Object>>)structure.get("references");assertEquals(2,references.size());
        assertEquals("10.1000/test",references.get(1).get("doi"));
        var heading=((List<Map<String,Object>>)structure.get("blocks")).stream().filter(block->"## References".equals(block.get("text"))).findFirst().orElseThrow();
        assertEquals("heading",heading.get("type"));
        assertEquals("b-"+ScholarlyStructureParser.digest("scan:1:10:0:## References").substring(0,20),heading.get("id"));
    }
    @Test void markdownHashInsideCodeAndDisplayMathRemainsLiteral() {
        String raw="# Real paper title\n```python\n## References\nprint('# marker')\n```\n$$\n# References\n\\newcommand{\\f}[1]{#1}\n$$\n## References\n[1] Genuine source reference.";
        var structure=new ScholarlyStructureParser().fromPages("scan",1,List.of(Map.of("page",1,"method","DEEPSEEK_OCR","text",raw)));
        var sections=(List<Map<String,Object>>)structure.get("sections");
        assertEquals(1,sections.stream().filter(section->"References".equals(section.get("title"))).count());
        var blocks=(List<Map<String,Object>>)structure.get("blocks");
        assertTrue(blocks.stream().anyMatch(block->"print('# marker')".equals(block.get("text"))));
        assertTrue(blocks.stream().anyMatch(block->"\\newcommand{\\f}[1]{#1}".equals(block.get("text"))));
        assertEquals(1,((List<?>)structure.get("references")).size());
    }
}
