package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class HistoryRerunHttpTest extends VerificationHttpFixture {
    private String base;
    private JsonNode old;
    private Map<String,Object> target;
    private void prepareHistory() throws Exception {
        target=paper(project,1);
        old=runUntilDone(enginePreview(List.of(claim()),List.of(original,target)));
        base="/runs/"+old.get("runId").asText()+"/rerun";
    }

    private JsonNode preview() throws Exception {
        return send(owner,base+"/preview",null,Map.of(),200);
    }
    private Map<String,Object> approve(JsonNode p){
        return Map.of("confirmed",true,"previewHash",p.get("previewHash").asText());
    }

    @Test void previewIsReadOnlyAndConfirmationForksOnceWithFrozenClaims() throws Exception {
        prepareHistory();
        var originalId=old.at("/claims/0/claimId").asText();
        var modified=new LinkedHashMap<>(question(original));
        modified.put("previous",Map.of("claimId",originalId,"claimRev",1));
        modified.put("text","后来重新编辑的问题");
        send(owner,"/claims","edit",modified,201);
        var before=readRun(old.get("runId").asText());
        var ticket=preview();
        assertEquals(2,ticket.get("kept").size());
        assertEquals(quote,ticket.at("/questions/0").asText());
        assertTrue(ticket.get("canRun").asBoolean());
        assertFalse(ticket.get("externalSearch").asBoolean(true));
        assertEquals(1,store.list(project,"task").size());
        assertEquals(1,store.list(project,"verification_plan").size());
        assertEquals(1,store.list(project,"verification_claim").size());
        var allowed=approve(ticket);
        var created=send(owner,base,"fork",allowed,202);
        assertEquals(created,send(owner,base,"fork",allowed,202));
        send(owner,base,"fork",Map.of("confirmed",true,"previewHash","different"),409);
        assertEquals(2,store.list(project,"task").size());
        var next=waitForRun(created.get("runId").asText());
        assertEquals(old.get("runId"),next.get("parentRunId"));
        assertNotEquals(old.get("scopeId"),next.get("scopeId"));
        assertEquals(quote,next.at("/origins/0/text").asText());
        assertNotEquals(originalId,next.at("/claims/0/claimId").asText());
        assertFalse(next.at("/grants/externalSearch").asBoolean(true));
        assertEquals(0,next.path("externalCalls").asInt(-1));
        assertEquals(before,readRun(old.get("runId").asText()));
    }

    @Test void archivedNonOriginIsNotSubstitutedAndChangeAfterPreviewIsRejected() throws Exception {
        prepareHistory();
        var initial=preview();
        target.put("archived",true);
        store.put(project,"paper",target.get("id").toString(),target);
        paper(project,2);
        send(owner,base,"stale",approve(initial),409);
        var reduced=preview();
        assertEquals(1,reduced.get("kept").size());
        assertEquals(target.get("id"),reduced.at("/unavailable/0/versionId").asText());
        assertTrue(reduced.get("canRun").asBoolean());
        var created=send(owner,base,"new",approve(reduced),202);
        var next=waitForRun(created.get("runId").asText());
        assertEquals(1,next.get("versions").size());
        assertEquals(original.get("id"),next.at("/versions/0/versionId").asText());
        assertEquals(2,readRun(old.get("runId").asText()).get("versions").size());
    }

    @Test void changedOriginBlocksReuseAndForgedSelectionNeverReachesScheduler() throws Exception {
        prepareHistory();
        send(other,base+"/preview",null,Map.of(),404);
        send(owner,base+"/preview",null,Map.of("externalSearch",true),422);
        var first=preview();
        var forged=new LinkedHashMap<>(approve(first));forged.put("grants",Map.of("externalSearch",true));
        send(owner,base,"forged",forged,422);
        send(owner,base,"denied",Map.of("confirmed",false,"previewHash",first.get("previewHash").asText()),422);
        original.put("parseRevision",2);
        store.put(project,"paper",original.get("id").toString(),original);
        var changed=preview();
        assertEquals(1,changed.get("changed").size());
        assertFalse(changed.get("canRun").asBoolean());
        assertFalse(changed.get("blockers").isEmpty());
        send(owner,base,"no",approve(changed),422);
        assertEquals(1,store.list(project,"task").size());
    }

    @Test void samePinWithDifferentOriginalTextMustFailClosed() throws Exception {
        prepareHistory();
        original.put("blocks",List.of(Map.of("id","b","text","🌐"+quote.replace("图像","视频"),"page",1)));
        store.put(project,"paper",original.get("id").toString(),original);
        var t=preview();
        assertFalse(t.get("canRun").asBoolean());
        send(owner,base,"blocked",approve(t),422);
        assertEquals(1,store.list(project,"task").size());
    }
}
