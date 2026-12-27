package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class AgentPlanHttpTest extends VerificationHttpFixture {
    private Map<String,Object> request(String goal,Map<String,Object>... docs) {
        return new LinkedHashMap<>(Map.of("goal",goal,"objective"," 图像任务证据 ",
            "versions",Arrays.stream(docs).map(this::pin).toList(),
            "grants",Map.of("externalSearch",false,"generation",List.of(),"embedding",List.of(),"ocr",List.of())));
    }
    private JsonNode start(JsonNode p,String key,int status)throws Exception{
        return send(owner,"/runs",key,Map.of("planId",p.get("planId").asText(),"planRev",p.get("planRev").asInt(),"confirmed",true),status);
    }
    private JsonNode await(String id,String status)throws Exception{
        for (int i=0;i<180;i++){
            tasks.dispatch();
            var res=http.perform(get(root+"/runs/"+id+"/execution").header("Authorization",owner)).andReturn().getResponse();
            assertEquals(200,res.getStatus());
            var n=json.readTree(res.getContentAsByteArray());
            if(status.equals(n.path("status").asText()))return n;
            if("FAILED".equals(n.path("status").asText())) fail(n.path("step").asText());
            Thread.sleep(60);
        }
        throw new AssertionError("timeout "+status);
    }

    @Test void onePaperReviewPausesAndResumesWithoutDuplicateOutputs() throws Exception {
        var req=request("REVIEW",original);
        var plan=send(owner,"/plans","p",req,201);
        assertEquals("图像任务证据",plan.path("objective").asText());
        assertTrue(plan.path("steps").size()>=4);
        assertTrue(store.list(project,"task").isEmpty());
        var ticket=start(plan,"go",202);
        String id=ticket.path("runId").asText();
        assertEquals(ticket,start(plan,"repeat",202));
        var wait=await(id,"WAITING_INPUT");
        assertEquals("OUTLINE",wait.at("/result/kind").asText());
        assertFalse(wait.path("deadline").asText().isBlank());
        var body=Map.of("attempt",1,"pendingId",wait.path("pendingId").asText(),"confirmed",true);
        var path="/runs/"+id+"/resume";
        send(other,path,"next",body,404);
        send(owner,path,"bad",Map.of("attempt",1,"pendingId","unknown","confirmed",true),409);
        send(owner,"/tasks/"+id+"/resume",null,Map.of("confirmed",true,"input",Map.of()),409);
        var ok=send(owner,path,"next",body,202);
        assertEquals(ok,send(owner,path,"next",body,202));
        assertEquals(2,ok.path("attempt").asInt());
        assertEquals(id,ok.path("runId").asText());
        var done=await(id,"SUCCEEDED");
        assertEquals("REVIEW",done.at("/result/kind").asText());
        assertEquals(1,done.at("/result/rows").size());
        assertEquals(original.get("id"),done.at("/result/rows/0/versionId").asText());
        assertEquals("b",done.at("/result/rows/0/blockId").asText());
        assertEquals(0,done.at("/budget/requests").asInt(-1));
        assertTrue(store.list(project,"draft").isEmpty());
        assertEquals(1,store.list(project,"task").size());
        int seq=0;
        for(var event:done.path("events"))assertEquals(++seq,event.path("seq").asInt());
        assertTrue(seq>wait.path("lastSeq").asInt());
        assertEquals(seq,done.path("lastSeq").asInt());
        assertEquals("END",done.get("events").get(seq-1).path("type").asText());
        send(owner,"/runs/"+id+"/retry","bad-retry",Map.of("attempt",2),409);
        assertEquals(404,http.perform(get(root+"/runs/"+id+"/execution").header("Authorization",other)).andReturn().getResponse().getStatus());
    }

    @Test void comparePinsExactlyTwoVersionsAndRejectsOldRevisionOrExpandedPermissions()throws Exception{
        send(owner,"/plans","one",request("COMPARE",original),422);
        var req=request("COMPARE",original,paper(project,1));
        var a=send(owner,"/plans","a",req,201);
        req.put("replacePlanId",a.get("planId").asText());req.put("expectedPlanRev",1);
        req.put("objective","图像任务实验");
        var b=send(owner,"/plans","b",req,201);
        assertEquals(2,b.get("planRev").asInt());
        assertEquals("PLAN_STALE",start(a,"old",409).path("code").asText());
        var run=await(start(b,"current",202).get("runId").asText(),"SUCCEEDED");
        assertEquals(2,run.at("/result/rows").size());
        assertFalse(run.has("fingerprints"));
        req=request("COMPARE",original,paper(project,3));
        req.put("grants",Map.of("externalSearch",true,"queries",List.of("task"),"sources",List.of("arxiv")));
        send(owner,"/plans","denied",req,422);
    }

    @Test void optionalSearchBudgetDoesNotGrantOtherProvidersOrCauseAnyCalls()throws Exception{
        var req=request("VERIFY",original);
        req.put("claims",List.of(claim()));
        var grants=new LinkedHashMap<String,Object>(Map.of("externalSearch",true,"generation",List.of(),"embedding",List.of(),
                "ocr",List.of(),"queries",List.of("image attention"),"sources",List.of("arxiv")));
        req.put("grants",grants);
        var p=send(owner,"/plans","optional",req,201);
        assertEquals(2,p.at("/limits/queries").asInt());
        assertEquals(0,p.get("maxExternalCalls").asInt());
        var run=await(start(p,"start",202).get("runId").asText(),"SUCCEEDED");
        assertEquals(0,run.at("/budget/requests").asInt(-1));
        assertEquals("INSUFFICIENT",run.at("/decisions/0/verdict").asText());
        assertTrue(run.path("events").toString().contains("DECISION"));
        grants.put("queries",List.of("one","two","three"));
        send(owner,"/plans","overspend",req,422);
        grants.put("queries",List.of("test"));grants.put("ocr",List.of("unknown"));
        send(owner,"/plans","remote",req,422);
    }

    @Test void unsafeQueriesNeverBecomeReusableGrants() throws Exception{
        var req=request("VERIFY",original);
        req.put("claims",List.of(claim()));
        var bad=List.of("/home/me/paper.pdf","Bearer example","C:/papers/document.pdf","user@example.org");
        for (String q:bad) {
            req.put("grants",Map.of("externalSearch",true,"queries",List.of(q),"sources",List.of("arxiv"),
                    "generation",List.of(),"embedding",List.of(),"ocr",List.of()));
            send(owner,"/plans","denied-"+bad.indexOf(q),req,422);
        }
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void linkedReviewKeepsConfirmedParentEvenWhenInputsChange() throws Exception{
        var a=send(owner,"/plans","first",request("REVIEW",original),201);
        var id=start(a,"one",202).get("runId").asText();
        var before=await(id,"WAITING_INPUT");
        var req=request("COMPARE",original,paper(project,2));
        req.put("parentRunId",id);
        var b=send(owner,"/plans","second",req,201);
        assertEquals(id,b.path("parentRunId").asText());
        var otherId=start(b,"two",202).get("runId").asText();
        assertNotEquals(id,otherId);
        var done=await(otherId,"SUCCEEDED");
        assertEquals(id,done.path("parentRunId").asText());
        assertEquals(before.path("result"),await(id,"WAITING_INPUT").path("result"));
        assertEquals(409,http.perform(get(root+"/runs/"+id+"/events").header("Authorization",owner)
                .header("Last-Event-ID","999999")).andReturn().getResponse().getStatus());
    }

    @Test void explicitGoalAndClosedPlanShapeAreRequired() throws Exception{
        var req=request("REVIEW",original);
        for(String s:List.of("    ","🌐".repeat(4001))) {
            req.put("objective",s);send(owner,"/plans","long",req,422);
        }
        req.put("objective","🌐".repeat(4000));
        send(owner,"/plans","ok",req,201);
        req.put("steps",List.of("upload"));
        send(owner,"/plans","bad-steps",req,422);
        assertTrue(store.list(project,"task").isEmpty());
    }
}
