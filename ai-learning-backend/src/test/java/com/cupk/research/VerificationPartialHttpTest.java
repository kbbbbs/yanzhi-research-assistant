package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** D09 and D12: a missing key page is a recoverable execution problem, not a scholarly negative. */
class VerificationPartialHttpTest extends VerificationHttpFixture {
    private Map<String,Object> unavailable(Map<String,Object> paper,int failedPage) {
        paper.put("status","PARTIAL");
        paper.put("failedPages",1);
        paper.put("pageCount",2);
        paper.put("pages",List.of(Map.of("page",1,"status",failedPage==1?"FAILED":"READY"),
                Map.of("page",2,"status",failedPage==2?"FAILED":"READY")));
        return store.put(project,"paper",paper.get("id").toString(),paper);
    }

    private JsonNode start(List<Map<String,Object>> refs, List<Map<String,Object>> papers) throws Exception {
        var plan=enginePreview(refs,papers);
        var receipt=send(owner,"/runs",UUID.randomUUID().toString(),confirmation(plan),202);
        return terminal(receipt.get("runId").asText());
    }

    private JsonNode terminal(String id) throws Exception {
        for(int i=0;i<180;i++) {
            tasks.dispatch();
            var run=readRun(id);
            if(!Set.of("QUEUED","RUNNING").contains(run.get("status").asText()))return run;
            Thread.sleep(75);
        }
        throw new AssertionError("No terminal state");
    }

    private JsonNode retry(String id) throws Exception {
        for(int i=0;;i++) {
            try {tasks.retry(project,id);break;}
            catch(IllegalArgumentException finishing) {
                if(i>=10 || !finishing.getMessage().contains("正在停止"))throw finishing;
                Thread.sleep(25);
            }
        }
        return terminal(id);
    }

    @Test void missingPageLeavesIndependentJudgmentAdoptableAndRetryTargetsOnlyFailedChecks() throws Exception {
        var d0=fixture("D06/D0");var d1=fixture("D06/D1");
        var d2=unavailable(fixture("D06/D2"),1);
        var refs=threeClaims(d0);
        var run=start(List.of(refs.getFirst(),refs.getLast()),List.of(d0,d1,d2));
        assertEquals("PARTIAL",run.get("status").asText());
        var decisions=finals(run,"SUPPORTED","PENDING");
        var image=decisions.getFirst();var audio=decisions.getLast();
        assertTrue(image.get("adoptable").asBoolean());
        assertEquals("PARTIAL",image.path("coverage").asText());
        assertEquals(3,image.path("totalCount").asInt());
        assertFalse(audio.get("adoptable").asBoolean());
        assertEquals("PARTIAL",audio.get("coverage").asText());
        assertEquals(2,audio.get("checkedCount").asInt());
        assertEquals(3,audio.get("totalCount").asInt());
        assertEquals("PAGE_FAILED",audio.at("/checks/2/reason").asText());
        assertTrue(audio.at("/checks/2/evidenceIds").isEmpty(),"Do not attach a phantom passage from an unreadable page");
        var scope=run.get("scopeId").asText();
        var draft=send(owner,"/drafts","new",Map.of("scopeId",scope,"title","部分核验"),201);
        var route="/drafts/"+draft.get("draftId").asText();
        var choice=new LinkedHashMap<String,Object>();
        for(var field:List.of("sentenceId","claimId","sentenceRev","claimRev","decisionRev"))choice.put(field,image.get(field));
        var body=Map.of("draftRev",1,"runId",run.get("runId"),"scopeId",scope,
                "artifactRev",run.get("artifactRev"),"selected",List.of(choice));
        var adopted=send(owner,route+"/insert","insert",body,200);
        assertEquals("VERIFIED",adopted.at("/lines/0/status").asText());
        var after=retry(run.get("runId").asText());
        assertEquals("PARTIAL",after.get("status").asText());
        assertEquals(2,after.get("attempt").asInt());
        assertEquals(2,after.path("retryChecks").asInt());
        assertEquals(2,after.get("reusedVersions").asInt());
        assertEquals(run.get("decisions"),after.get("decisions"));
        assertEquals(run.get("artifactRev"),after.get("artifactRev"));
        assertTrue(send(owner,route+"/preflight","verified",Map.of("draftRev",2,"mode","VERIFIED"),200)
                .get("downloadable").asBoolean());
    }

    @Test void anExplicitlyReadablePageCanProveExistenceButNotUnseenGroupEffects() throws Exception {
        var origin=fixture("D06/D0");
        var article=unavailable(fixture("D06/D1"),2);
        var refs=threeClaims(origin);
        var run=start(refs,List.of(origin,article));
        assertEquals("PARTIAL",run.get("status").asText());
        var judgments=finals(run,"SUPPORTED","PENDING","PENDING");
        assertTrue(judgments.getFirst().path("adoptable").asBoolean());
        assertEquals("DIRECT_SUPPORT",judgments.getFirst().at("/checks/1/reason").asText());
        assertEquals("PAGE_FAILED",judgments.get(1).at("/checks/1/reason").asText());
        assertEquals("PAGE_FAILED",judgments.getLast().at("/checks/1/reason").asText());
    }

    @Test void noIndependentResultKeepsAPendingExplanationAndCannotPublish() throws Exception {
        var origin=fixture("D06/D0");var article=unavailable(fixture("D06/D2"),1);
        var run=start(List.of(threeClaims(origin).getLast()),List.of(origin,article));
        assertEquals("FAILED",run.path("status").asText());
        assertEquals("PENDING",run.at("/decisions/0/verdict").asText());
        assertEquals("PAGE_FAILED",run.at("/decisions/0/checks/1/reason").asText());
        assertFalse(run.has("artifactRev"));
        assertFalse(run.at("/decisions/0/adoptable").asBoolean(true));
    }

    @Test void aFailedOriginCannotBeRescuedByAnotherArticlesPositiveObservation() throws Exception {
        var origin=unavailable(fixture("D06/D0"),1);
        var article=fixture("D06/D1");
        var run=start(List.of(threeClaims(origin).getFirst()),List.of(origin,article));
        assertEquals("FAILED",run.path("status").asText());
        assertEquals("PENDING",run.at("/decisions/0/verdict").asText());
        assertEquals("PAGE_FAILED",run.at("/decisions/0/checks/0/reason").asText());
        assertEquals("DIRECT_SUPPORT",run.at("/decisions/0/checks/1/reason").asText());
        assertFalse(run.has("artifactRev"));
    }

    @Test void pageWithoutAnAvailabilityRecordMustNotProveAnEffect() throws Exception {
        var origin=fixture("D06/D0");
        var article=fixture("D06/D1");
        article.put("pageCount",2);
        article=store.put(project,"paper",article.get("id").toString(),article);
        var run=start(List.of(threeClaims(origin).get(1)),List.of(origin,article));
        assertEquals("FAILED",run.path("status").asText());
        assertEquals("PENDING",run.at("/decisions/0/verdict").asText());
        assertEquals("PAGE_FAILED",run.at("/decisions/0/checks/1/reason").asText());
        assertFalse(run.has("artifactRev"));
    }

    @Test void repairedContentRequiresNewConfirmationInsteadOfSilentlyExpandingAReplay() throws Exception {
        var source=fixture("D06/D0");var image=fixture("D06/D1");
        var audio=fixture("D06/D2");
        var failed=unavailable(new LinkedHashMap<>(audio),1);
        var refs=threeClaims(source);
        var questions=List.of(refs.getFirst(),refs.getLast());
        var snapshot=start(questions,List.of(source,image,failed));
        assertEquals("PARTIAL",snapshot.get("status").asText());
        audio.put("parseRevision",2);
        var restored=store.put(project,"paper",audio.get("id").toString(),audio);
        var oldId=snapshot.get("runId").asText();
        var stale=readRun(oldId);
        assertFalse(stale.get("scopeValid").asBoolean());
        assertFalse(stale.at("/decisions/2/adoptable").asBoolean(true));
        var blocked=retry(oldId);
        assertEquals("WAITING_INPUT",blocked.get("status").asText());
        assertEquals("SUPPORTED",blocked.at("/decisions/2/verdict").asText());
        assertFalse(blocked.at("/decisions/2/adoptable").asBoolean(true));
        var payload=plan(questions.getFirst(),List.of(pin(source),pin(image),pin(restored)));
        payload.put("claims",questions);payload.put("parentRunId",oldId);
        var next=runUntilDone(send(owner,"/plans","fresh",payload,201));
        assertEquals(oldId,next.path("parentRunId").asText());
        assertNotEquals(snapshot.get("scopeId"),next.get("scopeId"));
        assertTrue(finals(next,"SUPPORTED","SUPPORTED").stream().allMatch(d->d.get("adoptable").asBoolean()));
    }
}
