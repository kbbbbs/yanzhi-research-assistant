package com.cupk.research.documents;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;

class ResearchComparisonTest {
    private static Map<String,Object> paper(String id, String... paragraphs) {
        var paper=new LinkedHashMap<String,Object>();
        paper.put("id",id);
        paper.put("title","试验 "+id);
        paper.put("parseRevision",3);
        paper.put("status","READY");
        var blocks=new ArrayList<Map<String,Object>>();
        for(String paragraph:paragraphs)blocks.add(Map.of("id",id+"-"+blocks.size(),"text",paragraph,
                "page",blocks.size()+2,"type","paragraph"));
        paper.put("blocks",blocks);
        return paper;
    }

    private static String labeled(String dataset,String split,String model,String result) {
        return "任务：图像分类。数据集："+dataset+"。样本划分："+split+"。方法："+model
                +"。指标："+result+"。局限：缺少跨域验证。";
    }

    private static String pair(String split,String measured) {
        return "在 TestImage 的 "+split+" 上，Global-A 与 Local-A 均为八层，使用同一训练预算和评测协议。"
                +"测试集 NLL 越低越好，Global-A 为 3.20 bits/dim，采用局部注意力的 Local-A 为 "+measured+" bits/dim。";
    }

    private static Map<String,Object> compare(Map<String,Object> left,Map<String,Object> right) {
        return ResearchComparison.compare(List.of(left,right),"比较 TestImage 中 Local-A 相对 Global-A 的 NLL");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> list(Map<String,Object> m,String key) {
        return (List<Map<String,Object>>)m.get(key);
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> cell(Map<String,Object> row,String key) {
        return ((Map<String,Map<String,Object>>)row.get("cells")).get(key);
    }

    @Test void oneRowPerFileWithSixColumnsAndReproducibleEvidenceOffsets() {
        var a=paper("v1",labeled("VisionSet","A","CNN","准确率 88%"));
        var b=paper("v2","Task: Image classification. Dataset: ImageNet. Split: test. Method: RF. Metric: accuracy 83%.");
        var result=compare(a,b);
        assertEquals(2,result.get("fileCount"));
        assertEquals("comparison",result.get("type"));
        var rows=list(result,"rows");
        assertEquals(List.of("v1","v2"),rows.stream().map(row->row.get("versionId")).toList());
        for(int i=0;i<2;i++) {
            var row=rows.get(i);
            var raw=list(i==0?a:b,"blocks").getFirst().get("text").toString();
            for(String name:List.of("task","dataset","split","method","metric","limitations")) {
                var c=cell(row,name);
                if(i==1 && name.equals("limitations")) {
                    assertEquals("未报告",c.get("value"));
                    assertFalse((boolean)c.get("reported"));
                    assertTrue(list(c,"sources").isEmpty());
                    continue;
                }
                assertTrue((boolean)c.get("reported"),name);
                var source=list(c,"sources").getFirst();
                assertEquals(row.get("versionId"),source.get("versionId"));
                assertEquals(3,source.get("parseRev"));
                assertEquals(2,source.get("page"));
                assertEquals(row.get("paperId")+"-0",source.get("blockId"));
                assertEquals(source.get("quote"),raw.substring((int)source.get("start"),(int)source.get("end")));
                assertTrue(source.get("quote").toString().contains(c.get("value").toString()));
            }
        }
    }

    @Test void sameProtocolOppositeDirectionsAreConflictsNotMissingEvidence() {
        var b=paper("other",pair("split-A","3.40"),
                "在 TestAudio 上进行局部注意力实验，Local-A 的测试集 NLL 为 2.80 bits/dim。");
        var result=compare(paper("base",pair("split-A","3.00")),b);
        assertEquals("CONFLICT",result.get("status"));
        assertEquals(false,result.get("canRank"));
        var right=list(result,"rows").getLast();
        assertEquals("TestImage",cell(right,"dataset").get("value"));
        assertTrue(cell(right,"metric").get("value").toString().contains("3.40"));
        assertFalse(cell(right,"metric").get("value").toString().contains("2.80"));
        var conflict=list(result,"conflicts").getFirst();
        assertEquals(List.of("base","other"),conflict.get("versionIds"));
        assertEquals(2,list(conflict,"sources").size());
    }

    @Test void differentSplitOrUnitsNeverAuthorizesRankingOrConflict() {
        var a=paper("a",pair("split-A","3.00"));
        var result=compare(a,paper("b",pair("split-B","3.40")));
        assertEquals("INCOMPARABLE",result.get("status"));
        assertEquals(false,result.get("canRank"));
        assertTrue(((List<?>)result.get("differences")).contains("split"));
        assertTrue(list(result,"rows").stream().allMatch(row->Boolean.TRUE.equals(cell(row,"split").get("different"))));
        assertTrue(list(result,"conflicts").isEmpty());
        var units=compare(a,paper("c",pair("split-A","3.40").replace("bits/dim","bits/pixel")));
        assertEquals("INCOMPARABLE",units.get("status"));
        assertTrue(list(units,"conflicts").isEmpty());
    }

    @Test void versionPairsKeepTwoRowsWithoutDoubleCountingStudiesOrCallingConflict() {
        var a=paper("first",pair("split-A","3.00"));
        var b=paper("last",pair("split-A","3.40"));
        a.put("sourceVersion","1706.03762v1");
        b.put("sourceVersion","1706.03762v7");
        var result=compare(a,b);
        assertEquals(1,result.get("workCount"));
        assertEquals(2,list(result,"rows").size());
        assertEquals("SAME_WORK",result.get("status"));
        assertEquals(false,result.get("canRank"));
        assertTrue(list(result,"conflicts").isEmpty());
    }

    @Test void matchingConditionsAllowComparisonButMissingEvidenceDoesNot() {
        var a=paper("v1",labeled("VisionSet","A","CNN","准确率 88%"));
        var b=paper("v2",labeled("VisionSet","A","RNN","准确率 77%"));
        var ok=compare(a,b);
        assertEquals("COMPARABLE",ok.get("status"));
        assertEquals(true,ok.get("canRank"));
        var absent=paper("v3","背景介绍。未来拟验证准确率是否达到 99%。");
        list(absent,"blocks").add(Map.of("id","ref","type","reference","text",labeled("VisionSet","A","CNN","准确率 98%"),"page",4));
        var result=compare(a,absent);
        assertEquals("INCOMPARABLE",result.get("status"));
        assertEquals(false,result.get("canRank"));
        assertEquals("未报告",cell(list(result,"rows").getLast(),"metric").get("value"));
    }

    @Test void budgetNoiseAndEvaluationDifferencesAreNotLostWhenOnSeparateLines() {
        var common=labeled("InversionSet","区域 A","方法 X","MAE 0.032");
        var a=paper("a",common,"噪声：10 dB。训练预算：100 轮。评测协议：甲。");
        var b=paper("b",common,"噪声：20 dB。训练预算：100 轮。评测协议：甲。");
        var result=compare(a,b);
        assertEquals("INCOMPARABLE",result.get("status"));
        assertEquals(false,result.get("canRank"));
        var first=list(result,"rows").getFirst();
        assertTrue((boolean)cell(first,"method").get("different"));
        assertTrue(list(first,"conditions").stream().anyMatch(c->c.get("value").toString().contains("10 dB")));
        assertFalse((boolean)compare(a,paper("c",common,"噪声：10 dB。训练预算：40 轮。评测协议：甲。")).get("canRank"));
        assertFalse((boolean)compare(a,paper("d",common,"噪声：10 dB。训练预算：100 轮。评测协议：乙。")).get("canRank"));
    }

    @Test void directReversalRequiresTheSameBaselineAndComparedMethod() {
        var a=paper("a",labeled("VisionSet","A","CNN","准确率较基线提高 2%"));
        var b=paper("b",labeled("VisionSet","A","CNN","准确率较基线下降 1%"));
        assertEquals("CONFLICT",compare(a,b).get("status"));
        var other=paper("c",labeled("VisionSet","A","RNN","准确率较基线下降 1%"));
        assertTrue(list(compare(a,other),"conflicts").isEmpty());
        var opposite=paper("d",labeled("VisionSet","A","CNN","准确率较对照下降 1%"));
        assertEquals("INCOMPARABLE",compare(a,opposite).get("status"));
    }

    @Test void isolatesPendingPagesAndSplitsCommaSeparatedFieldLabels() {
        var a=paper("a","任务：图像分类，数据集：VisionSet，样本划分：A，方法：CNN，指标：准确率 90%，局限：样本不足。");
        var b=paper("b",labeled("VisionSet","A","CNN","准确率 95%"));
        b.put("pages",List.of(Map.of("page",2,"needsReview",true)));
        var result=compare(a,b);
        var rows=list(result,"rows");
        assertEquals("图像分类",cell(rows.getFirst(),"task").get("value"));
        assertEquals("VisionSet",cell(rows.getFirst(),"dataset").get("value"));
        assertEquals("准确率 90%",cell(rows.getFirst(),"metric").get("value"));
        assertFalse((boolean)cell(rows.getLast(),"metric").get("reported"));
        assertFalse((boolean)result.get("canRank"));
    }

    @Test void absentValuesOrCrossExperimentMetricsCannotEnableRanking() {
        var a=paper("a",labeled("VisionSet","A","CNN","准确率 88%"));
        var missing=paper("m",labeled("VisionSet","A","CNN","未报告"),
                "数据集：SpeechSet。指标：准确率 95%。");
        var result=ResearchComparison.compare(List.of(a,missing),"VisionSet");
        assertEquals("未报告",cell(list(result,"rows").getLast(),"metric").get("value"));
        assertFalse((boolean)result.get("canRank"));
        var bad=paper("b",labeled("VisionSet","A","CNN","准确率不是 80%"));
        assertFalse((boolean)compare(a,bad).get("canRank"));
        var planned=paper("c",labeled("VisionSet","A","CNN","目标准确率 90%"));
        assertFalse((boolean)compare(a,planned).get("canRank"));
    }

    @Test void reversedOrderOfNamedComparatorsDoesNotHideOppositeResults() {
        String first=pair("split-A","3.00");
        String second=pair("split-A","3.40").replace("Global-A 与 Local-A","Local-A 与 Global-A")
                .replace("Global-A 为 3.20 bits/dim，采用局部注意力的 Local-A 为 3.40 bits/dim",
                         "Local-A 为 3.40 bits/dim，Global-A 为 3.20 bits/dim");
        var result=compare(paper("a",first),paper("b",second));
        assertEquals("CONFLICT",result.get("status"));
        assertEquals(false,result.get("canRank"));
        var uncertain=compare(paper("a",first),paper("b",pair("split-A","3.10")));
        assertEquals(false,uncertain.get("canRank"),"Do not rank independent studies when no task is reported");
    }

    @Test void ambiguousMeasurementsAndFailedSourceDataCannotAuthorizeRanking() {
        var base=paper("a",labeled("VisionSet","A","CNN","准确率 93%"));
        for(String metric:List.of("准确率 80% 或 83%","准确率 88–91%","准确率 2021 年未公布","准确率不超过 94%")) {
            var other=paper("b",labeled("VisionSet","A","RNN",metric));
            assertFalse((boolean)compare(base,other).get("canRank"),metric);
        }
        var failed=paper("failed",labeled("VisionSet","A","RNN","准确率 92%"));
        failed.put("status","FAILED");
        var result=compare(base,failed);
        assertFalse((boolean)result.get("canRank"));
        assertTrue(list(cell(list(result,"rows").getLast(),"metric"),"sources").isEmpty());
    }

    @Test void sameConditionQualitativeReversalsAreConflictOnlyNotRankable() {
        var a=paper("a",labeled("VisionSet","A","CNN","准确率较基线提高"));
        var b=paper("b",labeled("VisionSet","A","CNN","准确率较基线下降"));
        var result=compare(a,b);
        assertEquals("CONFLICT",result.get("status"));
        assertFalse((boolean)result.get("canRank"));
        assertFalse((boolean)compare(a,paper("c",labeled("VisionSet","A","CNN","准确率较基线提高"))).get("canRank"));
    }

    @Test void validatesFileScopeAndRejectsDuplicateIds() {
        var many=IntStream.range(0,31).mapToObj(i->paper("paper"+i,"No results.")).toList();
        assertEquals(30,list(ResearchComparison.compare(many.subList(0,30),""),"rows").size());
        for(var inputs:List.of(many.subList(0,1),many,List.of(many.getFirst(),many.getFirst()))) {
            var error=assertThrows(ResponseStatusException.class,()->ResearchComparison.compare(inputs,""));
            assertEquals(400,error.getStatusCode().value());
        }
    }
}
