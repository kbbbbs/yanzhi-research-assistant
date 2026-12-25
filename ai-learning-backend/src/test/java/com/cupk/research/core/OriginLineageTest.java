package com.cupk.research.core;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.cupk.research.core.ResearchChronology.*;

class OriginLineageTest {
    private static Map<String,Object> article(String text) {
        return Map.of("id","older","parseRevision",7,"blocks",List.of(
                Map.of("id","b1","text",text,"type","paragraph","page",10)));
    }

    @Test void aNegatedPlanOrAnAttributionDoesNotMoveTheOriginEarlier() {
        for(String old:List.of("尚不计划开展音频实验。","未计划开展音频实验。",
                "本文转述其他组计划开展音频实验。","此前文献[2]计划开展音频实验。"))
            assertFalse(containsOrigin(article(old),"计划开展音频实验"),old);
        assertFalse(containsOrigin(article("We do not plan to study audio."),"plan to study audio"));
        assertFalse(containsOrigin(article("A baseline measured 102 samples."),"2 samples"));
        assertTrue(containsOrigin(article("未来将检验局部注意力能否用于图像建模。"),"局部注意力能否用于图像建模"));
        var hit=locateOrigin(article("尚不计划开展音频实验。修订后计划开展音频实验。"),"计划开展音频实验").orElseThrow();
        assertEquals("尚不计划开展音频实验。修订后".length(),hit.get("start"));
    }

    @Test void aLigatureAndWrappedLineKeepOriginalPageOffsetsAndExactSourceText() {
        String prefix="📑 to investigate ";
        String early="local, restricted attention mechanisms to efﬁciently handle inputs\nand outputs";
        String later=early.replace("ﬁ","fi").replace("\n","  ");
        String raw=prefix+early+" such as images.";
        var hit=locateOrigin(article(raw),later).orElseThrow();
        assertEquals("older",hit.get("versionId"));
        assertEquals(7,hit.get("parseRev"));
        assertEquals("b1",hit.get("blockId"));
        assertEquals(10,hit.get("page"));
        assertEquals(prefix.codePointCount(0,prefix.length()),hit.get("start"));
        assertEquals(early,hit.get("quote"));
        assertEquals(early,raw.substring(raw.offsetByCodePoints(0,(int)hit.get("start")),
                raw.offsetByCodePoints(0,(int)hit.get("end"))));
        assertFalse(containsOrigin(article("10² observations"),"102 observations"));
        assertTrue(locateOrigin(article("arbitrary"),"bit").isEmpty());
    }

    @Test void uncertainPageOrConflictingProvenanceCannotSupplyAnEarlierDate() {
        var doc=new LinkedHashMap<>(article("计划开展音频实验。"));
        doc.put("status","PARTIAL");
        assertTrue(locateOrigin(doc,"计划开展音频实验").isEmpty());
        doc.put("pages",List.of(Map.of("page",10,"status","FAILED")));
        assertTrue(locateOrigin(doc,"计划开展音频实验").isEmpty());
        doc.put("pages",List.of(Map.of("page",10,"status","TEXT_READY")));
        assertTrue(locateOrigin(doc,"计划开展音频实验").isPresent());
        var source=Map.<String,Object>of("id","old","sourceVersion","1706.03762v1","arxivId","1202.3302v1");
        assertFalse(conflictingIdentity(source,Map.of("id","other","arxivId","1911.3307v1")));
    }

    @Test void onlyAHeaderOrFormalDatedStampCanIdentifyThePaper() {
        for(String body:List.of("本文比较 arXiv:1706.03762v1 的实验。",
                "Our Paper\nReferences\n[1] arXiv:1706.03762v1",
                "Our Paper\nReferences\narXiv:1706.03762v1 [cs.CL] 12 Jun 2017",
                "Our Paper\narXiv:1706.03762v1\nWe cite this paper.",
                "arXiv:1706.03762v1 [cs.CL] 31 Feb 2017"))
            assertTrue(firstPageIdentity(body).isEmpty(),body);
        assertEquals("1706.03762v7",firstPageIdentity("arXiv:1706.03762v7\nBody").get("version"));
        String raw="ar X i v : 1 7 0 6 . 0 3 7 6 2 v 1 [cs.CL] 12 Jun 2017";
        var stamp=firstPageIdentity("A title\nAbstract\n"+raw+"\nMore text.");
        assertEquals("1706.03762v1",stamp.get("version"));
        assertEquals(raw,stamp.get("quote"));
        var source=Map.<String,Object>of("sourceVersion",stamp.get("version"),
                "metadata",Map.of("arxivStamp",stamp),"blocks",List.of(Map.of("text","Abstract")));
        assertEquals("2017-06-12",date(source).get("reportedDate"));
        assertTrue(date(Map.of("sourceVersion","1706.03762v7","metadata",source.get("metadata"))).isEmpty());
    }

    @Test void aConflictingImportedIdentifierCannotMergeTwoUnrelatedWorks() {
        var a=Map.<String,Object>of("id","a","arxivId","2104.01234v1","sourceVersion","1706.03762v1");
        var b=Map.<String,Object>of("id","b","sourceVersion","1706.03762v7");
        assertFalse(sameWork(a,b));
        assertTrue(conflictingIdentity(a,b));
        assertFalse(identifiers(a).containsKey("arxivId"));
    }
}
