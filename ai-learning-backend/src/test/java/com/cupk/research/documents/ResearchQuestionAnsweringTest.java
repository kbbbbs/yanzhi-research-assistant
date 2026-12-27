package com.cupk.research.documents;

import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.cupk.research.core.ResearchModel;
import com.cupk.research.core.ResearchStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Development cases reproduce the supplied v1/v7 and book evidence, not a blind evaluation set. */
class ResearchQuestionAnsweringTest {
    private static final String V1_GPU = "We trained our models on one machine with 8 NVIDIA P100 GPUs.";
    private static final String V7_GPU = "Training took 3.5 days on 8 P100 GPUs.";
    private static final String BOOK_270 = "Given one of the above methods to form batches, we can now train the network\n"
            + "parameters in the same way as for the inductive setting, dividing the labeled nodes into\n"
            + "train, test, and validation sets as desired; we have effectively converted a transductive\n"
            + "problem to an inductive one.";

    @TempDir Path directory;
    private ResearchStore store;
    private ResearchDocuments documents;
    private ResearchModel model;
    private String project;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach void setup() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        store = new ResearchStore(new JdbcTemplate(source), json, directory.toString());
        store.initialize();
        model = mock(ResearchModel.class);
        when(model.generate(anyString(), anyString(), org.mockito.ArgumentMatchers.any(java.time.Duration.class), org.mockito.ArgumentMatchers.any(java.util.function.BooleanSupplier.class)))
                .thenAnswer(call -> model.generate(call.getArgument(0), call.getArgument(1)));
        documents = new ResearchDocuments(store, model, new RuntimeModelProperties(), json, new GrobidAdapter(""));
        project = store.createProject(1, "question-answering-development-regressions").get("id").toString();
    }

    @Test void missingVersionGetsOneTargetedSupplementWithoutReplacingVerifiedAnswer() throws Exception {
        String v1 = paper("1706.03762v1", 7, V1_GPU);
        String v7 = paper("1706.03762v7", 8, V7_GPU);
        when(model.generate(anyString(), anyString()))
                .thenReturn(claim("使用8块NVIDIA P100 GPU", 1, V1_GPU))
                .thenReturn(claim("使用8块P100 GPU，耗时3.5天", 2, V7_GPU));

        var result = documents.ask(project, List.of(v1, v7), "Compare training GPU count and model for each version");

        assertEquals("ANSWERED", result.get("status"));
        assertEquals(List.of(), result.get("missingPaperIds"));
        assertTrue(result.get("answer").toString().contains(V1_GPU));
        assertTrue(result.get("answer").toString().contains(V7_GPU));
        verify(model, times(2)).generate(anyString(), anyString());
        var calls = mockingDetails(model).getInvocations().stream().filter(call -> call.getMethod().getName().equals("generate") && call.getMethod().getParameterCount() == 2).toList();
        String supplement = calls.get(1).getArgument(1);
        assertTrue(supplement.contains(V7_GPU));
        assertFalse(supplement.contains(V1_GPU), "Supplement must only contain the unanswered paper's frozen evidence");
    }

    @Test void knownVersionMetadataDoesNotBecomeAnExperimentalNumber() throws Exception {
        String paper = paper("1706.03762v7", 8, V7_GPU);
        when(model.generate(anyString(), anyString())).thenReturn(claim("v7版本使用8块P100 GPU，耗时3.5天", 1, V7_GPU));

        var result = documents.ask(project, List.of(paper), "What training GPU hardware is reported?");

        assertEquals("ANSWERED", result.get("status"));
        assertTrue(checks(result).stream().anyMatch(check -> "ACCEPTED".equals(check.get("code"))));
        verify(model, times(1)).generate(anyString(), anyString());
    }

    @Test void incorrectVersionIsRejectedEvenWhenItsDigitOccursInTheQuote() throws Exception {
        String paper = paper("1706.03762v7", 8, V7_GPU);
        when(model.generate(anyString(), anyString())).thenReturn(claim("v8版本使用8块P100 GPU", 1, V7_GPU));

        var result = documents.ask(project, List.of(paper), "What training GPU hardware is reported?");

        assertEquals("NO_EVIDENCE", result.get("status"));
        assertTrue(checks(result).stream().anyMatch(check -> "SOURCE_VERSION_MISMATCH".equals(check.get("code"))));
        verify(model, times(2)).generate(anyString(), anyString());
    }

    @Test void book270WhitespaceMatchReturnsTheExactOriginalSpan() throws Exception {
        String paper = paper("", 270, BOOK_270);
        String quote = "train, test, and validation sets as desired; we have effectively converted a transductive problem to an inductive one.";
        when(model.generate(anyString(), anyString())).thenReturn(claim("将有标签节点划分到训练、测试和验证集合，把传导式问题转为归纳式问题。", 1, quote));

        var result = documents.ask(project, List.of(paper), "Explain the transductive train test validation passage");

        assertEquals("ANSWERED", result.get("status"));
        var accepted = checks(result).stream().filter(check -> "ACCEPTED".equals(check.get("code"))).findFirst().orElseThrow();
        int start = ((Number) accepted.get("quoteStart")).intValue();
        int end = ((Number) accepted.get("quoteEnd")).intValue();
        assertEquals(BOOK_270.substring(start, end), accepted.get("quote"));
        assertTrue(accepted.get("quote").toString().contains("transductive\nproblem"));
    }

    @Test void book500CanConfirmOnlyTheAuthorsFromTheIntactSourceLine() throws Exception {
        String authors = "Lakshminarayanan, B., Pritzel, A., & Blundell, C.";
        String paper = paper("", 500, authors + "\nLeCun, Y. A., Bottou, L., Orr, G. B., & Müller,\n(2017). Simple and scalable predictive uncer-");
        when(model.generate(anyString(), anyString()))
                .thenReturn("{\"claims\":[],\"missing\":[\"无法确认完整书目\"]}")
                .thenReturn(claim("原文列出作者Lakshminarayanan、Pritzel和Blundell。", 1, authors));

        var result = documents.ask(project, List.of(paper), "参考文献中是否有Lakshminarayanan、Pritzel和Blundell合著的条目？仅确认作者。");

        assertEquals("ANSWERED", result.get("status"));
        assertTrue(checks(result).stream().anyMatch(check -> "NO_CLAIMS".equals(check.get("code"))));
        assertFalse(result.get("answer").toString().contains("2017"));
    }

    @Test void failedSupplementKeepsTheFirstVerifiedAnswerAndReportsTheFailure() throws Exception {
        String v1 = paper("1706.03762v1", 7, V1_GPU);
        String v7 = paper("1706.03762v7", 8, V7_GPU);
        when(model.generate(anyString(), anyString())).thenReturn(claim("使用8块P100 GPU", 1, V1_GPU))
                .thenThrow(new IllegalStateException("provider unavailable"));

        var result = documents.ask(project, List.of(v1, v7), "Compare training GPU hardware");

        assertEquals("PARTIAL", result.get("status"));
        assertEquals(List.of(v7), result.get("missingPaperIds"));
        assertEquals(List.of(v7), result.get("failedPaperIds"));
        assertTrue(result.get("answer").toString().contains(V1_GPU));
        assertTrue(checks(result).stream().anyMatch(check -> "GENERATION_FAILED".equals(check.get("code"))));
        verify(model, times(2)).generate(anyString(), anyString());
    }

    @Test void fabricatedNumberRemainsRejectedAfterTheBoundedSupplement() throws Exception {
        String paper = paper("1706.03762v7", 8, V7_GPU);
        when(model.generate(anyString(), anyString())).thenReturn(claim("使用999块P100 GPU", 1, V7_GPU));

        var result = documents.ask(project, List.of(paper), "What training GPU hardware is reported?");

        assertEquals("NO_EVIDENCE", result.get("status"));
        assertTrue(checks(result).stream().anyMatch(check -> "NUMBER_UNSUPPORTED".equals(check.get("code"))));
        verify(model, times(2)).generate(anyString(), anyString());
    }

    @Test void unanswerableQuestionHasAnExplicitRetrievalReasonAndNoGeneration() {
        String paper = paper("", 1, "Attention projections use queries and keys.");
        var result = documents.ask(project, List.of(paper), "volcano mineral chemistry lava");
        assertEquals("NO_EVIDENCE", result.get("status"));
        assertTrue(checks(result).stream().anyMatch(check -> "NO_RETRIEVAL_EVIDENCE".equals(check.get("code"))));
        verify(model, never()).generate(anyString(), anyString());
    }

    @Test void trustedSourceVersionChangingDuringGenerationStopsPublication() throws Exception {
        String paper = paper("1706.03762v7", 8, V7_GPU);
        when(model.generate(anyString(), anyString())).thenAnswer(call -> {
            var changed = store.get(project, "paper", paper);
            changed.put("sourceVersion", "1706.03762v9");
            store.put(project, "paper", paper, changed);
            return claim("使用8块P100 GPU", 1, V7_GPU);
        });
        var result = documents.ask(project, List.of(paper), "What training GPU hardware is reported?");
        assertEquals("NO_EVIDENCE", result.get("status"));
        assertTrue(checks(result).stream().anyMatch(check -> "SOURCE_CHANGED".equals(check.get("code"))));
        verify(model, times(1)).generate(anyString(), anyString());
    }

    @Test void secondBlockAnchorsUseCodepointsAndFallbackIsVisible() throws Exception {
        String id=paper("v1",3,"First paragraph.\n🚀 "+V1_GPU);
        var item=store.get(project,"paper",id);
        item.put("blocks",List.of(Map.of("id","source-block-3","page",3,"text","First paragraph."),
                Map.of("id","second","page",3,"text","🚀 "+V1_GPU)));
        store.put(project,"paper",id,item);
        var chunk=store.list(project,"chunk").getFirst();
        chunk.put("sourceBlockIds",List.of("source-block-3","second"));
        store.put(project,"chunk",chunk.get("id").toString(),chunk);
        when(model.embeddingConfigured()).thenReturn(true);
        when(model.embed(anyList())).thenThrow(new IllegalStateException("unavailable"));
        when(model.generate(anyString(),anyString())).thenReturn(claim("使用8块NVIDIA P100 GPU",1,V1_GPU));
        var result=documents.ask(project,List.of(id),"What GPU hardware was used for training?");
        assertEquals("KEYWORD",result.get("actualMode"));
        assertFalse(((List<?>)result.get("retrievalWarnings")).isEmpty());
        assertEquals(List.of(id),result.get("hitPaperIds"));
        assertEquals(List.of(id),result.get("supportedPaperIds"));
        var check=checks(result).stream().filter(v->Boolean.TRUE.equals(v.get("accepted"))).findFirst().orElseThrow();
        var anchor=(Map<?,?>)check.get("anchor");
        assertEquals("second",anchor.get("blockId"));
        assertEquals(2,anchor.get("start"));
        assertEquals(2+V1_GPU.length(),anchor.get("end"));
        assertEquals(true,check.get("adoptable"));
    }

    @Test void failedPaperAndNoSearchHitRemainDistinct() throws Exception {
        String a=paper("v1",1,"First paper about fish population.");
        String b=paper("v2",2,V1_GPU);
        var failed=store.get(project,"paper",b);failed.put("status","FAILED");
        store.put(project,"paper",b,failed);
        var result=documents.ask(project,List.of(a,b),"Which P100 GPUs?");
        assertEquals(List.of(b),result.get("failedPaperIds"));
        assertEquals(List.of(),result.get("hitPaperIds"));
        assertEquals(List.of(),result.get("supportedPaperIds"));
        verify(model,never()).generate(anyString(),anyString());
    }

    @Test void hardwareCountsAreNotEvidenceOfProcurementCost() throws Exception {
        String id=paper("v1",7,V1_GPU);
        when(model.generate(anyString(),anyString())).thenReturn(claim("训练使用8张P100 GPU",1,V1_GPU));
        var result=documents.ask(project,List.of(id),"训练用 GPU 的采购价格是多少钱？");
        assertEquals("NO_EVIDENCE",result.get("status"));
        assertEquals(List.of(id),result.get("hitPaperIds"),"retrieved hardware is a hit even when it does not support a price");
        assertEquals(List.of(),result.get("supportedPaperIds"));
        assertTrue(checks(result).stream().anyMatch(c->"PRICE_NOT_SUPPORTED".equals(c.get("code"))));
        assertTrue(checks(result).stream().noneMatch(c->Boolean.TRUE.equals(c.get("accepted"))));
    }

    @Test void actualGpuPurchaseAmountCanBeReported() throws Exception {
        String original="The purchase price of the GPU was 800 USD.";
        String id=paper("v1",7,original);
        when(model.generate(anyString(),anyString())).thenReturn(claim(original,1,original));
        assertEquals("ANSWERED",documents.ask(project,List.of(id),"What was the GPU purchase price?").get("status"));
    }

    @Test void duplicateOrOversizedQuestionsAreRejectedBeforeRetrieval() {
        String id=paper("v1",1,V1_GPU);
        assertThrows(IllegalArgumentException.class,()->documents.ask(project,List.of(id,id),"GPU"));
        assertThrows(IllegalArgumentException.class,()->documents.ask(project,List.of(id),"a".repeat(4001)));
        assertThrows(IllegalArgumentException.class,()->documents.ask(project,List.of(id),"  "));
    }

    private String paper(String version, int page, String text) {
        var paper = store.put(project, "paper", null, Map.of("title", "Source " + version, "sourceVersion", version,
                "status", "READY", "indexVersion", "fixed", "sha256", UUID.randomUUID().toString(), "parseRevision", 2, "documentVersion", 1));
        String id = paper.get("id").toString();
        store.put(project, "chunk", null, Map.of("paperId", id, "indexVersion", "fixed", "page", page,
                "blockId", "source-block-" + page, "type", "paragraph", "text", text));
        return id;
    }

    private String claim(String text, int citation, String quote) throws Exception {
        return json.writeValueAsString(Map.of("claims", List.of(Map.of("text", text, "citation", citation, "quote", quote))));
    }

    @SuppressWarnings("unchecked") private List<Map<String,Object>> checks(Map<String,Object> result) {
        assertInstanceOf(List.class, result.get("claimChecks"), "Every result must expose deterministic claim decisions");
        return (List<Map<String,Object>>) result.get("claimChecks");
    }
}
