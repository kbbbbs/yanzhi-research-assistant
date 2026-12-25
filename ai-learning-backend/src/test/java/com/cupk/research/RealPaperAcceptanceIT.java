package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** T06 uses supplied, unmodified PDF bytes. Run explicitly with -Dresearch.acceptance.dir=... . */
@org.springframework.test.context.TestPropertySource(properties="research.ocr.policy=native-first")
class RealPaperAcceptanceIT extends VerificationHttpFixture {
    // Discovery eagerly initializes an HTTP client. No network is needed for this profile.
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.cupk.research.core.ResearchDiscovery offlineDiscovery;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.cupk.research.core.ResearchModel offlineModel;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.cupk.research.documents.GrobidAdapter offlineGrobid;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.cupk.research.documents.PdfTableExtractor offlineTable;

    private Map<String,Object> parsePdf(String file,String uploadedName) throws Exception {
        Path path=Path.of(Objects.requireNonNull(System.getProperty("research.acceptance.dir")),file);
        try(var data=Files.newInputStream(path)){
            var accepted=documents.upload(project,uploadedName,data);
            var paper=documents.parse(project,accepted.get("id").toString());
            System.out.printf("T06 %s sha256=%s state=%s pages=%s version=%s candidates=%s%n",
                    file,paper.get("sha256"),paper.get("status"),paper.get("pageCount"),paper.get("sourceVersion"),
                    json.valueToTree(paper).path("duplicateCandidates").size());
            for(var page:json.valueToTree(paper).path("pages")){
                if(page.hasNonNull("error") || page.path("status").asText().equals("FAILED"))
                    System.out.printf("Page %d %s %s%n",page.path("page").asInt(),page.path("status").asText(),page.path("error").asText());
            }
            assertEquals("READY",paper.get("status"));
            return paper;
        }
    }

    private String proposal(Map<String,Object> paper){
        for(var block:json.valueToTree(paper).path("blocks")){
            if(block.path("page").asInt()!=10)continue;
            String raw=block.path("text").asText();
            int start=raw.indexOf("local, restricted attention");
            if(start<0)continue;
            int end=raw.indexOf('.',start);
            var phrase=raw.substring(start,end<0?raw.length():end);
            System.out.printf("T06 anchor v=%s block=%s page=10 length=%s ligature=%s%n",
                    paper.get("sourceVersion"),block.get("id"),phrase.length(),phrase.contains("ﬁ"));
            assertTrue(phrase.contains("efficiently") || phrase.contains("efﬁciently"),phrase);
            return phrase;
        }
        fail("Page 10 missing the restricted-attention proposal");
        return "";
    }

    @Test void twoOriginalEditionsKeepTheEarliestSupportedDateAndNoIndependentOutcome() throws Exception {
        var f7=parsePdf("1706.03762v7.pdf","later.pdf");
        var f1=parsePdf("1706.03762v1.pdf","renamed.pdf");
        String quote=proposal(f7);
        proposal(f1);
        var req=Map.of("decision","KEEP_BOTH","candidateId",f7.get("id"),
                "expectedRevision",f1.get("revision"),"expectedCandidateRevision",f7.get("revision"),
                "preferredVersionId",f7.get("id"));
        send(owner,"/papers/"+f1.get("id")+"/duplicate",null,req,200);
        var late=store.get(project,"paper",f7.get("id").toString());
        var early=store.get(project,"paper",f1.get("id").toString());
        assertEquals(true,late.get("preferred"));
        var refs=new ArrayList<Map<String,Object>>();
        for(String target:List.of("图像","音频","视频")){
            refs.add(register(late,quote,"EXISTS","ANY",Map.of("method","局部注意力","object",target,"workType","实验")));
        }
        var run=runUntilDone(enginePreview(refs,List.of(late,early)));
        System.out.printf("T06 original-only run=%s scope=%s dates=%s%n",run.get("runId"),run.get("scopeId"),run.get("originDates"));
        for(var d:finals(run,"INSUFFICIENT","INSUFFICIENT","INSUFFICIENT")){
            assertEquals("FULL",d.get("coverage").asText());
            assertEquals(2,d.get("checkedCount").asInt());
            assertEquals(0,d.get("laterWorkCount").asInt());
            assertFalse(d.get("adoptable").asBoolean());
        }
        for(JsonNode origin:run.path("originDates")){
            assertEquals("2017-06-12",origin.path("start").asText());
            assertEquals(2,origin.path("versionIds").size());
            assertEquals(2,origin.path("locations").size());
            for(JsonNode a:origin.path("locations")){
                assertEquals(10,a.path("page").asInt());
                assertTrue(a.path("end").asInt()>a.path("start").asInt());
                assertTrue(a.path("quote").asText().contains("local, restricted attention"));
            }
        }
        assertEquals(1,json.valueToTree(f1).path("duplicateCandidates").size());
    }
}
