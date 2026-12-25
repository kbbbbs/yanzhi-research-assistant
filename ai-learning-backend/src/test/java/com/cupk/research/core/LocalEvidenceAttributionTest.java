package com.cupk.research.core;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** D03: citation direction, attribution and empirical observations are independent. */
class LocalEvidenceAttributionTest {
    private static final Map<String,Object> EXISTS=Map.of("claimType","EXISTS","quantifier","ANY",
            "conditions",Map.of("object","图像建模","method","局部注意力","workType","实验"));
    private static final String RESULT="图像建模的局部注意力实验，测试 NLL 为 2.80 bits/dim。";
    private static final String REF="[1] 测试图谱组，合成图谱研究 G01，2019。";

    private static Map<String,Object> relation(String kind) {
        return Map.of("claimType","RELATION","conditions",Map.of("versionIds",List.of("source","target"),
                "relationType",kind,"object","局部注意力"));
    }
    private static Map<String,Object> block(String id,String kind,String body) {
        return Map.of("id",id,"type",kind,"text",body,"page",1);
    }
    private static Map<String,Object> article(List<?> blocks) {
        var paper=new LinkedHashMap<String,Object>();
        paper.put("id","source");
        paper.put("parseRevision",1);
        paper.put("relationTargetTitle","合成图谱研究 G01");
        paper.put("blocks",blocks);
        return paper;
    }
    private static boolean supports(Map<String,Object> claim,Map<String,Object> article) {
        return LocalEvidence.find(claim,article).stream().anyMatch(row->"FOR".equals(row.get("signal")));
    }

    @Test void onlyABibliographicEntryProvesCitationAndThatEntryDoesNotProveAnExperiment() {
        var citing=article(List.of(block("b","paragraph","相关工作中，[1] 报告了"+RESULT),
                block("r","reference",REF)));
        assertTrue(supports(relation("CITES"),citing));
        assertFalse(supports(relation("ADOPTS"),citing));
        assertFalse(supports(relation("RESPONDS"),citing));
        var evidence=LocalEvidence.find(EXISTS,citing);
        assertFalse(evidence.isEmpty());
        assertTrue(evidence.stream().allMatch(e->"CONTEXT".equals(e.get("signal"))));
        assertFalse(supports(relation("CITES"),article(List.of(block("a","paragraph",
                "[1] 合成图谱研究 G01 使用了局部注意力。")))));
    }

    @Test void anIndependentExperimentDoesNotInventACitationAnAdoptionOrAResponse() {
        var experiment=article(List.of(block("b","paragraph","在 TestImage 的 split-A 上，Global-A 与 Local-A 均为八层，"
                +"使用同一训练预算和评测协议。测试集 NLL 越低越好，Global-A 为 3.20 bits/dim，采用局部注意力的 Local-A 为 3.00 bits/dim。")));
        assertTrue(supports(EXISTS,experiment));
        for(String kind:List.of("CITES","ADOPTS","RESPONDS"))assertFalse(supports(relation(kind),experiment));
    }

    @Test void attributedAndReportedResultsCannotSupplyEitherDirectionOfEmpiricalEvidence() {
        for(String row:List.of("据 [2, 3] 报告，"+RESULT,"以往工作发现，"+RESULT,"他人论文中的"+RESULT,
                "本文仅转述"+RESULT,"Lee et al. reported image local attention experiments, test NLL was 2.8.",
                "Lee (2020) evaluated local attention in image experiments. Test NLL was 2.8.",
                "The image experiment with local attention obtained test NLL of 2.8 (Lee, 2020).",
                "图像局部注意力实验的测试 NLL 为 2.80 bits/dim [1]。")) {
            var findings=LocalEvidence.find(EXISTS,article(List.of(block("a","paragraph",row))));
            assertFalse(findings.stream().anyMatch(e->Set.of("FOR","AGAINST").contains(e.get("signal"))),row);
        }
        var value=Map.<String,Object>of("claimType","VALUE","conditions",Map.of("object","图像建模",
                "configuration","bsize=256","metric","NLL","unit","bits/dim","target","2.90","precision",2));
        var findings=LocalEvidence.find(value,article(List.of(block("v","paragraph",
                "据 [1]，图像建模 bsize=256 NLL 为 2.99 bits/dim。"))));
        assertTrue(findings.stream().noneMatch(e->"AGAINST".equals(e.get("signal"))));
    }

    @Test void aRelatedWorkHeadingAndAttributedSetupCannotSupplyMissingExperimentalContext() {
        var related=article(List.of(block("h1","heading","2. Related Work"),
                block("h2","heading","2.1 Image Models"),block("a","paragraph",RESULT)));
        assertFalse(supports(EXISTS,related));
        assertFalse(supports(EXISTS,article(List.of(block("h","heading","相关工作"),block("a","paragraph",RESULT)))));
        assertFalse(supports(EXISTS,article(List.of(block("a","paragraph","据 [1] 的图像建模局部注意力实验，"),
                block("b","paragraph","测试集 NLL 为 2.80 bits/dim。")))));
        var after=article(List.of(block("h","heading","相关工作"),block("a","paragraph",RESULT),
                block("h2","heading","实验结果"),block("b","paragraph",RESULT)));
        var accepted=LocalEvidence.find(EXISTS,after).stream().filter(e->"FOR".equals(e.get("signal"))).toList();
        assertEquals(1,accepted.size());
        assertEquals("b",((Map<?,?>)accepted.getFirst().get("anchor")).get("blockId"));
    }

    @Test void explicitOwnMeasurementWithMethodCitationStillCountsButAnotherAuthorsAdoptionDoesNot() {
        var own=article(List.of(block("a","paragraph","我们采用 [1] 的局部注意力方法，独立完成图像建模实验，测试 NLL 为 2.80 bits/dim。"),
                block("r","reference",REF)));
        assertTrue(supports(EXISTS,own));
        assertTrue(supports(relation("ADOPTS"),own));
        assertFalse(supports(relation("RESPONDS"),own));
        var paraphrase=article(List.of(block("a","paragraph","本文仅转述其他论文的观点：我们采用 [1] 的局部注意力方法。"),
                block("r","reference",REF)));
        assertFalse(supports(relation("ADOPTS"),paraphrase));
        assertFalse(supports(relation("RESPONDS"),article(List.of(block("b","paragraph",
                "Lee 等回应了 [1] 的局部注意力设想。"),block("r","reference",REF)))));
        assertTrue(supports(relation("RESPONDS"),article(List.of(block("a","paragraph",
                "我们直接回应 [1] 的局部注意力问题。"),block("r","reference",REF)))));
    }
}
