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
