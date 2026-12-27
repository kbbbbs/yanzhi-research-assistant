package com.cupk.research.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class VerificationRecoveryTest {
    @TempDir Path dir;

    @Test void transientFailureAfterOneSavedVersionDoesNotRedoOrDuplicateItsEvidence() throws Exception {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
        var mapper=new ObjectMapper();
        var writes=new AtomicInteger();
        var store=new ResearchStore(jdbc,mapper,dir.toString()){
            @Override public Map<String,Object> put(String p,String kind,String id,Map<String,Object> data) {
                if("verification_slice".equals(kind) && writes.incrementAndGet()==2)
                    throw new IllegalStateException("Injected interruption before second version commit");
                return super.put(p,kind,id,data);
            }
        };
        store.initialize();
        String project=store.createProject(1,"recovery").get("id").toString();
        var auth=mock(ResearchAuth.class);
        var tasks=new ResearchTasks(store,auth);
        var api=new VerificationScopes(store,tasks,new FrozenSources(store,mapper));
        api.register();
        var pins=new ArrayList<Map<String,Object>>();
        for(int i=0;i<2;i++){
            String text=i==0?"后续验证图像方法":"在 TestImage 上进行局部注意力实验，测试集 NLL 为 2.80 bits/dim。";
            var p=store.put(project,"paper",null,Map.of("title","source"+i,"parseRevision",1,"indexVersion","i"+i,
                    "sha256",String.format("%064x",i+1),"status","READY",
                    "blocks",List.of(Map.of("id","header","text","年份　"+(2020+i)),Map.of("id","b","text",text))));
            pins.add(Map.of("versionId",p.get("id"),"workId",p.get("id"),"workRev",1,"indexRev",p.get("indexVersion"),
                    "parseRev",1,"sha256",p.get("sha256")));
        }
        try{
            var c=api.submit(1,project,"claims","c",Map.of("text","图像实验是否存在？","claimType","EXISTS","quantifier","ANY",
                    "conditions",Map.of("object","图像建模","method","局部注意力","workType","实验"),
                    "origins",List.of(Map.of("versionId",pins.getFirst().get("versionId"),"parseRev",1,"blockId","b","start",0,"end",4))));
            var plan=api.submit(1,project,"plans","p",Map.of("goal","VERIFY","versions",pins,
                    "claims",List.of(Map.of("claimId",c.get("claimId"),"claimRev",1)),
                    "grants",Map.of("externalSearch",false,"embedding",List.of(),"generation",List.of(),"ocr",List.of())));
            String id=api.submit(1,project,"runs","r",Map.of("planId",plan.get("planId"),"planRev",1,"confirmed",true)).get("runId").toString();
            tasks.dispatch();
            waitFor(store,project,id,"FAILED");
            assertEquals(1,store.list(project,"verification_slice").size());
            assertEquals(List.of(),api.snapshot(project,id).get("decisions"));
            for(int i=0;i<100;i++){
                try { tasks.retry(project,id); break; }
                catch(IllegalArgumentException busy){Thread.sleep(10);}
            }
            tasks.dispatch();
            waitFor(store,project,id,"SUCCEEDED");
            var snap=mapper.valueToTree(api.snapshot(project,id));
            assertEquals(2,snap.get("attempt").asInt());
            assertEquals(1,snap.get("reusedVersions").asInt());
            assertEquals(3,writes.get());
            assertEquals(2,store.list(project,"verification_slice").size());
            assertEquals(2,store.list(project,"verification_review").size());
            assertEquals(2,store.list(project,"verification_evidence").size());
            assertEquals("SUPPORTED",snap.at("/decisions/1/verdict").asText());
            assertEquals(1,snap.at("/decisions/1/laterWorkCount").asInt());
            assertEquals(0,snap.path("externalCalls").asInt(-1));
            assertTrue(snap.path("timeline").findValuesAsText("status").contains("FAILED"));
        } finally {tasks.close();}
    }

    @Test void thirdBatchReadTimeoutPreservesBothIndependentSourcesThenRetriesOnlyMissingVersions() throws Exception {
        checkThirdBatch(false,false);
    }

    @Test void changedVersionInsideThirdBatchRequiresNewConfirmation() throws Exception {
        checkThirdBatch(true,false);
    }

    @Test void failedAndCancelledRetriesKeepPriorDraftProofButForbidNewAdoption() throws Exception {
        checkThirdBatch(false,true);
    }

    @Test void failedBeforeFinalReviewStillListsTheUnloadedBatchInFrozenOrder() {
        var store=mock(ResearchStore.class);
        var engine=new VerificationEngine(store,new FrozenSources(store,new ObjectMapper()));
        var ids=List.of("a","b");
        var pins=ids.stream().map(id->Map.of("versionId",id)).toList();
        String initial=VerificationEngine.key("scope","INITIAL",VerificationEngine.RULES);
        org.mockito.Mockito.when(store.find("project","verification_review",initial)).thenReturn(
                Map.of("decisions",List.of(),"missingVersionIds",ids));
        var view=new LinkedHashMap<String,Object>();
        view.put("batches",List.of());
        engine.populate("project",Map.of("scopeId","scope","rules",VerificationEngine.RULES,"versions",pins),
                Map.of("status","FAILED"),view,true);
        assertEquals(ids,view.get("missingVersionIds"));
        assertEquals(List.of(Map.of("batch",1,"versionIds",ids)),view.get("batches"));
        assertFalse(view.containsKey("artifactRev"));
    }

    private void checkThirdBatch(boolean changed,boolean interruptedRetries) throws Exception {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
        var mapper=new ObjectMapper();
        var versions=new ArrayList<String>();
        var saved=new AtomicInteger();
        var faults=new AtomicInteger();
        var snapshotTimeout=new java.util.concurrent.atomic.AtomicBoolean();
        var staleProof=new java.util.concurrent.atomic.AtomicBoolean();
        var store=new ResearchStore(jdbc,mapper,dir.toString()){
            @Override public Map<String,Object> put(String p,String kind,String id,Map<String,Object> data) {
                var result=super.put(p,kind,id,data);
                if("verification_slice".equals(kind))saved.incrementAndGet();
                return result;
            }
            @Override public Map<String,Object> get(String p,String kind,String id) {
                var result=super.get(p,kind,id);
                // Inject during the actual batch read, not while submitting or validating the plan.
                if("paper".equals(kind) && saved.get()>=60 && id.equals(versions.get(74)) && faults.compareAndSet(0,1)){
                    if(changed)result.put("parseRevision",2);
                    else throw new org.springframework.dao.QueryTimeoutException("Injected transient read timeout");
                }
                if("paper".equals(kind) && snapshotTimeout.get() && id.equals(versions.get(74)))
                    throw new org.springframework.dao.QueryTimeoutException("private-store-diagnostic");
                if("paper".equals(kind) && staleProof.get() && id.equals(versions.get(30)))
                    result.put("parseRevision",2);
                return result;
            }
        };
        store.initialize();
        String project=store.createProject(1,"batch recovery").get("id").toString();
        var tasks=new ResearchTasks(store,mock(ResearchAuth.class));
        var api=new VerificationScopes(store,tasks,new FrozenSources(store,mapper));
        api.register();
        try(var zip=new java.util.zip.ZipInputStream(Objects.requireNonNull(
                getClass().getResourceAsStream("/verification/batch100.zip")))){
            var files=new TreeMap<String,String>();
            for(var e=zip.getNextEntry();e!=null;e=zip.getNextEntry())
                files.put(e.getName(),new String(zip.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
            var pins=new ArrayList<Map<String,Object>>();
            for(int i=1;i<=100;i++){
                String name="B%03d.txt".formatted(i);
                String raw=files.get(name);
                var parts=raw.split("\\n\\n",2);
                var p=store.put(project,"paper",null,Map.of("title",name,"parseRevision",1,"indexVersion","i"+i,
                        "sha256",String.format("%064x",i),"status","READY",
                        "blocks",List.of(Map.of("id","header","text",parts[0]),Map.of("id","b","text",parts[1]))));
                versions.add(p.get("id").toString());
                pins.add(Map.of("versionId",p.get("id"),"workId",p.get("id"),"workRev",1,
                        "indexRev",p.get("indexVersion"),"parseRev",1,"sha256",p.get("sha256")));
            }
            var refs=new ArrayList<Map<String,Object>>();
            for(boolean image:List.of(true,false)){
                String text=image?"Block-L 是否已在 TileSet-31 上完成图像分割实验":"Pulse-R 是否已在 SoundSet-100 上完成声音分类实验";
                int start=files.get("B001.txt").split("\\n\\n",2)[1].indexOf(text);
                var c=api.submit(1,project,"claims","claim-"+image,Map.of("text",text,"claimType","EXISTS","quantifier","ANY",
                        "conditions",Map.of("object",image?"图像分割":"声音分类","method",image?"Block-L":"Pulse-R",
                                "dataset",image?"TileSet-31":"SoundSet-100","workType","实验"),
                        "origins",List.of(Map.of("versionId",versions.getFirst(),"parseRev",1,"blockId","b","start",start,"end",start+text.length()))));
                refs.add(Map.of("claimId",c.get("claimId"),"claimRev",1));
            }
            var plan=api.submit(1,project,"plans","p",Map.of("goal","VERIFY","versions",pins,"claims",refs,
                    "grants",Map.of("externalSearch",false,"embedding",List.of(),"generation",List.of(),"ocr",List.of())));
            String id=api.submit(1,project,"runs","r",Map.of("planId",plan.get("planId"),"planRev",1,"confirmed",true)).get("runId").toString();
            tasks.dispatch();
            awaitBatch(store,project,id,changed?"WAITING_INPUT":"PARTIAL");
            assertEquals(1,faults.get());
            var snap=mapper.valueToTree(api.snapshot(project,id));
            if(changed){
                assertTrue(snap.path("decisions").isEmpty());
                assertFalse(snap.has("artifactRev"));
                return;
            }
            assertEquals(70,saved.get());
            assertEquals(4,snap.path("batches").size());
            assertEquals(mapper.valueToTree(versions.subList(60,90)),snap.path("missingVersionIds"));
            assertHistoryOnlyDuringTimeout(api,project,id,snapshotTimeout);
            for(int i=0;i<2;i++){
                var decision=snap.path("decisions").get(i+2);
                assertEquals("FINAL",decision.path("stage").asText());
                assertEquals("SUPPORTED",decision.path("verdict").asText());
                assertEquals("PARTIAL",decision.path("coverage").asText());
                assertEquals(70,decision.path("checkedCount").asInt());
                assertEquals(100,decision.path("totalCount").asInt());
                assertEquals(versions,decision.path("checks").findValuesAsText("versionId"));
                for(int n=60;n<90;n++){
                    var missing=decision.path("checks").get(n);
                    assertFalse(missing.path("checked").asBoolean(true));
                    assertEquals("BATCH_FAILED",missing.path("reason").asText());
                    assertTrue(missing.path("evidenceIds").isEmpty());
                }
                int index=i==0?30:99;
                var source=decision.path("checks").get(index);
                assertEquals("DIRECT_SUPPORT",source.path("reason").asText());
                var proof=mapper.valueToTree(api.evidence(project,source.path("evidenceIds").get(0).asText()));
                assertEquals(versions.get(index),proof.at("/anchor/versionId").asText());
            }
            var history=store.list(project,"verification_review");
            assertEquals(2,history.size());
            var drafts=new VerificationDrafts(store,api,new FrozenSources(store,mapper));
            String scope=snap.path("scopeId").asText();
            String draft=drafts.create(1,project,"draft",Map.of("scopeId",scope,"title","批次恢复")).get("draftId").toString();
            var decision=snap.path("decisions").get(2);
            var selection=new LinkedHashMap<String,Object>();
            for(String field:List.of("claimId","claimRev","decisionRev","sentenceId","sentenceRev"))
                selection.put(field,mapper.convertValue(decision.get(field),Object.class));
            var inserted=drafts.insert(1,project,draft,"before-retry",Map.of("draftRev",1,"runId",id,"scopeId",scope,
                    "artifactRev",snap.path("artifactRev").asInt(),"selected",List.of(selection)));
            assertEquals("VERIFIED",mapper.valueToTree(inserted).at("/lines/0/status").asText());
            if(interruptedRetries){
                var other=new LinkedHashMap<String,Object>();
                for(String field:selection.keySet())
                    other.put(field,mapper.convertValue(snap.path("decisions").get(3).get(field),Object.class));
                for(String state:List.of("FAILED","CANCELLED")){
                    queueRetry(tasks,project,id);
                    if("FAILED".equals(state)){
                        // Fail mandatory scope revalidation before any new slice is committed.
                        snapshotTimeout.set(true);
                        try {
                            tasks.dispatch();
                            awaitBatch(store,project,id,state);
                        } finally { snapshotTimeout.set(false); }
                    } else {
                        tasks.cancel(project,id);
                        awaitBatch(store,project,id,state);
                    }
                    assertEquals("PARTIAL",ResearchOperations.map(store.get(project,"task",id),"result").get("status"));
                    var current=drafts.read(1,project,draft,null,true);
                    assertEquals(inserted.get("lines"),current.get("lines"),state);
                    var reject=assertThrows(VerificationProblem.class,()->drafts.insert(1,project,draft,"reject-"+state,
                            Map.of("draftRev",current.get("draftRev"),"runId",id,"scopeId",scope,
                                    "artifactRev",snap.path("artifactRev").asInt(),"selected",List.of(other))));
                    assertEquals("NOT_ADOPTABLE",reject.code());
                    staleProof.set(true);
                    try {
                        var lost=mapper.valueToTree(drafts.read(1,project,draft,null,true));
                        assertEquals("INVALIDATED",lost.at("/lines/0/status").asText());
                    } finally { staleProof.set(false); }
                    var retained=VerificationProblem.rows(current,"lines").getFirst();
                    var line=Map.of("lineId",retained.get("lineId"),"lineRev",retained.get("lineRev"),"text",retained.get("text"));
                    inserted=drafts.save(1,project,draft,Map.of("draftRev",current.get("draftRev"),
                            "lines",List.of(line,Map.of("text","工作笔记 "+state))));
                    assertEquals(retained,VerificationProblem.rows(inserted,"lines").getFirst());
                }
            }
            queueRetry(tasks,project,id);
            tasks.dispatch();
            awaitBatch(store,project,id,"SUCCEEDED");
            var after=mapper.valueToTree(api.snapshot(project,id));
            assertHistoryOnlyDuringTimeout(api,project,id,snapshotTimeout);
            // Cancelling while still queued does not consume an execution attempt.
            assertEquals(interruptedRetries?3:2,after.path("attempt").asInt());
            assertEquals(70,after.path("reusedVersions").asInt());
            assertEquals(100,saved.get());
            assertTrue(after.path("missingVersionIds").isEmpty());
            assertTrue(after.path("artifactRev").asInt()>snap.path("artifactRev").asInt());
            assertTrue(store.list(project,"verification_review").containsAll(history));
            assertEquals(inserted.get("lines"),drafts.read(1,project,draft,null,true).get("lines"));
            for(int i=2;i<=3;i++) {
                assertEquals(100,after.path("decisions").get(i).path("checkedCount").asInt());
                assertEquals("FULL",after.path("decisions").get(i).path("coverage").asText());
                assertEquals(snap.path("decisions").get(i).path("evidenceIds"),after.path("decisions").get(i).path("evidenceIds"));
            }
        } finally {tasks.close();}
    }

    private static void queueRetry(ResearchTasks tasks,String project,String id) throws Exception {
        for(int i=0;;i++) {
            try { tasks.retry(project,id); return; }
            catch(IllegalArgumentException busy){ if(i>=100 || !busy.getMessage().contains("正在停止"))throw busy; Thread.sleep(20); }
        }
    }

    private static void assertHistoryOnlyDuringTimeout(VerificationScopes api,String project,String id,
                                                       java.util.concurrent.atomic.AtomicBoolean timeout) {
        var mapper=new ObjectMapper();
        var before=mapper.valueToTree(api.snapshot(project,id));
        assertTrue(before.path("scopeValid").asBoolean());
        assertTrue(before.at("/decisions/2/adoptable").asBoolean());
        timeout.set(true);
        try {
            var historical=mapper.valueToTree(api.snapshot(project,id));
            assertEquals(before.path("status"),historical.path("status"));
            assertEquals(before.path("artifactRev"),historical.path("artifactRev"));
            assertEquals(before.path("missingVersionIds"),historical.path("missingVersionIds"));
            assertEquals(before.at("/decisions/2/evidenceIds"),historical.at("/decisions/2/evidenceIds"));
            assertTrue(historical.path("readOnly").asBoolean());
            assertFalse(historical.path("scopeValid").asBoolean(true));
            assertEquals("REVALIDATION_UNAVAILABLE",historical.path("scopeValidationReason").asText());
            assertFalse(historical.path("scopeValidationMessage").asText().isBlank());
            assertFalse(historical.toString().contains("private-store-diagnostic"));
            for(var decision:historical.path("decisions"))assertFalse(decision.path("adoptable").asBoolean(true));
        } finally {
            timeout.set(false);
        }
        assertEquals(before,mapper.valueToTree(api.snapshot(project,id)));
    }

    private static void awaitBatch(ResearchStore store,String project,String id,String expected)throws Exception {
        long deadline=System.nanoTime()+java.time.Duration.ofMinutes(4).toNanos();
        while(System.nanoTime()<deadline) {
            var task=store.get(project,"task",id);
            if(!Set.of("QUEUED","RUNNING").contains(task.get("status"))){
                assertEquals(expected,task.get("status"),()->String.valueOf(task.get("error")));
                return;
            }
            Thread.sleep(100);
        }
        fail("Batch job timed out");
    }

    private static void waitFor(ResearchStore store,String project,String id,String target)throws Exception {
        for(int i=0;i<150;i++){
            var job=store.get(project,"task",id);
            if(target.equals(job.get("status")))return;
            Thread.sleep(40);
        }
        fail(store.get(project,"task",id).toString());
    }
}
