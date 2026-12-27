package com.cupk.research.core;

import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.cupk.research.documents.GrobidAdapter;
import com.cupk.research.documents.ResearchDocuments;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import static com.cupk.research.core.ResearchOperations.map;
import static com.cupk.research.core.VerificationProblem.rows;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class SupplementSearchTest {
    @TempDir Path directory;
    private ResearchStore store;
    private ResearchTasks tasks;
    private ResearchDocuments documents;
    private String project;
    private final AtomicLong clock = new AtomicLong(1_800_000_000_000L);
    private final List<Long> waits = new ArrayList<>();
    private final List<String> requests = new ArrayList<>();
    private final List<String> downloads = new ArrayList<>();

    @BeforeEach void setup() {
        var db = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
        var json = new ObjectMapper();
        store = new ResearchStore(db,json,directory.toString());
        store.initialize();
        project = store.createProject(1,"P03").get("id").toString();
        tasks = new ResearchTasks(store,mock(ResearchAuth.class));
        documents = new ResearchDocuments(store,mock(ResearchModel.class),new RuntimeModelProperties(),json,new GrobidAdapter(""));
    }

    @AfterEach void close() { tasks.close(); }

    private ResearchTasks.TaskContext context() {
        var task = store.put(project,"task",null,Map.of("type","agent_plan","ownerId",1,"status","RUNNING","attempt",1));
        return tasks.new TaskContext(project,1,task.get("id").toString(),1,false);
    }

    private Map<String,Object> plan(int selected,boolean enabled) {
        return Map.of("versions",java.util.stream.IntStream.range(0,selected)
                        .mapToObj(i->Map.of("versionId","original"+i)).toList(),
                "supplementClaims",List.of("c","c","c","unrelated"),
                "grants",Map.of("externalSearch",enabled,"queries",List.of("Q1","Q1","Q2","Q3"),
                        "sources",List.of("arxiv","unconfirmed","openalex","arxiv")));
    }

    private Map<String,Object> item(String name) {
        return Map.of("id",name,"title","Document "+name,"pdfUrl","https://example.org/"+name,"filename",name+".txt");
    }

    private byte[] content(String name) {
        return ("Article "+name+"\n\nTest report "+name+" evaluated a held-out dataset under controlled conditions.").getBytes(UTF_8);
    }

    private class Service implements SupplementSearch.Transport {
        public List<Map<String,Object>> search(String source,String query,Duration timeout) throws Exception {
            assertTrue(timeout.isPositive() && timeout.compareTo(Duration.ofSeconds(15))<=0);
            requests.add(source+" "+query);
            return List.of(item("one"),item("two"),item("three"));
        }
        public byte[] download(String source,Map<String,Object> candidate,Duration timeout) throws Exception {
            String id=candidate.get("id").toString();
            downloads.add(id);
            return content(id);
        }
    }

    private SupplementSearch worker(Service service) {
        return new SupplementSearch(store,documents,service,clock::get,ms->{waits.add(ms);clock.addAndGet(ms);});
    }

    @Test void onlyOpenDirectFilesAreEligibleAndServiceDelayIsRespected() throws Exception {
        var service=new SupplementTransport(new ResearchDiscovery(),new ObjectMapper());
        String payload="""
            {"results":[
             {"id":"W1","title":"closed","best_oa_location":{"is_oa":false,"pdf_url":"https://arxiv.org/pdf/1706.03762"}},
             {"id":"W2","title":"unsafe","best_oa_location":{"is_oa":true,"pdf_url":"https://127.0.0.1/x.pdf"}},
             {"id":"W3","title":"allowed","best_oa_location":{"is_oa":true,"pdf_url":"https://arxiv.org/pdf/1706.03762v7"}},
             {"id":"W4","title":"contradiction","open_access":{"is_oa":false},"best_oa_location":{"is_oa":true,"pdf_url":"https://arxiv.org/pdf/1706.03762v7"}},
             {"id":"W5","title":"query","best_oa_location":{"is_oa":true,"pdf_url":"https://arxiv.org/pdf/1706.03762v7?ref=unexpected"}}
            ]}
            """;
        var items=service.openAlex(payload.getBytes(UTF_8));
        assertEquals(5,items.size());
        assertEquals("",items.get(0).get("pdfUrl"));
        assertEquals("",items.get(1).get("pdfUrl"));
        assertEquals("https://arxiv.org/pdf/1706.03762v7",items.get(2).get("pdfUrl"));
        assertEquals("",items.get(3).get("pdfUrl"));
        assertEquals("",items.get(4).get("pdfUrl"));
        assertThrows(IllegalArgumentException.class,()->service.download("openalex",
                Map.of("pdfUrl","https://127.0.0.1/denied.pdf"),Duration.ofSeconds(1)));
        assertThrows(IllegalArgumentException.class,()->service.openAlex("{bad".getBytes(UTF_8)));
        assertEquals(5000L,SupplementTransport.retryAfter("5"));
        assertTrue(SupplementTransport.retryAfter("9999999999999999999999")>=90_000);
    }

    @Test void noGapNoGrantOrFullScopeMakesNoRequests() {
        var engine=worker(new Service());
        for(var result:List.of(engine.collect(context(),plan(1,false),List.of("c")),
                engine.collect(context(),plan(1,true),List.of()),
                engine.collect(context(),plan(100,true),List.of("c")))) {
            assertEquals(0,map(result,"budget").get("requests"));
            assertTrue(rows(result,"added").isEmpty());
        }
        assertTrue(requests.isEmpty());
        assertTrue(downloads.isEmpty());
    }

    @Test void fourLogicalQueriesFiveSearchCallsFiveCandidatesThreeNewVersions() {
        var ctx=context();
        var engine=worker(new Service(){
            @Override public List<Map<String,Object>> search(String source,String query,Duration timeout) throws Exception {
                super.search(source,query,timeout);
                var saved=ctx.current();
                assertEquals(1,map(saved,"budget").get("rounds"));
                assertEquals(true,saved.get("externalPending"));
                if(requests.size()==1) throw new SupplementSearch.Failure(429,2500);
                return List.of(item("a"),item("a"),Map.of("id","meta","title","Citation only"),
                        Map.of("id","closed","pdfUrl","https://example.org/paywall","openAccess",false),
                        item("b"),item("c"),item("d"),item("e"),item("f"));
            }
            @Override public byte[] download(String source,Map<String,Object> candidate,Duration timeout) throws Exception {
                var result=super.download(source,candidate,timeout);
                if(downloads.size()==1) throw new SupplementSearch.Failure(503,0);
                if(downloads.size()<=3) throw new SupplementSearch.Failure(403,0);
                return result;
            }
        });
        var result=engine.collect(ctx,plan(1,true),List.of("c"));
        assertEquals(List.of("arxiv Q1","arxiv Q1","openalex Q1","arxiv Q2","openalex Q2"),requests);
        assertEquals(List.of("a","a","b","c","d","e"),downloads);
        assertEquals(List.of(2500L,1000L),waits);
        var b=map(result,"budget");
        assertEquals(4,b.get("logicalQueries"));
        assertEquals(5,b.get("sourceRequests"));
        assertEquals(6,b.get("downloadRequests"));
        assertEquals(11,b.get("requests"));
        assertEquals(5,b.get("candidates"));
        assertEquals(3,b.get("additions"));
        assertEquals(3,b.get("adopted"));
        assertEquals(3,rows(result,"added").size());
        for(var pin:rows(result,"added")) {
            var paper=store.get(project,"paper",pin.get("versionId").toString());
            assertEquals("READY",paper.get("status"));
            assertEquals(paper.get("indexVersion"),pin.get("indexRev"));
            assertFalse(rows(paper,"blocks").isEmpty());
        }
        assertNotEquals(true,ctx.current().get("externalPending"));
    }

    @Test void replayAndConcurrentResumeRespectLastSlot() throws Exception {
        var ctx=context();
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var service=new Service(){
            @Override public List<Map<String,Object>> search(String source,String query,Duration timeout) throws Exception {
                entered.countDown();
                assertTrue(release.await(5,TimeUnit.SECONDS));
                return super.search(source,query,timeout);
            }
        };
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            var first=executor.submit(()->worker(service).collect(ctx,plan(99,true),List.of("c")));
            try {
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                var concurrent=worker(service).collect(ctx,plan(99,true),List.of("c"));
                assertTrue((boolean)concurrent.get("partial"));
                assertTrue(downloads.isEmpty());
            } finally { release.countDown(); }
            var result=first.get(20,TimeUnit.SECONDS);
            assertEquals(1,rows(result,"added").size());
            assertEquals(0,map(map(result,"budget"),"remaining").get("additions"));
            for(int i=0;i<2;i++) assertEquals(result,worker(service).collect(ctx,plan(99,true),List.of("c")));
            assertEquals(4,requests.size());
            assertEquals(1,downloads.size());
        }
    }

    @Test void ninetyNineParsedFilesAndTwoActualRetriesUseOneSlotAndOneRound() throws Exception {
        var versions=new ArrayList<Map<String,Object>>();
        for(int i=0;i<99;i++) {
            String name="original"+i;
            var uploaded=documents.upload(project,name+".txt",new ByteArrayInputStream(content(name)));
            var id=uploaded.get("id").toString();
            var paper=documents.parse(project,id);
            versions.add(Map.of("versionId",id,"workId",id,"workRev",1,"sha256",paper.get("sha256"),
                    "parseRev",paper.get("parseRevision"),"indexRev",paper.get("indexVersion")));
        }
        var frozen=new FrozenSources(store,new ObjectMapper());
        var plan=new LinkedHashMap<>(plan(99,true));
        plan.put("versions",frozen.freeze(project,versions,null).versions());
        var submitted=tasks.submit(project,1,"agent_plan",Map.of("planId","capacity"),(ctx,input)->{
            var result=worker(new Service()).collect(ctx,plan,List.of("c"));
            if(ctx.attempt()<3) throw new IllegalStateException("simulated downstream failure");
            return result;
        });
        String id=submitted.get("id").toString();
        for(int attempt=1;attempt<=3;attempt++) {
            if(attempt>1) {
                for(int i=0;;i++) {
                    try {tasks.retry(project,id);break;}
                    catch(IllegalArgumentException stopping) {if(i>100)throw stopping;Thread.sleep(10);}
                }
            }
            tasks.dispatch();
            String expected=attempt==3?"SUCCEEDED":"FAILED";
            Map<String,Object> saved=store.get(project,"task",id);
            for(int i=0;i<1000 && !expected.equals(saved.get("status"));i++) {
                Thread.sleep(10);
                saved=store.get(project,"task",id);
            }
            assertEquals(expected,saved.get("status"));
            assertEquals(attempt,saved.get("attempts"));
            assertEquals(1,map(saved,"budget").get("rounds"));
            assertEquals(1,map(saved,"budget").get("additions"));
            assertEquals(100,store.listPaperSummaries(project).size());
            assertEquals(1,downloads.size());
            assertEquals(4,requests.size());
            if(attempt==3) versions.addAll(rows(map(saved,"result"),"added"));
        }
        plan.put("versions",frozen.freeze(project,versions,null).versions());
        var full=worker(new Service()).collect(context(),plan,List.of("c"));
        assertEquals(0,map(full,"budget").get("requests"));
        assertEquals("CAPACITY",full.get("reason"));
        assertEquals(1,downloads.size());
    }

    @Test void archivedUnknownAndPostDownloadDuplicatesNeverJoinScope() {
        var paper=documents.upload(project,"old.txt",new ByteArrayInputStream(content("old")));
        paper.put("title","Document known");
        paper.put("archived",true);
        store.put(project,"paper",paper.get("id").toString(),paper);
        documents.upload(project,"unselected.txt",new ByteArrayInputStream(content("unselected")));
        var engine=worker(new Service(){
            @Override public List<Map<String,Object>> search(String source,String query,Duration timeout) {
                return List.of(item("known"),item("old"),item("unselected"),item("new"));
            }
        });
        var result=engine.collect(context(),plan(1,true),List.of("c"));
        assertEquals(List.of("old","unselected","new"),downloads);
        assertEquals(3,map(result,"budget").get("candidates"));
        assertEquals(1,rows(result,"added").size());
        assertFalse(result.toString().contains(paper.get("id").toString()));
    }

    @Test void lateResponseIsIgnoredAndLongRetryStopsEntireRound() {
        for(long delay:List.of(0L,95_000L)) {
            requests.clear();
            var engine=worker(new Service(){
                @Override public List<Map<String,Object>> search(String source,String query,Duration timeout) throws Exception {
                    var data=super.search(source,query,timeout);
                    if(delay>0)throw new SupplementSearch.Failure(429,delay);
                    clock.addAndGet(91_000);
                    return data;
                }
            });
            var ctx=context();
            var result=engine.collect(ctx,plan(1,true),List.of("c"));
            assertTrue((boolean)result.get("partial"));
            assertEquals(1,requests.size());
            assertEquals(result,engine.collect(ctx,plan(1,true),List.of("c")));
            assertTrue(downloads.isEmpty());
            assertTrue(waits.isEmpty());
        }
    }

    @Test void onlyConfirmedGapGetsItsExactTermAndProviderAndMetadataDoesNotUseSlots() {
        var one=new LinkedHashMap<>(plan(1,true));
        one.put("grants",Map.of("externalSearch",true,"queries",List.of("supported","Audio Local-A"),
                "sources",List.of("openalex")));
        one.put("supplementClaims",List.of("image","audio"));
        var service=new Service(){
            @Override public List<Map<String,Object>> search(String source,String query,Duration timeout) throws Exception {
                super.search(source,query,timeout);
                return List.of(Map.of("id","citation","title","Citation only"));
            }
        };
        var engine=worker(service);
        var result=engine.collect(context(),one,List.of("audio"));
        assertEquals(List.of("openalex Audio Local-A"),requests);
        assertEquals(0,map(result,"budget").get("candidates"));
        assertTrue(downloads.isEmpty());
        assertFalse(result.toString().contains("Audio Local-A"));
        one.remove("supplementClaims");
        assertEquals(0,map(engine.collect(context(),one,List.of("audio")),"budget").get("requests"));
    }

    @Test void twoQueriesForOneGapMergeByRankSourcePriorityThenStableIdentifier() {
        var service=new Service(){
            @Override public List<Map<String,Object>> search(String source,String query,Duration timeout) {
                if(source.equals("arxiv")) return query.equals("Q1")?List.of(item("z"),item("b")):List.of(item("a"));
                return List.of(item(query.equals("Q1")?"c":"y"));
            }
        };
        var result=worker(service).collect(context(),plan(1,true),List.of("c"));
        assertEquals(List.of("a","z","c"),downloads);
        assertEquals(3,rows(result,"added").size());
    }

    @Test void expiredLocalParseCannotWriteOrOpenASecondRound() {
        var ctx=context();
        var guarded=org.mockito.Mockito.spy(documents);
        org.mockito.Mockito.doAnswer(invocation->{
            assertEquals(true,map(ctx.current(),"budget").get("closed"));
            assertEquals(1,downloads.size());
            clock.addAndGet(600_001);
            return invocation.callRealMethod();
        }).when(guarded).parseLocal(org.mockito.Mockito.eq(project),org.mockito.Mockito.anyString());
        var engine=new SupplementSearch(store,guarded,new Service(),clock::get,clock::addAndGet);
        var result=engine.collect(ctx,plan(99,true),List.of("c"));
        assertTrue((boolean)result.get("partial"));
        assertTrue(rows(result,"records").stream().anyMatch(row->"TIMEOUT".equals(row.get("status"))));
        assertEquals(1,map(result,"budget").get("additions"));
        assertEquals(0,map(result,"budget").get("adopted"));
        assertEquals("UPLOADED",store.listPaperSummaries(project).getFirst().get("status"));
        assertEquals(result,worker(new Service()).collect(ctx,plan(99,true),List.of("c")));
        assertEquals(1,downloads.size());
        assertTrue(rows(result,"added").isEmpty());
    }

    @Test void restartWithUnknownResultCannotSpendANewRound() {
        var ctx=context();
        var used=Map.of("rounds",1,"requests",1,"deadline","2026-01-01T00:00:00Z");
        ctx.updateSupplement(task->{
            task.put("externalPending",true);
            task.put("leaseUntil",java.time.Instant.EPOCH.toString());
            task.put("budget",used);
            task.put("supplement",Map.of("reason","IN_PROGRESS","budget",used,"added",List.of(),"records",List.of()));
        });
        var result=worker(new Service()).collect(ctx,plan(1,true),List.of("c"));
        assertEquals("UNCERTAIN",result.get("reason"));
        assertEquals(used,map(result,"budget"));
        assertTrue((boolean)result.get("partial"));
        tasks.dispatch();
        var stopped=store.get(project,"task",ctx.taskId());
        assertEquals("WAITING_INPUT",stopped.get("status"));
        assertEquals(used,map(stopped,"budget"));
        assertThrows(VerificationProblem.class,()->tasks.retry(project,ctx.taskId()));
        assertTrue(requests.isEmpty());
        assertTrue(downloads.isEmpty());
    }

    @Test void cancellationDuringSearchCannotCommitLateDataOrSendAnotherRequest() {
        var ctx=context();
        var service=new Service(){
            @Override public List<Map<String,Object>> search(String source,String query,Duration timeout) throws Exception {
                var data=super.search(source,query,timeout);
                tasks.cancel(project,ctx.taskId());
                return data;
            }
        };
        assertThrows(CancellationException.class,()->worker(service).collect(ctx,plan(2,true),List.of("c")));
        var cancelled=store.get(project,"task",ctx.taskId());
        assertEquals("CANCELLED",cancelled.get("status"));
        assertEquals(true,cancelled.get("externalPending"));
        assertEquals(1,map(cancelled,"budget").get("requests"));
        assertThrows(VerificationProblem.class,()->tasks.retry(project,ctx.taskId()));
        assertEquals(1,requests.size());
        assertTrue(downloads.isEmpty());
        assertTrue(store.listPaperSummaries(project).isEmpty());
    }
}
