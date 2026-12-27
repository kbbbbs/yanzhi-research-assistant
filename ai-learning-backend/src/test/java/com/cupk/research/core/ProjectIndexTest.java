package com.cupk.research.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ProjectIndexTest {
    @TempDir Path storage;
    JdbcTemplate db;
    ResearchStore store;

    @BeforeEach void init() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        db = new JdbcTemplate(source);
        store = new ResearchStore(db, new ObjectMapper(), storage.toString());
        store.initialize();
    }

    @Test void originalProjectsRemainVisibleAndActivePaperCountExcludesArchivesAndOtherOwners() {
        var mine = store.createProject(1, "Transformer 评审样例");
        var id = mine.get("id").toString();
        store.put(id, "paper", null, Map.of("archived", true));
        store.put(id, "paper", null, Map.of("title", "活动版本"));
        store.put(store.createProject(2, "另一个项目").get("id").toString(), "paper", null, Map.of());
        store.initialize();
        var projects = store.projects(1);
        assertEquals(1, projects.size());
        var view = projects.getFirst();
        assertEquals(mine.get("createdAt"), view.get("lastVisitedAt"));
        assertEquals(1, view.get("paperCount"));
        assertEquals(false, view.get("sample"));
        assertEquals(List.of(), view.get("sampleArtifactIds"));
    }

    @Test void existingPartialSummaryGetsPageNumbersWithoutDisclosingThePageText() {
        var project = store.createProject(1, "历史项目").get("id").toString();
        var old = store.put(project, "paper", null, Map.of("status", "PARTIAL", "failedPages", 2,
                "pages", List.of(Map.of("page", 5, "error", "sensitive"),
                        Map.of("page", 1, "status", "TEXT_READY"), Map.of("page", 2, "status", "FAILED"))));
        db.update("UPDATE research_record SET summary_json=? WHERE id=?",
                "{\"status\":\"PARTIAL\",\"failedPages\":2}", old.get("id"));
        var view = store.listPaperSummaries(project).getFirst();
        assertEquals(List.of(2,5), view.get("missingPages"));
        assertFalse(view.toString().contains("sensitive"));
        assertFalse(view.containsKey("pages"));
        assertEquals(view, store.listPaperSummaries(project).getFirst());
        assertEquals(1, store.get(project, "paper", old.get("id").toString()).get("revision"));
    }

    @Test void readOnlyArtifactCannotBeReplacedThroughEitherWritePath() {
        var id = store.createProject(1, "样例项目").get("id").toString();
        var note = store.put(id, "artifact", null, Map.of("readOnly", true, "content", "历史结果"));
        var key = note.get("id").toString();
        assertThrows(ResponseStatusException.class, () -> store.editArtifact(id,key,1,"new"));
        assertThrows(ResponseStatusException.class, () -> store.put(id,"artifact",key,Map.of("content","new")));
        assertEquals("历史结果", store.get(id,"artifact",key).get("content"));
    }
}
