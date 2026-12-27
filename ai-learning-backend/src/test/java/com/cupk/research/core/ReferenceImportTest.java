package com.cupk.research.core;

import com.cupk.research.documents.ResearchDocuments;
import java.util.*;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ReferenceImportTest {
    private final ResearchStore store=mock(ResearchStore.class);
    private final ResearchDiscovery discovery=mock(ResearchDiscovery.class);
    private final ResearchTasks.TaskContext context=mock(ResearchTasks.TaskContext.class);
    private final ResearchDocuments documents=mock(ResearchDocuments.class);
    private BiFunction<ResearchTasks.TaskContext,Map<String,Object>,Map<String,Object>> action;
    private final Map<String,Object> paper=new LinkedHashMap<>(Map.of("id","a","revision",6,"documentVersion",1,"parseRevision",2,
            "status","READY","blocks",List.of(Map.of("id","b","text","We use [1].")),
            "citationMarkers",List.of(Map.of("label","1","blockId","b")),
            "references",List.of(Map.of("id","skip","label","1","title","Unchecked method"),
                    Map.of("id","kept","label","2","doi","10.1000/abc","raw","Existing"),
                    Map.of("id","weak","label","3","title","Selected bibliography"))));

    ReferenceImportTest() {
        var tasks=mock(ResearchTasks.class);
        doAnswer(i->{action=i.getArgument(1);return null;}).when(tasks).register(eq("reference_import"),any());
        new ResearchOperations(store,tasks,documents,null,discovery,null,null,null).register();
        when(context.projectId()).thenReturn("P");
        when(store.get("P","paper","a")).thenReturn(paper);
        when(store.put(eq("P"),eq("bibliography"),any(),anyMap())).thenAnswer(i->i.getArgument(3));
    }
    private Map<String,Object> request(String... ids) {
        return new LinkedHashMap<>(Map.of("paperId","a","documentVersion",1,"parseRevision",2,"paperRevision",6,
                "confirmed",true,"referenceIds",List.of(ids),"maxPapers",5));
    }

    @Test void explicitIdentifiersUseCanonicalUrlsAndNeverSendRawBibliographyAsTitle() throws Exception {
        paper.put("references",List.of(
                Map.of("id","base","raw","Author et al. https: //arxiv.org/abs/1702.00783.","arxivId","1702.00783"),
                Map.of("id","edition","raw","A paper, arXiv:1706.03762v1.","arxivId","1706.03762v1"),
                Map.of("id","unknown","raw","Table measurement 1702.00783","arxivId","1702.00783")));
        when(discovery.open(anyString())).thenThrow(new java.io.IOException("offline"));
        var result=action.apply(context,request("base","edition","unknown"));
        assertEquals(3,((List<?>)result.get("missing")).size());
        verify(discovery).open("https://arxiv.org/pdf/1702.00783");
        verify(discovery).open("https://arxiv.org/pdf/1706.03762v1");
        verifyNoMoreInteractions(discovery);
        verifyNoInteractions(documents);
    }

    @Test void neverGuessIdentifiersFromAmbiguousOrMismatchedReferenceText() {
        paper.put("references",List.of(
                Map.of("id","other","raw","arXiv:1706.03762v1","arxivId","1702.00783"),
                Map.of("id","ambiguous","raw","arXiv:1702.00783 and arXiv:1706.03762","arxivId","1702.00783")));
        var result=action.apply(context,request("other","ambiguous"));
        assertEquals(2,((List<?>)result.get("missing")).size());
        verifyNoInteractions(discovery,documents);
    }

    @Test void reusesOnlyAPreviouslyFetchedUnversionedSourceBeforeNetworkAndReportsPartialParsing() {
        paper.put("references",List.of(Map.of("id","base","raw","https://arxiv.org/abs/1702.00783.","arxivId","1702.00783")));
        var downloaded=Map.<String,Object>of("id","previous","arxivId","1702.00783","sourceVersion","1702.00783v2",
                "sourceUrl","https://arxiv.org/pdf/1702.00783","status","PARTIAL");
        assertFalse(ResearchOperations.sameSource(downloaded,Map.of("arxivId","1702.00783v1")));
        assertFalse(ResearchOperations.sameSource(Map.of("sourceVersion","1702.00783v1"),Map.of("arxivId","1702.00783")));
        when(store.listPaperSummaries("P")).thenReturn(List.of(downloaded));
        var result=action.apply(context,request("base"));
        verifyNoInteractions(discovery,documents);
        assertEquals("PARTIAL",result.get("status"));
        assertTrue(((List<?>)result.get("missing")).isEmpty());
        var row=(Map<?,?>)((List<?>)result.get("papers")).getFirst();
        assertEquals("ALREADY_IN_LIBRARY",row.get("acquisition"));
        assertEquals("PARTIAL",row.get("status"));
    }

    @Test void onlyConfirmedRowsCanSearchAndExistingCopiesAreReused() {
        when(store.listPaperSummaries("P")).thenReturn(List.of(Map.of("id","known","doi","https://doi.org/10.1000/ABC","status","READY")));
        when(discovery.searchExactTitle("Selected bibliography")).thenReturn(Map.of("papers",List.of()));
        var result=action.apply(context,request("weak","kept"));
        assertEquals("PARTIAL",result.get("status"));
        var imported=(List<?>)result.get("papers");
        assertEquals(1,imported.size());
        var kept=(Map<?,?>)imported.getFirst();
        assertEquals("known",kept.get("id"));
        assertEquals("kept",kept.get("referenceId"));
        assertEquals("ALREADY_IN_LIBRARY",kept.get("acquisition"));
        var missing=(List<?>)result.get("missing");
        assertEquals(1,missing.size());
        assertEquals("weak",((Map<?,?>)((Map<?,?>)missing.getFirst()).get("reference")).get("id"));
        verify(discovery).searchExactTitle("Selected bibliography");
        verifyNoMoreInteractions(discovery);
        verifyNoInteractions(documents);
        verify(store,never()).put(eq("P"),eq("task"),any(),anyMap());
    }

    @Test void workerChecksAllIdsAndVersionAgainBeforeAnyAccess() {
        for(var input:List.of(request("skip","foreign"),request("skip","skip"),request()))
            assertThrows(VerificationProblem.class,()->action.apply(context,input));
        paper.put("revision",7);
        assertThrows(VerificationProblem.class,()->action.apply(context,request("skip")));
        verifyNoInteractions(discovery,documents);
    }

    @Test void aChangeDuringABatchStopsSubsequentRequests() {
        when(discovery.searchExactTitle("Unchecked method")).thenAnswer(i->{
            paper.put("parseRevision",3);
            return Map.of("papers",List.of());
        });
        assertThrows(VerificationProblem.class,()->action.apply(context,request("skip","weak")));
        verify(discovery).searchExactTitle("Unchecked method");
        verifyNoMoreInteractions(discovery);
    }

    @Test void exactPrintedTitleIsLookedUpButWrongEditionsAreNeverDownloaded() throws Exception {
        String printed="Lee. Dense estimation methods. 2023.";
        paper.put("references",List.of(Map.of("id","r1","title",printed,"raw",printed),
                Map.of("id","r2","title","A study","arxivId","1706.03762v1")));
        when(discovery.searchExactTitle("Dense estimation methods")).thenReturn(Map.of("papers",List.of()));
        when(discovery.searchExactTitle("A study")).thenReturn(Map.of("papers",List.of(
                Map.of("title","A study","pdfUrl","https://arxiv.org/pdf/1706.03762v7","arxivId","1706.03762v7"))));
        var result=action.apply(context,request("r1","r2"));
        verify(discovery).searchExactTitle("Dense estimation methods");
        verify(discovery,never()).open(anyString());
        assertEquals(2,((List<?>)result.get("missing")).size());
        verifyNoInteractions(documents);
    }

    @Test void aChangeWhileMatchingAnExactTitlePreventsTheDownload() throws Exception {
        when(discovery.searchExactTitle("Selected bibliography")).thenAnswer(i->{
            paper.put("revision",7);
            return Map.of("papers",List.of(Map.of("title","Selected bibliography","pdfUrl","https://example.org/paper.pdf")));
        });
        assertThrows(VerificationProblem.class,()->action.apply(context,request("weak")));
        verify(discovery,never()).open(anyString());
        verifyNoInteractions(documents);
    }
}
