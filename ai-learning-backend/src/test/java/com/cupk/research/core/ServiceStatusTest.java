package com.cupk.research.core;

import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ServiceStatusTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void exposesOnlyConfigurationAndTimesWithNoEndpointOrModelText() throws Exception {
        var props = new RuntimeModelProperties();
        props.getOcr().setEnabled(false);
        props.getGeneration().setModel("INTERNAL_IDENTIFIER");
        props.getGeneration().setBaseUrl("https://fixture.invalid/v1");
        props.getGeneration().setApiKey("fixture-value");
        var model = new ResearchModel(props, JSON);
        var reply = model.capabilities();
        assertEquals(Set.of("generation", "planning", "embedding", "ocr", "chart"), reply.keySet());
        assertEquals("CONFIGURED_UNVERIFIED", state(reply, "generation").get("status"));
        assertEquals("UNVERIFIED", state(reply, "generation").get("availability"));
        assertEquals("MODEL_DISABLED", state(reply, "ocr").get("status"));
        assertEquals("UNAVAILABLE", state(reply, "embedding").get("availability"));
        for (String role : reply.keySet()) {
            var row = state(reply, role);
            assertEquals(Set.of("status", "availability", "checkedAt"), row.keySet());
            assertNotNull(Instant.parse(row.get("checkedAt").toString()));
        }
        String view = JSON.writeValueAsString(reply);
        assertFalse(view.contains("INTERNAL_IDENTIFIER") || view.contains("fixture"));
    }

    @Test void rendersRecentSuccessFailureAndRecoveryOnlyAfterActualCalls() throws Exception {
        var calls = new AtomicInteger();
        var local = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        local.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            boolean fail = calls.incrementAndGet() == 1;
            var body = (fail ? "private-response-text" : "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(fail ? 503 : 200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        local.start();
        try {
            var props = new RuntimeModelProperties();
            props.getGeneration().setModel("testing");
            props.setPlanning(props.getGeneration());
            props.getGeneration().setApiKey("fixture-value");
            props.getGeneration().setBaseUrl("http://127.0.0.1:" + local.getAddress().getPort());
            var model = new ResearchModel(props, JSON);
            assertEquals("UNVERIFIED", state(model.capabilities(), "generation").get("availability"));
            assertThrows(CancellationException.class, () -> model.generate("input", "note", Duration.ofSeconds(2), () -> true));
            assertEquals(0, calls.get());
            assertThrows(IllegalStateException.class, () -> model.generate("private-input", "private-source"));
            var failed = model.capabilities();
            assertEquals("UNVERIFIED", state(failed, "planning").get("availability"));
            assertEquals("RECENT_FAILURE", state(failed, "generation").get("availability"));
            assertFalse(JSON.writeValueAsString(failed).contains("private-"));
            assertNotNull(Instant.parse(state(failed, "generation").get("observedAt").toString()));
            assertEquals("ok", model.generate("prompt", "note"));
            assertEquals("RECENT_SUCCESS", state(model.capabilities(), "generation").get("availability"));
            assertEquals("CONFIGURED_UNVERIFIED", state(model.capabilities(), "generation").get("status"));
            assertEquals("UNVERIFIED", state(model.capabilities(), "planning").get("availability"));
            assertEquals("ok", model.plan("prompt", "note"));
            assertEquals("RECENT_SUCCESS", state(model.capabilities(), "planning").get("availability"));
            assertEquals(3, calls.get());
        } finally { local.stop(0); }
    }

    @Test void staleObservationsNeverOverrideMissingOrDisabledConfiguration(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        var props = new RuntimeModelProperties();
        var chart = java.nio.file.Files.createFile(dir.resolve("worker.py"));
        var interpreter = ProcessHandle.current().info().command().orElseThrow();
        var service = new ServiceAvailability();
        service.observed("chart", true);
        service.observed("ocr", true);
        props.getOcr().setEnabled(false);
        var now = Instant.now();
        var current = service.snapshot(props, interpreter, chart.toString(), now);
        assertEquals("RECENT_SUCCESS", state(current, "chart").get("availability"));
        assertEquals("UNAVAILABLE", state(current, "ocr").get("availability"));
        var later = service.snapshot(props, interpreter, chart.toString(), now.plus(Duration.ofHours(1)));
        assertEquals("STALE", state(later, "chart").get("availability"));
        var broken = service.snapshot(props, interpreter, chart + ".missing", now);
        assertEquals("CHART_MISSING", state(broken, "chart").get("status"));
        assertFalse(JSON.writeValueAsString(current).contains("worker.py"));
        assertEquals("CHART_MISSING", state(service.snapshot(props, dir.resolve("absent").toString(),
                chart.toString(), now), "chart").get("status"));
    }

    @Test void ocrAndEmbeddingObserveRealRequestsSeparately() throws Exception {
        var calls = new AtomicInteger();
        var local = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        local.createContext("/v1/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            var vector = exchange.getRequestURI().getPath().endsWith("embeddings");
            var body = (vector ? "{\"data\":[{\"index\":0,\"embedding\":[1,0]}]}"
                    : "{\"choices\":[{\"message\":{\"content\":\"ocr-text\"}}]}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(calls.incrementAndGet() == 1 ? 503 : 200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        local.start();
        try {
            var props = new RuntimeModelProperties();
            for (var endpoint : java.util.List.of(props.getOcr(), props.getEmbedding())) {
                endpoint.setBaseUrl("http://127.0.0.1:" + local.getAddress().getPort());
                endpoint.setModel("fixture");
                endpoint.setApiKey("fixture-value");
            }
            var model = new ResearchModel(props, JSON);
            var documents = new com.cupk.research.documents.ResearchDocuments(null, model, props, JSON,
                    new com.cupk.research.documents.GrobidAdapter(""));
            assertThrows(com.cupk.aiacademy.model.ModelInvocationException.class,
                    () -> documents.recognizeDocument(new byte[]{1,2,3}));
            assertEquals("RECENT_FAILURE", state(model.capabilities(), "ocr").get("availability"));
            assertEquals("UNVERIFIED", state(model.capabilities(), "embedding").get("availability"));
            assertEquals(1, model.embed(java.util.List.of("input")).size());
            assertEquals("RECENT_SUCCESS", state(model.capabilities(), "embedding").get("availability"));
            assertEquals("ocr-text", documents.recognizeDocument(new byte[]{4,5,6}).rawText());
            assertEquals("RECENT_SUCCESS", state(model.capabilities(), "ocr").get("availability"));
            assertEquals(3, calls.get());
        } finally { local.stop(0); }
    }

    @Test void missingInterpreterRecordsAFailureButRejectedFieldsDoNot(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        var script = java.nio.file.Files.createFile(dir.resolve("worker.py"));
        var store = org.mockito.Mockito.mock(ResearchStore.class);
        var model = org.mockito.Mockito.mock(ResearchModel.class);
        org.mockito.Mockito.when(store.file("project", "csv")).thenReturn(dir.resolve("source.csv"));
        var analysis = new com.cupk.research.analysis.ResearchAnalysis(store, model,
                dir.resolve("missing-program").toString(), script.toString());
        assertThrows(IllegalArgumentException.class,
                () -> analysis.chart("project", "csv", Map.of("verified", true)));
        org.mockito.Mockito.verifyNoInteractions(model);
        assertThrows(IllegalStateException.class,
                () -> analysis.chart("project", "csv", Map.of("kind","line","x","x","y",java.util.List.of("y"))));
        org.mockito.Mockito.verify(model).observedChart(false);
    }

    private static Map<?, ?> state(Map<String, Object> reply, String role) {
        return (Map<?, ?>) reply.get(role);
    }
}
