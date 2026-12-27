package com.cupk.research.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ResearchTasksTest {
    @TempDir Path directory;
    @Test void failedAnswerEndsTheStreamWithoutClaimingSuccessAndRetryClearsTheFailure() throws Exception {
        var store = new ResearchStore(new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "")), new ObjectMapper(), directory.toString());
        store.initialize();
        var tasks = new ResearchTasks(store, mock(ResearchAuth.class));
        try {
            String project = store.createProject(1, "Questions").get("id").toString();
            String msg = "生成超时，请重试。";
            var job = tasks.submit(project, 1, "ask", Map.of("question","GPU"), (ctx, input) ->
                Map.of("status","FAILED", "answer",msg, "failedPaperIds",List.of("a")));
            String id=job.get("id").toString();
            tasks.dispatch();
            Map<String,Object> task;
            long until=System.nanoTime()+java.time.Duration.ofSeconds(10).toNanos();
            do {
                Thread.sleep(20);
                task=store.get(project,"task",id);
            } while (Set.of("RUNNING","QUEUED").contains(task.get("status")) && System.nanoTime()<until);
            assertEquals("FAILED", task.get("status"));
            assertEquals(msg, task.get("error"));
            assertEquals("FAILED", ((Map<?,?>)task.get("result")).get("status"));
            assertEquals("DONE", AnswerJournal.after(task,0).getLast().get("type"));
            var queued=tasks.retry(project,id);
            assertEquals("QUEUED",queued.get("status"));
            assertFalse(queued.containsKey("error"));
            assertFalse(queued.containsKey("result"));
        } finally { tasks.close(); }
    }

    @Test void reviewableTranslationDoesNotMisreportParseFailureOrAllowANoopRetry() throws Exception {
        var store = new ResearchStore(new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "")), new ObjectMapper(), directory.toString());
        store.initialize();
        var tasks = new ResearchTasks(store,mock(ResearchAuth.class));
        try {
            String project=store.createProject(1,"Reading").get("id").toString();
            var job=tasks.submit(project,1,"translate",Map.of(),(ctx,input)->Map.of(
                    "type","translation","status","PARTIAL","fileRef","draft.md",
                    "data",Map.of("reviewRequired",true,"reviewSegments",2,"failedPages",0)));
            String id=job.get("id").toString();
            tasks.dispatch();
            var task=store.get(project,"task",id);
            for(int i=0;i<200 && Set.of("QUEUED","RUNNING").contains(task.get("status"));i++){
                Thread.sleep(20);
                task=store.get(project,"task",id);
            }
            assertEquals("PARTIAL",task.get("status"));
            assertTrue(task.get("step").toString().contains("2 段"),task.get("step").toString());
            assertFalse(task.get("step").toString().contains("解析不完整"));
            assertThrows(IllegalArgumentException.class,()->tasks.retry(project,id));
            assertEquals("PARTIAL",store.get(project,"task",id).get("status"));
        } finally { tasks.close(); }
    }

    @Test void terminalResultsCannotBeCancelledAndSubmissionIsIdempotent() {
        var store = new ResearchStore(new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "")), new ObjectMapper(), directory.toString());
        store.initialize();
        var tasks = new ResearchTasks(store, mock(ResearchAuth.class));
        try {
            String project = store.createProject(1, "Tasks").get("id").toString();
            tasks.register("probe", (ctx, input) -> Map.of("value", true));
            var first = tasks.submit(project, 1, "probe", Map.of("a", 1));
            var duplicate = tasks.submit(project, 1, "probe", Map.of("a", 1));
            assertEquals(first.get("id"), duplicate.get("id"));
            String id = first.get("id").toString();
            tasks.update(project, id, Map.of("status", "SUCCEEDED", "result", Map.of("value", true)));
            assertThrows(IllegalArgumentException.class, () -> tasks.cancel(project, id));
            assertEquals("SUCCEEDED", store.get(project, "task", id).get("status"));
        } finally { tasks.close(); }
    }
}
