package com.cupk.research.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ResearchStoreTest {
    @TempDir Path directory;

    ResearchStore store() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        var store = new ResearchStore(new JdbcTemplate(source), new ObjectMapper(), directory.toString());
        store.initialize();
        return store;
    }

    @Test void projectsAndArtifactsRemainOwnerScoped() {
        var store = store();
        String project = store.createProject(1, "Evidence").get("id").toString();
        assertThrows(ResponseStatusException.class, () -> store.requireProject(project, 2));
        var artifact = store.put(project, "artifact", null, Map.of("content", "original"));
        var edited = store.editArtifact(project, artifact.get("id").toString(), 1, "edited");
        assertEquals(2, edited.get("revision"));
        assertThrows(ResponseStatusException.class, () -> store.editArtifact(project, artifact.get("id").toString(), 1, "stale"));
        assertEquals("edited", store.get(project, "artifact", artifact.get("id").toString()).get("content"));
    }

    @Test void storageRejectsTraversalAndOversizedStreams() throws Exception {
        var store = store();
        String project = store.createProject(1, "Files").get("id").toString();
        String file = store.saveFile(project, new ByteArrayInputStream(new byte[]{1, 2, 3}), 3);
        assertEquals(3, java.nio.file.Files.size(store.file(project, file)));
        assertThrows(ResponseStatusException.class, () -> store.file(project, "../../secret"));
        assertThrows(ResponseStatusException.class, () -> store.saveFile(project, new ByteArrayInputStream(new byte[4]), 3));
        assertEquals(1, java.nio.file.Files.list(directory.resolve(project)).count());
    }

    @Test void cancelledWorkCannotPublishAnArtifact() {
        var store = store();
        String project = store.createProject(1, "Cancelled").get("id").toString();
        store.beginWork(() -> true);
        try {
            assertThrows(java.util.concurrent.CancellationException.class, () -> store.put(project, "artifact", null, Map.of("content", "late result")));
        } finally { store.endWork(); }
        assertTrue(store.list(project, "artifact").isEmpty());
    }

    @Test void libraryProjectionRetainsMetadataWithoutDocumentBody() {
        var store = store();
        String project = store.createProject(1, "Library").get("id").toString();
        var paper = store.put(project, "paper", null, Map.of("title", "A long book", "status", "READY", "blocks", List.of(Map.of("text", "private document body")), "sections", List.of(Map.of("title", "Chapter"))));
        var summary = store.listPaperSummaries(project).getFirst();
        assertEquals(paper.get("id"), summary.get("id"));
        assertEquals("A long book", summary.get("title"));
        assertFalse(summary.containsKey("blocks"));
        assertFalse(summary.containsKey("sections"));
        assertTrue(store.get(project, "paper", paper.get("id").toString()).containsKey("blocks"));
    }
    @Test void existingH2TableAcceptsTwoHundredSupplementaryCharactersAfterUpgrade() {
        var source=new JdbcDataSource();
        source.setURL("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1;MODE=MySQL");
        var db=new JdbcTemplate(source);
        db.execute("CREATE TABLE research_project(id VARCHAR(36) PRIMARY KEY, owner_id INTEGER NOT NULL, title VARCHAR(240) NOT NULL, created_at VARCHAR(40) NOT NULL)");
        var store=new ResearchStore(db,new ObjectMapper(),directory.toString());
        store.initialize();
        store.initialize();
        String name="🌊".repeat(200);
        assertEquals(name,store.createProject(1,name).get("title"));
    }
}
