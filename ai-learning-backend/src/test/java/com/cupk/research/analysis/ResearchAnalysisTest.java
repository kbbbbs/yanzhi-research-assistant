package com.cupk.research.analysis;

import com.cupk.research.core.ResearchModel;
import com.cupk.research.core.ResearchStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ResearchAnalysisTest {
    @TempDir Path temporary;

    @Test void reviewRejectsFabricatedSourceLabelsBeforeSaving() {
        var store = mock(ResearchStore.class);
        var model = mock(ResearchModel.class);
        var paper = Map.<String,Object>of("id", "paper", "title", "Known paper", "status", "READY", "blocks", List.of(Map.of("id", "b1", "page", 1, "text", "A tested method improves speed.")));
        when(store.get("p", "paper", "paper")).thenReturn(paper);
        when(model.generate(anyString(), anyString())).thenReturn("{\"content\":\"Result [UNKNOWN]\",\"claims\":[]}");
        var analysis = new ResearchAnalysis(store, model, "python", "../research-worker/chart_worker.py");
        assertThrows(IllegalArgumentException.class, () -> analysis.review("p", List.of("paper"), "speed"));
        verify(store, never()).put(anyString(), eq("artifact"), any(), anyMap());
    }

    @Test void graphIsPersistedFromRealReferencesWithoutModel() {
        var store = mock(ResearchStore.class);
        var model = mock(ResearchModel.class);
        when(store.get("p", "paper", "a")).thenReturn(Map.of("id", "a", "title", "A", "status", "READY", "doi", "10.1/a"));
        when(store.get("p", "paper", "b")).thenReturn(Map.of("id", "b", "title", "B", "status", "READY", "references", List.of(Map.of("doi", "10.1/a", "raw", "A"))));
        when(store.put(eq("p"),eq("artifact"),isNull(),anyMap())).thenAnswer(call -> call.getArgument(3));
        var analysis = new ResearchAnalysis(store, model, "python", "../research-worker/chart_worker.py");
        var artifact = analysis.graph("p", List.of("a", "b"));
        assertEquals("graph", artifact.get("type"));
        assertEquals(1, ((List<?>)((Map<?,?>)artifact.get("data")).get("edges")).size());
        verifyNoInteractions(model);
    }

    @Test void futureWorkDoesNotPromoteUnverifiedIdeasToResolved() {
        var store = mock(ResearchStore.class);
        var model = mock(ResearchModel.class);
        when(store.get("p", "paper", "paper")).thenReturn(Map.of("id", "paper", "title", "Source", "year", 2020, "status", "READY", "blocks", List.of(Map.of("id", "b1", "page", 1, "text", "Future work will investigate scaling to larger datasets."))));
        when(store.list("p", "paper")).thenReturn(List.of());
        when(store.put(eq("p"),eq("artifact"),isNull(),anyMap())).thenAnswer(call -> call.getArgument(3));
        var analysis = new ResearchAnalysis(store, model, "python", "../research-worker/chart_worker.py");
        var result = analysis.futureWork("p", List.of("paper"), "scaling");
        assertEquals("future", result.get("type"));
        var items = (List<Map<String,Object>>) ((Map<?,?>)result.get("data")).get("items");
        assertEquals("NO_LATER_EVIDENCE", items.getFirst().get("status"));
        verifyNoInteractions(model);
    }

    @Test void architectureRejectsClickableOrHtmlModelOutput() {
        var model = mock(ResearchModel.class);
        when(model.generate(anyString(), anyString())).thenReturn("flowchart LR\nA-->B\nclick A \"https://unknown.example\"");
        var analysis = new ResearchAnalysis(mock(ResearchStore.class), model, "python", "../research-worker/chart_worker.py");
        assertThrows(IllegalArgumentException.class, () -> analysis.architecture("p", "architecture"));
    }

    @Test void reviewPreservesExactQuotesAndVersionedAnchors() {
        var store = mock(ResearchStore.class);
        var model = mock(ResearchModel.class);
        when(store.get("p", "paper", "a")).thenReturn(Map.of("id", "a", "title", "A", "status", "READY", "documentVersion", 2,
                "parseRevision", 3, "blocks", List.of(Map.of("id", "block", "page", 7, "text", "The measured speed is 12 samples per second."))));
        when(model.generate(anyString(), anyString())).thenReturn("{\"content\":\"The speed is 12 samples per second. [P1B1]\",\"claims\":[{\"text\":\"The speed is 12 samples per second.\",\"evidenceIds\":[\"P1B1\"],\"quotes\":[\"12 samples per second\"]}]}",
                "{\"claims\":[{\"index\":0,\"supported\":true}]}");
        when(store.put(eq("p"), eq("artifact"), isNull(), anyMap())).thenAnswer(call -> call.getArgument(3));
        var result = new ResearchAnalysis(store, model, "python", "../research-worker/chart_worker.py").review("p", List.of("a"), "speed");
        var evidence = (List<Map<String,Object>>) result.get("evidence");
        assertEquals(2, evidence.getFirst().get("documentVersion"));
        assertEquals(3, evidence.getFirst().get("parseRevision"));
        assertEquals(7, evidence.getFirst().get("page"));
        assertEquals("block", evidence.getFirst().get("blockId"));
    }

    @Test void hallucinatedQuoteIsRejected() {
        var store = mock(ResearchStore.class);
        var model = mock(ResearchModel.class);
        when(store.get("p", "paper", "a")).thenReturn(Map.of("id", "a", "title", "A", "status", "READY", "blocks", List.of(Map.of("id", "b", "page", 1, "text", "Measured speed is 12."))));
        when(model.generate(anyString(), anyString())).thenReturn("{\"content\":\"Speed is 100. [P1B1]\",\"claims\":[{\"text\":\"Speed is 100.\",\"evidenceIds\":[\"P1B1\"],\"quotes\":[\"speed is 100\"]}]}");
        assertThrows(IllegalArgumentException.class, () -> new ResearchAnalysis(store, model, "python", "unused").review("p", List.of("a"), "speed"));
    }

    @Test void recommendationsUseProjectInterestsAndExplicitFeedback() {
        var store = mock(ResearchStore.class);
        var model = mock(ResearchModel.class);
        var graphPaper = Map.<String,Object>of("id", "g", "title", "graph learning", "year", 2025);
        var visionPaper = Map.<String,Object>of("id", "v", "title", "medical vision", "year", 2025);
        when(store.listPaperSummaries("graphs")).thenReturn(List.of(Map.of("title", "graph learning")));
        when(store.listPaperSummaries("vision")).thenReturn(List.of(Map.of("title", "medical vision")));
        when(store.list("graphs", "feedback")).thenReturn(List.of());
        when(store.list("vision", "feedback")).thenReturn(List.of());
        var analysis = new ResearchAnalysis(store, model, "python", "unused");
        var graphResult = (List<Map<String,Object>>) analysis.recommend("graphs", List.of(graphPaper, visionPaper)).get("papers");
        var visionResult = (List<Map<String,Object>>) analysis.recommend("vision", List.of(graphPaper, visionPaper)).get("papers");
        assertEquals("g", graphResult.getFirst().get("id"));
        assertEquals("v", visionResult.getFirst().get("id"));
        when(store.list("graphs", "feedback")).thenReturn(List.of(Map.of("paperKey", "g", "value", -1), Map.of("paperKey", "v", "value", 1)));
        var changed = (List<Map<String,Object>>) analysis.recommend("graphs", List.of(graphPaper, visionPaper)).get("papers");
        assertEquals("v", changed.getFirst().get("id"));
    }

    @Test void exactButIrrelevantQuoteCannotPassFailedSupportCheck() {
        var store = mock(ResearchStore.class);
        var model = mock(ResearchModel.class);
        when(store.get("p", "paper", "a")).thenReturn(Map.of("id", "a", "title", "A", "status", "READY", "blocks", List.of(Map.of("id", "b", "page", 1, "text", "The experiment did not improve accuracy."))));
        when(model.generate(anyString(), anyString())).thenReturn("{\"content\":\"Accuracy improved. [P1B1]\",\"claims\":[{\"text\":\"Accuracy improved.\",\"evidenceIds\":[\"P1B1\"],\"quotes\":[\"The experiment did not improve accuracy.\"]}]}",
                "{\"claims\":[{\"index\":0,\"supported\":false}]}");
        assertThrows(IllegalArgumentException.class, () -> new ResearchAnalysis(store, model, "python", "unused").review("p", List.of("a"), "accuracy"));
        verify(store, never()).put(anyString(), eq("artifact"), any(), anyMap());
    }

    @Test void groundedPromptDefinesExactClaimsAndPairedEvidenceArrays() {
        var store = mock(ResearchStore.class);
        var model = mock(ResearchModel.class);
        when(store.get("p", "paper", "a")).thenReturn(Map.of("id", "a", "title", "A", "status", "READY", "blocks", List.of(Map.of("id", "b", "page", 1, "text", "Measured speed is twelve samples per second."))));
        when(model.generate(anyString(), anyString())).thenReturn(
                "{\"content\":\"Speed is twelve samples per second. [P1B1]\",\"claims\":[{\"text\":\"Speed is twelve samples per second.\",\"evidenceIds\":[\"P1B1\"],\"quotes\":[\"twelve samples per second\"]}]}",
                "{\"claims\":[{\"index\":0,\"supported\":true}]}");
        when(store.put(eq("p"), eq("artifact"), isNull(), anyMap())).thenAnswer(call -> call.getArgument(3));
        new ResearchAnalysis(store, model, "python", "unused").review("p", List.of("a"), "speed");
        var prompts = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(model, times(2)).generate(prompts.capture(), anyString());
        String instruction = prompts.getAllValues().getFirst();
        assertTrue(instruction.contains("逐字复制content中的完整事实句"));
        assertTrue(instruction.contains("标点、Markdown和来源标签"));
        assertTrue(instruction.contains("evidenceIds和quotes必须都是等长数组"));
        assertTrue(instruction.contains("第i个quote"));
        assertTrue(instruction.contains("禁止把数组写成字符串"));
        assertTrue(instruction.contains("\"evidenceIds\":[\"P1B1\"]"));
        assertTrue(instruction.contains("每条事实先使用1个最直接来源"));
    }
}
