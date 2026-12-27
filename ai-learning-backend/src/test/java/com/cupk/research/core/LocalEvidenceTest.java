package com.cupk.research.core;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class LocalEvidenceTest {
    private static final String SETUP = "在 TestImage 的 split-A 上，Global-A 与 Local-A 均为八层，使用同一训练预算和评测协议。";
    private static final String MEASURE = "测试集 NLL 越低越好，Global-A 为 3.20 bits/dim，采用局部注意力的 Local-A 为 3.00 bits/dim。";
    private static final String AUDIO = "在 TestAudio 上进行局部注意力实验，Local-A 的测试集 NLL 为 2.80 bits/dim。";

    private Map<String,Object> claim(String type, Object... pairs) {
        var c=new LinkedHashMap<String,Object>();
        for (int i=0;i<pairs.length;i+=2) c.put((String)pairs[i],pairs[i+1]);
        return Map.of("claimType",type,"conditions",c,"quantifier","EFFECT".equals(type)?"GROUP":"ANY");
    }

    private Map<String,Object> effect() {
        return claim("EFFECT","object","图像建模","method","Local-A","baseline","Global-A","dataset","TestImage",
                "split","split-A","configuration","八层","metric","NLL","direction","LOWER","unit","bits/dim");
    }

    private Map<String,Object> exists(String object) {
        return claim("EXISTS","object",object,"method","局部注意力","workType","实验");
    }

    private List<Map<String,Object>> find(Map<String,Object> claim,String... texts) {
        var blocks=new ArrayList<Map<String,Object>>();
        for(String text:texts) blocks.add(Map.of("id","b"+blocks.size(),"page",2,"text",text));
        var result=LocalEvidence.find(claim,Map.of("id","p","parseRevision",3,"blocks",blocks));
        for(var row:result){
            assertAnchor(texts,row);
            if(row.get("evidenceParts") instanceof List<?> parts)
                for(var part:parts) assertAnchor(texts,(Map<?,?>)part);
        }
        return result;
    }

    private void assertAnchor(String[] texts, Map<?,?> row) {
        var a=(Map<?,?>)row.get("anchor");
        String text=texts[Integer.parseInt(a.get("blockId").toString().substring(1))];
        assertEquals("p",a.get("versionId"));
        assertEquals(3,a.get("parseRev"));
        assertEquals(2,a.get("page"));
        assertEquals(row.get("quote"),text.substring(text.offsetByCodePoints(0,(int)a.get("start")),
                text.offsetByCodePoints(0,(int)a.get("end"))));
        assertFalse(row.get("quote").toString().isBlank());
    }

    private Map<String,Object> direct(String signal,Map<String,Object> claim,String... texts) {
        var rows=find(claim,texts);
        return rows.stream().filter(r->signal.equals(r.get("signal"))).findFirst().orElseThrow(()->new AssertionError(rows));
    }
    private void noProof(Map<String,Object> claim,String... texts) {
        for(var row:find(claim,texts))
            assertFalse(Set.of("FOR","AGAINST").contains(row.get("signal")),row.toString());
    }

    @Test void matchingComparisonBindsTwoValuesAndRetainsTheirPrecision() {
        var row=direct("FOR",effect(),"🧪\n"+SETUP+MEASURE);
        assertEquals("-0.20",row.get("delta"));
        assertEquals(SETUP+MEASURE,row.get("quote"));
        assertTrue(row.get("observation").toString().contains("3.00"));
        assertTrue(row.get("observation").toString().contains("3.20"));
        assertEquals("split-A",((Map<?,?>)row.get("conditions")).get("split"));
    }

    @Test void reverseDirectionAndEquivalentValueAreCounterexamplesToStrictImprovement() {
        direct("AGAINST",effect(),SETUP+MEASURE.replace("3.00","3.40"));
        direct("AGAINST",effect(),SETUP+MEASURE.replace("3.00","3.20"));
    }

    @Test void conflictingSplitIsNotEvidenceOfRegression() {
        String other=SETUP.replace("split-A","split-B")+MEASURE.replace("3.00","3.40");
        var row=direct("INCOMPARABLE",effect(),other);
        assertEquals("split-B",((Map<?,?>)row.get("conditions")).get("split"));
        noProof(effect(),other);
    }

    @Test void adjacentSetupHasItsOwnAnchor() {
        var row=direct("FOR",effect(),SETUP,MEASURE);
        assertEquals(MEASURE,row.get("quote"));
        assertEquals(SETUP,((Map<?,?>)((List<?>)row.get("evidenceParts")).getFirst()).get("quote"));
    }

    @Test void modalitiesDoNotLeakAcrossParagraphs() {
        String worse=SETUP+MEASURE.replace("3.00","3.40");
        direct("FOR",exists("图像建模"),worse);
        noProof(exists("音频建模"),worse);
        noProof(exists("视频建模"),worse,AUDIO);
        var audio=direct("FOR",exists("音频建模"),worse+"\n\n"+AUDIO);
        assertEquals(AUDIO,audio.get("quote"));
        direct("FOR",exists("音频建模"),"在 WaveSet-A 上开展了局部注意力音频建模实验。测试集 360 段音频的平均绝对误差为 0.18。");
    }

    @Test void planningHearsayAndUnrelatedNumbersCannotCountAsExperiments() {
        for(String s:List.of("未来拟验证局部注意力图像实验，预计 NLL 为 2.8。",
                "已有研究报告局部注意力图像实验，测试 NLL 为 2.8。",
                "未开展局部注意力图像实验，基线 NLL 为 2.8。",
                "图像局部注意力实验包含 128 个样本、2 层和 16 组。",
                "图像局部注意力实验没有报告结果。",
                "图像局部注意力模型仅提出设想。\n另在音频任务中，测试 NLL 为 2.8。"))
            noProof(exists("图像建模"),s);
        noProof(effect(),SETUP+"测试集 NLL 越低越好，Global-A 为 3.20 bits/dim，Other-A 为 3.00 bits/dim。");
        noProof(effect(),SETUP+MEASURE.replace("3.00 bits/dim","3.00 bits/sample"));
    }

    @Test void ablationsDoNotCreditResultsToTheDisabledMethod() {
        var question=exists("图像建模");
        for(String action:List.of("禁用","移除","去掉","关闭","剔除","排除"))
            noProof(question,"图像实验"+action+"局部注意力，实测 NLL 为 3.00 bits/dim。");
        for(String action:List.of("disabled","removed","excluded"))
            noProof(question,"In our image experiment we "+action+" local attention. Test NLL was 3.00 bits/dim.");
        direct("FOR",question,"图像实验禁用全局注意力，使用局部注意力，实测 NLL 为 3.00 bits/dim。");
    }

    @Test void contrastDoesNotDenyTheExplicitlyUsedAlternative() {
        var question=exists("图像建模");
        direct("FOR",question,"图像实验未采用全局注意力而采用局部注意力，实测 NLL 为 3.00 bits/dim。");
        noProof(question,"图像实验未采用局部注意力而采用全局注意力，实测 NLL 为 3.00 bits/dim。");
    }

    @Test void deniedMethodCannotBorrowAnObservedResult() {
        var question=exists("图像建模");
        for(String denial:List.of("不使用","未使用","并没有使用","不采用","未曾启用"))
            noProof(question,"图像实验仅使用全局注意力，"+denial+"局部注意力，实测 NLL 为 3.00 bits/dim。");
        noProof(question,"图像实验中局部注意力未被使用，实测 NLL 为 3.00 bits/dim。");
        noProof(question,"图像实验不使用局部注意力。","实测 NLL 为 3.00 bits/dim。");
        noProof(question,"Image experiments without local attention achieved test NLL of 3.00 bits/dim.");
    }

    @Test void nonLocalAndAbsentMethodsDoNotEstablishLocalAttention() {
        var question=exists("图像建模");
        for(String name:List.of("non-local attention","non‑local self-attention","non local attention",
                "no local attention","not using local attention","no form of local attention"))
            noProof(question,"We evaluated an image model with "+name+". Test NLL was 3.00 bits/dim.");
        for(String name:List.of("未用局部注意力","不含局部注意力","无局部注意力","使用非局部注意力","不带局部自注意力"))
            noProof(question,"图像实验"+name+"，实测 NLL 为 3.00 bits/dim。");
        noProof(question,"图像实验的测试 NLL，不含局部注意力的 Local-A 为 3.00 bits/dim。");
        direct("FOR",question,"We evaluated an image model with local self-attention. Test NLL was 3.00 bits/dim.");
        direct("FOR",question,"图像实验使用非局部注意力与局部注意力，局部注意力的实测 NLL 为 3.00 bits/dim。");
        direct("FOR",question,"图像实验使用局部注意力，实测 NLL 为 3.00 bits/dim，无明显改善。");
    }

    @Test void existenceRequiresTheMeasuredSubjectNotJustAnInScopeMethodMention() {
        var question=exists("图像建模");
        noProof(question,"图像实验讨论局部注意力，实际使用全局注意力，实测 NLL 为 3.00 bits/dim。");
        noProof(question,"图像实验使用局部注意力，但仅报告基线的测试 NLL 为 3.00 bits/dim。");
        noProof(question,"图像实验中仅全局注意力的实测 NLL 为 3.00 bits/dim。附录讨论局部注意力。");
        noProof(question,"图像实验讨论局部注意力。","全局注意力的实测 NLL 为 3.00 bits/dim。");
        var named=claim("EXISTS","object","segmentation","method","Block-S","workType","experiment");
        noProof(named,"We evaluated Block-S for segmentation. Only Block-T achieved test accuracy of 85.13%.");
        noProof(named,"Segmentation experiment: test accuracy for Block-T was 85.13%. We also discuss Block-S.");
    }

    @Test void noGainStillProvesExecutionAndNegatingAnAlternativeDoesNotNegateTheTarget() {
        var question=exists("图像建模");
        direct("FOR",question,"图像实验使用局部注意力，实测 NLL 为 3.00 bits/dim。");
        direct("FOR",question,"图像实验使用局部注意力，实测 NLL 为 3.00 bits/dim，未取得提升。");
        direct("FOR",question,"图像实验不使用全局注意力，使用局部注意力，实测 NLL 为 3.00 bits/dim。");
        direct("FOR",question,"图像实验采用局部注意力。","实测 NLL 为 3.00 bits/dim。");
        direct("FOR",question,"图像实验中，全局注意力测试 NLL 为 3.00 bits/dim，局部注意力测试 NLL 为 3.40 bits/dim。");
    }

    @Test void noImprovementAndNonUseOfAnotherMethodAreNotDenialsOfTheExperiment() {
        var question=exists("图像建模");
        direct("FOR",question,"图像实验未采用全局注意力，采用局部注意力，实测 NLL 为 3.00 bits/dim。");
        direct("FOR",question,"We used local attention for image experiments. Test NLL was 3.40 bits/dim and did not improve.");
        noProof(question,"We tested an image model. We did not use local attention. Test NLL was 3.40 bits/dim.");
        var named=claim("EXISTS","object","segmentation","method","Block-S","workType","experiment");
        direct("FOR",named,"Segmentation experiment: test accuracy for Block-T was 88.00%, for Block-S was 85.13%.");
        noProof(named,"Segmentation experiment: test accuracy for Block-T was 88.00%, for Block-S was not measured.");
    }

    @Test void arbitraryEnglishIdentifiersAreLiteralAndAStandaloneMetricIsNotEnough() {
        var c=claim("EXISTS","object","segmentation","method","Block-S","workType","experiment","dataset","Tiles-2");
        direct("FOR",c,"We evaluated Block-S for segmentation on Tiles-2. The test accuracy was 85.13%.");
        noProof(c,"We evaluated Block-S2 for segmentation on Tiles-2. The test accuracy was 85.13%.");
        noProof(c,"We plan to evaluate Block-S for segmentation on Tiles-2. The expected accuracy is 85.13%.");
        noProof(c,"No experiment evaluated Block-S for segmentation on Tiles-2. Baseline test accuracy was 85.13%.");
    }

    @Test void valueBoundToTheRightConfigurationRow() {
        var c=claim("VALUE","object","图像建模","dataset","CIFAR-10","configuration","bsize=256","metric","NLL",
                "unit","bits/dim","target","2.90","precision",2,"versionIds",List.of("p"));
        String other="图像建模 CIFAR-10 bsize=128 NLL 为 2.90 bits/dim。";
        String correct="图像建模 CIFAR-10 bsize=256 NLL 为 2.99 bits/dim。";
        var row=direct("AGAINST",c,other+"\n"+correct);
        assertEquals(correct,row.get("quote"));
        noProof(c,other);
        direct("FOR",c,correct.replace("2.99","2.90"));
    }

    @Test void efficiencyNeedsMeasuredResourceAndMatchedEnvironment() {
        var c=claim("EFFICIENCY","object","图像建模","method","Block-S","baseline","Base-X",
                "environment","GPU-A","workload","batch=32","efficiencyType","MEMORY","direction","LOWER","unit","MiB");
        String text="图像建模 GPU-A batch=32 的峰值显存测量，Base-X 为 560 MiB，Block-S 为 430 MiB。";
        direct("FOR",c,text);
        noProof(c,text.replace("GPU-A","GPU-B"));
        noProof(c,text.replace("峰值显存","准确率"));
    }

    @Test void noSilentTopThirtyTruncationAndNoActionOnBibliographyAlone() {
        var c=claim("EXISTS","object","图像分割","method","Block-L","workType","实验","dataset","TileSet-31");
        String tested="我们在 TileSet-31 上完成了 Block-L 图像分割实验。测试集含 640 幅图像，网络使用 16 像素宽的方形块，平均交并比为 0.76。";
        var blocks=new ArrayList<Map<String,Object>>();
        for(int i=0;i<75;i++)blocks.add(Map.of("id","p"+i,"text","实验未完成。"));
        blocks.add(Map.of("id","tail","type","reference","text",tested));
        assertTrue(LocalEvidence.find(c,Map.of("id","p","parseRevision",3,"blocks",blocks)).stream().noneMatch(r->"FOR".equals(r.get("signal"))));
        blocks.add(Map.of("id","last","text",tested));
        assertTrue(LocalEvidence.find(c,Map.of("id","p","parseRevision",3,"blocks",blocks)).stream().anyMatch(r->"FOR".equals(r.get("signal"))));
    }

    @Test void noSpuriousCreditForUnrelatedOrPlannedResultInOneBlock() {
        noProof(exists("图像建模"),"本文讨论图像的局部注意力。音频实验的测试集 NLL 为 3.21。");
        noProof(exists("图像建模"),"图像任务中，局部注意力尚无实验数据。其他方法的测试集 NLL 为 3.21。");
        noProof(exists("图像建模"),"We did not use local attention for image modeling. Test accuracy was 73%.");
        noProof(effect(),SETUP+"测试集 NLL 无可用结果。准确率 Global-A 为 3.20 bits/dim，Local-A 为 3.00 bits/dim。");
        noProof(effect(),SETUP+MEASURE.replace("3.00 bits/dim","3.00 bits/dim per sample"));
    }

    @Test void directionCannotBeInferredFromUnrelatedNumbers() {
        noProof(effect(),SETUP+"测试集 NLL，Global-A 为 3.2 bits/dim，Local-A 尚未获得结果，替代项为 3.0 bits/dim。");
        noProof(effect(),SETUP+"测试集 NLL，Global-A 为 3.2 bits/dim，Local-A 为 3.0 bits/dim 或 3.5 bits/dim。");
        noProof(effect(),SETUP+"测试集 NLL，Global-A 为 3.2 bits/dim，Local-A 为 3.0 bits/dim，评测协议不同。");
    }

    @Test void referenceSupportsOnlyTheRequestedRelationshipAndAuthorPair() {
        var paper=Map.<String,Object>of("id","source","parseRevision",1,"relationTargetTitle","Sparse Neural Coding",
                "blocks",List.of(Map.of("id","a","text","本文采用文献 [5] 的计算方法。"),
                        Map.of("id","b","text","[5] A. Researcher. Sparse Neural Coding. 2021.","type","reference")));
        for(String type:List.of("CITES","ADOPTS","RESPONDS")) {
            var c=claim("RELATION","object","计算方法","versionIds",List.of("source","target"),"relationType",type);
            assertEquals(!type.equals("RESPONDS"),LocalEvidence.find(c,paper).stream().anyMatch(r->"FOR".equals(r.get("signal"))));
            var reversed=claim("RELATION","object","计算方法","versionIds",List.of("target","source"),"relationType",type);
            assertTrue(LocalEvidence.find(reversed,paper).isEmpty());
        }
        var other=claim("RELATION","object","未出现的比较基准","versionIds",List.of("source","target"),"relationType","ADOPTS");
        assertFalse(LocalEvidence.find(other,paper).stream().anyMatch(r->"FOR".equals(r.get("signal"))));
    }

    @Test void layerSettingsMustBeIdenticalForAComparison() {
        noProof(effect(),SETUP.replace("均为八层","分别为六层和八层")+MEASURE);
        noProof(effect(),SETUP.replace("同一训练预算","不同训练预算")+MEASURE);
        noProof(effect(),SETUP.replace("八层","十八层")+MEASURE);
    }

    @Test void controlledEnglishComparisonsUseDecimalsNotRoundedResults() {
        var c=claim("EFFECT","object","image modeling","method","Study-X","baseline","Study-Z","configuration","eight layers",
                "dataset","ImageNet","metric","accuracy","direction","HIGHER","unit","%");
        var proof=direct("FOR",c,"On ImageNet, both methods used eight layers. Test accuracy: Study-X achieved 89.79%, Study-Z achieved 89.78%.");
        assertEquals("0.01",proof.get("delta"));
    }
}
