package com.cupk.research.analysis;

import com.cupk.research.core.ResearchModel;
import com.cupk.research.core.ResearchStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ResearchChartIntegrationTest {
    @TempDir Path directory;

    @Test void runsRealPythonAndPersistsDownloadablePrivateArtifacts() throws Exception {
        var database = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var store = new ResearchStore(new JdbcTemplate(database), new ObjectMapper(), directory.resolve("private").toString());
        store.initialize();
        String project = store.createProject(1, "Chart validation").get("id").toString();
        String fileRef = store.saveFile(project, new ByteArrayInputStream("epoch,loss\n1,0.8\n2,0.4\n3,0.2\n".getBytes(StandardCharsets.UTF_8)), 1024);
        Path worker = Path.of("../research-worker/chart_worker.py").toAbsolutePath().normalize();
        assertTrue(Files.exists(worker), "Run Maven from ai-learning-backend");
        var analysis = new ResearchAnalysis(store, mock(ResearchModel.class), "python", worker.toString());
        var result = analysis.chart(project, fileRef, Map.of("kind", "line", "x", "epoch", "y", List.of("loss"), "title", "Loss"));
        assertEquals("chart", result.get("type"));
        Path figure = store.file(project, result.get("imageFileRef").toString());
        assertTrue(Files.size(figure) > 1000);
        assertArrayEquals(new byte[]{(byte)137,80,78,71}, Files.readAllBytes(figure).length > 4 ? java.util.Arrays.copyOf(Files.readAllBytes(figure),4) : new byte[0]);
        var data = (Map<?,?>) result.get("data");
        assertEquals(3, data.get("rows"));
        assertTrue(data.containsKey("sourceSha256"));
        assertEquals(7, ((List<?>) result.get("files")).size());
        assertTrue(Files.size(store.file(project, result.get("scriptFileRef").toString())) > 1000);
        assertThrows(Exception.class, () -> store.file("wrong-project", result.get("imageFileRef").toString()));
    }
}
