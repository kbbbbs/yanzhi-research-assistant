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
        var res=http.perform(get(root+"/runs/"+id).param("include","scope").header("Authorization",owner)).andReturn().getResponse();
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
        assertEquals(2,res.path("decisions").size());
        assertEquals(100,res.at("/decisions/1/checks").size());
        assertFalse(res.at("/decisions/1/adoptable").asBoolean(true));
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
    @Autowired com.cupk.research.documents.ResearchDocuments documents;

    @Test void archivedPaperCannotBeResurrectedByLateParser() throws Exception {
        var id=original.get("id").toString();
        http.perform(delete(root+"/papers/"+id).header("Authorization",owner))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        original.put("status","READY");
        store.put(project,"paper",id,original);
        assertEquals(true,store.get(project,"paper",id).get("archived"));
        send(owner,"/claims","late",question(original),422);
    }

    @Test void partialVerificationPayloadNeverFallsThroughToSearchOrResume() throws Exception {
        var input=Map.of("steps",List.of("search","parse"),"confirmed",true,
                "grants",Map.of("externalSearch",false),"scopeId","old");
        send(owner,"/runs",null,input,422);
        assertTrue(store.list(project,"task").isEmpty());
        var job=store.put(project,"task",null,Map.of("type","run","status","WAITING_INPUT","input",Map.of()));
        send(owner,"/tasks/"+job.get("id")+"/resume",null,Map.of("confirmed",true,"input",input),422);
        assertEquals("WAITING_INPUT",store.get(project,"task",job.get("id").toString()).get("status"));
    }

    @Test void engineReadingPreferenceAloneDoesNotInvalidateTheSnapshot() throws Exception {
        var otherVersion=paper(project,1);
        String a=original.get("id").toString(), b=otherVersion.get("id").toString();
        send(owner,"/papers/"+a+"/duplicate",null,Map.of("decision","PREFER_EXISTING","candidateId",b,
                "expectedRevision",original.get("revision"),"expectedCandidateRevision",otherVersion.get("revision")),200);
        original=store.get(project,"paper",a);
        otherVersion=store.get(project,"paper",b);
        var preview=send(owner,"/plans","preferred",plan(claim(),List.of(pin(original),pin(otherVersion))),201);
        var updated=send(owner,"/papers/"+b+"/duplicate",null,Map.of("decision","PREFER_EXISTING","candidateId",a,
                "expectedRevision",otherVersion.get("revision"),"expectedCandidateRevision",original.get("revision")),200);
        assertFalse(updated.path("preferred").asBoolean(true));
        assertEquals(2,updated.path("workRev").asInt());
        send(owner,"/runs","same-scope",confirmation(preview),202);
    }

    @Test void explicitSameWorkDecisionTargetsOnlyChosenVersionAndInvalidatesEarlierPreview() throws Exception {
        var a=paper(project,3);
        var b=paper(project,4);
        original.put("duplicateCandidates",List.of(Map.of("paperId",a.get("id")),Map.of("paperId",b.get("id"))));
        original=store.put(project,"paper",original.get("id").toString(),original);
        String path="/papers/"+original.get("id")+"/duplicate";
        var preview=send(owner,"/plans","before",plan(claim(),List.of(pin(original),pin(b))),201);
        send(owner,path,null,Map.of("decision","PREFER_EXISTING"),422);
        var req=Map.of("decision","KEEP_BOTH","candidateId",b.get("id"),
                "expectedRevision",original.get("revision"),"expectedCandidateRevision",b.get("revision"),
                "preferredVersionId",b.get("id"));
        var saved=send(owner,path,null,req,200);
        assertEquals(b.get("id"),saved.path("workId").asText());
        assertEquals(2,saved.path("workRev").asInt());
        assertFalse(saved.path("preferred").asBoolean(true));
        assertNull(store.get(project,"paper",a.get("id").toString()).get("workId"));
        assertEquals(true,store.get(project,"paper",b.get("id").toString()).get("preferred"));
        send(owner,path,null,req,409);
        send(owner,"/runs","old",confirmation(preview),409);
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void concurrentConfirmationsCreateExactlyOneTask() throws Exception {
        var preview=send(owner,"/plans","parallel-preview",plan(claim(),List.of(pin(original))),201);
        var barrier=new java.util.concurrent.CyclicBarrier(2);
        try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            java.util.concurrent.Callable<JsonNode> confirm=()->{
                barrier.await(5,java.util.concurrent.TimeUnit.SECONDS);
                return send(owner,"/runs","parallel",confirmation(preview),202);
            };
            var first=pool.submit(confirm);
            var second=pool.submit(confirm);
            assertEquals(first.get(10,java.util.concurrent.TimeUnit.SECONDS),second.get(10,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1,store.list(project,"task").size());
        }
    }

    @Test void realTextUploadCanSupplyAnAnchorAndIsPinnedByItsListSummary() throws Exception {
        String content="A study of experimental design.\n\nFuture work should include additional measurements.";
        var upload=documents.upload(project,"real.txt",new java.io.ByteArrayInputStream(content.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String id=upload.get("id").toString();
        var paper=documents.parse(project,id);
        var block=json.valueToTree(paper).path("blocks").get(0);
        var ref=Map.of("versionId",id,"parseRev",paper.get("parseRevision"),"blockId",block.path("id").asText(),
                "start",0,"end",5);
        var body=new LinkedHashMap<>(question(original));
        body.put("origins",List.of(ref));
        var c=send(owner,"/claims","real",body,201);
        assertEquals(block.path("text").asText().substring(0,5),c.path("quotes").get(0).asText());
        var summary=store.listPaperSummaries(project).stream().filter(p->id.equals(p.get("id"))).findFirst().orElseThrow();
        var preview=send(owner,"/plans","text",plan(Map.of("claimId",c.path("claimId").asText(),"claimRev",1),List.of(pin(summary))),201);
        send(owner,"/runs","text",confirmation(preview),202);
    }
    @Test void preparationRecordsMissingPagesAndKeepsTheOriginalSummaryWhenPaperChanges() throws Exception {
        original.put("status","PARTIAL");
        original.put("pageCount",3);
        original.put("failedPages",1);
        original.put("pages",List.of(Map.of("page",1,"status","READY"),Map.of("page",2,"status","FAILED","error","local path not for display"),
                Map.of("page",3,"status","READY")));
        original=store.put(project,"paper",original.get("id").toString(),original);
        var view=send(owner,"/plans","pages",plan(claim(),List.of(pin(original))),201);
        var records=view.path("preparation");
        assertEquals(1,records.size());
        var record=records.get(0);
        assertEquals("file-0",record.path("title").asText());
        assertEquals("PARTIAL",record.path("status").asText());
        assertEquals(List.of(1,3),json.convertValue(record.path("readablePages"),List.class));
        assertEquals(2,record.at("/missingPages/0/page").asInt());
        assertEquals("PAGE_FAILED",record.at("/missingPages/0/reason").asText());
        assertFalse(record.toString().contains("local path"));
        var run=send(owner,"/runs","pages",confirmation(view),202);
        original.put("title","new title");
        store.put(project,"paper",original.get("id").toString(),original);
        assertEquals(records,readRun(run.path("runId").asText()).path("preparation"));
    }

    @Test void pageStatusChangeWithSameFailureCountInvalidatesConfirmation() throws Exception {
        original.put("pages",List.of(Map.of("page",1,"status","READY"),Map.of("page",2,"status","FAILED")));
        original=store.put(project,"paper",original.get("id").toString(),original);
        var view=send(owner,"/plans","pages",plan(claim(),List.of(pin(original))),201);
        original.put("pages",List.of(Map.of("page",1,"status","FAILED"),Map.of("page",2,"status","READY")));
        store.put(project,"paper",original.get("id").toString(),original);
        send(owner,"/runs","pages",confirmation(view),409);
        assertTrue(store.list(project,"task").isEmpty());
    }
    @Test void defaultResponsesHaveOnlyV11FieldsAndErrorsHaveRequestIds() throws Exception {
        var body=plan(claim(),List.of(pin(original)));
        var url=root+"/plans";
        var created=http.perform(post(url).header("Authorization",owner).header("Idempotency-Key","strict")
                .contentType("application/json").content(json.writeValueAsBytes(body)))
                .andReturn().getResponse();
        assertEquals(201,created.getStatus());
        var preview=json.readTree(created.getContentAsByteArray());
        var run=send(owner,"/runs","confirm",confirmation(preview),202);
        String path=root+"/runs/"+run.path("runId").asText();
        var snapshot=http.perform(get(path).header("Authorization",owner)).andReturn().getResponse();
        var result=json.readTree(snapshot.getContentAsByteArray());
        var denied=http.perform(get(path).header("Authorization",other)).andReturn().getResponse();
        var error=json.readTree(denied.getContentAsByteArray());
        assertAll(
            ()->assertEquals(Set.of("planId","planRev","scopeId","versions","claims","steps","grants","maxExternalCalls","warnings"), keys(preview)),
            ()->assertEquals(Set.of("runId","scopeId","attempt","planId","planRev","versions","status","lastSeq","decisions","externalCalls","warnings"),keys(result)),
            ()->assertEquals(404,denied.getStatus()),
            ()->assertTrue(error.path("code").isTextual()),
            ()->assertFalse(error.path("requestId").asText().isBlank()),
            ()->assertFalse(error.toString().contains(project)),
            ()->assertTrue(readRun(run.path("runId").asText()).has("preparation"))
        );
    }
    private Set<String> keys(JsonNode body) {
        var names=new TreeSet<String>();
        body.fieldNames().forEachRemaining(names::add);
        return names;
    }
    // V1.1 E04, E07–E12, E14. These are the original, synthetic acceptance texts, not research results.
    private Map<String,Object> fixture(String name) throws Exception {
        try(var data=getClass().getResourceAsStream("/verification/"+name+".txt")) {
            assertNotNull(data);
            var doc=documents.upload(project,"sample-"+UUID.randomUUID()+".txt",data);
            return documents.parse(project,doc.get("id").toString());
        }
    }

    private Map<String,Object> register(Map<String,Object> doc, String text, String type, String quantifier,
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

    private List<Map<String,Object>> threeClaims(Map<String,Object> source) throws Exception {
        return List.of(register(source,quote,"EXISTS","ANY",Map.of("object","图像建模","method","局部注意力","workType","实验")),
                register(source,"Local-A 相对 Global-A 能否降低图像测试集 NLL","EFFECT","GROUP",
                        Map.of("object","图像建模","method","Local-A","baseline","Global-A","metric","NLL",
                               "direction","LOWER","configuration","八层","dataset","TestImage","split","split-A","unit","bits/dim")),
                register(source,"音频任务是否有局部注意力实验","EXISTS","ANY",
                        Map.of("object","音频建模","method","局部注意力","workType","实验")));
    }

    private JsonNode enginePreview(List<Map<String,Object>> refs,List<Map<String,Object>> papers) throws Exception {
        var pins=papers.stream().map(p->{
            var entry=new LinkedHashMap<>(pin(p));
            entry.put("workRev",p.getOrDefault("workRev",1));
            return entry;
        }).toList();
        var request=plan(refs.getFirst(),pins);
        request.put("claims",refs);
        return send(owner,"/plans",UUID.randomUUID().toString(),request,201);
    }

    private JsonNode runUntilDone(JsonNode preview) throws Exception {
        var receipt=send(owner,"/runs",UUID.randomUUID().toString(),confirmation(preview),202);
        return waitForRun(receipt.path("runId").asText());
    }

    private JsonNode waitForRun(String id) throws Exception {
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

    private List<JsonNode> finals(JsonNode run,String... verdicts) {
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

    @Test void engineD06CanGainAndLoseSupportWithoutReadingTheRestOfTheLibrary() throws Exception {
        var d0=fixture("D06/D0");var d1=fixture("D06/D1");var d2=fixture("D06/D2");var d2b=fixture("D06/D2B");
        var refs=threeClaims(d0);
        var a=runUntilDone(enginePreview(refs,List.of(d0,d1)));
        var before=finals(a,"SUPPORTED","SUPPORTED","INSUFFICIENT");
        assertTrue(before.getFirst().path("adoptable").asBoolean());
        assertEquals(1,before.getFirst().path("laterWorkCount").asInt());
        assertEquals("FULL",before.getLast().path("coverage").asText());
        assertFalse(a.toString().contains(d2.get("id").toString()));
        var b=runUntilDone(enginePreview(refs,List.of(d0,d1,d2)));
        var conflict=finals(b,"SUPPORTED","CONFLICT","SUPPORTED").get(1);
        assertEquals(3,conflict.path("checkedCount").asInt());
        assertTrue(conflict.path("reasonCodes").toString().contains("BOTH_DIRECTIONS"));
        assertFalse(conflict.path("adoptable").asBoolean(true));
        assertEquals("PARTIAL",b.at("/summary/verdict").asText());
        var dirs=new HashSet<String>();
        for (var id:conflict.path("evidenceIds")) {
            var path=root+"/evidence/"+id.asText();
            var response=http.perform(get(path).header("Authorization",owner)).andReturn().getResponse();
            assertEquals(200,response.getStatus());
            var e=json.readTree(response.getContentAsByteArray());
            assertEquals(b.path("scopeId"),e.path("scopeId"));
            assertTrue(e.at("/anchor/end").asInt()>e.at("/anchor/start").asInt());
            dirs.add(e.path("direction").asText());
            http.perform(get(path).header("Authorization",other))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound());
        }
        assertTrue(dirs.containsAll(List.of("FOR","AGAINST","CONTEXT")));
        finals(runUntilDone(enginePreview(refs,List.of(d0,d1,d2b))),"SUPPORTED","INCOMPARABLE","SUPPORTED");
        finals(runUntilDone(enginePreview(refs,List.of(d0,d2))),"SUPPORTED","REFUTED","SUPPORTED");
        finals(runUntilDone(enginePreview(refs,List.of(d0))),"INSUFFICIENT","INSUFFICIENT","INSUFFICIENT");
        assertEquals(a.path("decisions"),readRun(a.path("runId").asText()).path("decisions"));
    }

    @Test void engineD04DatesBelongToTheClaimNotTheOldestVersion() throws Exception {
        var first=fixture("D04/Early");var last=fixture("D04/Late");
        first.put("workId","same");last.put("workId","same");
        store.put(project,"paper",first.get("id").toString(),first);
        store.put(project,"paper",last.get("id").toString(),last);
        var ref=register(last,"后续将检验局部注意力能否用于音频建模","EXISTS","ANY",
                Map.of("object","音频建模","method","局部注意力","workType","实验"));
        var result=runUntilDone(enginePreview(List.of(ref),List.of(first,last,fixture("D04/Audio21"),fixture("D04/Audio22"))));
        var d=finals(result,"PENDING").getFirst();
        assertEquals("2022-01-01",result.at("/originDates/0/start").asText());
        assertEquals("PRIOR",result.at("/traces/2/dateRelation").asText());
        assertEquals("UNCERTAIN",result.at("/traces/3/dateRelation").asText());
        assertEquals(0,d.path("laterWorkCount").asInt(-1));
        assertEquals(3,d.path("checkedCount").asInt());
    }

    @Test void engineNeverPromotesAnInitialResultOrAStaleSentence() throws Exception {
        var d0=fixture("D06/D0");var d1=fixture("D06/D1");
        var preview=enginePreview(List.of(threeClaims(d0).getFirst()),List.of(d0,d1));
        assertEquals(List.of("prepare","select","retrieve","check","decide","finalize"),
                preview.path("steps").findValuesAsText("tool"));
        var result=runUntilDone(preview);
        assertTrue(finals(result,"SUPPORTED").getFirst().path("adoptable").asBoolean());
        var run=result.path("runId").asText();
        d1.put("archived",true);
        store.put(project,"paper",d1.get("id").toString(),d1);
        var historical=readRun(run);
        assertFalse(historical.path("scopeValid").asBoolean(true));
        assertFalse(historical.at("/decisions/1/adoptable").asBoolean(true));
        assertEquals(result.at("/decisions/1/verdict"),historical.at("/decisions/1/verdict"));
        assertEquals(result.at("/decisions/1/evidenceIds"),historical.at("/decisions/1/evidenceIds"));
    }

    @Test void engineSameKeyAndCancellationCannotDoubleCountOrUpgradeOldAttempts() throws Exception {
        var d0=fixture("D06/D0");var d1=fixture("D06/D1");
        var preview=enginePreview(List.of(threeClaims(d0).getFirst()),List.of(d0,d1));
        String id;
        synchronized(tasks){
            var receipt=send(owner,"/runs","one",confirmation(preview),202);
            id=receipt.path("runId").asText();
            tasks.cancel(project,id);
            assertTrue(readRun(id).path("decisions").isEmpty());
            assertEquals(id,send(owner,"/runs","one",confirmation(preview),202).path("runId").asText());
            tasks.retry(project,id);
        }
        var after=waitForRun(id);
        assertEquals(2,after.path("attempt").asInt());
        assertEquals(1,finals(after,"SUPPORTED").getFirst().path("laterWorkCount").asInt());
        assertEquals(1,store.list(project,"task").size());
        assertTrue(after.path("timeline").size()>=6);
        assertTrue(store.list(project,"artifact").isEmpty());
    }
    @Test void engineChecksObservedConditionsEvenWhenUserDidNotSpecifySplit() throws Exception {
        var d0=fixture("D06/D0");
        var claim=register(d0,"Local-A 相对 Global-A 能否降低图像测试集 NLL","EFFECT","GROUP",
                Map.of("object","图像建模","method","Local-A","baseline","Global-A","metric","NLL",
                       "direction","LOWER","configuration","八层","dataset","TestImage","unit","bits/dim"));
        var docs=List.of(d0,fixture("D06/D1"),fixture("D06/D2B"));
        var result=runUntilDone(enginePreview(List.of(claim),docs));
        assertEquals("INCOMPARABLE",result.at("/decisions/1/verdict").asText());
        assertFalse(result.at("/decisions/1/adoptable").asBoolean(true));
    }

    @Test void engineIdentityBridgeDoesNotChangeVerdictWhenVersionsAreReordered() throws Exception {
        var d0=fixture("D06/D0");var d1=fixture("D06/D1");var bridge=fixture("D06/D2");
        d0.put("doi","10.1234/test"); d1.put("arxivId","2102.01001v2");
        bridge.put("doi","10.1234/test");bridge.put("arxivId","2102.01001v1");
        for(var p:List.of(d0,d1,bridge))store.put(project,"paper",p.get("id").toString(),p);
        var claims=List.of(threeClaims(d0).getFirst());
        for(var order:List.of(List.of(d0,d1,bridge),List.of(bridge,d1,d0))) {
            var result=runUntilDone(enginePreview(claims,order));
            var d=result.at("/decisions/1");
            assertEquals("INSUFFICIENT",d.path("verdict").asText());
            assertEquals(0,d.path("laterWorkCount").asInt(-1));
        }
    }
    @Test void engineTwoUploadsOfFiftyReachTheSecondAndLastBatches() throws Exception {
        var files=new TreeMap<String,byte[]>();
        try(var zip=new java.util.zip.ZipInputStream(Objects.requireNonNull(
                getClass().getResourceAsStream("/verification/batch100.zip")))){
            for(var e=zip.getNextEntry();e!=null;e=zip.getNextEntry())files.put(e.getName(),zip.readAllBytes());
        }
        assertEquals(101,files.size());
        var versions=new ArrayList<String>();
        for(int offset:List.of(0,50)){
            var form=multipart(root+"/papers");
            for(int i=1;i<=50;i++){
                String name="B%03d.txt".formatted(offset+i);
                form.file(new org.springframework.mock.web.MockMultipartFile("files",name,"text/plain",files.get(name)));
            }
            var response=http.perform(form.header("Authorization",owner)).andReturn().getResponse();
            assertEquals(200,response.getStatus());
            var batch=json.readTree(response.getContentAsByteArray());
            assertTrue(batch.path("errors").isEmpty(),batch.path("errors").toString());
            assertEquals(50,batch.path("tasks").size());
            batch.path("papers").forEach(p->versions.add(p.get("id").asText()));
        }
        // Drive the same worker more frequently in a test so the scheduler interval isn't the benchmark.
        long deadline=System.nanoTime()+java.time.Duration.ofMinutes(4).toNanos();
        while(System.nanoTime()<deadline) {
            tasks.dispatch();
            if("READY".equals(store.get(project,"paper",versions.getLast()).get("status")) &&
                store.list(project,"task").stream().allMatch(t->"SUCCEEDED".equals(t.get("status"))))break;
            Thread.sleep(20);
        }
        var docs=versions.stream().map(id->store.get(project,"paper",id)).toList();
        assertEquals(100,docs.stream().filter(d->"READY".equals(d.get("status"))).count());
        var refs=List.of(
                register(docs.getFirst(),"Block-L 是否已在 TileSet-31 上完成图像分割实验","EXISTS","ANY",
                        Map.of("object","图像分割","method","Block-L","dataset","TileSet-31","workType","实验")),
                register(docs.getFirst(),"Pulse-R 是否已在 SoundSet-100 上完成声音分类实验","EXISTS","ANY",
                        Map.of("object","声音分类","method","Pulse-R","dataset","SoundSet-100","workType","实验")));
        var result=runUntilDone(enginePreview(refs,docs));
        var answers=finals(result,"SUPPORTED","SUPPORTED");
        for(int i=0;i<2;i++){
            int index=i==0?30:99;
            var d=answers.get(i);
            assertEquals(100,d.path("checkedCount").asInt());
            assertEquals(1,d.path("laterWorkCount").asInt());
            assertEquals(versions.get(index),d.path("checks").get(index).path("versionId").asText());
            assertEquals("DIRECT_SUPPORT",d.path("checks").get(index).path("reason").asText());
            assertTrue(d.path("adoptable").asBoolean());
        }
        var last=documents.upload(project,"B101.txt",new java.io.ByteArrayInputStream(files.get("B101.txt")));
        var extra=documents.parse(project,last.get("id").toString());
        var all=new ArrayList<>(docs.stream().map(this::pin).toList());
        all.add(pin(extra));
        send(owner,"/plans","tooMany",plan(refs.getFirst(),all),422);
        assertEquals(101,store.list(project,"task").size());
    }
}
