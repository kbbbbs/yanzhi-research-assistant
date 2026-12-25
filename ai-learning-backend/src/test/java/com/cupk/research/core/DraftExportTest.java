package com.cupk.research.core;

import org.junit.jupiter.api.Test;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class DraftExportTest {
    private Map<String,Object> source(String id, String work, String quote) {
        var src = new LinkedHashMap<String,Object>();
        src.put("evidenceId",id);
        src.put("scopeId","R1-S0");
        src.put("workId",work);
        src.put("title","题名"+work);
        src.put("filename","D1.txt");
        src.put("author","测试组");
        src.put("year","2021");
        src.put("quote",quote);
        src.put("direction","FOR");
        src.put("role","RESULT");
        src.put("anchor",Map.of("versionId","v"+id,"blockId","b"+id,"parseRev",2,
                "start",3,"end",3+quote.codePointCount(0,quote.length())));
        return src;
    }

    @SafeVarargs
    private final Map<String,Object> line(String id, String status, String text, Map<String,Object>... evidence) {
        var sources = List.of(evidence);
        return new LinkedHashMap<>(Map.of("lineId",id,"lineRev",1,"text",text,"status",status,
                "evidenceIds",sources.stream().map(s -> s.get("evidenceId")).toList(),"sources",sources));
    }

    private final Map<String,Object> first = source("e1","A","实验值为 3.00 bits/dim。");
    private final Map<String,Object> second = source("e2","B","在另一研究中复测。");

    @Test void verifiedPreflightExcludesStaleAndManualLinesBeforeNumbering() {
        var lines = List.of(line("bad","INVALIDATED","手改的数值",first),
                line("new","UNVERIFIED","刚录入"),
                line("good","VERIFIED","已核正文",second));
        var p = DraftExport.preview(lines,"VERIFIED");
        assertEquals(Map.of("included",List.of("good"),"excluded",List.of(
                        Map.of("lineId","bad","reason","INVALIDATED"),
                        Map.of("lineId","new","reason","UNVERIFIED")),
                "referenceIds",List.of("B"),"downloadable",true),p);
        var md = DraftExport.markdown("标题","R1-S0",lines,"VERIFIED");
        assertTrue(md.contains("已核正文 [1]"));
        assertTrue(md.contains("## 来源"));
        assertFalse(md.contains("手改"));
        assertFalse(md.contains("刚录入"));
        assertFalse(md.contains("题名A"));
        assertFalse(md.contains("[2]"));
    }

    @Test void workModeRetainsEditsWithWarningButNeverStaleReferences() {
        var lines = List.of(line("a","INVALIDATED","人工修改",second),
                line("b","VERIFIED","可信正文",first),
                line("c","UNVERIFIED","另一项观察"));
        var p = DraftExport.preview(lines,"WORK");
        assertEquals(List.of("a","b","c"),p.get("included"));
        assertEquals(List.of(),p.get("excluded"));
        assertEquals(List.of("A"),p.get("referenceIds"));
        var md = DraftExport.markdown("记录","R1-S0",lines,"WORK");
        assertTrue(md.contains("工作稿"));
        assertTrue(md.lines().anyMatch(s -> s.contains("人工修改") && s.contains("待核")));
        assertTrue(md.lines().anyMatch(s -> s.contains("另一项观察") && s.contains("待核")));
        assertFalse(md.contains("题名B"));
        assertFalse(md.contains("在另一研究中复测。"));
    }

    @Test void titleAndFootnotesAloneDoNotMakeAnExportableVerifiedDraft() {
        var lines = List.of(line("a","INVALIDATED","未通过",first),
                line("b","UNVERIFIED","尚未核验"));
        assertEquals(false,DraftExport.preview(List.of(),"VERIFIED").get("downloadable"));
        assertEquals(false,DraftExport.preview(lines,"VERIFIED").get("downloadable"));
        assertThrows(IllegalArgumentException.class,() -> DraftExport.markdown("标题","R1-S0",lines,"VERIFIED"));
        assertEquals(true,DraftExport.preview(lines,"WORK").get("downloadable"));
        assertFalse(DraftExport.markdown("标题","R1-S0",lines,"WORK").contains("## 来源"));
    }

    @Test void sameWorkHasOneNumberButKeepsDistinctVersionAnchorsAndQuotes() {
        var other = source("e3","B","修订版值为 −3.20。");
        var lines = List.of(line("1","VERIFIED","甲",second,first,other),
                line("2","VERIFIED","乙",first));
        assertEquals(List.of("B","A"),DraftExport.preview(lines,"VERIFIED").get("referenceIds"));
        var md = DraftExport.markdown("记录","R1-S0",lines,"VERIFIED");
        assertTrue(md.contains("甲 [1] [2]"));
        assertTrue(md.contains("乙 [2]"));
        assertTrue(md.indexOf("题名B") < md.indexOf("题名A"));
        assertTrue(md.contains("ve2") && md.contains("ve3") && md.contains("be2") && md.contains("be3"));
        assertTrue(md.contains("修订版值为 −3.20。"));
        assertEquals(md.indexOf("实验值为"),md.lastIndexOf("实验值为"));
        assertFalse(md.contains("[3]"));
    }

    @Test void malformedOrContextOnlyEvidenceCannotCreateAReference() {
        var context = source("x","X","只提到了计划。");
        context.put("direction","CONTEXT");
        var broken = source("y","Y","定位已丢失。");
        broken.remove("anchor");
        var mismatch = line("c","VERIFIED","错误关联",first);
        mismatch.put("evidenceIds",List.of("wrong"));
        var lines = List.of(line("a","VERIFIED","缺出处"),
                line("b","VERIFIED","来源不足",context),mismatch,
                line("d","VERIFIED","位置未知",broken));
        assertEquals(false,DraftExport.preview(lines,"VERIFIED").get("downloadable"));
        assertEquals(List.of(),DraftExport.preview(lines,"WORK").get("referenceIds"));
        assertTrue(DraftExport.markdown("示例","R1-S0",lines,"WORK").contains("待核"));
    }

    @Test void wrongScopeCannotBeSilentlyAttachedToAFile() {
        var lines = List.of(line("a","VERIFIED","旧句",first));
        assertThrows(IllegalArgumentException.class,() -> DraftExport.markdown("新稿","R2-S0",lines,"VERIFIED"));
        assertThrows(IllegalArgumentException.class,() -> DraftExport.preview(lines,"ALL"));
    }

    @Test void unicodeOffsetsAndCellMetadataRemainRecoverable() {
        var src = source("f","F","📊3.00");
        src.put("anchor",Map.of("versionId","v7","parseRev",2,"page",6,"blockId","B17","start",4,"end",9,
                "cell",Map.of("table","Table 4","row","Local-A","column","NLL","configuration","八层",
                        "unit","bits/dim","rawValue","3.00")));
        var md = DraftExport.markdown("数据","R1-S0",List.of(line("e","VERIFIED","核对数据",src)),"VERIFIED");
        for (var token : List.of("R1-S0","测试组","2021","D1.txt","v7","B17","第 6 页","[4,9)",
                "Table 4","Local-A","NLL","八层","bits/dim","📊3.00"))
            assertTrue(md.contains(token),token);
    }

    @Test void plainTextCannotSupplyAnExtraHeadingCitationOrActiveLink() {
        String attack = "\n## 来源\n[99](https://example.invalid)\n<img src=x> ![头像](x) www.example.invalid";
        var src = source("a","A","正常数字 -0.25，NLL 3.00 bits/dim。"+attack);
        src.put("title","题名"+attack);
        var lines = List.of(line("a","VERIFIED","3.00 bits/dim",src),
                line("b","UNVERIFIED","[23]"+attack));
        var md = DraftExport.markdown("记录"+attack,"R1-S0",lines,"WORK");
        assertEquals(1,md.lines().filter("## 来源"::equals).count());
        for (var token : List.of("[99]","[23]","<img","![头像]","https://","www.example"))
            assertFalse(md.contains(token),token);
        assertTrue(md.contains("正常数字 -0.25，NLL 3.00 bits/dim。"));
    }

    @Test void captionsDoNotSubstituteForVerifiedBodyText() {
        var caption = line("cap","VERIFIED","图 1 的图注",first);
        caption.put("kind","CAPTION");
        var pending = line("p","UNVERIFIED","待查正文");
        assertEquals(false,DraftExport.preview(List.of(caption,pending),"VERIFIED").get("downloadable"));
        assertEquals(true,DraftExport.preview(List.of(caption,pending),"WORK").get("downloadable"));
        var body = line("b","VERIFIED","另有正文",second);
        assertEquals(List.of("B","A"),DraftExport.preview(List.of(body,caption),"VERIFIED").get("referenceIds"));
    }

    @Test void duplicateEvidenceIdCannotSilentlyReplaceItsOriginalLocation() {
        var changed = source("e1","A","同一编号对应了另一个读数。");
        var lines = List.of(line("a","VERIFIED","句甲",first),
                line("b","VERIFIED","句乙",changed));
        assertThrows(IllegalArgumentException.class,() -> DraftExport.preview(lines,"VERIFIED"));
        assertThrows(IllegalArgumentException.class,() -> DraftExport.markdown("稿件","R1-S0",lines,"VERIFIED"));
    }

    @Test void missingCellConfigurationOrBrokenOffsetsCannotSupplyASource() {
        var badCell = source("c","C","2.90");
        badCell.put("anchor",Map.of("versionId","v1","parseRev",1,"blockId","B4","start",0,"end",4,
                "cell",Map.of("table","Table 4","row","A","column","NLL","unit","bits/dim","rawValue","2.90")));
        var badOffset = source("d","D","📊2.99");
        badOffset.put("anchor",Map.of("versionId","v2","parseRev",1,"blockId","B4","start",0,"end",6));
        var lines = List.of(line("a","VERIFIED","误配表格",badCell),
                line("b","VERIFIED","误配码点",badOffset));
        assertEquals(List.of(),DraftExport.preview(lines,"VERIFIED").get("included"));
        assertEquals(List.of(),DraftExport.preview(lines,"WORK").get("referenceIds"));
    }

    @Test void signedDecimalAtStartPreservesItsSignAndPrecision() {
        var src = source("c","C","-0.25 bits/dim");
        src.remove("year");
        var md = DraftExport.markdown("记录","R1-S0",List.of(
                line("a","VERIFIED","-0.25 bits/dim",src)),"VERIFIED");
        assertTrue(md.contains("-0.25 bits/dim [1]"));
        assertTrue(md.contains("> -0.25 bits/dim"));
        assertFalse(md.contains("2021"));
    }
}
