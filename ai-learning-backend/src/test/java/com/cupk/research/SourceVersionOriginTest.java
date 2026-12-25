package com.cupk.research;

import com.cupk.research.core.ResearchChronology;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

/** 05.01/05.05: use the actual intake path, not a pre-populated sourceVersion field. */
class SourceVersionOriginTest extends VerificationHttpFixture {
    private Map<String,Object> parse(String text) {
        var accepted=documents.upload(project,"identical-name.txt",new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        return documents.parse(project,accepted.get("id").toString());
    }

    @Test void citingTheSameIdentifierCannotTurnTwoShortReportsIntoVersionsOfOneWork() {
        var a=parse("新模型实验记录\n本文比较 arXiv:1706.03762v1 的方法。");
        var b=parse("另一份实验\n参考文献\n[1] arXiv:1706.03762v1");
        assertEquals("",a.get("sourceVersion"));
        assertEquals("",b.get("sourceVersion"));
        assertFalse(ResearchChronology.sameWork(a,b));
        assertEquals(0,json.valueToTree(b).path("duplicateCandidates").size());
    }

    @Test void aVersionStampRemainsAuditableAfterParsingAndCanIdentifyAnotherEdition() {
        String label="arXiv:1706.03762v7 [cs.CL] 2 Aug 2023";
        var later=parse(label+"\nImage experiment plans.");
        var earlier=parse("arXiv:1706.03762v1 [cs.CL] 12 Jun 2017\nEarlier plans for image models.");
        assertEquals(label,json.valueToTree(later).at("/metadata/arxivStamp/quote").asText());
        assertEquals("2023-08-02",ResearchChronology.date(later).get("reportedDate"));
        assertEquals("2017-06-12",ResearchChronology.date(earlier).get("reportedDate"));
        assertTrue(ResearchChronology.sameWork(later,earlier));
        var first=json.valueToTree(earlier).at("/duplicateCandidates/0");
        assertEquals(later.get("id"),first.path("paperId").asText());
        assertEquals("SAME_IDENTIFIER",first.path("identityStatus").asText());
    }
}
