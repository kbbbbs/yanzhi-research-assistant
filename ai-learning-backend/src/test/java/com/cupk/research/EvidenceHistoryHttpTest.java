package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class EvidenceHistoryHttpTest extends VerificationHttpFixture {
    private JsonNode linked(JsonNode previous,Map<String,Object> claim,Map<String,Object>... papers) throws Exception {
        var input=plan(claim,Arrays.stream(papers).map(this::pin).toList());
        input.put("parentRunId",previous.path("runId").asText());
        return runUntilDone(send(owner,"/plans",UUID.randomUUID().toString(),input,201));
    }

    @Test void recheckingAfterRemovingAStudyFreezesEveryWithdrawalAndLeavesPastJudgmentsIntact() throws Exception {
        var d0=fixture("D06/D0");
        var d1=fixture("D06/D1");
        var claim=threeClaims(d0).getFirst();
        var first=runUntilDone(enginePreview(List.of(claim),List.of(d0)));
        var second=linked(first,claim,d0,d1);
        var third=linked(second,claim,d0);
        assertEquals("SUPPORTED",second.at("/decisions/1/verdict").asText());
        assertEquals("INSUFFICIENT",third.at("/decisions/1/verdict").asText());
        var added=second.at("/decisions/1/previousEvidenceChanges");
        var removed=third.at("/decisions/1/previousEvidenceChanges");
        assertEquals(second.path("runId"),removed.get("fromRunId"));
        assertEquals(second.path("scopeId"),removed.get("fromScopeId"));
        assertEquals(third.path("scopeId"),removed.get("toScopeId"));
        assertEquals("FINAL",removed.path("fromStage").asText());
        assertEquals(second.at("/decisions/1/decisionRev"),removed.get("fromDecisionRev"));
        assertEquals(first.at("/decisions/1/evidenceIds").size(),removed.path("kept").asInt(-1));
        var ids=new HashSet<JsonNode>();
        for(var item:added.path("items")) {
            assertEquals("ADDED",item.path("type").asText());
            assertEquals("VERSION_ADDED",item.path("reason").asText());
            assertEquals(d1.get("id"),item.path("versionId").asText());
            assertTrue(ids.add(item.get("evidenceId")));
        }
        assertFalse(ids.isEmpty());
        for(var item:removed.path("items")) {
            assertEquals("WITHDRAWN",item.path("type").asText());
            assertEquals("VERSION_REMOVED",item.path("reason").asText());
            assertTrue(ids.remove(item.get("evidenceId")));
            var response=http.perform(get(root+"/evidence/"+item.path("evidenceId").asText())
                    .header("Authorization",owner)).andReturn().getResponse();
            assertEquals(200,response.getStatus());
            assertEquals(second.path("scopeId"),json.readTree(response.getContentAsByteArray()).get("scopeId"));
        }
        assertTrue(ids.isEmpty());
        assertEquals(second.get("decisions"),readRun(second.get("runId").asText()).get("decisions"));
        assertEquals(third.get("decisions"),readRun(third.get("runId").asText()).get("decisions"));
        var persisted=json.valueToTree(store.list(project,"verification_review"));
        assertTrue(persisted.findValues("previousEvidenceChanges").contains(removed));
        assertEquals(0,third.path("externalCalls").asInt(-1));
        assertEquals(0,third.at("/decisions/1/evidenceChanges/items").size());
        assertFalse(first.at("/decisions/1").has("previousEvidenceChanges"));
    }

    @Test void unrelatedClaimIsNeverInterpretedAsAWithdrawal() throws Exception {
        var d0=fixture("D06/D0");
        var refs=threeClaims(d0);
        var first=runUntilDone(enginePreview(List.of(refs.getFirst()),List.of(d0,fixture("D06/D1"))));
        var second=linked(first,refs.getLast(),d0);
        assertFalse(second.at("/decisions/1").has("previousEvidenceChanges"));
    }
}
