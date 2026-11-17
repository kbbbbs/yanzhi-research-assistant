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
            tasks.update(project, id, Map.of("status", "WAITING_INPUT", "outputs", Map.of("graph", Map.of("id", "old-artifact")), "plan", List.of("graph")));
            var resumed = tasks.resume(project, id, Map.of("paperIds", List.of("new")));
            assertEquals("QUEUED", resumed.get("status"));
            assertEquals(List.of("new"), ((Map<?,?>)resumed.get("input")).get("paperIds"));
            assertFalse(resumed.containsKey("outputs"));
            assertFalse(resumed.containsKey("plan"));
            assertNotNull(resumed.get("previousOutputs"));
        } finally { tasks.close(); }
    }
}
