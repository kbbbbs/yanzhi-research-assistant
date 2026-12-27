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
        assertEquals("FAILED", result.get("status"));
        assertEquals(List.of("a", "b"), result.get("failedPaperIds"));
        assertTrue(result.get("answer").toString().contains("超时"));
        assertTrue(hasCode(result, "GENERATION_TIMEOUT"));
        verify(model, times(1)).generate(anyString(), anyString());
    }

    @Test void generationFailureIsNotNegativeEvidenceAndDoesNotExposeProviderText() {
        when(model.generate(anyString(), anyString())).thenThrow(new IllegalStateException("private provider detail"));
        var result = answer(null, () -> true);
        assertEquals("FAILED", result.get("status"));
        assertEquals(List.of("a", "b"), result.get("hitPaperIds"));
        assertEquals(List.of("a", "b"), result.get("failedPaperIds"));
        assertEquals(List.of(), result.get("supportedPaperIds"));
        assertTrue(hasCode(result, "GENERATION_FAILED"));
        assertFalse(result.toString().contains("private provider detail"));
        verify(model, times(2)).generate(anyString(), anyString());
    }

    @Test void repeatedMalformedResponsesExhaustOneCorrectionWithoutReportingNoEvidence() {
        when(model.generate(anyString(), anyString())).thenReturn("bad json", "{}");
        var result = answer(null, () -> true);
        assertEquals("FAILED", result.get("status"));
        assertTrue(hasCode(result, "INVALID_JSON"));
        assertTrue(hasCode(result, "INVALID_SCHEMA"));
        verify(model, times(2)).generate(anyString(), anyString());
    }

    @Test void validRefusalAfterRetryClearsThePreviousGenerationFailure() {
        when(model.generate(anyString(), anyString())).thenThrow(new IllegalStateException("temporary"))
                .thenReturn("{\"claims\":[],\"missing\":[\"not reported\"]}");
        var result = answer(null, () -> true);
        assertEquals("NO_EVIDENCE", result.get("status"));
        assertEquals(List.of(), result.get("failedPaperIds"));
        assertTrue(hasCode(result,"GENERATION_FAILED"));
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
    private Map<String,Object> blocks(String paper,int label,String... lines) {
        var src = new LinkedHashMap<>(source(paper,label,String.join("\n",lines)));
        var blocks = new ArrayList<Map<String,Object>>();
        for (String line:lines) blocks.add(Map.of("id","b"+blocks.size(),"page",src.get("page"),"text",line));
        src.put("sourceBlockIds",blocks.stream().map(b->b.get("id")).toList());
        QuestionSources.attach(src,Map.of("blocks",blocks,"parseRevision",1));
        return src;
    }

    private Map<String,Object> askForExcerpts(String question,String reply) {
        when(model.generate(anyString(),anyString())).thenReturn(reply);
        return answering.answer(question,List.of("a","b"),sources,comparison,"KEYWORD",null,()->true);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> verified(Map<String,Object> result) {
        return ((List<Map<String,Object>>)result.get("claimChecks")).stream()
                .filter(c->Boolean.TRUE.equals(c.get("accepted"))).toList();
    }

    private Map<String,Object> askOne(String query,Map<String,Object> source,String reply) {
        when(model.generate(anyString(),anyString())).thenReturn(reply);
        return answering.answer(query,List.of("a"),List.of(source),List.of(new LinkedHashMap<>(source)),"KEYWORD",null,()->true);
    }

    @Test void indexLookupBindsListedPageToTheEntryAndKeepsThePhysicalSourceSeparate() {
        var row=blocks("a",1,"Tidal motion, 43","Wave energy, 112","Wetting, 113");
        var result=askOne("末页索引中，紧接 Tidal motion 的 Wave energy 对应的页码是多少？",row,"{\"claims\":[1]}");
        assertEquals("ANSWERED",result.get("status"));
        var claim=verified(result).getFirst();
        assertEquals("Wave energy, 112",claim.get("quote"));
        assertEquals("INDEX_ENTRY",claim.get("projection"));
        assertEquals(false,claim.get("adoptable"));
        assertTrue(result.get("answer").toString().contains("索引"));
        assertFalse(result.get("answer").toString().contains("113"));
        assertEquals(1,((Map<?,?>)claim.get("anchor")).get("page"));
    }

    @Test void indexedEntryOutranksBodyMentionsButDoesNotHijackOrdinaryQuestions() {
        var weak=Map.<String,Object>of("text","Wave energy, 112\nWetting, 113","score",1.0,"id","index");
        var hits=new ArrayList<Map<String,Object>>();
        for(int i=0;i<6;i++)hits.add(Map.of("text","Wave energy was measured in the experiment.","score",9.0,"id","b"+i));
        hits.add(weak);
        var direct=ScientificEvidenceSelector.select("According to the index, which page is listed for Wave energy?",hits,4);
        assertEquals(4,direct.size());
        assertEquals("index",direct.getFirst().get("id"));
        assertFalse(ScientificEvidenceSelector.select("How is wave energy measured?",hits,4).contains(weak));
        assertNull(ExcerptSelection.prepare("索引中，紧接 Tidal motion 的 Wave energy 对应的页码是多少？",List.of("a"),
                List.of(blocks("a",1,"Other, 25","Wave energy, 112"))));
        assertNull(ExcerptSelection.prepare("According to the index, which page is listed for Wave energy?",List.of("a"),
                List.of(blocks("a",1,"Wave energy, 18","Wave energy, 57"))));
    }

    @Test void directQuantityQuoteRequiresTheRequestedSubjectAndUnit() {
        String q="How many sensors does the Arc array have?";
        var row=blocks("a",1,"The Arc array has exactly 17 sensors.","The Orion array has 25 sensors.");
        var answer=askOne(q,row,"{\"claims\":[1]}");
        assertEquals("ANSWERED",answer.get("status"));
        var check=verified(answer).getFirst();
        assertEquals("The Arc array has exactly 17 sensors.",check.get("quote"));
        assertEquals("SOURCE_EXCERPT",check.get("projection"));
        assertTrue(answer.get("answer").toString().contains("17"));
        for(String sentence:List.of("The Orion array has exactly 17 sensors.","The Arc array has 17 samples.",
                "The Arc array does not have 17 sensors.","The Arc array has 17 sensors in the initial configuration.",
                "The Arc array has 17 sensors. The Arc array has 18 sensors.")){
            assertNull(ExcerptSelection.prepare(q,List.of("a"),List.of(blocks("a",1,sentence))));
        }
        assertNull(ExcerptSelection.prepare("How many sensors does the Arc array have and at what cost?",List.of("a"),List.of(row)));
    }

    @Test void selectionCannotOverrideSourceCoordinatesOrInventAnIndexId() {
        var result=askOne("According to the index, which page is listed for Wetting?",
                blocks("a",1,"Wetting, 113","Wood, 127"),"{\"claims\":[8]}");
        assertEquals("FAILED",result.get("status"));
        assertTrue(verified(result).isEmpty());
        assertFalse(result.get("answer").toString().contains("113"));
        assertNull(ExcerptSelection.prepare("How many sensors does the Arc array have?",List.of("a"),
                List.of(source("a",1,"The Arc array has 17 sensors."))));
    }

    @Test void selectedAssignmentsStayBoundToTheirOwnVersions() {
        sources = List.of(blocks("a",1,"batch_size = 128."),blocks("b",2,"batch_size = 32."));
        var result = askForExcerpts("逐版查找 batch_size 的取值和原文","```json\n{\"claims\":[1,2]}\n```");
        assertEquals("ANSWERED",result.get("status"));
        assertEquals(List.of("batch_size = 128.","batch_size = 32."),verified(result).stream().map(c->c.get("quote")).toList());
        assertTrue(verified(result).stream().allMatch(c->Boolean.TRUE.equals(c.get("adoptable")) && "SOURCE_EXCERPT".equals(c.get("projection"))));
    }

    @Test void bibliographyPreservesBothBlocksWithoutGrantingSingleAnchorAdoption() {
        sources=List.of(blocks("a",1,"[3] Nina Davis. On the effects of","a small sample. Journal."),
                blocks("b",2,"[7] Nina Davis. On the effects of","a small sample. Journal."));
        var result=askForExcerpts("逐版查阅书目是否收录 Davis 的 On the effects of a small sample？","[1,2]");
        assertEquals("ANSWERED",result.get("status"));
        for(var check:verified(result)){
            assertFalse(check.containsKey("anchor"));
            assertEquals(false,check.get("adoptable"));
            assertEquals(2,((List<?>)check.get("readingAnchors")).size());
            assertEquals("Nina Davis. On the effects of\na small sample.",check.get("quote"));
        }
    }

    @Test void sameMethodClauseDoesNotProveFullMethodEquivalence() {
        sources=List.of(blocks("a",1,"😀. We compare the vector","lengths for each layer, then sum."),
                blocks("b",2,"We compare the vector","lengths for each layer, then divide."));
        var result=askForExcerpts("比较两版 vector lengths 的计算方法，引用原句。","{\"claims\":[1,2]}");
        assertEquals("ANSWERED",result.get("status"));
        var part=(Map<?,?>)((List<?>)verified(result).getFirst().get("readingAnchors")).getFirst();
        assertEquals(3,part.get("start"));
        assertEquals("We compare the vector",part.get("quote"));
        assertTrue(result.get("comparisonNote").toString().contains("片段"));
    }

    @Test void unknownRepeatedOrNonIntegerSelectionNeverProducesAClaim() {
        sources=List.of(blocks("a",1,"batch_size = 4."),blocks("b",2,"batch_size = 12."));
        for(String reply:List.of("[1,1]","[1,3]","[1.0]","[1]{}","[\"1\"]","{\"claims\":[1],\"quote\":\"bogus\"}","{\"claims\":[1],\"claims\":[2]}")){
            var result=askForExcerpts("逐版给出 batch_size 的取值和原文",reply);
            assertTrue(verified(result).isEmpty(),reply);
            assertEquals("FAILED",result.get("status"),reply);
        }
        assertEquals("NO_EVIDENCE",askForExcerpts("逐版给出 batch_size 的取值和原文","[]").get("status"));
    }

    @Test void supplementMayNotReusePreviouslyAcceptedExcerpt() {
        sources=List.of(blocks("a",1,"batch_size = 4."),blocks("b",2,"batch_size = 12."));
        var result=askForExcerpts("逐版给出 batch_size 的取值和原文","[1]");
        assertEquals("PARTIAL",result.get("status"));
        assertEquals(1,verified(result).size());
        assertEquals(List.of("b"),result.get("failedPaperIds"));
    }

    @Test void aSpeculativeAsideIsNotAMethodStep() {
        sources=List.of(blocks("a",1,"We suspect this is because vector lengths vary."),
                blocks("a",2,"We calculate the vector lengths over rows."),
                blocks("b",3,"We calculate the vector lengths over rows."));
        var result=askForExcerpts("两版 vector lengths 计算方法的原句是什么？","[2,3]");
        assertEquals("ANSWERED",result.get("status"));
        assertFalse(result.get("answer").toString().contains("suspect"));
        assertEquals("FAILED",askForExcerpts("两版 vector lengths 计算方法的原句是什么？","[1,3]").get("status"));
    }

    @Test void trainingHardwareRequiresExplicitCountAndDeviceAndNoOtherQuestion() {
        sources=List.of(blocks("a",1,"We trained our baseline on 2 AMD MI250 GPUs."),
                blocks("b",2,"We trained our baseline on 4 H100 GPUs."));
        var result=askForExcerpts("逐版查找训练 GPU 的数量和型号。","[1,2]");
        assertEquals("ANSWERED",result.get("status"));
        assertTrue(result.get("answer").toString().contains("2 AMD MI250"));
        assertTrue(result.get("answer").toString().contains("4 H100"));
        assertNull(ExcerptSelection.prepare("逐版查找训练 GPU 的数量、型号和耗时。",List.of("a","b"),sources));
        assertNull(ExcerptSelection.prepare("逐版查找训练 GPU 的数量和型号。",List.of("a","b"),
                List.of(sources.getFirst(),blocks("b",2,"We tested our baseline on 4 H100 GPUs."))));
    }

    @Test void titleMatchWithUnrelatedAuthorCannotBecomeAnAffirmativeBibliographicClaim() {
        sources=List.of(blocks("a",1,"[1] Adam Smith. An inquiry into the nature of things."),
                blocks("b",2,"[2] Adam Smith. An inquiry into the nature of things."));
        assertNull(ExcerptSelection.prepare("逐版核实书目是否收录 Davis 的 An inquiry into the nature of things？",List.of("a","b"),sources));
    }

    @Test void ambiguityAndGapsCannotSupplyAnExcerpt() {
        var a=blocks("a",1,"batch_size = 4.","batch_size = 16.");
        sources=List.of(a,blocks("b",2,"batch_size = 12."));
        assertEquals("FAILED",askForExcerpts("逐版给出 batch_size 的取值和原文","[1,2]").get("status"));
        var b=blocks("b",2,"first","hidden","last");
        b.put("text","first\nlast");
        var check=new HashMap<String,Object>();check.put("quote","first\nlast");
        QuestionSources.locate(check,b);
        assertFalse(check.containsKey("readingAnchors"));
    }

    private static final String TEMPLATE_ECHO =
            "{\"claims\":[{\"text\":\"中文事实\",\"citation\":1,\"quote\":\"支持该陈述的完整原句\"}],\"missing\":[\"缺失信息\"]}";

    @Test void returningAnAnswerTemplateTwiceFailsInsteadOfClaimingThatThePapersAreSilent() {
        when(model.generate(anyString(), anyString())).thenReturn(TEMPLATE_ECHO);
        var result=answer(null,()->true);
        assertEquals("FAILED",result.get("status"));
        assertEquals(List.of("a","b"),result.get("failedPaperIds"));
        assertTrue(hasCode(result,"INVALID_SCHEMA"));
        assertEquals(List.of(),result.get("supportedPaperIds"));
        verify(model,times(2)).generate(anyString(),anyString());
    }

    @Test void aValidCorrectionAfterCopyingTheTemplateStillAllowsARealRefusal() {
        when(model.generate(anyString(), anyString())).thenReturn(TEMPLATE_ECHO,
                "{\"claims\":[],\"missing\":[\"not reported\"]}");
        var result=answer(null,()->true);
        assertTrue(hasCode(result,"INVALID_SCHEMA"));
        assertEquals("NO_EVIDENCE",result.get("status"));
        assertEquals(List.of(),result.get("failedPaperIds"));
    }

}
