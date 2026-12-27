package com.cupk.research.documents;

import com.cupk.research.core.*;
import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ResearchDocumentsTest {
    @TempDir Path temp;
    ResearchStore store;
    ResearchDocuments documents;
    ResearchModel model;
    RuntimeModelProperties properties;
    String project;

    @BeforeEach void setup() {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        store=new ResearchStore(new JdbcTemplate(ds),new ObjectMapper(),temp.toString());store.initialize();
        model=mock(ResearchModel.class);
        when(model.generate(anyString(),anyString(),any(java.time.Duration.class),any(java.util.function.BooleanSupplier.class)))
                .thenAnswer(call->model.generate(call.getArgument(0),call.getArgument(1)));
        properties=new RuntimeModelProperties();
        documents=new ResearchDocuments(store,model,properties,new ObjectMapper(),new GrobidAdapter(""));
        project=store.createProject(1,"test").get("id").toString();
    }
    @Test void autoWithoutOcrRetainsRichNativeMathTextButMarksItForReview() throws Exception {
        try(var pdf=new PDDocument();var out=new ByteArrayOutputStream()) {
            var page=new PDPage();pdf.addPage(page);
            var formulaFont=new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            formulaFont.getCOSObject().setName(org.apache.pdfbox.cos.COSName.BASE_FONT,"CMMI10");
            try(var stream=new PDPageContentStream(pdf,page)) {
                stream.beginText();stream.setFont(formulaFont,10);stream.newLineAtOffset(40,700);
                for(int i=0;i<6;i++) {
                    stream.showText("Experiment "+i+" reports a measured result with the same protocol and baseline.");
                    stream.newLineAtOffset(0,-14);
                }
                stream.endText();
            }
            pdf.save(out);
            var paper=documents.upload(project,"math-layout.pdf",new ByteArrayInputStream(out.toByteArray()));
            var parsed=documents.parse(project,paper.get("id").toString());
            assertTrue(parsed.get("warnings").toString().contains("公式需对照原页复核"));
            var data=store.list(project,"page").getFirst();
            assertEquals(true,data.get("needsReview"));
            assertEquals("TEXT_READY",data.get("status"));
            assertTrue(data.get("text").toString().contains("Experiment 5"));
            assertEquals("NATIVE_FIRST_FORMULA_OR_IMAGE_REVIEW_AVAILABLE",data.get("enhancementStatus"));
            assertNull(data.get("error"));
            assertFalse(data.containsKey("ocrRaw"));
        }
    }

    @Test void real541PagePdfParsesAndResumeKeepsOneRecordPerPage() throws Exception {
        try(var pdf=new PDDocument();var output=new ByteArrayOutputStream()) {
            for(int i=0;i<541;i++) {
                var page=new PDPage();pdf.addPage(page);
                try(var stream=new PDPageContentStream(pdf,page)) {
                    stream.beginText();stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),10);stream.newLineAtOffset(40,700);
                    stream.showText("Page "+(i+1)+" describes attention training with beta1 equal to 0.9 and beta2 equal to 0.98 using a controlled experiment.");stream.endText();
                }
            }
            pdf.save(output);
            var paper=documents.upload(project,"long-book.pdf",new ByteArrayInputStream(output.toByteArray()));
            var parsed=documents.parse(project,paper.get("id").toString());
            assertEquals("READY",parsed.get("status"));assertEquals(541,parsed.get("pageCount"));assertEquals(541,store.list(project,"page").size());
            assertEquals(541,store.list(project,"chunk").size());
            documents.parse(project,paper.get("id").toString());assertEquals(541,store.list(project,"page").size());
        }
    }
    @Test void changedFilenameAndFormattingYieldContentDuplicateAndVersionAdvice() {
        String base="A transformer encodes token sequences using scaled dot product attention and an encoder decoder architecture. ".repeat(20);
        var newer=uploadText("new-name.txt","arXiv:1706.03762v7\n"+base);
        documents.parse(project,newer.get("id").toString());
        var older=uploadText("unrelated-name.txt","arXiv:1706.03762v1\n"+base.replace(" ","  "));
        var parsed=documents.parse(project,older.get("id").toString());
        var duplicates=(List<Map<String,Object>>)parsed.get("duplicateCandidates");
        assertEquals(1,duplicates.size());assertTrue(duplicates.getFirst().get("recommendation").toString().contains("较新"));
        documents.resolveDuplicate(project,older.get("id").toString(),"PREFER_EXISTING");
        assertEquals(false,store.get(project,"paper",older.get("id").toString()).get("preferred"));
        assertNotNull(store.file(project,older.get("fileRef").toString()));
    }
    @Test void unrelatedQuestionRefusesWithoutCallingGenerator() {
        var paper=uploadText("paper.txt","Attention mechanisms use query key and value projections for token sequences.");
        documents.parse(project,paper.get("id").toString());
        var answer=documents.ask(project,List.of(paper.get("id").toString()),"volcano chemistry mineral lava");
        assertEquals("NO_EVIDENCE",answer.get("status"));verify(model,never()).generate(anyString(),anyString());
    }
    @Test void comparisonWithOnlyOneAnsweredPaperReportsPartialCoverage() {
        var a=uploadText("a.txt","The experiment uses 8 GPUs for attention training.");
        var b=uploadText("b.txt","The experiment uses 4 GPUs for attention training.");
        documents.parse(project,a.get("id").toString());documents.parse(project,b.get("id").toString());
        when(model.generate(anyString(),anyString())).thenReturn("{\"claims\":[{\"text\":\"使用8张GPU\",\"citation\":1,\"quote\":\"The experiment uses 8 GPUs for attention training.\"}]}");
        var answer=documents.ask(project,List.of(a.get("id").toString(),b.get("id").toString()),"Compare GPU hardware");
        assertEquals("PARTIAL",answer.get("status"));
        assertEquals(List.of(b.get("id")),answer.get("missingPaperIds"));
    }
    @Test void fakeQuotedNumberFailsClaimCheckAndMultiPaperEvidenceIsBalanced() {
        var a=uploadText("a.txt","Attention training beta1 uses 0.9. The first model uses query projections.");
        var b=uploadText("b.txt","Attention training beta1 uses 0.8. The second model uses key projections.");
        documents.parse(project,a.get("id").toString());documents.parse(project,b.get("id").toString());
        when(model.generate(anyString(),anyString())).thenReturn("{\"claims\":[{\"text\":\"beta1为999\",\"citation\":1,\"quote\":\"Attention training beta1 uses 0.9.\"}]}");
        var answer=documents.ask(project,List.of(a.get("id").toString(),b.get("id").toString()),"Compare attention beta1");
        assertEquals("NO_EVIDENCE",answer.get("status"));
        var comparison=(List<Map<String,Object>>)answer.get("comparison");assertEquals(2,comparison.size());
        assertTrue(comparison.stream().allMatch(row->"EVIDENCE_FOUND".equals(row.get("status"))));
    }
    @Test void compoundComparisonKeepsHardwareEvidenceForEverySelectedPaper() {
        var ids=new ArrayList<String>();
        for(String title:List.of("Version one","Version seven")) {
            var paper=store.put(project,"paper",null,Map.of("title",title,"status","READY","indexVersion","active"));
            String id=paper.get("id").toString();ids.add(id);
            int page=1;
            for(String detail:List.of("warmup schedule decay","momentum variance epsilon","gradient clipping batch","precision floating regularization","parameters steps rates")) {
                store.put(project,"chunk",null,Map.of("paperId",id,"indexVersion","active","blockId","optimizer-"+page,"page",page++,"type","paragraph","text","Adam optimizer beta "+detail+" settings are described in this experiment."));
            }
            store.put(project,"chunk",null,Map.of("paperId",id,"indexVersion","active","blockId","hardware","page",7,"type","paragraph","text","We trained our models on one machine with 8 NVIDIA P100 GPUs."));
        }
        when(model.generate(anyString(),anyString())).thenReturn("{\"claims\":[]}");
        var answer=documents.ask(project,ids,"Compare Adam optimizer beta warmup schedule decay momentum variance epsilon gradient clipping batch precision floating regularization parameters steps rates and GPU hardware");
        var comparison=(List<Map<String,Object>>)answer.get("comparison");
        assertEquals(2,comparison.size());
        for(var row:comparison) {
            var evidence=(List<Map<String,Object>>)row.get("evidence");
            assertTrue(evidence.size()<=4);
            assertTrue(evidence.stream().anyMatch(hit->hit.get("text").toString().contains("NVIDIA P100")),"Requested hardware evidence must survive per-paper selection");
            assertTrue(evidence.stream().anyMatch(hit->hit.get("text").toString().contains("Adam optimizer")));
        }
    }
    @Test void unrelatedBetaDistributionQuestionPreservesOriginalRankedBudget() {
        var hits=new ArrayList<Map<String,Object>>();
        for(int index=0;index<4;index++)hits.add(Map.of("id","distribution-"+index,"score",10-index,"type","paragraph","text","A beta distribution represents an uncertain probability."));
        hits.add(Map.of("id","optimizer","score",1,"type","paragraph","text","Adam optimizer learning rate settings."));
        assertEquals(hits.subList(0,4),ScientificEvidenceSelector.select("What is the beta distribution in this study?",hits,4));
    }
    @Test void repairsCorruptedSameVersionOnceAndNeverMutatesPaperOrHistoricalIndex() {
        String id=uploadText("repair.txt","We trained our models on one machine with eight P100 GPUs. Training took 3.5 days.").get("id").toString();
        var before=documents.parse(project,id);
        var chunk=store.list(project,"chunk").getFirst();
        String key=chunk.get("id").toString();
        var stale=new LinkedHashMap<>(chunk);stale.put("indexVersion","old");stale.put("text","Training never involved GPUs.");
        var archive=store.put(project,"chunk",null,stale);
        chunk.put("text","Damaged passage, missing all hardware.");
        store.put(project,"chunk",key,chunk);
        when(model.generate(anyString(),anyString())).thenReturn("{\"claims\":[{\"text\":\"训练使用8块P100 GPU\",\"citation\":1,\"quote\":\"We trained our models on one machine with eight P100 GPUs.\"}]}");
        var answer=documents.ask(project,List.of(id),"Which GPUs were used for training?");
        assertEquals("ANSWERED",answer.get("status"));
        assertTrue(answer.get("retrievalWarnings").toString().contains("修复"));
        assertEquals(archive,store.get(project,"chunk",archive.get("id").toString()));
        assertEquals(before.get("revision"),store.get(project,"paper",id).get("revision"));
        var restored=store.get(project,"chunk",key);
        assertTrue(restored.get("text").toString().contains("eight P100"));
        assertEquals(before.get("indexVersion"),restored.get("indexVersion"));
        documents.ask(project,List.of(id),"Which GPUs were used for training?");
        assertEquals(restored.get("revision"),store.get(project,"chunk",key).get("revision"));
        verify(model,never()).embed(anyList());
    }

    @Test void brokenRepairReadbackIsNotAFalseNegativeAndIsNeverRetried() {
        String id=uploadText("repair.txt","We trained on eight P100 GPUs. This is an independently indexed document.").get("id").toString();
        documents.parse(project,id);
        var broken=spy(store);
        doReturn(List.of()).when(broken).list(project,"chunk");
        var docs=new ResearchDocuments(broken,model,properties,new ObjectMapper(),new GrobidAdapter(""));
        var failure=assertThrows(IllegalStateException.class,()->docs.ask(project,List.of(id),"Which GPUs were used for training?"));
        assertTrue(failure.getMessage().contains("索引"));
        verify(broken,times(1)).put(eq(project),eq("chunk"),anyString(),anyMap());
        verify(model,never()).generate(anyString(),anyString());
    }
    @Test void spelledGpuCountInSourceSupportsEquivalentArabicCount() {
        var paper=uploadText("gpu.txt","We trained our models on one machine with eight P100 GPUs. Training took 3.5 days.");
        documents.parse(project,paper.get("id").toString());
        when(model.generate(anyString(),anyString())).thenReturn("{\"claims\":[{\"text\":\"训练使用8块P100 GPU\",\"citation\":1,\"quote\":\"We trained our models on one machine with eight P100 GPUs.\"}]}");
        assertEquals("ANSWERED",documents.ask(project,List.of(paper.get("id").toString()),"Which GPUs were used for training?").get("status"));
    }
    @Test void verifiedPageMetadataCanAccompanyAQuotedScientificNumber() {
        var paper=uploadText("gpu.txt","The experiment uses 8 NVIDIA P100 GPUs.");documents.parse(project,paper.get("id").toString());
        when(model.generate(anyString(),anyString())).thenReturn("{\"claims\":[{\"text\":\"第1页说明实验使用8张GPU\",\"citation\":1,\"quote\":\"The experiment uses 8 NVIDIA P100 GPUs.\"}]}");
        assertEquals("ANSWERED",documents.ask(project,List.of(paper.get("id").toString()),"What GPU hardware is used?").get("status"));
    }
    @Test void incorrectPageNumberCannotPassByMatchingAnExperimentalCount() {
        var paper=uploadText("gpu.txt","The experiment uses 8 NVIDIA P100 GPUs.");documents.parse(project,paper.get("id").toString());
        when(model.generate(anyString(),anyString())).thenReturn("{\"claims\":[{\"text\":\"第8页说明实验使用8张GPU\",\"citation\":1,\"quote\":\"The experiment uses 8 NVIDIA P100 GPUs.\"}]}");
        assertEquals("NO_EVIDENCE",documents.ask(project,List.of(paper.get("id").toString()),"What GPU hardware is used?").get("status"));
    }
    @Test void chineseIntegerCountSupportsArabicCountWithoutAcceptingDifferentDecimal() {
        var paper=uploadText("gpu.txt","训练使用八张P100显卡，学习率为0.8。");documents.parse(project,paper.get("id").toString());
        when(model.generate(anyString(),anyString())).thenReturn("{\"claims\":[{\"text\":\"使用8张P100显卡\",\"citation\":1,\"quote\":\"训练使用八张P100显卡，学习率为0.8。\"}]}");
        assertEquals("ANSWERED",documents.ask(project,List.of(paper.get("id").toString()),"P100").get("status"));
        when(model.generate(anyString(),anyString())).thenReturn("{\"claims\":[{\"text\":\"学习率为8\",\"citation\":1,\"quote\":\"学习率为0.8。\"}]}");
        assertEquals("NO_EVIDENCE",documents.ask(project,List.of(paper.get("id").toString()),"P100").get("status"));
    }
    @Test void cachedNativePageRestoresVersionAfterGrobidRemovedMarginMarker() {
        var paper=uploadText("untrusted-name.txt","A source paragraph about attention and training.");documents.parse(project,paper.get("id").toString());
        String id=paper.get("id").toString();var cached=store.get(project,"paper",id);cached.put("sourceVersion","");store.put(project,"paper",id,cached);
        String pageId=UUID.nameUUIDFromBytes((id+":1").getBytes(StandardCharsets.UTF_8)).toString();
        store.put(project,"page",pageId,Map.of("page",1,"nativeText","ar X i v : 1 7 0 6 . 0 3 7 6 2 v 7 [cs.CL] 2 Aug 2023","text","A normalized source paragraph.","status","TEXT_READY"));
        assertEquals("1706.03762v7",documents.structure(project,id).get("sourceVersion"));
        assertEquals("1706.03762v7",documents.parse(project,id).get("sourceVersion"));
    }
    @Test void parserUpgradePreservesOldStructureAndCreatesNewParseAndIndexVersions() {
        var paper=uploadText("book.txt","Understanding Deep Learning\nA real paragraph about learning.");
        String id=paper.get("id").toString();var old=documents.parse(project,id);
        String oldIndex=old.get("indexVersion").toString();old.put("parserVersion","source-lines-v2");old.put("title","Understanding");
        old.put("blocks",List.of(Map.of("id","old-word-anchor","page",1,"text","Understanding","type","heading")));
        store.put(project,"paper",id,old);
        var upgraded=documents.parse(project,id);
        assertEquals(2,upgraded.get("parseRevision"));assertNotEquals(oldIndex,upgraded.get("indexVersion"));
        assertEquals("Understanding Deep Learning",upgraded.get("title"));assertNotNull(upgraded.get("parserVersion"));
        var historical=documents.structure(project,id,1);
        assertEquals(id,historical.get("id"));assertEquals("Understanding",historical.get("title"));
        assertEquals("source-lines-v2",historical.get("parserVersion"));
        assertEquals(oldIndex,historical.get("indexVersion"));
        assertEquals("old-word-anchor",((List<Map<String,Object>>)historical.get("blocks")).getFirst().get("id"));
        assertEquals(2,documents.parse(project,id).get("parseRevision"));
    }
    @Test void configuredEmbeddingUpgradesReadyKeywordIndexAndPreservesSourceAndOldChunks() {
        var paper=uploadText("paper.txt","Attention uses query key and value projections to represent token sequences.");
        String id=paper.get("id").toString();var keyword=documents.parse(project,id);
        assertEquals("KEYWORD",keyword.get("actualMode"));String oldIndex=keyword.get("indexVersion").toString();
        var oldChunks=store.list(project,"chunk");
        properties.getEmbedding().setModel("Qwen/Qwen3-VL-Embedding-8B");
        when(model.embeddingConfigured()).thenReturn(true);
        when(model.embed(anyList())).thenAnswer(call->((List<?>)call.getArgument(0)).stream().map(text->new double[]{.2,.8}).toList());
        var upgraded=documents.parse(project,id);
        assertEquals("HYBRID",upgraded.get("actualMode"));assertNotEquals(oldIndex,upgraded.get("indexVersion"));
        assertEquals(keyword.get("documentVersion"),upgraded.get("documentVersion"));
        assertEquals(keyword.get("parseRevision"),upgraded.get("parseRevision"));
        assertEquals(keyword.get("blocks"),upgraded.get("blocks"));
        for(var old:oldChunks)assertEquals(old.get("text"),store.get(project,"chunk",old.get("id").toString()).get("text"));
        assertEquals(keyword.get("blocks"),documents.structure(project,id,((Number)keyword.get("parseRevision")).intValue()).get("blocks"));
        String active=upgraded.get("indexVersion").toString();
        assertEquals(active,documents.parse(project,id).get("indexVersion"));
        var previousVectorChunks=store.list(project,"chunk").stream().filter(chunk->active.equals(chunk.get("indexVersion"))).toList();
        properties.getEmbedding().setModel("another-non-gpt-embedding-model");
        when(model.embed(anyList())).thenAnswer(call->((List<?>)call.getArgument(0)).stream().map(text->new double[]{.1,.2,.7}).toList());
        var changedModel=documents.parse(project,id);
        assertEquals("HYBRID",changedModel.get("actualMode"));assertEquals(3,changedModel.get("embeddingDimensions"));
        assertNotEquals(active,changedModel.get("indexVersion"));assertEquals(keyword.get("parseRevision"),changedModel.get("parseRevision"));
        for(var old:previousVectorChunks)assertEquals(2,((List<?>)store.get(project,"chunk",old.get("id").toString()).get("vector")).size());
    }
    @Test void embeddingBatchRetryReusesCompletedVectorsAndOnlyRequestsMissingBatches() {
        var text=new StringBuilder();
        for(int section=1;section<=17;section++)text.append(section).append(" Topic\nOriginal source paragraph for segment ").append(section).append(" describes attention and training.\n");
        var paper=uploadText("batch-source.txt",text.toString());String id=paper.get("id").toString();
        var original=documents.parse(project,id);assertEquals(17,original.get("chunkCount"));
        properties.getEmbedding().setModel("Qwen/Qwen3-VL-Embedding-8B");when(model.embeddingConfigured()).thenReturn(true);
        var attempts=new AtomicInteger();
        when(model.embed(anyList())).thenAnswer(call->{
            // Document-level semantic identity is a separate request from the three chunk batches.
            var input=(List<?>)call.getArgument(0);
            if(input.size()==1 && input.getFirst().toString().contains("\n"))return List.of(new double[]{.3,.7});
            if(attempts.incrementAndGet()==2)throw new IllegalStateException("Simulated upstream embedding HTTP503");
            return input.stream().map(value->new double[]{.3,.7}).toList();
        });
        var failed=documents.parse(project,id);assertEquals("KEYWORD",failed.get("actualMode"));
        assertEquals(original.get("indexVersion"),failed.get("indexVersion"));
        var restored=documents.parse(project,id);assertEquals("HYBRID",restored.get("actualMode"));
        assertEquals(4,attempts.get(),"The already-completed first batch must not be requested again");
        assertEquals(original.get("parseRevision"),restored.get("parseRevision"));
        assertEquals(original.get("blocks"),restored.get("blocks"));
    }
    @Test void readyKeywordUpgradeBuildsSemanticIdentityAndRefreshesContentDissimilarCandidates() {
        String first="Full waveform inversion reconstructs subsurface velocity from observed seismic wavefields through iterative forward modeling. ".repeat(4);
        String second="Estimating underground elastic structure with recorded earthquake traces requires repeated simulation and optimization of a physical propagator. ".repeat(4);
        var a=uploadText("a.txt",first);var b=uploadText("b.txt",second);
        var oldA=documents.parse(project,a.get("id").toString());var oldB=documents.parse(project,b.get("id").toString());
        properties.getEmbedding().setModel("Qwen/Qwen3-VL-Embedding-8B");when(model.embeddingConfigured()).thenReturn(true);
        when(model.embed(anyList())).thenAnswer(call->((List<?>)call.getArgument(0)).stream().map(value->new double[]{.3,.7}).toList());
        var upgradedA=documents.parse(project,a.get("id").toString());var upgradedB=documents.parse(project,b.get("id").toString());
        assertNotNull(upgradedA.get("semanticVector"));assertNotNull(upgradedA.get("semanticFingerprint"));
        assertEquals(upgradedA.get("semanticFingerprint"),upgradedB.get("semanticFingerprint"));
        var candidates=(List<Map<String,Object>>)upgradedB.get("duplicateCandidates");assertEquals(1,candidates.size());
        assertEquals(a.get("id"),candidates.getFirst().get("paperId"));
        assertTrue(((Number)candidates.getFirst().get("contentOverlap")).doubleValue()<.65);
        assertTrue(((Number)candidates.getFirst().get("semanticSimilarity")).doubleValue()>.99);
        assertEquals(oldA.get("blocks"),upgradedA.get("blocks"));assertEquals(oldB.get("parseRevision"),upgradedB.get("parseRevision"));
    }
    @Test void changingSemanticModelCannotCompareVectorsFromDifferentModels() {
        var a=uploadText("a.txt","Subsurface inversion estimates geological structure from elastic waves using a physical solver. ".repeat(5));
        var b=uploadText("b.txt","Unrelated molecules combine in a laboratory experiment with chemical reagents and calibrated sensors. ".repeat(5));
        documents.parse(project,a.get("id").toString());documents.parse(project,b.get("id").toString());
        when(model.embeddingConfigured()).thenReturn(true);properties.getEmbedding().setModel("semantic-model-a");
        when(model.embed(anyList())).thenAnswer(call->((List<?>)call.getArgument(0)).stream().map(value->new double[]{.2,.8}).toList());
        var oldModel=documents.parse(project,a.get("id").toString());
        properties.getEmbedding().setModel("semantic-model-b");
        var newModel=documents.parse(project,b.get("id").toString());
        assertNotNull(newModel.get("semanticFingerprint"));assertNotEquals(oldModel.get("semanticFingerprint"),newModel.get("semanticFingerprint"));
        assertTrue(((List<?>)newModel.get("duplicateCandidates")).isEmpty(),"Identical vector values from different models cannot establish semantic similarity");
    }
    @Test void legacyHybridSemanticVectorIsRefreshedWithoutRebuildingCurrentChunks() {
        var paper=uploadText("paper.txt","Attention reconstructs velocity features using seismic observations and iterative optimization. ".repeat(4));
        when(model.embeddingConfigured()).thenReturn(true);properties.getEmbedding().setModel("Qwen/Qwen3-VL-Embedding-8B");
        when(model.embed(anyList())).thenAnswer(call->((List<?>)call.getArgument(0)).stream().map(value->new double[]{.4,.6}).toList());
        var ready=documents.parse(project,paper.get("id").toString());ready.remove("semanticFingerprint");ready.remove("semanticSourceFingerprint");
        store.put(project,"paper",paper.get("id").toString(),ready);clearInvocations(model);
        var repaired=documents.parse(project,paper.get("id").toString());
        assertNotNull(repaired.get("semanticFingerprint"));assertEquals(ready.get("indexVersion"),repaired.get("indexVersion"));
        assertEquals(ready.get("parseRevision"),repaired.get("parseRevision"));verify(model,times(1)).embed(anyList());
    }
    @Test void translationCachesSegmentsAndPreservesFormula() {
        var paper=uploadText("formula.md","The coefficient $\\beta_1=0.9$ is used in [11].");documents.parse(project,paper.get("id").toString());
        when(model.generate(anyString(),anyString())).thenAnswer(invocation->invocation.<String>getArgument(1)
                .replace("The coefficient","系数").replace("is used in","用于"));
        var first=documents.translate(project,paper.get("id").toString(),"zh");var second=documents.translate(project,paper.get("id").toString(),"zh");
        assertTrue(first.get("content").toString().contains("$\\beta_1=0.9$"));assertEquals(first.get("id"),second.get("id"));verify(model,times(1)).generate(anyString(),anyString());
    }
    @Test void completedTranslationKeepsUserEditedDraft() {
        var paper=uploadText("paper.txt","Attention is used in the model.");documents.parse(project,paper.get("id").toString());
        when(model.generate(anyString(),anyString())).thenReturn("模型使用注意力机制。");
        var first=documents.translate(project,paper.get("id").toString(),"zh");
        store.editArtifact(project,first.get("id").toString(),((Number)first.get("revision")).intValue(),"User revised translation");
        var resumed=documents.translate(project,paper.get("id").toString(),"zh");
        assertEquals("User revised translation",resumed.get("content"));verify(model,times(1)).generate(anyString(),anyString());
    }
    @Test void translationCancellationStopsBeforeNextModelCallAndKeepsCompletedSegment() {
        var paper=uploadText("paper.txt","First paragraph with attention.\nSecond paragraph with projections.");
        documents.parse(project,paper.get("id").toString());
        when(model.generate(anyString(),anyString())).thenReturn("首段介绍注意力。");
        var context=mock(ResearchTasks.TaskContext.class);
        var calls=new AtomicInteger();
        doAnswer(invocation->{if(calls.incrementAndGet()>1)throw new CancellationException();return null;})
                .when(context).checkpoint(anyString(),anyInt());
        assertThrows(CancellationException.class,()->documents.translate(project,paper.get("id").toString(),"zh",context));
        verify(model,times(1)).generate(anyString(),anyString());assertEquals(1,store.list(project,"translation_segment").size());
    }
    @Test void privatePaperCannotBeFetchedThroughAnotherProject() {
        var paper=uploadText("private.txt","Private attention paper.");String other=store.createProject(2,"other").get("id").toString();
        assertThrows(ResponseStatusException.class,()->documents.structure(other,paper.get("id").toString()));
    }
    private Map<String,Object> uploadText(String filename,String text) {return documents.upload(project,filename,new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));}
}
