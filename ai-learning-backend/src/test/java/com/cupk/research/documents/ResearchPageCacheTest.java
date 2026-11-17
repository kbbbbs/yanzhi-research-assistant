package com.cupk.research.documents;

import com.cupk.research.core.*;
import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ResearchPageCacheTest {
    @TempDir Path temp;
    ResearchStore store;
    ResearchDocuments documents;
    String project;

    @BeforeEach void setup() {
        var database = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        store = new ResearchStore(new JdbcTemplate(database), new ObjectMapper(), temp.toString());
        store.initialize();
        documents = new ResearchDocuments(store, mock(ResearchModel.class), new RuntimeModelProperties(), new ObjectMapper(), new GrobidAdapter(""));
        project = store.createProject(1, "cache migration").get("id").toString();
    }

    @Test void legacySuccessfulNativePageIsReextractedAndHistoricalAnchorsRemain() throws Exception {
        var parsed = source();
        String paper = parsed.get("id").toString();
        String pageId = pageId(paper);
        var cached = store.get(project, "page", pageId);
        cached.put("text", "Stale page text from an old extractor.");
        cached.put("nativeText", "Stale page text from an old extractor.");
        cached.put("lines", List.of(Map.of("text", "Stale page text from an old extractor.")));
        cached.remove("extractionVersion");
        store.put(project, "page", pageId, cached);
        parsed.put("parserVersion", "legacy-parser");
        store.put(project, "paper", paper, parsed);

        var upgraded = documents.parse(project, paper);
        var refreshed = store.get(project, "page", pageId);
        assertTrue(refreshed.get("text").toString().contains("Original native evidence"));
        assertNotNull(refreshed.get("extractionVersion"));
        assertNotNull(refreshed.get("readingOrderVersion"));
        assertEquals(2, refreshed.get("parseRevision"));
        assertEquals(parsed.get("blocks"), documents.structure(project, paper, 1).get("blocks"));
        assertNotEquals(parsed.get("indexVersion"), upgraded.get("indexVersion"));
        var repeated = documents.parse(project, paper);
        assertEquals(upgraded.get("indexVersion"), repeated.get("indexVersion"));
        assertEquals(1, store.list(project, "page").size());
    }

    @Test void retainedOcrRawIsReplayedDuringMigrationWithoutCallingUnconfiguredProvider() throws Exception {
        var parsed = source();
        String paper = parsed.get("id").toString();
        var cached = store.get(project, "page", pageId(paper));
        cached.put("method", "DEEPSEEK_OCR");
        cached.put("status", "OCR_READY");
        cached.put("text", "Stale normalized text.");
        cached.put("ocrRaw", "## References\n[1] Actual recognized reference. 2017.");
        cached.remove("ocrNormalizationVersion");
        store.put(project, "page", pageId(paper), cached);
        parsed.put("parserVersion", "legacy-parser");
        store.put(project, "paper", paper, parsed);

        var upgraded = documents.parse(project, paper);
        var refreshed = store.get(project, "page", pageId(paper));
        assertEquals("## References\n[1] Actual recognized reference. 2017.", refreshed.get("text"));
        assertEquals(cached.get("ocrRaw"), refreshed.get("ocrRaw"));
        assertNotNull(refreshed.get("ocrNormalizationVersion"));
        assertFalse(refreshed.containsKey("lines"));
        assertEquals("READY", upgraded.get("status"));
        assertEquals(1, ((List<?>) upgraded.get("references")).size());
    }

    @Test void explicitReparseSnapshotsCurrentStructureWithoutChangingParserIdentity() throws Exception {
        var previous = source();
        String paper = previous.get("id").toString();
        var reparsed = documents.reparse(project, paper, null);
        assertEquals(previous.get("parserVersion"), reparsed.get("parserVersion"));
        assertEquals(2, reparsed.get("parseRevision"));
        assertNotEquals(previous.get("indexVersion"), reparsed.get("indexVersion"));
        assertEquals(previous.get("blocks"), documents.structure(project, paper, 1).get("blocks"));
        assertEquals(2, store.get(project, "page", pageId(paper)).get("parseRevision"));
    }

    private Map<String,Object> source() throws Exception {
        try (var pdf = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            var page = new PDPage();
            pdf.addPage(page);
            try (var stream = new PDPageContentStream(pdf, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                stream.newLineAtOffset(40, 700);
                stream.showText("Original native evidence describes controlled attention training and preserves source references for cache migration.");
                stream.endText();
            }
            pdf.save(bytes);
            var uploaded = documents.upload(project, "cache.pdf", new ByteArrayInputStream(bytes.toByteArray()));
            return documents.parse(project, uploaded.get("id").toString());
        }
    }

    private static String pageId(String paper) {
        return UUID.nameUUIDFromBytes((paper + ":1").getBytes(StandardCharsets.UTF_8)).toString();
    }
}
