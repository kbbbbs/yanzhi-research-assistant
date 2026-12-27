package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@TestPropertySource(properties="research.plan-confirmation-seconds=2")
class PlanLifetimeHttpTest extends VerificationHttpFixture {
    @Test void expiredPreviewCannotStartButAConfirmedReceiptSurvivesItsFormerDeadline() throws Exception {
        var request=plan(claim(),List.of(pin(original)));
        var accepted=send(owner,"/plans","first",request,201);
        var receipt=send(owner,"/runs","run",confirmation(accepted),202);
        var previous=send(owner,"/plans","second",request,201);
        assertTrue(previous.hasNonNull("expiresAt"));
        var until=Instant.parse(previous.path("expiresAt").asText());
        assertTrue(until.isAfter(Instant.now()));
        assertTrue(until.isBefore(Instant.now().plusSeconds(3)));
        while(Instant.now().isBefore(until))Thread.sleep(50);
        assertEquals("PLAN_EXPIRED",send(owner,"/runs","expired",confirmation(previous),409).path("code").asText());
        assertEquals(receipt,send(owner,"/runs","replay",confirmation(accepted),202));
        assertEquals(1,store.list(project,"task").size());
        assertEquals("SUCCEEDED",waitForRun(receipt.path("runId").asText()).path("status").asText());
    }

    @Test void unresolvedSupplementRequiresTheExactPendingDecisionAndNeverSpendsAnotherRequest() throws Exception {
        var input=plan(claim(),List.of(pin(original)));
        input.put("objective","按图像命题缺口补检");
        input.put("grants",Map.of("externalSearch",true,"sources",List.of("arxiv"),"queries",List.of("image"),
                "generation",List.of(),"embedding",List.of(),"ocr",List.of()));
        input.put("supplementClaims",List.of(json.valueToTree(input).at("/claims/0/claimId").asText()));
        var plan=send(owner,"/plans","preview",input,201);
        String id;
        synchronized(tasks) {
            id=send(owner,"/runs","start",confirmation(plan),202).get("runId").asText();
            var spent=Map.of("rounds",1,"requests",1);
            tasks.update(project,id,Map.of("status","RUNNING","attempts",1,"leaseUntil",Instant.EPOCH.toString(),
                    "externalPending",true,"budget",spent,"supplement",Map.of("reason","IN_PROGRESS",
                            "budget",spent,"records",List.of(),"added",List.of())));
            tasks.dispatch();
        }
        var res=http.perform(get(root+"/runs/"+id+"/execution").header("Authorization",owner)).andReturn().getResponse();
        var pending=json.readTree(res.getContentAsByteArray());
        assertEquals("WAITING_INPUT",pending.get("status").asText());
        assertTrue(pending.path("actions").toString().contains("ABANDON_SUPPLEMENT"));
        var path="/runs/"+id+"/resume";
        var body=new LinkedHashMap<String,Object>(Map.of("attempt",1,"confirmed",true,
                "pendingId",pending.path("pendingId").asText()));
        send(owner,path,"generic",body,409);
        body.put("decision","ABANDON_SUPPLEMENT");
        body.put("planRev",2);
        send(owner,path,"wrong-plan",body,409);
        body.put("planRev",1);
        var wrong=new LinkedHashMap<>(body);
        wrong.put("pendingId","old");
        send(owner,path,"wrong-id",wrong,409);
        var receipt=send(owner,path,"abandon",body,202);
        assertEquals(id,receipt.get("runId").asText());
        assertEquals(2,receipt.get("attempt").asInt());
        assertEquals(receipt,send(owner,path,"abandon",body,202));
        send(owner,path,"late",body,409);
        var finished=waitForRun(id);
        assertEquals("ABANDONED",finished.at("/supplement/reason").asText());
        assertEquals(1,finished.path("externalCalls").asInt());
        assertEquals(1,finished.at("/supplement/budget/requests").asInt());
        assertEquals(plan.path("scopeId"),finished.path("scopeId"));
        assertEquals("COMPLETE",finished.path("stage").asText());
    }
}
