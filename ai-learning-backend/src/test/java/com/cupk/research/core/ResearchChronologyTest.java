package com.cupk.research.core;

import org.junit.jupiter.api.Test;
import java.util.*;

import static com.cupk.research.core.ResearchChronology.*;
import static org.junit.jupiter.api.Assertions.*;

class ResearchChronologyTest {
    private static Map<String,Object> paper(String... body) {
        var blocks=new ArrayList<Map<String,Object>>();
        for (String text:body) blocks.add(Map.of("page",1,"id","b"+blocks.size(),"text",text));
        return new HashMap<>(Map.of("blocks",blocks));
    }

    @Test void audioClaimCannotInheritTheOlderImageDate() {
        var first=paper("题名　多种信号建模的研究计划","作者　测试时间组","年份　2020","版本　v1",
                "本研究讨论序列上的局部注意力。未来将检验局部注意力能否用于图像建模。");
        String audio="后续将检验局部注意力能否用于音频建模。";
        var next=paper("题名　多种信号建模的研究计划 作者　测试时间组 年份　2022 版本　v2",
                "本研究讨论序列上的局部注意力。未来将检验局部注意力能否用于图像建模。",audio);
        first.put("workId","w"); next.put("workId","w");
        assertTrue(sameWork(first,next));
        assertFalse(containsOrigin(first,audio));
        assertTrue(containsOrigin(next,audio));
        var start=earliest(List.of(first,next).stream().filter(p->containsOrigin(p,audio))
                .map(ResearchChronology::date).toList());
        assertEquals("2022-01-01",start.get("start"));
        assertEquals("2022-12-31",start.get("end"));
        assertEquals("PRIOR",compare(start,date(paper("年份　2021"))));
        assertEquals("UNCERTAIN",compare(start,date(paper("年份　2022"))));
        assertEquals("LATER",compare(start,date(paper("年份　2023"))));
    }

    @Test void fullwidthHeaderAndSplitLinesHaveLocatableDateEvidence() {
        var merged=date(paper("题名　图像建模\n作者　测试组甲\n年份　2021\n【合成材料】"));
        assertEquals("2021",merged.get("reportedDate"));
        assertTrue(merged.get("dateBasis").toString().contains("2021"));
        assertTrue(merged.get("dateBasis").toString().contains("b0"));
        var split=date(paper("题名　研究设想","年份","2020","后续拟验证三个问题。"));
        assertEquals("2020",split.get("reportedDate"));
        assertEquals("LATER",compare(split,merged));
        assertTrue(split.get("dateBasis").toString().contains("b2"));
    }

    @Test void strictClosedIntervalsAndLeapDays() {
        var month=date(paper("公开日期：2024年2月"));
        var end=date(paper("Published: 2024-02-29"));
        assertEquals("2024-02",month.get("reportedDate"));
        assertEquals("2024-02-29",month.get("end"));
        assertEquals("2024-02-29",end.get("start"));
        assertEquals("UNCERTAIN",compare(month,end));
        assertEquals("UNCERTAIN",compare(end,end));
        assertEquals("LATER",compare(month,date(paper("公开日期 2024/03/01"))));
        for (String invalid:List.of("2023-02-29","2021-13","2024-00-09","2024-02-31","2024-02-291","2020–2022"))
            assertTrue(date(paper("公开日期："+invalid)).isEmpty(),invalid);
        assertEquals("UNCERTAIN",compare(Map.of(),month));
        assertTrue(earliest(List.of(Map.of())).isEmpty());
    }

    @Test void earliestTakesTheTwoEndpointMinimaIndependently() {
        var year=date(paper("年份 2021"));
        var month=date(paper("Published: 2021-04"));
        var first=earliest(List.of(Map.of(),month,year));
        assertEquals("2021-01-01",first.get("start"));
        assertEquals("2021-04-30",first.get("end"));
        assertEquals("LATER",compare(first,date(paper("公开日期 2021-05-01"))));
        assertEquals(first,earliest(List.of(year,month)));
    }

    @Test void uploadedGuessedAndReferenceDatesDoNotBecomePublicationDates() {
        var p=paper("2017 年学者们提出了一个问题。","[1] Authors. Published: 2015-07-01.",
                "实验年份 2011", "参考文献","年份　1999");
        p.put("year",2016);
        p.put("createdAt","2014-01-01");
        p.put("updatedAt","2018-01-01");
        p.put("metadata",Map.of("year",2016,"pdfCreationDate","2015-01-01"));
        assertTrue(date(p).isEmpty());
        assertTrue(date(Map.of("blocks",List.of(Map.of("page",1,"type","reference","text","年份 2011")))).isEmpty());
        assertTrue(date(Map.of("blocks",List.of(Map.of("page",4,"text","年份 2021")))).isEmpty());
        assertTrue(date(paper("年份 2022","年份 2019")).isEmpty());
        assertTrue(date(paper("Abstract","年份 2014")).isEmpty());
        assertTrue(date(paper("年份：2020 仅为引文年份")).isEmpty());
    }

    @Test void sourcedMetadataAndOriginalArxivVersionStampAreUsable() {
        var sourced=date(Map.of("metadata",Map.of("year",2018,"dateBasis","原件第 1 页出版信息")));
        assertEquals("2018",sourced.get("reportedDate"));
        assertTrue(sourced.get("dateBasis").toString().contains("原件第 1 页"));
        assertEquals("2017-06-12",date(paper("arXiv:1706.03762v1 [cs.CL] 12 Jun 2017")).get("reportedDate"));
        assertEquals("2023-08-02",date(paper("arXiv:1706.03762v7 [cs.CL] 2 Aug 2023")).get("reportedDate"));
        assertTrue(date(Map.of("arxivId","1706.03762v7")).isEmpty());
        assertTrue(date(Map.of("metadata",Map.of("year",2018,"dateBasis","用户补录"))).isEmpty());
    }

    @Test void workIdentityUsesConfirmedDecisionsThenConsistentIdentifiers() {
        var left=new HashMap<String,Object>(Map.of("id","x","doi","https://doi.org/10.1000/Foo"));
        var right=new HashMap<String,Object>(Map.of("id","y","metadata",Map.of("doi","doi:10.1000/foo")));
        assertTrue(sameWork(left,right));
        left.put("arxivId","arXiv:1706.03762v1");
        right.put("sourceVersion","2104.01234v2");
        assertFalse(sameWork(left,right));
        assertTrue(conflictingIdentity(left,right));
        left.put("workId","group-a");right.put("workId","group-a");
        assertTrue(sameWork(left,right));
        assertFalse(conflictingIdentity(left,right));
        right.put("workId","group-b");
        assertFalse(sameWork(left,right));
        var a=Map.<String,Object>of("id","f1","sourceVersion","1706.03762v1");
        var b=Map.<String,Object>of("id","f7","arxivId","https://arxiv.org/pdf/1706.03762v7.pdf");
        assertTrue(sameWork(a,b));
        var independent=new HashMap<>(a);
        independent.put("duplicateDecision","INDEPENDENT");
        independent.put("matchedVersionId","f7");
        assertFalse(sameWork(b,independent));
        assertFalse(sameWork(Map.of("title","A","doi","unknown"),Map.of("title","A","doi","unknown")));
        assertFalse(sameWork(Map.of("arxivId","v1"), Map.of("arxivId","v1")));
        assertFalse(sameWork(Map.of(),Map.of()));
    }

    @Test void exactOriginCannotBeBorrowedFromReferencesOrAnotherSentence() {
        var p=paper("题名　图像方法","未来将检验局部注意力能否用于图像建模。","参考文献","音频实验是否可行？");
        assertTrue(containsOrigin(p,"局部注意力能否用于图像建模"));
        assertFalse(containsOrigin(p,"局部注意力能否用于音频建模"));
        assertFalse(containsOrigin(p,"音频实验是否可行？"));
        assertFalse(containsOrigin(p,""));
        assertFalse(containsOrigin(p,"图像方法未来将检验"));
    }

    @Test void fallbackWorkIdDoesNotHideNormalizedIdentifiersOrSameFile() {
        var original=Map.<String,Object>of("id","f1","workId","f1","workRev",1,"arxivId","1706.03762v1");
        var updated=Map.<String,Object>of("id","f7","workId","f7","workRev",1,"arxivId","1706.03762v7");
        assertTrue(sameWork(original,updated));
        var x=Map.<String,Object>of("id","x","workId","x","workRev",1,"doi","10.1109/token-23");
        var y=Map.<String,Object>of("id","y","workId","y","workRev",1,"doi","https://doi.org/10.1109/TOKEN-23");
        assertTrue(sameWork(x,y));
        var independent=new HashMap<>(x);
        independent.put("duplicateDecision","INDEPENDENT");
        independent.put("matchedVersionId","y");
        assertFalse(sameWork(independent,y));
        assertTrue(sameWork(Map.of("sha256","d1".repeat(32)),Map.of("sha256","D1".repeat(32))));
        assertFalse(sameWork(Map.of("sha256","unknown"),Map.of("sha256","unknown")));
    }

    @Test void displayPreservesOriginalSpacingOfTheDateEvidence() {
        String header="年份　2020";
        String merged="题名　文章 作者　甲 "+header+" 版本　v1";
        assertTrue(date(paper(header)).get("dateBasis").toString().contains(header));
        assertTrue(date(paper(merged)).get("dateBasis").toString().contains(header));
    }
}
