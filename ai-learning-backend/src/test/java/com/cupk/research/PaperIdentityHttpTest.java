package com.cupk.research;

import com.cupk.research.core.ResearchChronology;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class PaperIdentityHttpTest extends VerificationHttpFixture {
    private Map<String,Object> parseText(String text,String doi,String version) {
        var paper=documents.upload(project,"same-title.md",new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        if(!doi.isBlank())paper.put("doi",doi);
        if(!version.isBlank())paper.put("arxivId",version);
        String id=paper.get("id").toString();
        store.put(project,"paper",id,paper);
        return documents.parse(project,id);
    }

    @Test void shortPaperUsesNormalizedIdentifiersAndNeverInventsVectorScore() {
        var a=parseText("基于局部注意力进行了初步验证。","doi:10.1234/EXample","1706.03762v1");
        var b=parseText("增加了新的图像实验。","https://doi.org/10.1234/example","1706.03762v7");
        var matches=json.valueToTree(b).path("duplicateCandidates");
        assertEquals(1,matches.size());
        var match=matches.get(0);
        assertEquals(a.get("id"),match.path("paperId").asText());
        assertEquals("SAME_IDENTIFIER",match.path("identityStatus").asText());
        assertTrue(match.path("semanticSimilarity").isMissingNode());
        assertEquals("1706.03762",match.at("/identifiers/arxivId").asText());
        assertEquals("10.1234/example",match.at("/otherIdentifiers/doi").asText());
        assertTrue(match.path("otherExcerpt").asText().contains("初步验证"));
        assertTrue(match.path("excerpt").asText().contains("图像"));
        assertFalse(a.get("id").equals(b.get("workId")));
        var distinct=parseText("同题名的独立研究。","10.1234/distinct","2212.33333v1");
        assertTrue(json.valueToTree(distinct).path("duplicateCandidates").isEmpty());
    }

    @Test void disagreementBetweenIdentifiersNeedsExplicitDecision() {
        parseText("实验观察。" ,"10.1234/two","1706.03762v1");
        var b=parseText("修订实验观察。","10.1234/two","1901.34567v3");
        var match=json.valueToTree(b).at("/duplicateCandidates/0");
        assertEquals("IDENTIFIER_CONFLICT",match.path("identityStatus").asText());
        assertTrue(match.path("recommendation").asText().contains("冲突"));
    }

    @Test void typographyIsEquivalentOnlyWhenTracingTheEarlierProposal() {
        var raw="study local, restricted attention efﬁciently\nwith image inputs";
        var original=Map.<String,Object>of("blocks",List.of(Map.of("text",raw)));
        assertTrue(ResearchChronology.containsOrigin(original,"local, restricted attention efficiently with image inputs"));
        assertFalse(ResearchChronology.containsOrigin(original,"local, restricted attention efficiently with audio inputs"));
        assertFalse(ResearchChronology.containsOrigin(Map.of("blocks",List.of(Map.of("text","10² experiments"))),"102 experiments"));
        assertEquals(raw,json.valueToTree(original).at("/blocks/0/text").asText());
    }
}
