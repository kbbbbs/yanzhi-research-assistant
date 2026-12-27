package com.cupk.research.documents;

import com.cupk.aiacademy.rag.ocr.OcrModelClient;
import com.cupk.aiacademy.rag.visual.VisualCropper;
import com.cupk.research.core.ResearchStore;
import com.cupk.research.core.ResearchTasks;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ResearchPageOcrRepairTest {
    @TempDir Path temporary;
    ResearchStore store;
    ResearchDocuments documents;
    OcrModelClient ocr;
    ResearchPageOcrRepair repair;
    ResearchTasks.TaskContext task;
    String project, paper, pageId;
    AtomicBoolean cancelled;
    final List<Integer> bounds = List.of(140, 815, 860, 925);
    final String initialRaw = "## References\n[35] B. Author. Synthetic previous entry. 2011.\n<image_caption>Figure 3: Synthetic caption.</image_caption>";
    final String regionRaw = "[36] C. Author. Synthetic missing entry. 2013.";

    @BeforeEach void setup() throws Exception {
        var source = new DriverManagerDataSource("jdbc:h2:mem:repair-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        store = new ResearchStore(new JdbcTemplate(source), new ObjectMapper(), temporary.toString());
        store.initialize();
        project = store.createProject(1, "Synthetic OCR repair fixture").get("id").toString();
        paper = store.put(project, "paper", null, Map.of("filename", "synthetic.pdf", "sha256", "a".repeat(64),
                "documentVersion", 1, "parseRevision", 2, "pageCount", 12, "references", List.of(Map.of("label", "35")))).get("id").toString();
        pageId = UUID.nameUUIDFromBytes((paper + ":12").getBytes(StandardCharsets.UTF_8)).toString();
        store.put(project, "page", pageId, Map.of("paperId", paper, "page", 12, "method", "DEEPSEEK_OCR",
                "status", "OCR_READY", "text", initialRaw, "ocrRaw", initialRaw));
        documents = mock(ResearchDocuments.class);
        ocr = mock(OcrModelClient.class);
        task = mock(ResearchTasks.TaskContext.class);
        cancelled = new AtomicBoolean();
        when(task.taskId()).thenReturn("synthetic-task");
        when(task.cancelled()).thenAnswer(call -> cancelled.get());
        when(documents.page(project, paper, 12)).thenAnswer(call -> store.get(project, "page", pageId));
        var image = new BufferedImage(1000, 1000, BufferedImage.TYPE_INT_RGB);
        var encoded = new ByteArrayOutputStream();
        ImageIO.write(image, "png", encoded);
        when(documents.pageImage(project, paper, 12)).thenReturn(encoded.toByteArray());
        when(ocr.recognizeDocument(any(byte[].class), eq("image/png"))).thenReturn(new OcrModelClient.Recognition(regionRaw, null));
        when(documents.reparse(eq(project), eq(paper), same(task))).thenAnswer(call -> {
            var page = store.get(project, "page", pageId);
            var structure = new ScholarlyStructureParser().fromPages(paper, 3, List.of(page));
            var updated = store.get(project, "paper", paper);
            updated.put("references", structure.get("references"));
            updated.put("parseRevision", 3);
            updated.put("status", "READY");
            return store.put(project, "paper", paper, updated);
        });
        repair = new ResearchPageOcrRepair(store, documents, ocr, new VisualCropper());
    }

    @Test void regionAddsARealSourceEntryAndRetriesReuseTheSameRepair() {
        var result = repair.repair(project, paper, 12, bounds, task);
        assertEquals(List.of("36"), result.get("addedReferenceLabels"));
        var page = store.get(project, "page", pageId);
        assertEquals(initialRaw, page.get("ocrRaw"));
        assertTrue(page.get("text").toString().contains(regionRaw));
        var regions = (List<Map<String,Object>>) page.get("ocrRegions");
        assertEquals(1, regions.size());
        assertEquals(bounds, regions.getFirst().get("bbox"));
        assertEquals("a".repeat(64), regions.getFirst().get("sourceSha256"));
        assertEquals("REGION_ONLY", regions.getFirst().get("coordinateCoverage"));
        assertEquals(result, repair.repair(project, paper, 12, bounds, task));
        verify(ocr, times(1)).recognizeDocument(any(byte[].class), eq("image/png"));
        verify(documents, times(1)).reparse(project, paper, task);
    }

    @Test void unsuccessfulOcrKeepsTheExistingPageAvailable() {
        when(ocr.recognizeDocument(any(byte[].class), eq("image/png")))
                .thenReturn(new OcrModelClient.Recognition("partial", "OCR_OUTPUT_TRUNCATED"));
        assertThrows(IllegalStateException.class, () -> repair.repair(project, paper, 12, bounds, task));
        assertFalse(store.get(project, "page", pageId).containsKey("ocrRegions"));
        verify(documents, never()).reparse(anyString(), anyString(), any());
    }

    @Test void cancellationAfterRecognitionPreventsPageWrites() {
        when(ocr.recognizeDocument(any(byte[].class), eq("image/png"))).thenAnswer(call -> {
            cancelled.set(true);
            return new OcrModelClient.Recognition(regionRaw, null);
        });
        assertThrows(CancellationException.class, () -> repair.repair(project, paper, 12, bounds, task));
        assertFalse(store.get(project, "page", pageId).containsKey("ocrRegions"));
        verify(documents, never()).reparse(anyString(), anyString(), any());
    }

    @Test void changedSourceCannotReceiveAnOldRecognitionResult() {
        when(ocr.recognizeDocument(any(byte[].class), eq("image/png"))).thenAnswer(call -> {
            var changed = store.get(project, "paper", paper);
            changed.put("sha256", "b".repeat(64));
            store.put(project, "paper", paper, changed);
            return new OcrModelClient.Recognition(regionRaw, null);
        });
        assertThrows(IllegalStateException.class, () -> repair.repair(project, paper, 12, bounds, task));
        assertFalse(store.get(project, "page", pageId).containsKey("ocrRegions"));
    }

    @Test void invalidCoordinatesAreRejectedBeforeAnOcrCall() {
        assertThrows(IllegalArgumentException.class, () -> repair.repair(project, paper, 12, List.of(900, 800, 100, 900), task));
        verifyNoInteractions(ocr);
    }
}
