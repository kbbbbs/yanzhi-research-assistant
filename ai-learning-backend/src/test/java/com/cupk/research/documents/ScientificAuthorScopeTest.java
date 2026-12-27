package com.cupk.research.documents;

import com.cupk.research.core.ResearchModel;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.*;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ScientificAuthorScopeTest {
    private static final String ACTUAL_QUESTION = "这本书的参考文献中是否有Lakshminarayanan、Pritzel和Blundell合著的文献条目？只回答能从原文确认的作者信息并给出处。";
    private static final String ACTUAL_QUOTE = "Lakshminarayanan, B., Pritzel, A., & Blundell, C.\n"
            + "(2017). Simple and scalable predictive uncer-\ntainty estimation using deep ensembles. Neu-\n"
            + "ral Information Processing Systems, 30, 6402–\n6413.";
    private static final String ACTUAL_MODEL_TEXT = "参考文献中有Lakshminarayanan、Pritzel和Blundell合著的条目，发表于2017年。";
    private static final String OTHER_QUOTE = "Smith, J., Doe, A., O’Neil, R., & Zhang, Q. (2021). Grounded reference title.";
    private final ObjectMapper json = new ObjectMapper();

    @Test void actualSupportedAuthorClaimIsProjectedAfterValidationAndKeepsModelText() throws Exception {
        var result = answer(ACTUAL_QUESTION, ACTUAL_MODEL_TEXT, ACTUAL_QUOTE);
        assertEquals("ANSWERED", result.get("status"));
        var check = checks(result).getFirst();
        assertEquals(ACTUAL_MODEL_TEXT, check.get("modelText"));
        assertEquals(List.of("Lakshminarayanan, B.", "Pritzel, A.", "Blundell, C."), check.get("authorNames"));
        assertFalse(check.get("text").toString().contains("2017"));
        assertEquals(ACTUAL_QUOTE, check.get("quote"));
        assertNameSpans(check, ACTUAL_QUOTE);
        String body = result.get("answer").toString().split("\n> ", 2)[0];
        assertFalse(body.contains("2017"));
        assertTrue(body.contains("Blundell, C."));
    }

    @Test void projectionUsesGenericSourceNamesAndTheirOriginalOrder() throws Exception {
        var result = answer("仅回答作者姓名并给出处。", "文献发表于2021年。", OTHER_QUOTE);
        assertEquals("ANSWERED", result.get("status"));
        var check = checks(result).getFirst();
        assertEquals(List.of("Smith, J.", "Doe, A.", "O’Neil, R.", "Zhang, Q."), check.get("authorNames"));
        assertFalse(check.get("text").toString().contains("2021"));
        assertNameSpans(check, OTHER_QUOTE);
    }

    @Test void wrongModelYearMustFailBeforeAuthorProjectionCanRemoveBackground() throws Exception {
        var result = answer(ACTUAL_QUESTION, "该条目发表于2014年。", ACTUAL_QUOTE);
        assertEquals("NO_EVIDENCE", result.get("status"));
        assertTrue(checks(result).stream().allMatch(check -> "NUMBER_UNSUPPORTED".equals(check.get("code"))));
        assertTrue(checks(result).stream().allMatch(check -> !check.containsKey("authorNames")));
    }

    @Test void firstCorrespondingAffiliationEmailAndGpuQuestionsKeepTheirRequestedRoles() throws Exception {
        String modelText = "原文作者记录包含Smith, J.。";
        for (String question : List.of("只回答第一作者信息并给出处。", "只回答通讯作者姓名并给出处。",
                "只回答作者机构信息。", "仅回答作者邮箱信息。", "只回答这些作者的GPU参数。")) {
            var result = answer(question, modelText, OTHER_QUOTE);
            assertEquals("ANSWERED", result.get("status"), question);
            assertEquals(modelText, checks(result).getFirst().get("text"), question);
            assertFalse(checks(result).getFirst().containsKey("authorNames"), question);
        }
    }

    @Test void unparseableSourceCannotProduceAnInventedAuthorList() throws Exception {
        String quote = "This reference discusses ensembling and reports results in 2017.";
        var result = answer("只回答作者名单并给出处。", "该文献发表于2017年。", quote);
        assertEquals("NO_EVIDENCE", result.get("status"));
        assertTrue(checks(result).stream().allMatch(check -> "AUTHOR_NAMES_UNAVAILABLE".equals(check.get("code"))));
    }

    @Test void ordinaryTitlePageAuthorsKeepTheirExistingAnswerPath() throws Exception {
        String quote = "Authors: Alice Smith and Bob Jones (2024)";
        String text = "作者为Alice Smith和Bob Jones。";
        var result = answer("这篇论文的作者是谁？只回答作者姓名并给出处。", text, quote);
        assertEquals("ANSWERED", result.get("status"));
        assertEquals(text, checks(result).getFirst().get("text"));
    }

    private Map<String,Object> answer(String question, String text, String quote) throws Exception {
        var model = mock(ResearchModel.class);
        String response = json.writeValueAsString(Map.of("claims", List.of(Map.of("text", text, "citation", 1, "quote", quote))));
        when(model.generate(anyString(), anyString(), any(Duration.class), any(BooleanSupplier.class))).thenReturn(response);
        var sources = List.<Map<String,Object>>of(Map.of("paperId", "book", "page", 500, "label", 1,
                "documentVersion", 1, "parseRevision", 3, "indexVersion", "fixed", "text", quote));
        var comparison = new ArrayList<Map<String,Object>>();
        comparison.add(new LinkedHashMap<>(Map.of("paperId", "book", "title", "Book", "sourceVersion", "未标注")));
        var result = new ScientificAnswering(model, json, Duration.ofSeconds(90))
                .answer(question, List.of("book"), sources, comparison, "KEYWORD", null, () -> true);
        int calls = result.get("status").equals("ANSWERED") ? 1 : 2;
        verify(model, times(calls)).generate(anyString(), anyString(), any(Duration.class), any(BooleanSupplier.class));
        return result;
    }

    @SuppressWarnings("unchecked") private List<Map<String,Object>> checks(Map<String,Object> result) {
        return (List<Map<String,Object>>) result.get("claimChecks");
    }

    @SuppressWarnings("unchecked") private void assertNameSpans(Map<String,Object> check, String quote) {
        var spans = (List<Map<String,Object>>) check.get("authorSpans");
        assertNotNull(spans);
        for (var span : spans) {
            int start = ((Number) span.get("quoteStart")).intValue();
            int end = ((Number) span.get("quoteEnd")).intValue();
            assertEquals(span.get("text"), quote.substring(start, end));
        }
    }
}
