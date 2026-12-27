package com.cupk.research.core;

import com.cupk.research.analysis.ResearchAnalysis;
import com.cupk.research.documents.ResearchDocuments;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ResearchResumeTest {
    @TempDir Path directory;
    @Test void resumingAfterNewInputRetainsOldOutputsAndRebuildsSteps() {
        var store = new ResearchStore(new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "")), new ObjectMapper(), directory.toString());
        store.initialize();
        var tasks = new ResearchTasks(store, mock(ResearchAuth.class));
        try {
            String project = store.createProject(1, "Resume").get("id").toString();
            tasks.register("probe", (ctx, input) -> Map.of("value", true));
            var task = tasks.submit(project, 1, "probe", Map.of("paperIds", List.of("old")));
            String id = task.get("id").toString();
            tasks.update(project, id, Map.of("status", "WAITING_INPUT", "outputs", Map.of("graph", Map.of("id", "old-artifact")), "plan", List.of("graph"), "resolvedSourceVersions", Map.of("old", Map.of("parseRevision", 1))));
            var resumed = tasks.resume(project, id, Map.of("paperIds", List.of("new")));
            assertEquals("QUEUED", resumed.get("status"));
            assertEquals(List.of("new"), ((Map<?,?>)resumed.get("input")).get("paperIds"));
            assertFalse(resumed.containsKey("outputs"));
            assertFalse(resumed.containsKey("plan"));
            assertFalse(resumed.containsKey("resolvedSourceVersions"));
            assertNotNull(resumed.get("previousOutputs"));
        } finally { tasks.close(); }
    }

    @Test void retryChecksPinnedAutomaticallyImportedPapersBeforeReusingArtifacts() {
        var store = new ResearchStore(new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "")), new ObjectMapper(), directory.toString());
        store.initialize();
        var auth = mock(ResearchAuth.class);
        var tasks = new ResearchTasks(store, auth);
        var documents = mock(ResearchDocuments.class);
        var analysis = mock(ResearchAnalysis.class);
        try {
            String project = store.createProject(1, "Imported versions").get("id").toString();
            var operations = new ResearchOperations(store, tasks, documents, analysis, mock(ResearchDiscovery.class), auth, mock(ResearchPlanner.class), mock(com.cupk.research.documents.ResearchPageOcrRepair.class));
            operations.register();
            var paper = store.put(project, "paper", null, Map.of("sha256", "source", "parseRevision", 1));
            String paperId = paper.get("id").toString();
            var pinned = ResearchOperations.pin(paper);
            paper.put("parseRevision", 2);
            store.put(project, "paper", paperId, paper);
            var task = tasks.submit(project, 1, "run", Map.of("paperIds", List.of(), "sourceVersions", Map.of(), "topic", "Evidence"));
            String id = task.get("id").toString();
            tasks.update(project, id, Map.of("status", "PARTIAL", "plan", List.of("search", "parse", "graph", "write"),
                    "outputs", Map.of("search", Map.of("importedPaperIds", List.of(paperId)), "parse", Map.of("status", "SUCCEEDED"), "graph", Map.of("id", "old-graph")),
                    "resolvedSourceVersions", Map.of(paperId, pinned)));
            when(analysis.write(eq(project), anyList(), anyString())).thenReturn(Map.of("id", "new-writing"));

            tasks.retry(project, id);
            tasks.dispatch();
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                while (Set.of("QUEUED", "RUNNING").contains(store.get(project, "task", id).get("status"))) Thread.sleep(10);
            });
            assertEquals("WAITING_INPUT", store.get(project, "task", id).get("status"));
            verifyNoInteractions(documents, analysis);

            // A search-only checkpoint has no parsed-source pin yet and can continue normally.
            var searchOnly = tasks.submit(project, 1, "run", Map.of("paperIds", List.of(), "sourceVersions", Map.of(), "topic", "New imports"));
            String searchOnlyId = searchOnly.get("id").toString();
            tasks.update(project, searchOnlyId, Map.of("status", "PARTIAL", "plan", List.of("search", "parse"),
                    "outputs", Map.of("search", Map.of("importedPaperIds", List.of(paperId)))));
            when(documents.parse(eq(project), eq(paperId), any())).thenReturn(Map.of("id", paperId, "status", "READY"));
            tasks.retry(project, searchOnlyId);
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                while (Set.of("QUEUED", "RUNNING").contains(store.get(project, "task", searchOnlyId).get("status"))) {
                    tasks.dispatch();
                    Thread.sleep(10);
                }
            });
            assertEquals("SUCCEEDED", store.get(project, "task", searchOnlyId).get("status"));
            verify(documents).parse(eq(project), eq(paperId), any());
        } finally { tasks.close(); }
    }
}
