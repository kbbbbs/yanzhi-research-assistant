package com.cupk.research.core;

import com.cupk.research.analysis.ResearchAnalysis;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SubscriptionTrackingTest {
    private final ResearchStore store = mock(ResearchStore.class);
    private final ResearchDiscovery source = mock(ResearchDiscovery.class);
    private final ResearchModel model = mock(ResearchModel.class);
    private final ResearchAnalysis analysis = new ResearchAnalysis(store, model, "python", "unused");
    private final ResearchOperations operations = new ResearchOperations(store, null, null, analysis,
            source, mock(ResearchAuth.class), null, null);

    private static Map<String,Object> candidate(String id, String title) {
        return Map.of("arxivId",id,"title",title,"source","arxiv","published","2025-01-01T00:00:00Z");
    }

    @Test void manualRefreshAndControlledDailyRefreshPreserveSuccessfulDataThroughErrors() {
        var item = new LinkedHashMap<String,Object>(Map.of("projectId","J1","ownerId",2,"id","topic",
                "enabled",true,"query","graph learning"));
        var first = candidate("a","Graph basics");
        var second = candidate("b","Message passing");
        when(store.get("J1","subscription","topic")).thenReturn(item);
        when(store.all("subscription")).thenReturn(List.of(item));
        when(store.put(eq("J1"),eq("subscription"),eq("topic"),anyMap())).thenAnswer(call -> call.getArgument(3));
        when(source.searchLatest("graph learning"))
                .thenReturn(Map.of("papers",List.of(first),"errors",List.of()))
                .thenReturn(Map.of("papers",List.of(second,first),"errors",List.of()))
                .thenReturn(Map.of("papers",List.of(),"errors",List.of("超时")))
                .thenThrow(new IllegalStateException("internal network detail"))
                .thenReturn(Map.of("papers",List.of(),"errors",List.of()));

        Instant initial = Instant.parse("2026-01-01T23:00:00Z");
        var justBefore = initial.plusSeconds(86399);
        var next = initial.plusSeconds(86400);
        var later = next.plusSeconds(10);
        try (var clock = mockStatic(Instant.class, CALLS_REAL_METHODS)) {
            clock.when(Instant::now).thenReturn(initial);
            operations.refresh("J1",2,"topic");
            assertEquals(initial.toString(),item.get("lastSuccessAt"));
            assertEquals(List.of(first),item.get("candidates"));
            clock.when(Instant::now).thenReturn(justBefore);
            operations.refreshDue();
            verify(source,times(1)).searchLatest("graph learning");
            clock.when(Instant::now).thenReturn(next);
            operations.refreshDue();
            assertEquals(next.toString(),item.get("lastSuccessAt"));
            verify(source,times(2)).searchLatest("graph learning");
            var success = List.copyOf((List<?>)item.get("candidates"));
            assertEquals(2,success.size());
            clock.when(Instant::now).thenReturn(later);
            for (int i=0;i<2;i++) {
                var failed = operations.refresh("J1",2,"topic");
                assertEquals(next.toString(),failed.get("lastSuccessAt"));
                assertEquals(success,failed.get("candidates"));
                assertTrue(failed.get("error") instanceof String message && message.contains("arXiv")
                        && message.contains("保留") && !message.contains("internal"));
            }
            var recovered = operations.refresh("J1",2,"topic");
            assertFalse(recovered.containsKey("error"));
            assertEquals(later.toString(),recovered.get("lastSuccessAt"));
        }
    }

    @Test void concurrentRefreshDoesNotFetchTwiceOrOverwriteTheSuccessfulRequest() throws Exception {
        var item = new LinkedHashMap<String,Object>(Map.of("projectId","J1","ownerId",2,"id","topic",
                "enabled",true,"query","graph learning"));
        when(store.get("J1","subscription","topic")).thenReturn(item);
        when(store.all("subscription")).thenReturn(List.of(item));
        when(store.put(eq("J1"),eq("subscription"),eq("topic"),anyMap())).thenAnswer(call -> call.getArgument(3));
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(source.searchLatest("graph learning")).thenAnswer(call -> {
            started.countDown();
            assertTrue(release.await(5,TimeUnit.SECONDS));
            return Map.of("papers",List.of(candidate("a","Graph")),"errors",List.of());
        }).thenReturn(Map.of("errors",List.of("超时")));
        var first = CompletableFuture.supplyAsync(() -> operations.refresh("J1",2,"topic"));
        try {
            assertTrue(started.await(5,TimeUnit.SECONDS));
            operations.refreshDue();
            var duplicate = assertThrows(ResponseStatusException.class, () -> operations.refresh("J1",2,"topic"));
            assertEquals(409,duplicate.getStatusCode().value());
        } finally {
            release.countDown();
        }
        var result = first.get(5,TimeUnit.SECONDS);
        assertFalse(result.containsKey("error"));
        verify(source,times(1)).searchLatest("graph learning");
        verify(store,times(1)).put(anyString(),eq("subscription"),anyString(),anyMap());
    }

    @SuppressWarnings("unchecked")
    @Test void mergeTopicsAndExposeScopedFeedbackFallbackAndCodeWithoutTreatingAQueryAsCode() {
        var a = candidate("a","Graph learning");
        var b = new LinkedHashMap<>(candidate("b","Graph learning"));
        b.put("abstract","See https://github.com/sample/model.");
        when(store.list("J1","subscription")).thenReturn(List.of(
                Map.of("query","graph","candidates",List.of(a,b)),
                Map.of("query","learning","candidates",List.of(b)),
                Map.of("query","https://github.com/fake/topic","candidates",List.of(a))));
        when(store.listPaperSummaries("J1")).thenReturn(List.of(Map.of("title","Graph learning")));
        when(model.embeddingConfigured()).thenReturn(true);
        when(model.embed(anyList())).thenThrow(new IllegalStateException());
        var result = operations.recommendations("J1");
        assertEquals("KEYWORD",result.get("actualMode"));
        assertTrue(result.get("warning").toString().contains("关键词"));
        var ranked = (List<Map<String,Object>>)result.get("papers");
        assertEquals(2,ranked.size());
        assertEquals("b",ranked.getFirst().get("paperKey"));
        assertEquals("https://github.com/sample/model",ranked.getFirst().get("githubUrl"));
        assertFalse(ranked.getLast().containsKey("githubUrl"));
        assertEquals(List.of("graph","learning"),ranked.getFirst().get("topics"));
        assertTrue(ranked.getFirst().get("reasons").toString().contains("learning"));
        assertEquals(0,ranked.getFirst().get("feedback"));
        when(store.list("J1","feedback")).thenReturn(List.of(Map.of("paperKey","b","value",-1)));
        ranked = (List<Map<String,Object>>)operations.recommendations("J1").get("papers");
        assertEquals("b",ranked.getLast().get("paperKey"));
        assertEquals(-1,ranked.getLast().get("feedback"));
        assertTrue(ranked.getLast().get("reasons").toString().contains("本项目"));
    }

    @SuppressWarnings("unchecked")
    @Test void useArxivSubmissionYearForRankingOnlyWithoutChangingEvidenceChronology() {
        String recent = java.time.Year.now().getValue()+"-01-01T00:00:00Z";
        var newer = Map.<String,Object>of("id","b","title","Graph","published",recent,"source","arxiv",
                "status","READY","blocks",List.of(Map.of("id","b1","page",1,"text","Future work will investigate scaling.")));
        var older = Map.<String,Object>of("id","a","title","Graph","published","1998-01-01T00:00:00Z","source","arxiv");
        var rows = (List<Map<String,Object>>)analysis.recommend("J1",List.of(older,newer)).get("papers");
        assertEquals("b",rows.getFirst().get("paperKey"));
        when(store.get("J1","paper","b")).thenReturn(newer);
        when(store.put(eq("J1"),eq("artifact"),isNull(),anyMap())).thenAnswer(call -> call.getArgument(3));
        var result = analysis.futureWork("J1",List.of("b"),"scaling");
        var items = (List<Map<String,Object>>)((Map<?,?>)result.get("data")).get("items");
        assertEquals("UNKNOWN",items.getFirst().get("sourceYear"));
    }

    @SuppressWarnings("unchecked")
    @Test void codeMayBreakNearTiesButCannotOutrankAClearlyBetterMatch() {
        var a = candidate("a","Graph learning");
        var b = new LinkedHashMap<>(candidate("b","Graph learning"));
        b.put("githubUrl","https://github.com/sample/model");
        when(store.listPaperSummaries("J1")).thenReturn(List.of(Map.of("title","Graph learning")));
        when(model.embeddingConfigured()).thenReturn(true);
        when(model.embed(anyList())).thenReturn(
                List.of(new double[]{1,0},new double[]{1,0},new double[]{.99,.14}),
                List.of(new double[]{1,0},new double[]{1,0},new double[]{.87,.49}),
                List.of(new double[]{1,0},new double[]{1,0},new double[]{1}));
        for (String expected : List.of("b","a")) {
            var result = analysis.recommend("J1", List.of(a,b));
            assertEquals("HYBRID",result.get("actualMode"));
            var ranked = (List<Map<String,Object>>)result.get("papers");
            assertEquals(expected,ranked.getFirst().get("paperKey"));
        }
        var fallback = analysis.recommend("J1", List.of(a,b));
        assertEquals("KEYWORD",fallback.get("actualMode"));
        assertFalse(fallback.get("warning").toString().isBlank());
    }
}
