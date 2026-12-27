package com.cupk.research.core;

import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class ResearchDiscoveryTest {
    @Test void exactTitleQueriesAndScheduledQueriesUseDistinctArxivSorts() {
        var discovery = new ResearchDiscovery();
        String title = java.net.URLDecoder.decode(discovery.queryUri("Attention Is All You Need", true, false).toString(), StandardCharsets.UTF_8);
        assertTrue(title.contains("ti:\"Attention Is All You Need\""));
        assertTrue(title.contains("sortBy=relevance"));
        assertTrue(discovery.queryUri("attention", false, true).toString().contains("sortBy=submittedDate"));
    }
    @Test void parsesMetadataAndRejectsExternalEntityPayloads() throws Exception {
        var discovery = new ResearchDiscovery();
        var papers = discovery.parseAtom(("<feed xmlns='http://www.w3.org/2005/Atom'><entry><id>http://arxiv.org/abs/1706.03762v7</id><title>Attention Is All You Need</title><author><name>Author</name></author></entry></feed>").getBytes(StandardCharsets.UTF_8));
        assertEquals("1706.03762v7", papers.getFirst().get("arxivId"));
        assertTrue(papers.getFirst().get("pdfUrl").toString().contains("/pdf/"));
        assertEquals("https://arxiv.org/pdf/1706.03762v7", papers.getFirst().get("pdfUrl"));
        assertThrows(Exception.class, () -> discovery.parseAtom("<!DOCTYPE feed [<!ENTITY x SYSTEM 'file:///private'>]><feed>&x;</feed>".getBytes(StandardCharsets.UTF_8)));
    }

    @Test void downloadsRejectPrivateAddressesAndCredentials() {
        var discovery = new ResearchDiscovery();
        for (String uri : new String[]{"https://127.0.0.1/file", "https://192.168.1.1/file", "https://user:password@example.org/paper.pdf", "file:///private", "http://example.org/file"})
            assertThrows(Exception.class, () -> discovery.validateRemote(URI.create(uri)));
    }

    @Test void stalledResponseBodyExpiresAndClosesWithoutPublishingTruncatedContent() throws Exception {
        var closed = new CountDownLatch(1);
        var upstream = new InputStream() {
            @Override public int read() throws java.io.IOException {
                try { closed.await(); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new java.io.IOException(failure); }
                return -1;
            }
            @Override public void close() { closed.countDown(); }
        };
        try (var stream = new ResearchDownloadStream(upstream, Duration.ofMillis(80))) {
            assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                    assertThrows(SocketTimeoutException.class, () -> stream.readNBytes(1024)));
            assertTrue(closed.await(1, TimeUnit.SECONDS));
        }
    }

    @Test void completeResponseBodyRetainsExactBytesAndEndOfStream() throws Exception {
        byte[] original = "A complete original PDF response".getBytes(StandardCharsets.UTF_8);
        try (var stream = new ResearchDownloadStream(new java.io.ByteArrayInputStream(original), Duration.ofSeconds(2))) {
            assertArrayEquals(original, stream.readAllBytes());
            assertEquals(-1, stream.read());
        }
    }

    @Test void deadlineUnblocksActualHttpClientAfterHeadersArrive() throws Exception {
        var release = new CountDownLatch(1);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/paper", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                output.flush();
                try { release.await(3, TimeUnit.SECONDS); }
                catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
            }
        });
        server.start();
        try {
            var request = java.net.http.HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/paper"))
                    .timeout(Duration.ofSeconds(2)).build();
            var response = java.net.http.HttpClient.newHttpClient().send(request, java.net.http.HttpResponse.BodyHandlers.ofInputStream());
            try (var stream = new ResearchDownloadStream(response.body(), Duration.ofMillis(80))) {
                assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                        assertThrows(SocketTimeoutException.class, () -> stream.readNBytes(1024)));
            }
        } finally { release.countDown(); server.stop(0); }
    }
}
