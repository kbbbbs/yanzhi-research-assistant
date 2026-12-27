package com.cupk.research.core;

import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.cupk.research.ProjectController;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.cupk.research.documents.GrobidAdapter;
import com.cupk.research.documents.ResearchDocuments;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class ProjectSampleTest {
    @TempDir Path storage;
    ResearchStore store;
    ProjectSample samples;
    TransactionTemplate tx;
    ResearchAuth auth;
    String bootstrap;

    @BeforeEach void init() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;MODE=MySQL;LOCK_TIMEOUT=10000");
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var db = new JdbcTemplate(source);
        bootstrap = UUID.randomUUID().toString();
        auth = new ResearchAuth(db,UUID.randomUUID().toString(),bootstrap);
        auth.initialize();
        var json = new ObjectMapper();
        store = new ResearchStore(db,json,storage.toString());
        store.initialize();
        var props = new RuntimeModelProperties();
        var docs = new ResearchDocuments(store,new ResearchModel(props,json),props,json,new GrobidAdapter(""));
        samples = new ProjectSample(store,docs);
    }

    @Test void visitsStayInOrderWhenTheSystemClockRepeatsAnInstant() {
        var fixed=Instant.parse("2026-01-05T12:13:14Z");
        try(var clock=org.mockito.Mockito.mockStatic(Instant.class,org.mockito.Mockito.CALLS_REAL_METHODS)){
            clock.when(Instant::now).thenReturn(fixed);
            String a=store.createProject(1,"A").get("id").toString();
            String b=store.createProject(1,"B").get("id").toString();
            tx.execute(s->store.visitProject(a,1));
            assertEquals(a,store.projects(1).getFirst().get("id"));
            tx.execute(s->store.visitProject(b,1));
            assertEquals(b,store.projects(1).getFirst().get("id"));
            tx.execute(s->store.visitProject(a,1));
            assertEquals(a,store.projects(1).getFirst().get("id"));
        }
    }

    @Test void onlyExplicitVisitsReorderTheOwnersList() {
        var first = store.createProject(1, "先建").get("id").toString();
        var next = store.createProject(1, "后建").get("id").toString();
        var visit = tx.execute(status -> store.visitProject(first,1));
        assertNotNull(visit);
        assertDoesNotThrow(() -> Instant.parse(visit.get("lastVisitedAt").toString()));
        assertEquals(0, visit.get("paperCount"));
        store.requireProject(next,1);
        store.put(next,"task",null,Map.of("status","SUCCEEDED"));
        assertEquals(List.of(first,next),store.projects(1).stream().map(p -> p.get("id")).toList());
        assertEquals(404,assertThrows(ResponseStatusException.class,() ->
                tx.execute(s -> store.visitProject(next,2))).getStatusCode().value());
        assertEquals(first,store.projects(1).getFirst().get("id"));
        assertTrue(store.projects(2).isEmpty());
    }

    @Test void eachOwnerGetsAnIsolatedSampleWithRealAnchorsAndNoInventedTask() {
        var personal = store.createProject(1, "Transformer 评审样例");
        var sample = open(1);
        assertNotEquals(personal.get("id"),sample.get("id"));
        assertTrue(store.list(personal.get("id").toString(),"paper").isEmpty());
        assertEquals(false, store.projects(1).getLast().get("sample"));
        assertEquals(true, sample.get("sample"));
        assertEquals(2, sample.get("paperCount"));
        String project = sample.get("id").toString();
        List<?> ids = (List<?>)sample.get("samplePaperIds");
        assertEquals(2,ids.size());
        assertTrue(store.list(project,"task").isEmpty());
        var result = store.list(project,"artifact").getFirst();
        assertEquals(List.of(result.get("id")),sample.get("sampleArtifactIds"));
        assertEquals(true, result.get("readOnly"));
        assertEquals("REVIEW", result.get("type"));
        assertNotEquals("VERIFIED", result.get("sourceStatus"));
        var evidence = VerificationProblem.rows(result,"evidence");
        assertEquals(2,evidence.size());
        for (var source : evidence) {
            String paperId = source.get("paperId").toString();
            assertTrue(ids.contains(paperId));
            var paper = store.get(project,"paper",paperId);
            assertEquals("READY",paper.get("status"));
            assertEquals(paper.get("parseRevision"),source.get("parseRevision"));
            assertEquals(1,source.get("page"));
            var block = VerificationProblem.rows(paper,"blocks").stream()
                    .filter(b -> b.get("id").equals(source.get("blockId"))).findFirst().orElseThrow();
            assertEquals(source.get("quote"),block.get("text"));
            assertTrue(java.nio.file.Files.isRegularFile(store.file(project,paper.get("fileRef").toString())));
        }
        var added = store.put(project,"task",null,Map.of("status","QUEUED"));
        var same = open(1);
        assertEquals(sample.get("id"),same.get("id"));
        assertEquals(added,store.list(project,"task").getFirst());
        assertEquals(1,store.list(project,"artifact").size());
        var other = open(2);
        assertNotEquals(sample.get("id"),other.get("id"));
        assertTrue(Collections.disjoint(ids,(List<?>)other.get("samplePaperIds")));
        assertThrows(ResponseStatusException.class,()->store.get(other.get("id").toString(),"paper",ids.getFirst().toString()));
    }

    @Test void simultaneousFirstOpensShareTheSameSeedAndUserCanReturnToTheProject() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        Callable<Object> load = () -> {
            assertTrue(gate.await(3,TimeUnit.SECONDS));
            return open(2).get("id");
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a=pool.submit(load);
            var b=pool.submit(load);
            gate.countDown();
            assertEquals(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS));
        }
        assertEquals(1,store.projects(2).size());
        assertEquals(2,store.projects(2).getFirst().get("paperCount"));
    }

    @Test void httpVisitAndSampleUseTheSessionOwnerAndHideMissingOrForeignProjectIds() throws Exception {
        var http = MockMvcBuilders.standaloneSetup(new ProjectController(auth,store,samples)).build();
        String api = "/api/research/projects/";
        assertEquals(401,http.perform(post(api+"sample")).andReturn().getResponse().getStatus());
        assertTrue(store.projects(2).isEmpty());
        var owner = "Bearer " + auth.login("teacher",bootstrap).get("token");
        var other = "Bearer " + auth.login("admin",bootstrap).get("token");
        var opened = http.perform(post(api+"sample").header("Authorization",owner)
                .param("ownerId","1")).andReturn().getResponse();
        assertEquals(200,opened.getStatus());
        var json = new ObjectMapper();
        var data = json.readTree(opened.getContentAsByteArray());
        assertEquals(2,data.path("ownerId").asInt());
        assertTrue(data.path("sample").asBoolean());
        String id = data.path("id").asText();
        assertEquals(200,http.perform(post(api+id+"/visit").header("Authorization",owner))
                .andReturn().getResponse().getStatus());
        for (String denied : List.of(id,UUID.randomUUID().toString())) {
            var res=http.perform(post(api+denied+"/visit").header("Authorization",other))
                    .andReturn().getResponse();
            assertEquals(404,res.getStatus());
            var error=json.readTree(res.getContentAsByteArray());
            assertEquals("NOT_FOUND",error.path("code").asText());
            assertFalse(error.toString().contains(denied));
        }
    }

    @Test void unexpectedSeedFailureDoesNotExposeStoragePaths() throws Exception {
        var broken = new ProjectSample(store,null) {
            @Override public Map<String,Object> open(int owner) { throw new IllegalStateException("private path"); }
        };
        var http = MockMvcBuilders.standaloneSetup(new ProjectController(auth,store,broken)).build();
        var owner = "Bearer " + auth.login("teacher",bootstrap).get("token");
        var response = http.perform(post("/api/research/projects/sample").header("Authorization",owner))
                .andReturn().getResponse();
        assertEquals(500,response.getStatus());
        assertFalse(response.getContentAsString().contains("private path"));
    }

    @Test void rollbackDoesNotLeavePartialSampleDataOrFiles() throws Exception {
        tx.executeWithoutResult(status -> {
            samples.open(2);
            status.setRollbackOnly();
        });
        assertTrue(store.projects(2).isEmpty());
        try(var files=java.nio.file.Files.walk(storage)) {
            assertTrue(files.noneMatch(java.nio.file.Files::isRegularFile));
        }
        assertEquals(2,open(2).get("paperCount"));
    }

    private Map<String,Object> open(int owner) {
        return tx.execute(status -> samples.open(owner));
    }
}
