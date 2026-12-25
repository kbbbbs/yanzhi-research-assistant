package com.cupk.research;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class VerificationRuleHistoryHttpTest extends VerificationHttpFixture {
    private String key(String scope,String stage,String rules){
        return UUID.nameUUIDFromBytes(String.join("/",scope,stage,rules).getBytes(StandardCharsets.UTF_8)).toString();
    }
    @Test void previousRulesRemainReadableWithoutConferringWritePrivileges() throws Exception {
        verifyArchivedRules("V1.1-local-3");
        verifyArchivedRules("V1.1-local-1");
    }
    @Test void preGroupingSnapshotsAreReadOnlyAndIsolatedByOwner() throws Exception {
        verifyArchivedRules("V1.1-local-2");
    }
    private void verifyArchivedRules(String previous) throws Exception {
        var d0=fixture("D06/D0");
        var d1=fixture("D06/D1");
        var preview=enginePreview(threeClaims(d0),List.of(d0,d1));
        var current=runUntilDone(preview);
        String now=current.path("rules").asText();
        assertNotEquals(previous,now);
        String scope=current.path("scopeId").asText();
        for(String stage:List.of("INITIAL","FINAL")){
            var old=store.get(project,"verification_review",key(scope,stage,now));
            old.put("rules",previous);
            store.put(project,"verification_review",key(scope,stage,previous),old);
        }
        var plan=store.get(project,"verification_plan",preview.path("planId").asText());
        plan.put("rules",previous);
        store.put(project,"verification_plan",plan.get("id").toString(),plan);
        var history=readRun(current.path("runId").asText());
        assertEquals(previous,history.path("rules").asText());
        assertFalse(history.path("scopeValid").asBoolean(true));
        assertTrue(history.path("readOnly").asBoolean());
        assertEquals(6,history.path("decisions").size());
        for(var d:history.path("decisions"))assertFalse(d.path("adoptable").asBoolean(true));
        var id=history.at("/decisions/0/evidenceIds/0").asText();
        assertFalse(id.isBlank());
        assertEquals(200,http.perform(get(root+"/evidence/"+id).header("Authorization",owner)).andReturn().getResponse().getStatus());
        assertEquals(404,http.perform(get(root+"/evidence/"+id).header("Authorization",other)).andReturn().getResponse().getStatus());
    }
}
