package com.cupk.research;

import com.cupk.research.core.ResearchAuth;
import com.cupk.research.core.ResearchStore;
import com.cupk.research.core.ResearchTasks;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.util.*;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(classes=ResearchApplication.class, properties={
        "spring.config.name=application-research", "spring.datasource.url=jdbc:h2:mem:v11scope;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.mode=never","spring.ai.openai.api-key=NOT_CONFIGURED",
        "research.jwt-secret=scope-local-test-only-secret-longer-than-thirty-two",
        "research.bootstrap-password=fixture-only", "research.storage=target/v11-test/files",
        "research.grobid-url=", "research.future.external-search=true"})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class VerificationScopeHttpTest {
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired ResearchStore store;
    @Autowired ResearchAuth auth;
    @Autowired ResearchTasks tasks;
    String project, owner, other, root;
    Map<String,Object> original;
    final String quote = "图像任务是否有局部注意力实验？";

    @BeforeEach void prepare() {
        owner = "Bearer " + auth.login("teacher","fixture-only").get("token");
        other = "Bearer " + auth.login("admin","fixture-only").get("token");
        project = store.createProject(2,"实验范围").get("id").toString();
        root = "/api/research/projects/" + project;
        original = paper(project,0);
    }

    Map<String,Object> paper(String projectId,int n) {
        return store.put(projectId,"paper",null,Map.of(
                "title","file-"+n,"status","READY","sha256",String.format("%064x",n+1),
                "documentVersion",1,"parseRevision",1,"indexVersion","idx-"+n,
                "blocks", List.of(Map.of("id","b","text","🌐"+quote,"page",1))));
    }

    Map<String,Object> pin(Map<String,Object> p) {
        return Map.of("workId",p.getOrDefault("workId",p.get("id")), "workRev",1,
                "versionId",p.get("id"),"parseRev",p.get("parseRevision"),
                "indexRev",p.get("indexVersion"),"sha256",p.get("sha256"));
    }

    JsonNode send(String who,String route,String key,Object input,int status) throws Exception {
        var request = post(root+route).contentType("application/json").content(json.writeValueAsBytes(input));
        if (who!=null) request.header("Authorization",who);
        if (key!=null) request.header("Idempotency-Key",key);
        var response=http.perform(request).andReturn().getResponse();
        assertEquals(status,response.getStatus(),route+" "+response.getContentAsString().substring(0,Math.min(160,response.getContentAsString().length())));
        return json.readTree(response.getContentAsByteArray());
    }

    Map<String,Object> question(Map<String,Object> doc) {
        return Map.of("text",quote,"claimType","EXISTS","quantifier","ANY",
                "conditions",Map.of("object","图像建模","method","局部注意力","workType","实验"),
                "origins",List.of(Map.of("versionId",doc.get("id"),"parseRev",1,"blockId","b","page",1,
                        "start",1,"end",1+quote.codePointCount(0,quote.length()))));
    }

    Map<String,Object> claim() throws Exception {
        var res=send(owner,"/claims","claim",question(original),201);
        assertEquals(quote,res.path("quotes").get(0).asText());
        return Map.of("claimId",res.path("claimId").asText(),"claimRev",res.path("claimRev").asInt());
    }
    Map<String,Object> plan(Map<String,Object> claim,List<?> versions) {
        return new LinkedHashMap<>(Map.of("goal","VERIFY","claims",List.of(claim),"versions",versions,
                "grants",Map.of("externalSearch",false,"generation",List.of(),"embedding",List.of(),"ocr",List.of())));
    }
    Map<String,Object> confirmation(JsonNode p) {
        return Map.of("planId",p.path("planId").asText(),"planRev",p.path("planRev").asInt(),"confirmed",true);
    }

    @Test void projectNameIsTrimmedBeforeCodePointLimit() {
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> store.createProject(2,"名".repeat(201)));
        String name="🌐".repeat(200);
        assertEquals(name,store.createProject(2,"  "+name+"  ").get("title"));
    }

    @Test void noLegacyPathCanQueueUnscopedResearchOrReadSomeoneElsesProject() throws Exception {
        var body=Map.of("steps",List.of("search","future"),"confirmed",true,"paperIds",List.of(original.get("id")));
        send(other,"/runs",null,body,404);
        send(owner,"/runs",null,body,422);
        send(owner,"/analysis/future",null,body,422);
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void authorizeBeforeReadingChildIdsOrReplayingAReceipt() throws Exception {
        send(null,"/claims","same",question(original),401);
        send(owner,"/claims","same",question(original),201);
        send(other,"/claims","same",question(original),404);
        var foreign=paper(store.createProject(2,"同用户另一个项目").get("id").toString(),8);
        send(owner,"/claims","foreign",question(foreign),404);
        send(owner,"/plans","p",plan(claim(),List.of(pin(original),pin(foreign))),404);
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void noScopeWideningNoRemoteGrantNoImplicitSelection() throws Exception {
        var c=claim();
        var p=paper(project,1);
        send(owner,"/plans","empty",plan(c,List.of()),422);
        send(owner,"/plans","duplicate",plan(c,List.of(pin(original),pin(original))),422);
        send(owner,"/plans","missing",plan(c,List.of(pin(p))),422);
        var remote=plan(c,List.of(pin(original)));
        remote.put("grants",Map.of("externalSearch",true));
        send(owner,"/plans","remote",remote,422);
        p.put("archived",true);
        store.put(project,"paper",p.get("id").toString(),p);
        send(owner,"/plans","archived",plan(c,List.of(pin(original),pin(p))),422);
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void revisionsAndContentAreCheckedAgainBeforeQueueing() throws Exception {
        var c=claim();
        for (String field:List.of("parseRevision","indexVersion","sha256","workId","workRev","archived","blocks")) {
            var p=paper(project,2);
            var preview=send(owner,"/plans",field,plan(c,List.of(pin(original),pin(p))),201);
            p.put(field,switch(field) {
                case "parseRevision","workRev" -> 2;
                case "archived" -> true;
                case "blocks" -> List.of(Map.of("id","b","text","changed"));
                default -> "changed";
            });
            store.put(project,"paper",p.get("id").toString(),p);
            var error=send(owner,"/runs",field,confirmation(preview),409);
            assertEquals("PLAN_STALE",error.path("code").asText());
        }
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void onlySelectedVersionsAreFrozenAndOnePreviewStartsAtMostOnce() throws Exception {
        var second=paper(project,2);
        var notSelected=paper(project,3);
        var req=plan(claim(),List.of(pin(second),pin(original)));
        var p=send(owner,"/plans","preview",req,201);
        assertEquals(p,send(owner,"/plans","preview",req,201));
        assertEquals(2,p.path("versions").size());
        assertEquals(second.get("id"),p.path("versions").get(0).path("versionId").asText());
        assertEquals(0,p.path("maxExternalCalls").asInt(-1));
        assertTrue(store.list(project,"task").isEmpty());
        second.put("indexRevision",99);
        store.put(project,"paper",second.get("id").toString(),second);
        var run=send(owner,"/runs","ok",confirmation(p),202);
        assertEquals(run,send(owner,"/runs","ok",confirmation(p),202));
        assertEquals(run,send(owner,"/runs","another",confirmation(p),202));
        assertEquals(1,store.list(project,"task").size());
        var id=run.path("runId").asText();
        assertFalse(id.isBlank());
        http.perform(get(root+"/runs/"+id).header("Authorization",other))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
        var result=readRun(id);
        assertEquals(2,result.path("versions").size());
        assertFalse(result.toString().contains(notSelected.get("id").toString()));
        assertEquals(p.path("scopeId"),result.path("scopeId"));
        assertEquals(0,result.path("externalCalls").asInt(-1));
    }

    JsonNode readRun(String id) throws Exception {
        var res=http.perform(get(root+"/runs/"+id).header("Authorization",owner)).andReturn().getResponse();
        assertEquals(200,res.getStatus());
        return json.readTree(res.getContentAsByteArray());
    }

    @Test void hundredAndOneIsRejectedAndHundredKeepsBatchBoundaries() throws Exception {
        var inputs=IntStream.rangeClosed(1,100).mapToObj(i -> pin(paper(project,i))).toList();
        var list=new ArrayList<>(inputs);
        list.addFirst(pin(original));
        var c=claim();
        send(owner,"/plans","overflow",plan(c,list),422);
        list.removeLast();
        var p=send(owner,"/plans","full",plan(c,list),201);
        var run=send(owner,"/runs","go",confirmation(p),202);
        JsonNode res=null;
        for(int i=0;i<100;i++) {
            tasks.dispatch();
            res=readRun(run.path("runId").asText());
            if ("SUCCEEDED".equals(res.path("status").asText())) break;
            Thread.sleep(100);
        }
        assertEquals("SUCCEEDED",res.path("status").asText());
        var batches=res.path("batches");
        assertEquals(List.of(30,30,30,10),batches.findValues("versionIds").stream().map(JsonNode::size).toList());
        assertEquals(list.get(30).get("versionId"),batches.get(1).get("versionIds").get(0).asText());
        assertEquals(list.get(99).get("versionId"),batches.get(3).get("versionIds").get(9).asText());
        assertTrue(res.path("decisions").isEmpty());
    }

    @Test void receiptsAreProjectScopedAndObsoletePreviewsCannotBeReconfirmed() throws Exception {
        var req=plan(claim(),List.of(pin(original)));
        send(owner,"/plans",null,req,422);
        var prev=send(owner,"/plans","key",req,201);
        req.put("expectedPlanRev",1);
        req.put("replacePlanId",prev.path("planId").asText());
        assertEquals("KEY_CONFLICT",send(owner,"/plans","key",req,409).path("code").asText());
        var updated=send(owner,"/plans","replace",req,201);
        assertEquals(2,updated.path("planRev").asInt());
        send(owner,"/runs","old",confirmation(prev),409);
        var wrong = new HashMap<>(confirmation(updated));
        wrong.put("paperIds",List.of("unapproved"));
        send(owner,"/runs","changed",wrong,422);
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void invalidAnchorsAndFabricatedQuotesCannotEnterAPlan() throws Exception {
        var forged=new HashMap<>(question(original));
        forged.put("origins",List.of(Map.of("versionId",original.get("id"),"parseRev",1,"blockId","bogus","start",0,"end",2)));
        send(owner,"/claims","fake",forged,422);
        forged.put("origins",List.of(Map.of("versionId",original.get("id"),"parseRev",1,"blockId","b","start",0,"end",2000)));
        send(owner,"/claims","range",forged,422);
        var body=new HashMap<>(question(original));
        body.put("adoptable",true);
        send(owner,"/claims","flag",body,422);
        var claim=claim();
        original.put("parseRevision",2);
        store.put(project,"paper",original.get("id").toString(),original);
        send(owner,"/plans","changed",plan(claim,List.of(pin(original))),409);
    }

    @Test void driftAfterQueueCannotBeRepairedByChangingInputsOnOldTask() throws Exception {
        var preview=send(owner,"/plans","preview",plan(claim(),List.of(pin(original))),201);
        String id;
        synchronized(tasks) {
            var run=send(owner,"/runs","run",confirmation(preview),202);
            id=run.path("runId").asText();
            original.put("archived",true);
            store.put(project,"paper",original.get("id").toString(),original);
        }
        for(int n=0;n<100;n++) {
            tasks.dispatch();
            if("WAITING_INPUT".equals(readRun(id).path("status").asText())) break;
            Thread.sleep(75);
        }
        assertEquals("WAITING_INPUT",readRun(id).path("status").asText());
        send(owner,"/tasks/"+id+"/resume","replace",Map.of("confirmed",true,"input",Map.of("paperIds",List.of())),409);
        var after=readRun(id);
        assertEquals(preview.path("versions"),after.path("versions"));
        assertEquals("WAITING_INPUT",after.path("status").asText());
        assertTrue(after.path("decisions").isEmpty());
    }

    @Test void planCannotBorrowAnotherProjectsClaimsOrAnOlderRevision() throws Exception {
        var claimed=claim();
        var replacement=new HashMap<>(question(original));
        replacement.put("previous",claimed);
        replacement.put("text","有没有图像实验？");
        send(owner,"/claims","new",replacement,201);
        send(owner,"/plans","superseded",plan(claimed,List.of(pin(original))),409);
        String second=store.createProject(2,"项目 B").get("id").toString();
        root="/api/research/projects/"+second;
        send(owner,"/plans","mismatch",plan(claimed,List.of(pin(paper(second,5)))),404);
    }
}
