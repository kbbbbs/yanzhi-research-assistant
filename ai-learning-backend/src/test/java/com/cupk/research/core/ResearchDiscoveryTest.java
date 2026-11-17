package com.cupk.research.core;

import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.charset.StandardCharsets;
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
}
