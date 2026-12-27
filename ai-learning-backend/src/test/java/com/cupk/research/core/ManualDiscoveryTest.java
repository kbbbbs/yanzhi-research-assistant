package com.cupk.research.core;

import com.cupk.research.documents.ResearchDocuments;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ManualDiscoveryTest {
    private final ResearchStore store=mock(ResearchStore.class);
    private final ResearchDiscovery discovery=mock(ResearchDiscovery.class);
    private final ResearchTasks.TaskContext context=mock(ResearchTasks.TaskContext.class);
    private final ResearchDocuments documents=mock(ResearchDocuments.class);
    private BiFunction<ResearchTasks.TaskContext,Map<String,Object>,Map<String,Object>> action;

    ManualDiscoveryTest() {
        var tasks=mock(ResearchTasks.class);
        doAnswer(i->{action=i.getArgument(1);return null;}).when(tasks).register(eq("import"),any());
        new ResearchOperations(store,tasks,documents,null,discovery,null,null,null).register();
        when(context.projectId()).thenReturn("P");
        when(store.put(eq("P"),eq("bibliography"),any(),anyMap())).thenAnswer(i->i.getArgument(3));
    }

    @Test void feedIsCappedAndSpoofedIdentifiersAreRejected() throws Exception {
        var real=new ResearchDiscovery();
        String entry="<entry><id>https://arxiv.org/abs/1706.03762v7</id><title>A</title></entry>";
        String feed="<feed xmlns='http://www.w3.org/2005/Atom'>"+entry.repeat(25)+"</feed>";
        assertEquals(20,real.parseAtom(feed.getBytes(StandardCharsets.UTF_8)).size());
        assertThrows(Exception.class,()->real.parseAtom(feed.replace("arxiv.org","notarxiv.org").getBytes(StandardCharsets.UTF_8)));
    }

    @Test void providerAccessAndRateLimitsDoNotLeakRequestsOrTriggerFallbacks() {
        var requests=new ArrayList<URI>();
        var source=new ResearchDiscovery(){
            @Override byte[] metadata(URI uri) throws Exception {
                requests.add(uri);
                if(requests.size()==3)throw new java.io.IOException("sensitive request: "+uri);
                throw new SourceStatus(requests.size()==1?429:403);
            }
        };
        var limited=source.search("alpha","semantic_scholar");
        assertEquals("RATE_LIMITED",limited.get("errorCode"));
        assertTrue(limited.get("errors").toString().contains("限流"));
        assertEquals("ACCESS_DENIED",source.search("beta","arxiv").get("errorCode"));
        var failed=source.search("private","openalex");
        assertEquals("UNAVAILABLE",failed.get("errorCode"));
        assertFalse(failed.toString().contains("private"));
        assertEquals(3,requests.size());
    }

    @Test void threeDistinctSourcesOneRequestEachIncludingEmptyAndFailure() {
        var requests=new ArrayList<URI>();
        var source=new ResearchDiscovery(){
            @Override byte[] metadata(URI uri) throws Exception {
                requests.add(uri);
                if(requests.size()>3) throw new java.net.SocketTimeoutException();
                String body=switch(uri.getHost()) {
                    case "export.arxiv.org" -> "<feed xmlns='http://www.w3.org/2005/Atom'/>";
                    case "api.openalex.org" -> """
                        {"results":[{"id":"A","title":"Alpha","publication_year":2024,"doi":"https://doi.org/10.1/test",
                        "authorships":[{"author":{"display_name":"Li"}}],"best_oa_location":{"pdf_url":"https://example.org/a.pdf"},
                        "abstract_inverted_index":{"Attention":[1],"Local":[0]}}]}
                        """;
                    case "api.semanticscholar.org" -> """
                        {"data":[{"paperId":"S","title":"Semantic","openAccessPdf":{"url":"https://127.0.0.1/x"},
                        "externalIds":{"DOI":"10.1/metadata"},"authors":[{"name":"Wang"}]}]}
                        """;
                    default -> throw new AssertionError(uri);
                };
                return body.getBytes(StandardCharsets.UTF_8);
            }
        };
        var empty=source.search("A & B","arxiv");
        assertEquals(List.of(),empty.get("papers"));
        assertEquals(List.of(),empty.get("errors"));
        var alex=(Map<?,?>)((List<?>)source.search("A & B","openalex").get("papers")).getFirst();
        assertEquals("10.1/test",alex.get("doi"));
        assertEquals("Local Attention",alex.get("abstract"));
        assertEquals("https://example.org/a.pdf",alex.get("pdfUrl"));
        var semantic=(Map<?,?>)((List<?>)source.search("A & B","semantic_scholar").get("papers")).getFirst();
        assertEquals(List.of("Wang"),semantic.get("authors"));
        assertEquals("",semantic.get("pdfUrl"));
        var failed=source.search("A & B","openalex");
        assertEquals(List.of("openalex"),failed.get("failedSources"));
        assertFalse(((List<?>)failed.get("errors")).isEmpty());
        assertEquals("TIMEOUT",failed.get("errorCode"));
        assertTrue(failed.get("errors").toString().contains("超时"));
        assertEquals(4,requests.size());
        assertTrue(requests.stream().allMatch(uri->uri.getRawQuery().contains("%26")));
    }

    @Test void titleFallbackMustNotConflateDistinctFormulaeAndMustPreserveBibliography() throws Exception {
        var input=Map.<String,Object>of("source","openalex","title","A+B","authors",List.of("Li"),"year",2023);
        when(discovery.searchExactTitle("A+B")).thenReturn(Map.of("papers",List.of(
                Map.of("title","A-B","pdfUrl","https://arxiv.org/pdf/1706.03762v7"))));
        var result=action.apply(context,input);
        assertEquals("METADATA_ONLY",result.get("acquisition"));
        assertEquals("PARTIAL",result.get("status"));
        verify(discovery,never()).open(anyString());
        verify(store).put(eq("P"),eq("bibliography"),any(),argThat(row -> row.entrySet().containsAll(input.entrySet())));
        verifyNoInteractions(documents);
    }

    @Test void retryDoesNotDownloadOrReparseAnExistingOriginal() throws Exception {
        var input=Map.<String,Object>of("title","A","pdfUrl","https://arxiv.org/pdf/1706.03762v7");
        var existing=Map.<String,Object>of("id","a","status","READY","sourceUrl",input.get("pdfUrl"));
        when(store.list("P","paper")).thenReturn(List.of(existing));
        when(store.listPaperSummaries("P")).thenReturn(List.of(existing));
        when(store.get("P","paper","a")).thenReturn(existing);
        var result=action.apply(context,input);
        assertEquals("a",result.get("id"));
        assertEquals("ALREADY_IN_LIBRARY",result.get("acquisition"));
        verifyNoInteractions(documents,discovery);
    }

    @Test void nativeVersionIsMatchedBeforeNetworkWithoutMergingOtherVersions() {
        var original=Map.<String,Object>of("sourceVersion","1706.03762v7");
        assertTrue(ResearchOperations.sameSource(original,Map.of("arxivId","1706.03762v7")));
        assertTrue(ResearchOperations.sameSource(original,Map.of("pdfUrl","https://arxiv.org/pdf/1706.03762v7.pdf")));
        assertFalse(ResearchOperations.sameSource(original,Map.of("arxivId","1706.03762v1")));
        assertFalse(ResearchOperations.sameSource(original,Map.of("title","1706.03762v7")));
    }

    @Test void downloadedOpenCopyAndDuplicateReviewStaySeparateFromVerification() throws Exception {
        String url="https://arxiv.org/pdf/1706.03762v7";
        var stream=new java.io.ByteArrayInputStream(new byte[0]);
        var paper=new LinkedHashMap<String,Object>(Map.of("id","copy","status","UPLOADED"));
        when(discovery.open(url)).thenReturn(stream);
        when(documents.upload("P","paper.pdf",stream)).thenReturn(paper);
        when(store.put(eq("P"),eq("paper"),eq("copy"),anyMap())).thenAnswer(i->i.getArgument(3));
        when(documents.parse("P","copy",context)).thenReturn(Map.of("id","copy","status","READY",
                "duplicateCandidates",List.of(Map.of("paperId","v1"))));
        var result=action.apply(context,Map.of("title","A","source","arxiv","pdfUrl",url,"arxivId","1706.03762v7"));
        assertEquals("DUPLICATE_REVIEW",result.get("acquisition"));
        assertEquals("copy",result.get("id"));
        assertEquals(url,paper.get("sourceUrl"));
        verify(discovery).open(url);
        verifyNoMoreInteractions(discovery);
        verify(store,never()).put(eq("P"),eq("task"),any(),anyMap());
    }

    @Test void sourceFailureKeepsMetadataAndNeverTouchesVerificationGrants() throws Exception {
        String url="https://arxiv.org/pdf/1706.03762v7";
        when(discovery.open(url)).thenThrow(new java.net.SocketTimeoutException());
        var result=action.apply(context,Map.of("pdfUrl",url,"title","A","source","arxiv"));
        assertEquals("METADATA_ONLY",result.get("acquisition"));
        assertEquals("SOURCE_FAILED",result.get("reason"));
        verify(store).put(eq("P"),eq("bibliography"),any(),anyMap());
        verify(store,never()).put(eq("P"),eq("task"),any(),anyMap());
        verifyNoInteractions(documents);
    }
}
