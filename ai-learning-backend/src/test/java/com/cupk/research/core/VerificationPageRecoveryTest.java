package com.cupk.research.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** D09: the page exists at confirmation. Only the inspection read is temporarily unavailable. */
class VerificationPageRecoveryTest {
    @TempDir Path dir;
    private final ObjectMapper json=new ObjectMapper();

    private JsonNode terminal(ResearchTasks tasks,VerificationScopes api,ResearchStore store,
                              String project,String runId)throws Exception {
        long deadline=System.nanoTime()+Duration.ofSeconds(25).toNanos();
        while(System.nanoTime()<deadline){
            tasks.dispatch();
            var task=store.get(project,"task",runId);
            if(!Set.of("QUEUED","RUNNING").contains(task.get("status")))return json.valueToTree(api.snapshot(project,runId));
            Thread.sleep(35);
        }
        throw new AssertionError("No terminal result");
    }

    @Test void oneLockedSourcePageRecoversInPlaceAndOnlyItsClaimIsReassessed() throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=150","sa","");
        var jdbc=new JdbcTemplate(ds);
        var pins=new ArrayList<Map<String,Object>>();
        var reads=new ArrayList<String>();
        var timeouts=new AtomicInteger();
        // Use the production FOR UPDATE reader only in batch inspection. Hold the one-page record in
        // another transaction, leaving metadata validation and the other two sources unaffected.
        var store=new ResearchStore(jdbc,json,dir.toString()){
            private final StackWalker stack=StackWalker.getInstance();
            private boolean inspecting() {
                return stack.walk(frames->frames.anyMatch(f->f.getClassName().equals(VerificationEngine.class.getName())
                        && f.getMethodName().equals("inspectBatch")));
            }
            @Override public Map<String,Object> get(String project,String kind,String id){
                if("paper".equals(kind) && inspecting()){
                    reads.add(id);
                    try{return lockPaper(project,id);}
                    catch(TransientDataAccessException timeout){timeouts.incrementAndGet();throw timeout;}
                }
                return super.get(project,kind,id);
            }
        };
        store.initialize();
        String project=store.createProject(1,"D09").get("id").toString();
        var sources=new FrozenSources(store,json);
        var tasks=new ResearchTasks(store,mock(ResearchAuth.class));
        var api=new VerificationScopes(store,tasks,sources);
        api.register();
        try{
            String origin="";
            for(int i=0;i<3;i++){
                String raw;
                try(var file=getClass().getResourceAsStream("/verification/D06/D"+i+".txt")){
                    assertNotNull(file);
                    raw=new String(file.readAllBytes(),StandardCharsets.UTF_8).replace("\r\n","\n");
                }
                var blocks=new ArrayList<Map<String,Object>>();
                for(String part:raw.strip().split("\n\n"))
                    blocks.add(Map.of("page",1,"id","b"+blocks.size(),"text",part));
                if(i==0)origin=blocks.get(1).get("text").toString();
                String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
                var paper=store.put(project,"paper",null,Map.of("title","D"+i,"status","READY","sha256",hash,
                        "blocks",blocks,"pageCount",1,"pages",List.of(Map.of("page",1,"status","READY")),
                        "parseRevision",1,"indexVersion","i"+i));
                pins.add(sources.inspect(project,paper.get("id").toString()).pin());
            }
            var refs=new ArrayList<Map<String,Object>>();
            for(int i=1;i<=2;i++){
                String modality=i==1?"图像":"音频";
                String quote=modality+"任务是否有局部注意力实验";
                int start=origin.indexOf(quote);
                assertTrue(start>=0);
                var claim=api.submit(1,project,"claims","claim-"+i,Map.of("text",quote,"claimType","EXISTS","quantifier","NAMED",
                        "conditions",Map.of("object",modality+"建模","method","局部注意力","workType","实验",
                                "versionIds",List.of(pins.get(i).get("versionId"))),
                        "origins",List.of(Map.of("versionId",pins.getFirst().get("versionId"),"parseRev",1,
                                "blockId","b1","start",start,"end",start+quote.length()))));
                refs.add(Map.of("claimId",claim.get("claimId"),"claimRev",1));
            }
            var plan=api.submit(1,project,"plans","plan",Map.of("goal","VERIFY","versions",pins,"claims",refs,
                    "grants",Map.of("externalSearch",false,"embedding",List.of(),"generation",List.of(),"ocr",List.of())));
            String id=api.submit(1,project,"runs","confirm",Map.of("planId",plan.get("planId"),"planRev",1,"confirmed",true))
                    .get("runId").toString();
            var frozen=store.get(project,"task",id).get("input");
            var fingerprint=sources.freeze(project,pins,null).fingerprints();
            String audio=pins.getLast().get("versionId").toString();
            JsonNode before;
            try(var lock=ds.getConnection()){
                lock.setAutoCommit(false);
                try(var statement=lock.prepareStatement("SELECT id FROM research_record WHERE project_id=? AND id=? AND kind='paper' FOR UPDATE")){
                    statement.setString(1,project);statement.setString(2,audio);
                    try(var cursor=statement.executeQuery()){assertTrue(cursor.next());}
                    before=terminal(tasks,api,store,project,id);
                }finally{lock.rollback();}
            }
            assertEquals(1,timeouts.get());
            assertEquals("PARTIAL",before.path("status").asText());
            assertEquals("SUPPORTED",before.at("/decisions/2/verdict").asText());
            assertTrue(before.at("/decisions/2/adoptable").asBoolean());
            assertEquals("PENDING",before.at("/decisions/3/verdict").asText());
            assertFalse(before.at("/decisions/3/adoptable").asBoolean(true));
            assertFalse(before.at("/decisions/3").has("sentenceId"));
            assertEquals("PAGE_TIMEOUT",before.at("/decisions/3/checks/2/reason").asText());
            assertTrue(before.at("/decisions/3/checks/2/evidenceIds").isEmpty());
            assertEquals(json.valueToTree(List.of(audio)),before.path("missingVersionIds"));
            var history=store.list(project,"verification_review");
            var oldEvidence=store.list(project,"verification_evidence");
            var firstReads=List.copyOf(reads);
            assertEquals(pins.stream().map(p->p.get("versionId")).toList(),firstReads);
            reads.clear();
            var receipt=api.act(1,project,id,"retry","retry",Map.of("attempt",1));
            assertEquals(id,receipt.get("runId"));
            var after=terminal(tasks,api,store,project,id);
            assertEquals("SUCCEEDED",after.path("status").asText());
            assertEquals(2,after.path("attempt").asInt());
            assertEquals(before.path("scopeId"),after.path("scopeId"));
            assertEquals(frozen,store.get(project,"task",id).get("input"));
            assertEquals(fingerprint,sources.freeze(project,pins,null).fingerprints());
            assertEquals(List.of(audio),reads);
            assertEquals(2,after.path("reusedVersions").asInt());
            assertEquals(1,after.path("retryChecks").asInt());
            assertEquals(json.valueToTree(List.of(refs.getFirst().get("claimId"))),after.path("retainedClaimIds"));
            assertEquals(json.valueToTree(List.of(refs.getLast().get("claimId"))),after.path("recheckedClaimIds"));
            assertEquals(before.at("/decisions/0"),after.at("/decisions/0"));
            assertEquals(before.at("/decisions/2"),after.at("/decisions/2"));
            assertTrue(after.at("/decisions/3/decisionRev").asInt()>before.at("/decisions/3/decisionRev").asInt());
            assertEquals("SUPPORTED",after.at("/decisions/3/verdict").asText());
            assertTrue(after.at("/decisions/3/adoptable").asBoolean());
            assertTrue(after.path("missingVersionIds").isEmpty());
            assertTrue(store.list(project,"verification_review").containsAll(history));
            assertTrue(store.list(project,"verification_evidence").containsAll(oldEvidence));
            assertEquals(0,before.path("externalCalls").asInt(-1));
            assertEquals(0,after.path("externalCalls").asInt(-1));
            var evidence=json.valueToTree(api.evidence(project,after.at("/decisions/3/checks/2/evidenceIds/0").asText()));
            assertEquals(audio,evidence.at("/anchor/versionId").asText());
            assertEquals(1,evidence.at("/anchor/page").asInt());
            assertTrue(evidence.path("quote").asText().contains("TestAudio"));
            var report=Map.of("before",before.path("decisions"),"after",after.path("decisions"),"input",frozen,
                    "runId",id,"scopeId",before.get("scopeId"),"firstReads",firstReads,"retryReads",reads,"timeouts",timeouts.get(),
                    "fingerprints",fingerprint,"restoredEvidence",evidence);
            var out=Path.of("target","acceptance","D09.json");
            Files.createDirectories(out.getParent());
            json.writerWithDefaultPrettyPrinter().writeValue(out.toFile(),report);
        }finally{tasks.close();}
    }
}
