package com.cupk.research;

import com.cupk.research.documents.ResearchDocuments;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ResearchRegionReviewTest extends VerificationHttpFixture {
    @Autowired ResearchDocuments documents;
    final String old = "## References\n[35] Previous source. 2010.\n[36] Old year. 2011.\nFigure 1: Caption.";
    final String replacement = "[36] New source. Pages 434–443. 2013.";
    final List<Integer> bbox = List.of(120,810,890,904);
    String paperId, pageId, route;
    Map<String,Object> request;

    @BeforeEach void sourcePage() throws Exception {
        try (var pdf = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            pdf.addPage(new PDPage()); pdf.save(bytes);
            var paper = documents.upload(project,"review.pdf",new ByteArrayInputStream(bytes.toByteArray()));
            paperId = paper.get("id").toString();
            paper.putAll(Map.of("status","READY","pageCount",1,"parseRevision",1,"indexVersion","prior",
                    "blocks",List.of(Map.of("id","frozen","page",1,"text",old))));
            store.put(project,"paper",paperId,paper);
        }
        pageId = UUID.nameUUIDFromBytes((paperId+":1").getBytes(StandardCharsets.UTF_8)).toString();
        store.put(project,"page",pageId,Map.of("paperId",paperId,"page",1,"parseRevision",1,
                "text",old,"ocrRaw",old,"status","OCR_READY","method","DEEPSEEK_OCR"));
        route = "/papers/"+paperId+"/pages/1/review/";
        request = new LinkedHashMap<>(Map.of("bbox",bbox,"parseRevision",1,"start",old.indexOf("[36]"),
                "end",old.indexOf("\nFigure"),"mode","MANUAL","text",replacement));
    }

    JsonNode preview() throws Exception { return send(owner,route+"preview",null,request,200); }
    Map<String,Object> receipt(JsonNode preview) {
        return new LinkedHashMap<>(Map.of("previewId",preview.path("previewId").asText(),"bbox",bbox,"parseRevision",1));
    }

    @Test void ownerOnlyPreviewCanBeCancelledAndDoesNotChangeTextOrIndex() throws Exception {
        send(null,route+"preview",null,request,401);
        send(other,route+"preview",null,request,404);
        var p = preview();
        assertEquals("[36] Old year. 2011.", p.path("oldText").asText());
        assertEquals(replacement,p.path("newText").asText());
        var receipt = receipt(p);
        send(other,route+"confirm",null,receipt,404);
        send(owner,route+"cancel",null,receipt,200);
        send(owner,route+"confirm",null,receipt,404);
        assertEquals(old,documents.page(project,paperId,1).get("text"));
        assertEquals("prior",store.get(project,"paper",paperId).get("indexVersion"));
        assertTrue(store.list(project,"paper_revision").isEmpty());
    }

    @Test void confirmPreservesPriorAnchorsAndRawSourceThenBuildsANewIndex() throws Exception {
        var receipt = receipt(preview());
        receipt.put("bbox",List.of(0,0,999,999));
        send(owner,route+"confirm",null,receipt,409);
        receipt.put("bbox",bbox);
        var result = send(owner,route+"confirm",null,receipt,200);
        assertEquals(2,result.path("parseRevision").asInt());
        var page = documents.page(project,paperId,1);
        assertEquals(old,page.get("ocrRaw"));
        assertEquals(old.replace("[36] Old year. 2011.",replacement),page.get("text"));
        assertEquals("prior",documents.structure(project,paperId,1).get("indexVersion"));
        assertTrue(documents.structure(project,paperId,1).get("blocks").toString().contains("frozen"));
        var current = documents.structure(project,paperId,2);
        assertNotEquals("prior",current.get("indexVersion"));
        assertEquals("KEYWORD",current.get("actualMode"));
        assertTrue(current.get("blocks").toString().contains("REGION_ONLY"));
        assertTrue(store.list(project,"chunk").stream().anyMatch(c ->
                current.get("indexVersion").equals(c.get("indexVersion")) && c.get("text").toString().contains("434–443")));
        send(owner,route+"confirm",null,receipt,404);
    }

    @Test void aReviewedNumberedReferenceNeedsNoInventedHeadingOnAFailedScan() throws Exception {
        store.put(project,"page",pageId,Map.of("paperId",paperId,"page",1,"parseRevision",1,
                "text","","status","FAILED","method","PDF_TEXT","error","MISSING_OCR"));
        var paper=store.get(project,"paper",paperId);
        paper.put("status","PARTIAL");paper.put("blocks",List.of());
        store.put(project,"paper",paperId,paper);
        request.putAll(Map.of("start",0,"end",0,"numberedReference",true));
        send(owner,route+"confirm",null,receipt(preview()),200);
        var revised=documents.structure(project,paperId,2);
        assertEquals("PARTIAL",revised.get("status"));
        assertEquals("review.pdf",revised.get("title"));
        JsonNode entry=json.valueToTree(revised.get("references")).get(0);
        assertNotNull(entry);
        assertEquals("36",entry.path("label").asText());
        assertEquals(1,entry.path("page").asInt());
        assertEquals("REGION_ONLY",entry.path("coordinateCoverage").asText());
        assertFalse(revised.get("blocks").toString().contains("## References"));
    }

    @Test void failureAfterStagingPageRollsBackPageSnapshotAndIndex() throws Exception {
        var paper=store.get(project,"paper",paperId);
        paper.put("pageCount",2); // A missing second page makes the structural rebuild fail.
        store.put(project,"paper",paperId,paper);
        var receipt=receipt(preview());
        send(owner,route+"confirm",null,receipt,404);
        assertEquals(old,documents.page(project,paperId,1).get("text"));
        assertEquals("prior",store.get(project,"paper",paperId).get("indexVersion"));
        assertTrue(store.list(project,"paper_revision").isEmpty());
        assertTrue(store.list(project,"chunk").isEmpty());
    }

    @Test void rejectsEmptyRemoteWithoutPermissionAndStalePreviews() throws Exception {
        request.put("mode","CONFIGURED");
        send(owner,route+"preview",null,request,400);
        request.put("mode","MANUAL");request.put("text","  ");
        send(owner,route+"preview",null,request,400);
        request.put("text",replacement);
        var receipt = receipt(preview());
        var page = documents.page(project,paperId,1);
        store.put(project,"page",pageId,page);
        send(owner,route+"confirm",null,receipt,409);
        assertEquals(old,documents.page(project,paperId,1).get("text"));
        assertEquals("prior",store.get(project,"paper",paperId).get("indexVersion"));
    }
}
