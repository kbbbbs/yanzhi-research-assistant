package com.cupk.research.documents;

import com.cupk.research.core.ResearchModel;
import com.cupk.research.core.ResearchTasks;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ScientificAnsweringTest {
    private static final String FIRST = "The experiment uses 8 P100 GPUs.";
    private static final String SECOND = "The experiment uses 4 A100 GPUs.";
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicLong time = new AtomicLong();
    private ResearchModel model;
    private ScientificAnswering answering;
    private List<Map<String,Object>> sources;
    private List<Map<String,Object>> comparison;

    @BeforeEach void setup() {
        model = mock(ResearchModel.class);
        when(model.generate(anyString(), anyString(), org.mockito.ArgumentMatchers.any(java.time.Duration.class), org.mockito.ArgumentMatchers.any(java.util.function.BooleanSupplier.class)))
                .thenAnswer(call -> model.generate(call.getArgument(0), call.getArgument(1)));
        answering = new ScientificAnswering(model, json, Duration.ofSeconds(1), time::get);
        sources = List.of(source("a", 1, FIRST), source("b", 2, SECOND));
        comparison = new ArrayList<>();
        comparison.add(new LinkedHashMap<>(Map.of("paperId", "a", "title", "A", "sourceVersion", "v1")));
        comparison.add(new LinkedHashMap<>(Map.of("paperId", "b", "title", "B", "sourceVersion", "v7")));
    }

    @Test void aLateFirstOutputIsNotPublishedAndCannotStartAnotherCall() throws Exception {
        when(model.generate(anyString(), anyString())).thenAnswer(call -> {
            time.set(Duration.ofSeconds(2).toNanos());
            return claim("使用8块P100 GPU", 1, FIRST);
        });
        var result = answer(null, () -> true);
        assertEquals("NO_EVIDENCE", result.get("status"));
        assertTrue(hasCode(result, "GENERATION_TIMEOUT"));
        verify(model, times(1)).generate(anyString(), anyString());
    }

    @Test void supplementCannotReplaceAClaimFromAnAlreadyAnsweredPaper() throws Exception {
        when(model.generate(anyString(), anyString())).thenReturn(claim("使用8块P100 GPU", 1, FIRST));
        var result = answer(null, () -> true);
        assertEquals("PARTIAL", result.get("status"));
        assertTrue(hasCode(result, "OUT_OF_SCOPE_CITATION"));
        assertEquals(1, result.get("answer").toString().split("使用8块", -1).length - 1);
        verify(model, times(2)).generate(anyString(), anyString());
    }

    @Test void cancellationBeforeGenerationMakesNoModelCall() {
        var context = mock(ResearchTasks.TaskContext.class);
        when(context.cancelled()).thenReturn(true);
        assertThrows(CancellationException.class, () -> answer(context, () -> true));
        verify(model, never()).generate(anyString(), anyString());
    }

    @Test void cancellationDuringGenerationDiscardsNewClaimsAndStopsSupplement() throws Exception {
        var context = mock(ResearchTasks.TaskContext.class);
        when(model.generate(anyString(), anyString())).thenAnswer(call -> {
            when(context.cancelled()).thenReturn(true);
            return claim("使用8块P100 GPU", 1, FIRST);
        });
        assertThrows(CancellationException.class, () -> answer(context, () -> true));
        verify(model, times(1)).generate(anyString(), anyString());
    }

    @Test void changedSourceBeforeSupplementPreservesTheVerifiedSnapshot() throws Exception {
        when(model.generate(anyString(), anyString())).thenReturn(claim("使用8块P100 GPU", 1, FIRST));
        var checks = new AtomicInteger();
        var result = answer(null, () -> checks.incrementAndGet() < 3);
        assertEquals("PARTIAL", result.get("status"));
        assertTrue(hasCode(result, "SOURCE_CHANGED"));
        assertTrue(result.get("answer").toString().contains(FIRST));
        verify(model, times(1)).generate(anyString(), anyString());
    }

    @Test void changedSourceDuringFirstGenerationDiscardsThatNewOutput() throws Exception {
        when(model.generate(anyString(), anyString())).thenReturn(claim("使用8块P100 GPU", 1, FIRST));
        var checks = new AtomicInteger();
        var result = answer(null, () -> checks.incrementAndGet() == 1);
        assertEquals("NO_EVIDENCE", result.get("status"));
        assertTrue(hasCode(result, "SOURCE_CHANGED"));
        verify(model, times(1)).generate(anyString(), anyString());
    }

    @Test void resultKeepsDecisionsWithoutPersistingFullGenerationOutput() throws Exception {
        when(model.generate(anyString(), anyString())).thenReturn(claim("使用8块P100 GPU", 1, FIRST));
        var result = answer(null, () -> true);
        assertFalse(json.writeValueAsString(result.get("generationAttempts")).contains("modelOutput"));
        assertTrue(hasCode(result, "ACCEPTED"));
    }

    @Test void supplementReceivesOnlyTheRemainingSharedBudget() throws Exception {
        var count = new AtomicInteger();
        when(model.generate(anyString(), anyString())).thenAnswer(call -> {
            if (count.incrementAndGet() == 1) {
                time.set(Duration.ofMillis(400).toNanos());
                return claim("使用8块P100 GPU", 1, FIRST);
            }
            time.set(Duration.ofMillis(800).toNanos());
            return claim("使用4块A100 GPU", 2, SECOND);
        });
        var result = answer(null, () -> true);
        assertEquals("ANSWERED", result.get("status"));
        var budget = org.mockito.ArgumentCaptor.forClass(Duration.class);
        verify(model, times(2)).generate(anyString(), anyString(), budget.capture(), any(java.util.function.BooleanSupplier.class));
        assertEquals(List.of(Duration.ofSeconds(1), Duration.ofMillis(600)), budget.getAllValues());
    }

    @Test void providerTimeoutHasAnExplicitReasonWhileTheRemainingBudgetAllowsOneSupplement() throws Exception {
        when(model.generate(anyString(), anyString()))
                .thenThrow(new IllegalStateException("request timed out", new java.net.http.HttpTimeoutException("timeout")))
                .thenReturn(claim("使用8块P100 GPU", 1, FIRST));
        var result = answer(null, () -> true);
        assertEquals("PARTIAL", result.get("status"));
        assertTrue(hasCode(result, "GENERATION_TIMEOUT"));
        verify(model, times(2)).generate(anyString(), anyString());
    }

    @Test void generationScopeAndSupplementFeedbackPointAtTheSpecificRejectedClaim() throws Exception {
        String unsupported = "在WMT 2014英语到德语翻译任务中，使用8块P100 GPU。";
        when(model.generate(anyString(), anyString())).thenReturn(claim(unsupported, 1, FIRST));
        answer(null, () -> true);
        var invocations = mockingDetails(model).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals("generate") && call.getMethod().getParameterCount() == 2).toList();
        assertTrue(invocations.getFirst().<String>getArgument(0).contains("只回答本次问题明确要求的字段"));
        String supplement = invocations.get(1).getArgument(1);
        assertTrue(supplement.contains(unsupported));
        assertTrue(supplement.contains("未支持的数字：[2014]"));
    }

    private Map<String,Object> answer(ResearchTasks.TaskContext task, java.util.function.BooleanSupplier unchanged) {
        return answering.answer("Compare GPU hardware", List.of("a", "b"), sources, comparison, "KEYWORD", task, unchanged);
    }

    private Map<String,Object> source(String paper, int label, String text) {
        return Map.of("paperId", paper, "label", label, "page", label, "sourceVersion", label == 1 ? "v1" : "v7", "text", text);
    }

    private String claim(String text, int citation, String quote) throws Exception {
        return json.writeValueAsString(Map.of("claims", List.of(Map.of("text", text, "citation", citation, "quote", quote))));
    }

    @SuppressWarnings("unchecked") private boolean hasCode(Map<String,Object> result, String code) {
        return ((List<Map<String,Object>>) result.get("claimChecks")).stream().anyMatch(check -> code.equals(check.get("code")));
    }
}
