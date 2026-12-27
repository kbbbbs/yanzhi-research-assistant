package com.cupk.research.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class AgentTaskLifecycleTest {
    @TempDir Path directory;
    private ResearchStore store;
    private ResearchTasks tasks;
    private String project;

    @BeforeEach void setup() {
        var db = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
        store = new ResearchStore(db,new ObjectMapper(),directory.toString());
        store.initialize();
        project = store.createProject(1,"P02").get("id").toString();
        tasks = new ResearchTasks(store,mock(ResearchAuth.class));
        tasks.register("agent_plan",(ctx,input)->Map.of("artifactId","ready"));
    }
    @AfterEach void close() { tasks.close(); }

    private String submit() {
        return tasks.submit(project,1,"agent_plan",Map.of("planId",UUID.randomUUID().toString())).get("id").toString();
    }
    private Map<String,Object> await(String id,String status) throws Exception {
        for (int tick=0;tick<500;tick++) {
            var saved=store.get(project,"task",id);
            if (status.equals(saved.get("status"))) return saved;
            Thread.sleep(10);
        }
        throw new AssertionError(store.get(project,"task",id));
    }

    @Test void cancellingBeforeDispatchAdvancesRequestIdsButNeverConsumesAnExecution() throws Exception {
        tasks.register(VerificationScopes.TASK,(ctx,input)->{
            ctx.step("s1","已核对范围","SUCCEEDED",20);
            return Map.of("requestAttempt",ctx.attempt());
        });
        var queued=tasks.submit(project,1,VerificationScopes.TASK,Map.of("planId","plan"));
        String id=queued.get("id").toString();
        for(int request=1;request<=2;request++) {
            assertEquals(request,tasks.attempt(queued));
            var cancelled=tasks.cancel(project,id);
            assertEquals(0,cancelled.get("attempts"));
            assertFalse(cancelled.containsKey("timeline"));
            assertEquals("END",VerificationProblem.rows(cancelled,"events").getLast().get("type"));
            assertEquals(request,VerificationProblem.rows(cancelled,"events").getLast().get("attempt"));
            queued=tasks.retry(project,id);
        }
        assertEquals(3,tasks.attempt(queued));
        assertEquals(0,queued.get("attempts"));
        tasks.dispatch();
        var done=await(id,"SUCCEEDED");
        assertEquals(1,done.get("attempts"));
        // Legacy verification displays the first confirmed request plus actual retries.
        assertEquals(2,tasks.verificationAttempt(done));
        var timeline=VerificationProblem.rows(done,"timeline");
        assertEquals(1,timeline.size());
        assertEquals(2,timeline.getFirst().get("attempt"));
        assertEquals(3,tasks.attempt(done));
        assertEquals(3,ResearchOperations.map(done,"result").get("requestAttempt"));
        assertEquals(3,VerificationProblem.rows(done,"events").getLast().get("attempt"));
    }

    @Test void cancelledAttemptRejectsLateWritesAndRetryKeepsMonotonicEvents() throws Exception {
        var started=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var stopped=new CountDownLatch(1);
        var executions=new AtomicInteger();
        tasks.register("agent_plan",(ctx,input)->{
            if (executions.incrementAndGet()==1) {
                ctx.step("prepare","已完成准备","SUCCEEDED",20);
                started.countDown();
                try {
                    if(!release.await(5,TimeUnit.SECONDS)) throw new IllegalStateException();
                    store.put(project,"artifact",null,Map.of("text","too late"));
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                finally { stopped.countDown(); }
            }
            return Map.of("artifactId","new");
        });
        String id=submit();
        tasks.dispatch();
        assertTrue(started.await(5,TimeUnit.SECONDS));
        var cancelled=tasks.cancel(project,id);
        release.countDown();
        assertTrue(stopped.await(5,TimeUnit.SECONDS));
        assertEquals(cancelled,tasks.cancel(project,id));
        assertTrue(store.list(project,"artifact").isEmpty());
        for(int i=0;;i++) {
            try { tasks.retry(project,id); break; }
            catch(IllegalArgumentException e) { if(i>=100) throw e; Thread.sleep(10); }
        }
        tasks.dispatch();
        var done=await(id,"SUCCEEDED");
        var events=VerificationProblem.rows(done,"events");
        assertEquals(events.size(),done.get("lastSeq"));
        for(int i=0;i<events.size();i++) {
            assertEquals(i+1,events.get(i).get("seq"));
            assertEquals(id,events.get(i).get("runId"));
            Instant.parse(events.get(i).get("time").toString());
        }
        assertEquals(2,events.getLast().get("attempt"));
        assertEquals("END",events.getLast().get("type"));
        assertEquals(2,events.stream().filter(e->"END".equals(e.get("type"))).count());
        assertTrue(events.stream().anyMatch(e->"prepare".equals(e.get("stepId"))));
    }

    @Test void waitingSnapshotCannotBeReplacedAndExpiresWithAnInputRequiredReason() {
        String id=submit();
        var waiting=tasks.update(project,id,Map.of("status","WAITING_INPUT","step","确认提纲"));
        assertNotNull(waiting.get("pendingId"));
        assertTrue(Instant.parse(waiting.get("deadline").toString()).isAfter(Instant.now().plusSeconds(86300)));
        assertThrows(VerificationProblem.class,()->tasks.resume(project,id,Map.of("topic","换题")));
        waiting.put("deadline",Instant.now().minusSeconds(2).toString());
        store.put(project,"task",id,waiting);
        tasks.dispatch();
        var expired=store.get(project,"task",id);
        assertEquals("FAILED",expired.get("status"));
        assertEquals("INPUT_REQUIRED",expired.get("errorCode"));
    }

    @Test void timeoutRetainsAUsableOutlineAndBlocksAnUnattendedReplay() {
        var id=submit();
        var outline=Map.of("kind","OUTLINE","rows",List.of(Map.of("excerpt","既有摘录")),"hits",1);
        var waiting=tasks.update(project,id,Map.of("status","WAITING_INPUT","step","确认提纲",
                "artifacts",Map.of("s3",outline)));
        var pending=waiting.get("pendingId").toString();
        waiting.put("deadline",Instant.now().minusSeconds(1).toString());
        store.put(project,"task",id,waiting);
        tasks.dispatch();
        var expired=store.get(project,"task",id);
        assertEquals("PARTIAL",expired.get("status"));
        assertEquals("INPUT_REQUIRED",expired.get("errorCode"));
        assertEquals(outline,expired.get("result"));
        assertThrows(VerificationProblem.class,()->tasks.continueRun(project,id,pending));
        assertThrows(VerificationProblem.class,()->tasks.retry(project,id));
    }

    @Test void restorationRespectsLiveLeaseAndNeverRepeatsUncertainExternalEffects() {
        String active=submit(),unsettled=submit();
        tasks.update(project,active,Map.of("status","RUNNING","attempts",1,"leaseUntil",Instant.now().plusSeconds(30).toString()));
        tasks.update(project,unsettled,Map.of("status","RUNNING","attempts",1,
                "leaseUntil",Instant.now().minusSeconds(1).toString(),"externalPending",true));
        tasks.dispatch();
        assertEquals("RUNNING",store.get(project,"task",active).get("status"));
        assertEquals("WAITING_INPUT",store.get(project,"task",unsettled).get("status"));
    }

    @Test void resumingTheSameOutlineKeepsAnAtomicReceiptAndNeverRechargesItsBudget() throws Exception {
        tasks.register("agent_plan",(ctx,input)-> {
            var artifact=Map.<String,Object>of("id","outline","hits",2,"inputIds",List.of("paperA","paperB"));
            if(ctx.attempt()==1) {
                ctx.step("outline","准备提纲","RUNNING",20);
                ctx.saveStep("outline","已生成提纲",50,artifact,Map.of("remaining",1));
                throw new ResearchInputRequired("请确认提纲");
            }
            ctx.saveStep("outline","不应覆盖",50,artifact,Map.of("remaining",0));
            return Map.of("artifactId","outline");
        });
        String id=submit();
        tasks.dispatch();
        var pending=await(id,"WAITING_INPUT");
        String token=pending.get("pendingId").toString();
        assertThrows(VerificationProblem.class,()->tasks.continueRun(project,id,"wrong"));
        var queued=tasks.continueRun(project,id,token);
        assertEquals(2,tasks.attempt(queued));
        assertEquals(token,queued.get("approvedPendingId"));
        assertEquals(pending.get("input"),queued.get("input"));
        assertThrows(VerificationProblem.class,()->tasks.continueRun(project,id,token));
        tasks.dispatch();
        var done=await(id,"SUCCEEDED");
        assertEquals(Map.of("remaining",1),done.get("budget"));
        assertEquals(pending.get("artifacts"),done.get("artifacts"));
        var receipts=VerificationProblem.rows(done,"timeline").stream()
                .filter(s->"SUCCEEDED".equals(s.get("status"))).toList();
        assertEquals(1,receipts.size());
        assertEquals(List.of("paperA","paperB"),receipts.getFirst().get("inputIds"));
        assertEquals(List.of("outline"),receipts.getFirst().get("outputIds"));
        assertTrue(receipts.getFirst().containsKey("elapsedMs"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                ()->store.put(project,"task",id,pending));
    }

    @Test void lostReadOnlyWorkerRequeuesButStaleInputRequiresAnotherPlan() throws Exception {
        tasks.register("agent_plan",(ctx,input)->{throw VerificationProblem.stale();});
        String id=submit();
        tasks.update(project,id,Map.of("status","RUNNING","leaseUntil",Instant.now().minusSeconds(30).toString()));
        tasks.dispatch();
        var failed=await(id,"FAILED");
        assertEquals(2,tasks.attempt(failed));
        assertEquals("PLAN_STALE",failed.get("errorCode"));
        assertThrows(VerificationProblem.class,()->tasks.retry(project,id));
    }

    @Test void internalFailureTextIsNotPublishedInManagedTaskHistory() throws Exception {
        tasks.register("agent_plan",(ctx,input)->{throw new IllegalStateException("private-test-diagnostic");});
        String id=submit();
        tasks.dispatch();
        var failed=await(id,"FAILED");
        assertFalse(failed.toString().contains("private-test-diagnostic"));
    }
}
