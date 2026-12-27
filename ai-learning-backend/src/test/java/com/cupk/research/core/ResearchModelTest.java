package com.cupk.research.core;

import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ResearchModelTest {
    @Test void sharedGenerationBudgetIncludesAStalledResponseBody() throws Exception {
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                output.flush();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
            }
        });
        server.start();
        try {
            var model = new ResearchModel(configured(server), new ObjectMapper());
            var failure = assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                    assertThrows(IllegalStateException.class, () ->
                            model.generate("Reply", "Source", Duration.ofMillis(300), () -> false)));
            assertTrue(failure.getMessage().contains("超时"));
        } finally { release.countDown(); server.stop(0); }
    }

    @Test void cancellationReleasesCallsWhileWaitingForHeadersAndBody() throws Exception {
        for (boolean sendHeaders : new boolean[]{false, true}) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var cancelled = new AtomicBoolean();
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/chat/completions", exchange -> {
                exchange.getRequestBody().readAllBytes();
                if (sendHeaders) exchange.sendResponseHeaders(200, 0);
                entered.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
                exchange.close();
            });
            server.start();
            try (var worker = Executors.newSingleThreadExecutor()) {
                var model = new ResearchModel(configured(server), new ObjectMapper());
                var future = worker.submit(() -> model.generate("Reply", "Source", Duration.ofSeconds(4), cancelled::get));
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                cancelled.set(true);
                var failure = assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                        assertThrows(ExecutionException.class, () -> future.get(2, TimeUnit.SECONDS)));
                assertInstanceOf(CancellationException.class, failure.getCause());
            } finally { release.countDown(); server.stop(0); }
        }
    }

    @Test void deepseekInteractiveModeIsExplicitAndProviderSpecific() {
        var properties = new RuntimeModelProperties();
        var endpoint = properties.getGeneration();
        endpoint.setBaseUrl("https://api.deepseek.com/v1");
        endpoint.setModel("deepseek-v4-pro");
        var model = new ResearchModel(properties, new ObjectMapper());
        var payload = model.requestPayload(endpoint, "Summarize", "Source");
        assertEquals("deepseek-v4-pro", payload.get("model"));
        assertEquals(java.util.Map.of("type", "disabled"), payload.get("thinking"));
        org.springframework.test.util.ReflectionTestUtils.setField(model, "deepseekThinking", true);
        assertEquals(java.util.Map.of("type", "enabled"), model.requestPayload(endpoint, "Summarize", "Source").get("thinking"));
        endpoint.setBaseUrl("https://another-provider.example/v1");
        assertFalse(model.requestPayload(endpoint, "Summarize", "Source").containsKey("thinking"));
    }

    @Test void generationBodyDeadlineReleasesStalledProviderAfterResponseHeaders() throws Exception {
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                output.flush();
                try { release.await(25, TimeUnit.SECONDS); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
            }
        });
        server.start();
        try {
            var properties = configured(server);
            var model = new ResearchModel(properties, new ObjectMapper());
            var failure = assertTimeoutPreemptively(Duration.ofSeconds(13), () ->
                    assertThrows(IllegalStateException.class, () -> model.generate("Reply with a fact", "Source")));
            assertInstanceOf(SocketTimeoutException.class, failure.getCause());
        } finally { release.countDown(); server.stop(0); }
    }

    @Test void completeProviderResponsesRemainUsableForGenerationAndPlanning() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] response = "{\"choices\":[{\"message\":{\"content\":\"可核对的结果\"}}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            try (var output = exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        try {
            var properties = configured(server);
            properties.setPlanning(properties.getGeneration());
            var model = new ResearchModel(properties, new ObjectMapper());
            assertEquals("可核对的结果", model.generate("Summarize", "Source"));
            assertEquals("可核对的结果", model.plan("Plan", "Source"));
        } finally { server.stop(0); }
    }

    private RuntimeModelProperties configured(HttpServer server) {
        var properties = new RuntimeModelProperties();
        properties.getGeneration().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.getGeneration().setApiKey("local-test-fixture");
        properties.getGeneration().setModel("deepseek-chat");
        properties.getGeneration().setTimeoutSeconds(10);
        return properties;
    }
}
