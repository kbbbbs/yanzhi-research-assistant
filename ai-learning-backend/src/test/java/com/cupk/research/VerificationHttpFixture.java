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
        // These synthetic HTTP fixtures must not inherit a workstation's live model settings.
        "runtime.models.generation.enabled=false", "runtime.models.planning.enabled=false",
        "runtime.models.embedding.enabled=false", "runtime.models.ocr.enabled=false",
        "spring.config.name=application-research",
        "spring.sql.init.mode=never","spring.ai.openai.api-key=NOT_CONFIGURED",
        "research.jwt-secret=scope-local-test-only-secret-longer-than-thirty-two",
        "research.bootstrap-password=fixture-only",
        "research.grobid-url=", "research.future.external-search=true"})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
abstract class VerificationHttpFixture {
    // Each cached Spring context runs its own scheduler. A shared database lets a
    // worker with different mocks or grants claim a neighbour's queued tasks.
    @org.springframework.test.context.DynamicPropertySource
    static void isolatedWorkerState(org.springframework.test.context.DynamicPropertyRegistry registry) {
        String scope = "v11scope-" + java.util.UUID.randomUUID();
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:" + scope + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        registry.add("research.storage", () -> "target/v11-test/" + scope + "/files");
    }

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
        return Map.of("workId",p.getOrDefault("workId",p.get("id")), "workRev",p.getOrDefault("workRev",1),
                "versionId",p.get("id"),"parseRev",p.get("parseRevision"),
                "indexRev",p.get("indexVersion"),"sha256",p.get("sha256"));
    }

    JsonNode send(String who,String route,String key,Object input,int status) throws Exception {
        var request = post(root+route).contentType("application/json").content(json.writeValueAsBytes(input));
        if (route.equals("/plans")) request.param("include","scope");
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

    JsonNode readRun(String id) throws Exception {
        var res=http.perform(get(root+"/runs/"+id).param("include","scope").header("Authorization",owner)).andReturn().getResponse();
        assertEquals(200,res.getStatus());
        return json.readTree(res.getContentAsByteArray());
    }

    @Autowired com.cupk.research.documents.ResearchDocuments documents;

    Set<String> keys(JsonNode body) {
        var names=new TreeSet<String>();
        body.fieldNames().forEachRemaining(names::add);
        return names;
    }
    // V1.1 E04, E07–E12, E14. These are the original, synthetic acceptance texts, not research results.
    Map<String,Object> fixture(String name) throws Exception {
        try(var data=getClass().getResourceAsStream("/verification/"+name+".txt")) {
            assertNotNull(data);
            var doc=documents.upload(project,"sample-"+UUID.randomUUID()+".txt",data);
            return documents.parse(project,doc.get("id").toString());
        }
    }

    Map<String,Object> register(Map<String,Object> doc, String text, String type, String quantifier,
                                        Map<String,Object> conditions) throws Exception {
        for (var block:json.valueToTree(doc).path("blocks")) {
            String raw=block.path("text").asText();
            int i=raw.indexOf(text);
            if(i<0)continue;
            int start=raw.codePointCount(0,i);
            var origin=Map.of("versionId",doc.get("id"),"parseRev",doc.get("parseRevision"),
                    "blockId",block.get("id").asText(),"start",start,"end",start+text.codePointCount(0,text.length()));
            var result=send(owner,"/claims",UUID.randomUUID().toString(),Map.of("text",text,"claimType",type,
                    "quantifier",quantifier,"conditions",conditions,"origins",List.of(origin)),201);
            assertTrue(result.path("missingFields").isEmpty(),result.toString());
            return Map.of("claimId",result.path("claimId").asText(),"claimRev",1);
        }
        throw new AssertionError("Text missing from parsed blocks: "+text+" "+doc.get("blocks"));
    }

    List<Map<String,Object>> threeClaims(Map<String,Object> source) throws Exception {
        return List.of(register(source,quote,"EXISTS","ANY",Map.of("object","图像建模","method","局部注意力","workType","实验")),
                register(source,"Local-A 相对 Global-A 能否降低图像测试集 NLL","EFFECT","GROUP",
                        Map.of("object","图像建模","method","Local-A","baseline","Global-A","metric","NLL",
                               "direction","LOWER","configuration","八层","dataset","TestImage","split","split-A","unit","bits/dim")),
                register(source,"音频任务是否有局部注意力实验","EXISTS","ANY",
                        Map.of("object","音频建模","method","局部注意力","workType","实验")));
    }

    JsonNode enginePreview(List<Map<String,Object>> refs,List<Map<String,Object>> papers) throws Exception {
        var pins=papers.stream().map(p->{
            var entry=new LinkedHashMap<>(pin(p));
            entry.put("workRev",p.getOrDefault("workRev",1));
            return entry;
        }).toList();
        var request=plan(refs.getFirst(),pins);
        request.put("claims",refs);
        return send(owner,"/plans",UUID.randomUUID().toString(),request,201);
    }

    JsonNode runUntilDone(JsonNode preview) throws Exception {
        var receipt=send(owner,"/runs",UUID.randomUUID().toString(),confirmation(preview),202);
        return waitForRun(receipt.path("runId").asText());
    }

    JsonNode waitForRun(String id) throws Exception {
        for(int i=0;i<180;i++){
            tasks.dispatch();
            var snap=readRun(id);
            if (!Set.of("QUEUED","RUNNING").contains(snap.path("status").asText())) {
                assertEquals("SUCCEEDED",snap.path("status").asText(),()->store.get(project,"task",id).toString());
                return snap;
            }
            Thread.sleep(75);
        }
        throw new AssertionError("Verification timed out");
    }

    List<JsonNode> finals(JsonNode run,String... verdicts) {
        assertEquals(0,run.path("externalCalls").asInt(-1));
        List<JsonNode> result=new ArrayList<>();
        for(var d:run.path("decisions")){
            if(d.path("stage").asText().equals("INITIAL")) assertFalse(d.path("adoptable").asBoolean(true));
            else {
                assertEquals("FINAL",d.path("stage").asText());
                assertEquals(d.path("adoptable").asBoolean(),d.hasNonNull("sentenceId"));
                assertEquals(run.path("versions").size(),d.path("checks").size());
                result.add(d);
            }
        }
        assertEquals(List.of(verdicts),result.stream().map(d->d.path("verdict").asText()).toList(),
                ()->run.path("decisions").toString());
        assertEquals(2*verdicts.length,run.path("decisions").size());
        return result;
    }
}
