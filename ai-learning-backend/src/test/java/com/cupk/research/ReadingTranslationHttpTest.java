package com.cupk.research;

import com.cupk.research.core.ResearchModel;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReadingTranslationHttpTest extends VerificationHttpFixture {
    @MockitoBean ResearchModel model;

    private String route() { return "/papers/" + original.get("id") + "/translate-selection"; }
    private Map<String,Object> query(Object revision, Object text, String language) {
        return Map.of("parseRevision", revision, "targetLanguage", language, "text", text);
    }

    @Test void oneThousandUnicodeCodePointsArePassedIntactInBothLanguages() throws Exception {
        String longText = "试".repeat(998) + "🌐好";
        when(model.generate(anyString(), anyString())).thenReturn("translation", "训练耗时 12 h。");
        assertEquals("translation", send(owner,route(),null,query(1,longText,"en"),200).path("translation").asText());
        assertEquals("训练耗时 12 h。", send(owner,route(),null,query(1,"Training took 12 h.","zh"),200).path("translation").asText());
        verify(model).generate(contains("en"),eq(longText));
        verify(model).generate(contains("zh"),eq("Training took 12 h."));
    }

    @Test void changedQuantitiesCannotBecomeASelectionOrACompletedTranslation() throws Exception {
        String source="Training took 12 h.";
        when(model.generate(anyString(),anyString())).thenReturn("训练用时 12 ms。", "训练用时 13 h。");
        send(owner,route(),null,query(1,source,"zh"),400);
        original.put("blocks",java.util.List.of(Map.of("id","b","page",1,"text",source)));
        String id=original.get("id").toString();
        store.put(project,"paper",id,original);
        assertThrows(IllegalArgumentException.class,()->documents.translate(project,id,"zh"));
        assertTrue(store.list(project,"translation_segment").isEmpty());
        assertTrue(store.list(project,"artifact").isEmpty());
    }

    @Test void fullDocumentChecksExactOrderedReferencesEvenIfTheNumbersAreTheSame() {
        String text="The earlier method [17] differs from the comparison [4] and [17].";
        original.put("blocks",java.util.List.of(Map.of("id","a","page",1,"text",text)));
        String id=original.get("id").toString();
        store.put(project,"paper",id,original);
        when(model.generate(anyString(),anyString())).thenReturn(
                "较早的方法 [4] 不同于对照 [17] 与 [17]。",
                "较早的方法 [17] 不同于对照 [4] 与 17。",
                "较早的方法 [17] 不同于对照 [4] 与 [17]。");
        for(int i=0;i<2;i++){
            assertThrows(IllegalArgumentException.class,()->documents.translate(project,id,"zh"));
            assertTrue(store.list(project,"translation_segment").isEmpty());
            assertTrue(store.list(project,"artifact").isEmpty());
        }
        var result=documents.translate(project,id,"zh");
        assertEquals("较早的方法 [17] 不同于对照 [4] 与 [17]。",result.get("content").toString().strip());
        verify(model,times(3)).generate(anyString(),eq(text));
    }

    @Test void leadingCitationAfterAPdfLineBreakDoesNotDependOnTheModelsPunctuation() {
        String text="[22], consuming the previous tokens as additional input.";
        original.put("blocks",java.util.List.of(Map.of("id","a","page",2,"text",text)));
        String id=original.get("id").toString();
        store.put(project,"paper",id,original);
        when(model.generate(anyString(),anyString())).thenReturn("将先前的标记用作额外输入。");
        var result=documents.translate(project,id,"zh");
        assertEquals("[22], 将先前的标记用作额外输入。",result.get("content").toString().strip());
        verify(model).generate(anyString(),eq("consuming the previous tokens as additional input."));
    }

    private Map<String,Object> line(String id,int page,String text,double x,double y) {
        return Map.of("id",id,"page",page,"text",text,"sectionId","section1",
                "type","paragraph","bbox",java.util.List.of(x,y,x+0.39,y+0.01));
    }

    private String installLines(java.util.List<Map<String,Object>> lines) {
        String id=original.get("id").toString();
        original.put("blocks",lines);
        store.put(project,"paper",id,original);
        return id;
    }

    @Test void consecutivePdfLinesAreTranslatedTogetherWithVerbatimBlockMapping() {
        var a=line("a",5,"It resembles earlier methods such as",0.1,0.2);
        var b=line("b",5,"[3, 8].",0.1,0.215);
        var c=line("c",5,"To make use of the",0.1,0.23);
        var d=line("d",5,"order in which observations arrive,",0.1,0.245);
        var e=line("e",5,"we encode the time of arrival.",0.1,0.26);
        String id=installLines(java.util.List.of(a,b,c,d,e));
        when(model.generate(anyString(),anyString())).thenReturn("与早期方法相似，例如 [3, 8]。","为利用观测顺序，我们对到达时间进行编码。");
        var result=documents.translate(project,id,"zh");
        var data=json.valueToTree(result.get("data"));
        assertEquals(2,data.path("alignmentVersion").asInt());
        var parts=data.path("segments");
        assertEquals(2,parts.size());
        assertEquals(json.valueToTree(java.util.List.of("a","b")),parts.get(0).get("sourceBlockIds"));
        assertFalse(parts.get(0).has("blockId"));
        assertEquals("It resembles earlier methods such as\n[3, 8].",parts.get(0).get("source").asText());
        assertEquals(json.valueToTree(java.util.List.of("c","d","e")),parts.get(1).get("sourceBlockIds"));
        verify(model).generate(anyString(),eq("It resembles earlier methods such as [3, 8]."));
        verify(model).generate(anyString(),eq("To make use of the order in which observations arrive, we encode the time of arrival."));
        verify(model,times(2)).generate(anyString(),anyString());
        assertEquals("与早期方法相似，例如 [3, 8]。\n\n为利用观测顺序，我们对到达时间进行编码。",result.get("content").toString().strip());
    }

    @Test void groupsStopAtGeometryAndSemanticBoundaries() {
        var heading=new java.util.HashMap<>(line("f",3,"Scope",0.1,0.375));
        heading.put("type","heading");
        var lines=java.util.List.<Map<String,Object>>of(
                line("a",2,"Old page ends here with",0.1,0.2),line("b",3,"a separate page with",0.1,0.215),
                line("c",3,"the other column with",0.55,0.23),line("d",3,"a change in column",0.1,0.245),
                line("e",3,"a new paragraph with",0.1,0.36),heading,
                line("g",3,"a separate heading below",0.1,0.39),line("h",3,"• A bullet",0.1,0.405));
        when(model.generate(anyString(),anyString())).thenReturn("段落译文");
        var result=documents.translate(project,installLines(lines),"zh");
        var parts=json.valueToTree(result.get("data")).path("segments");
        assertEquals(lines.size(),parts.size());
        for(int i=0;i<parts.size();i++)assertEquals(lines.get(i).get("id"),parts.get(i).get("blockId").asText());
    }

    @Test void aBadGroupCannotPublishOrHideLaterTranslationAndRetrySkipsVerifiedGroups() {
        var lines=java.util.List.of(line("a",1,"Only the first example.",0.1,0.15),
                line("b",1,"We waited for",0.1,0.165),line("c",1,"12 hours.",0.1,0.18),
                line("d",1,"Another independent sentence.",0.1,0.195));
        String id=installLines(lines);
        when(model.generate(anyString(),anyString())).thenReturn("第一个例子。","等了 42 小时。","另一个独立句子。","等了 12 小时。");
        var partial=documents.translate(project,id,"zh");
        assertEquals("PARTIAL",partial.get("status"));
        assertFalse(partial.containsKey("fileRef"));
        assertFalse(partial.toString().contains("42 小时"));
        assertTrue(store.list(project,"artifact").isEmpty());
        assertEquals(2,store.list(project,"translation_segment").size());
        var blocked=json.valueToTree(partial.get("data")).path("blockedSegments");
        assertEquals(1,blocked.size());
        assertEquals(json.valueToTree(java.util.List.of("b","c")),blocked.get(0).get("sourceBlockIds"));
        assertEquals(1,blocked.get(0).get("page").asInt());
        var result=documents.translate(project,id,"zh");
        assertTrue(result.containsKey("fileRef"));
        assertTrue(result.get("content").toString().contains("等了 12 小时"));
        assertEquals(1,store.list(project,"artifact").size());
        verify(model,times(4)).generate(anyString(),anyString());
        verify(model,times(2)).generate(anyString(),eq("We waited for 12 hours."));
    }

    private Map<String,Object> terminalTranslation(String task) throws Exception {
        for(int i=0;i<180;i++){
            tasks.dispatch();
            var row=store.get(project,"task",task);
            if(!java.util.Set.of("QUEUED","RUNNING").contains(row.get("status")))return row;
            Thread.sleep(50);
        }
        throw new AssertionError("Translation timed out");
    }

    @Test void repeatedMismatchNeverPublishesOrCachesModelNumbersAsFacts() throws Exception {
        String id=installLines(java.util.List.of(line("a",1,"Independent example.",0.1,0.15),
                line("b",1,"We waited for 12 hours.",0.1,0.165)));
        when(model.generate(anyString(),anyString())).thenReturn("独立示例。","等了 42 小时。","等了 48 小时。");
        String task=send(owner,"/papers/"+id+"/translate",null,
                Map.of("parseRevision",1,"targetLanguage","zh"),200).path("id").asText();
        assertEquals("PARTIAL",terminalTranslation(task).get("status"));
        assertTrue(store.list(project,"artifact").isEmpty());
        send(owner,"/tasks/"+task+"/retry",null,Map.of(),200);
        var finished=terminalTranslation(task);
        assertEquals("PARTIAL",finished.get("status"));
        var outputs=store.list(project,"artifact");
        assertEquals(1,outputs.size());
        var draft=json.valueToTree(outputs.getFirst());
        assertEquals("PARTIAL",draft.path("status").asText());
        assertTrue(draft.path("data").path("reviewRequired").asBoolean());
        assertEquals(1,draft.path("data").path("translatedSegments").asInt());
        var original=draft.path("data").path("segments").get(1);
        assertEquals("REVIEW_QUANTITY",original.path("preservedReason").asText());
        assertEquals("We waited for 12 hours.",original.path("translated").asText());
        assertTrue(draft.path("content").asText().contains("译稿待复核"));
        assertFalse(draft.toString().contains("48 小时"));
        assertEquals(1,store.list(project,"translation_segment").size());
        verify(model,times(3)).generate(anyString(),anyString());
    }

    @Test void blockedTranslationHasAccurateProgressAndNoStaleResultOnRetry() throws Exception {
        String id=installLines(java.util.List.of(line("a",1,"Independent example.",0.1,0.15),
                line("b",1,"We waited for 12 hours.",0.1,0.165)));
        when(model.generate(anyString(),anyString())).thenReturn("独立示例。","等了 42 小时。","等了 12 小时。");
        var submitted=send(owner,"/papers/"+id+"/translate",null,Map.of("parseRevision",1,"targetLanguage","zh"),200);
        String task=submitted.path("id").asText();
        var partial=terminalTranslation(task);
        assertEquals("PARTIAL",partial.get("status"));
        var queued=send(owner,"/tasks/"+task+"/retry",null,Map.of(),200);
        var finished=terminalTranslation(task);
        assertAll(
                ()->assertEquals(50,partial.get("progress")),
                ()->assertTrue(partial.get("step").toString().contains("未生成")),
                ()->assertFalse(queued.has("result")),
                ()->assertEquals(task,queued.path("id").asText()),
                ()->assertEquals(0,queued.path("progress").asInt(-1)),
                ()->assertEquals("SUCCEEDED",finished.get("status")),
                ()->assertEquals(100,finished.get("progress")),
                ()->assertEquals(1,store.list(project,"artifact").size()));
        verify(model,times(3)).generate(anyString(),anyString());
    }

    @Test void retrySeparatesSentencesAndKeepsACitationAtItsSentenceBoundary() throws Exception {
        var source="We compared both methods [8]. The trial took 1.5 seconds.";
        String id=installLines(java.util.List.of(line("a",1,"Overview.",0.1,0.12),line("b",1,source,0.1,0.15)));
        when(model.generate(anyString(),anyString())).thenReturn("概述。","比较了两种方法。试验耗时 1.5 秒。",
                "我们比较了两种方法。","试验耗时 1.5 秒。");
        String task=send(owner,"/papers/"+id+"/translate",null,Map.of("parseRevision",1,"targetLanguage","zh"),200)
                .path("id").asText();
        assertEquals("PARTIAL",terminalTranslation(task).get("status"));
        send(owner,"/tasks/"+task+"/retry",null,Map.of(),200);
        var latest=terminalTranslation(task);
        assertEquals("SUCCEEDED",latest.get("status"));
        var segments=json.valueToTree(latest).at("/result/data/segments");
        assertEquals(2,segments.size());
        assertEquals(source,segments.get(1).path("source").asText());
        assertEquals("我们比较了两种方法 [8]。试验耗时 1.5 秒。",segments.get(1).path("translated").asText());
        verify(model,times(4)).generate(anyString(),anyString());
    }

    @Test void preserveStandaloneFormulaAndBibliographyButTranslateSurroundingProse() {
        String id=installLines(java.util.List.of(line("a",1,"·min(step_num−0.5, step_num · warmup_steps−1.5)",0.1,0.1),
                line("b",1,"Lin et al. (2021) [8]",0.1,0.2),
                line("c",1,"Our method follows Lin et al. (2021) [8].",0.1,0.3)));
        when(model.generate(anyString(),anyString())).thenReturn("我们的方法沿用 Lin 等人 (2021) [8]。");
        var parts=json.valueToTree(documents.translate(project,id,"zh")).at("/data/segments");
        assertEquals("FORMULA",parts.get(0).path("preservedReason").asText());
        assertEquals("REFERENCE",parts.get(1).path("preservedReason").asText());
        assertEquals("我们的方法沿用 Lin 等人 (2021) [8]。",parts.get(2).path("translated").asText());
        verify(model,times(1)).generate(anyString(),anyString());
    }

    @Test void diagramIdentifiersAndNumberedFootnotesRemainSeparateFromBodyText() {
        var lines=new java.util.ArrayList<Map<String,Object>>();
        lines.add(line("a",1,"Results were collected in the field",0.1,0.86));
        lines.add(line("b",1,"3We collected additional measurements.",0.12,0.88));
        var diagram=new java.util.HashMap<>(line("c",2,"Output-Input Layer7",0.1,0.14));
        diagram.put("type","heading");
        lines.add(diagram);
        for(int i=0;i<30;i++){
            var label=new java.util.HashMap<>(line("x"+i,2,"word",0.15,0.2+i*.015));
            label.put("bbox",java.util.List.of(0.15,0.2+i*.015,0.19,0.21+i*.015));
            lines.add(label);
        }
        String id=installLines(lines);
        when(model.generate(anyString(),anyString())).thenReturn("现场采集了结果","3另作测量。");
        var parts=json.valueToTree(documents.translate(project,id,"zh")).at("/data/segments");
        assertEquals(lines.size(),parts.size());
        assertEquals("LAYOUT",parts.get(2).path("preservedReason").asText());
        verify(model,times(2)).generate(anyString(),anyString());
    }

    @Test void isolatedMathGlyphsAndWrappedFunctionDefinitionsAreNotSentToTheModel() {
        var lines=java.util.List.of(line("a",1,"Overview",0.1,0.1),
                line("b",1,"K",0.1,0.2),line("c",1,"Attention(Q,K, V) = dropout(softmax( √",0.1,0.3),
                line("d",1,"))V",0.1,0.4),line("e",1,"d",0.1,0.5),
                line("f",1,"The shortcut d works.",0.1,0.6));
        when(model.generate(anyString(),anyString())).thenReturn("概述","快捷方式 d 有效。");
        var segments=json.valueToTree(documents.translate(project,installLines(lines),"zh")).at("/data/segments");
        assertEquals(lines.size(),segments.size());
        for(int i=1;i<=4;i++) {
            assertEquals("FORMULA",segments.get(i).path("preservedReason").asText());
            assertEquals(lines.get(i).get("text"),segments.get(i).path("translated").asText());
        }
        verify(model,times(2)).generate(anyString(),anyString());
    }

    private Map<String,Object> span(String id, String text, double x, double y, double right) {
        var row=new java.util.HashMap<>(line(id,1,text,x,y));
        row.put("bbox",java.util.List.of(x,y,right,y+0.01));
        return row;
    }

    @Test void rightHandSentenceContinuesOnlyWithProofOfAPrecedingFragmentAndFullWidthLine() {
        String id=installLines(java.util.List.of(
                span("a","Previous sentence.",0.1,0.1,0.4),
                span("b","We compare the",0.41,0.1,0.8),
                span("c","methods with a dimension of",0.1,0.115,0.8),
                span("d","256.",0.1,0.13,0.16),
                span("e","Separate right column",0.41,0.2,0.8),
                span("f","not a continuation.",0.1,0.215,0.8)));
        when(model.generate(anyString(),anyString())).thenReturn("前句。","我们对比维度为 256 的方法。","右栏","独立行。");
        var parts=json.valueToTree(documents.translate(project,id,"zh")).at("/data/segments");
        assertEquals(4,parts.size());
        assertEquals(json.valueToTree(java.util.List.of("b","c","d")),parts.get(1).get("sourceBlockIds"));
        verify(model).generate(anyString(),eq("We compare the methods with a dimension of 256."));
    }

    @Test void corruptedMathOrderIsFlaggedAndNeverSentToTheModelOrSavedAsTranslation() throws Exception {
        var lines=java.util.List.of(
                span("prev","Previous result.",0.1,0.1,0.8),
                span("a","We normalize by",0.1,0.15,0.41),
                span("b","all observed terms",0.48,0.15,0.8),
                span("c","a√nd",0.42,0.15,0.47),
                span("d","the denominator",0.1,0.165,0.43),
                span("e","is positive.",0.1,0.18,0.21),
                span("f","equals x, which",0.44,0.165,0.8),
                span("next","The following result.",0.1,0.22,0.8));
        String id=installLines(lines);
        when(model.generate(anyString(),anyString())).thenAnswer(c->switch(c.<String>getArgument(1)){
            case "Previous result." -> "前一条结果。";
            case "The following result." -> "下一条结果。";
            default -> "误译内容。";
        });
        var result=documents.translate(project,id,"zh");
        assertEquals("PARTIAL",result.get("status"));
        var data=json.valueToTree(result.get("data"));
        int reviews=data.path("reviewSegments").asInt();
        assertTrue(reviews>0);
        assertTrue(data.path("reviewRequired").asBoolean());
        assertEquals(2,data.path("translatedSegments").asInt());
        assertEquals(reviews,data.path("preservedSegments").asInt());
        assertEquals(reviews+2,data.path("segments").size());
        var found=new java.util.ArrayList<String>();
        for(var row:data.path("segments")){
            if(!row.has("preservedReason"))continue;
            assertEquals("REVIEW_LAYOUT",row.path("preservedReason").asText());
            assertEquals(row.get("source"),row.get("translated"));
            if(row.has("blockId"))found.add(row.get("blockId").asText());
            else for(var value:row.get("sourceBlockIds"))found.add(value.asText());
        }
        assertEquals(java.util.List.of("a","b","c","d","e","f"),found);
        String file=java.nio.file.Files.readString(store.file(project,result.get("fileRef").toString()));
        assertTrue(file.startsWith("> 译稿待复核 · "+reviews+" 段保留原文，请对照原件。\n\n前一条结果。"));
        assertFalse(file.contains("误译内容"));
        assertEquals(file,result.get("content"));
        assertEquals(2,store.list(project,"translation_segment").size());
        var existing=documents.translate(project,id,"zh");
        assertEquals("PARTIAL",existing.get("status"));
        assertEquals(data,json.valueToTree(existing.get("data")));
        assertEquals(1,store.list(project,"artifact").size());
        verify(model,times(2)).generate(anyString(),anyString());
    }

    @Test void aRadicalInAnOrdinaryFormulaIsNotALayoutFailure() {
        String id=installLines(java.util.List.of(span("a","We use the factor √x.",0.1,0.15,0.8),
                span("b","This remains stable.",0.1,0.165,0.8)));
        when(model.generate(anyString(),anyString())).thenReturn("采用因子 √x。","该值保持稳定。");
        var result=documents.translate(project,id,"zh");
        var data=json.valueToTree(result.get("data"));
        assertFalse(data.path("reviewRequired").asBoolean(true));
        assertEquals(0,data.path("reviewSegments").asInt(-1));
        assertEquals(2,data.path("translatedSegments").asInt(-1));
        assertFalse(result.containsKey("status"));
        verify(model,times(2)).generate(anyString(),anyString());
    }

    @Test void flattenedExponentsAndDetachedSubscriptsAreNotRewrittenAsSubtraction() {
        String full="rate = d−0.5 ·min(step−0.5, step · warmup−1.5)";
        String detached="z−0.5width";
        String id=installLines(java.util.List.of(line("a",1,full,0.1,0.10),
                line("b",1,"(4)",0.1,0.2),line("c",1,"width",0.1,0.3),
                line("d",2,detached,0.1,0.10),line("e",2,"Learning rate",0.1,0.3)));
        when(model.generate(anyString(),anyString())).thenReturn("学习率");
        var result=documents.translate(project,id,"zh");
        var data=json.valueToTree(result.get("data"));
        assertEquals("PARTIAL",result.get("status"));
        assertEquals(3,data.path("reviewSegments").asInt());
        assertEquals(1,data.path("translatedSegments").asInt());
        for(int idx:new int[]{0,2,3}){
            var row=data.path("segments").get(idx);
            assertEquals("REVIEW_LAYOUT",row.path("preservedReason").asText());
            assertEquals(row.get("source"),row.get("translated"));
        }
        assertEquals(1,store.list(project,"translation_segment").size());
        verify(model,times(1)).generate(anyString(),eq("Learning rate"));
    }

    @Test void lostConditionsAreMarkedForSourceReviewAndNeverCached() {
        String head="With a single attention head, averaging limits this.";
        String dataset="We used 8K tokens for the ABC only setting and 12K for the semi-supervised setting.";
        String neighborhood="We used a neighborhood centered around the corresponding output position.";
        String id=installLines(java.util.List.of(line("a",1,head,0.1,0.1),
                line("b",1,dataset,0.1,0.2),line("c",1,neighborhood,0.1,0.3)));
        when(model.generate(anyString(),anyString())).thenReturn("该方法限制平均。",
                "我们使用了 8K 个词，在半监督设置下使用 12K 个词。","我们以输入中心为邻域。");
        var result=documents.translate(project,id,"zh");
        var data=json.valueToTree(result.get("data"));
        assertEquals("PARTIAL",result.get("status"));
        assertEquals(3,data.path("reviewSegments").asInt());
        assertEquals(0,data.path("translatedSegments").asInt(-1));
        assertTrue(store.list(project,"translation_segment").isEmpty());
        for(var row:data.path("segments")){
            assertEquals("REVIEW_SCOPE",row.path("preservedReason").asText());
            assertEquals(row.get("source"),row.get("translated"));
        }
        assertFalse(result.toString().contains("该方法限制平均"));
    }

    @Test void validTranslatedScopeAndEquivalentTerminologySurvive() {
        String id=installLines(java.util.List.of(
                line("a",1,"With a single attention head, averaging limits this.",0.1,0.1),
                line("b",1,"We used 8K tokens for the ABC only setting and 12K for the semi-supervised setting.",0.1,0.2),
                line("c",1,"We used a neighborhood centered on the corresponding output position.",0.1,0.3),
                line("d",1,"There are two different heads in the encoder self-attention.",0.1,0.4),
                line("e",1,"Several positional encodings can be used.",0.1,0.5),
                line("f",1,"We use beam search with a beam size of 7.",0.1,0.6)));
        when(model.generate(anyString(),anyString())).thenReturn("仅使用一个注意力头时，平均会限制这一能力。",
                "仅用 ABC 时选择 8K 个词元，半监督设置下选择 12K 个词元。","以相应输出位置为中心构造邻域。",
                "编码器自注意力有两个不同角度。","可以使用多种位移编码。","我们使用了带7个候选词的beam搜索。");
        var result=documents.translate(project,id,"zh");
        String content=result.get("content").toString();
        assertFalse(result.containsKey("status"));
        assertTrue(content.contains("不同注意力头") || content.contains("不同的注意力头"));
        assertTrue(content.contains("位置编码"));
        assertTrue(content.contains("束宽为 7"));
        assertFalse(content.contains("候选词"));
        assertEquals(6,store.list(project,"translation_segment").size());
    }

    @Test void anUnmarkedAcronymNumberWithMatchingNoteCannotBePresentedAsAMeasurement(){
        String id=installLines(java.util.List.of(span("a","We estimated the cost for each CPU 6.",0.1,0.2,0.8),
                span("b","We used CPU 7.",0.1,0.4,0.8),span("note","6We measured separately.",0.1,0.89,0.8)));
        when(model.generate(anyString(),anyString())).thenAnswer(call->switch(call.<String>getArgument(1)){
            case "We used CPU 7." -> "我们使用 CPU 7。";
            case "6We measured separately." -> "6 单独测量。";
            default -> "我们按 CPU 6 进行估算。";
        });
        var parts=json.valueToTree(documents.translate(project,id,"zh")).at("/data/segments");
        assertEquals("REVIEW_LAYOUT",parts.get(0).path("preservedReason").asText());
        assertEquals("我们使用 CPU 7。",parts.get(1).path("translated").asText());
        verify(model,times(2)).generate(anyString(),anyString());
    }

    @Test void ambiguousInputIdsCannotYieldAPublishedTranslation() {
        String id=installLines(java.util.List.of(line("a",1,"A first line.",0.1,0.1),line("a",1,"A duplicate.",0.1,0.115)));
        when(model.generate(anyString(),anyString())).thenReturn("译文。");
        assertThrows(IllegalArgumentException.class,()->documents.translate(project,id,"zh"));
        assertTrue(store.list(project,"artifact").isEmpty());
        verify(model,never()).generate(anyString(),anyString());
    }

    @Test void insetFirstLineAndAShortContinuationShareOneTranslation() {
        var beginning=new java.util.HashMap<>(line("a",1,"The prediction depends on the context",0.23,0.1));
        beginning.put("bbox",java.util.List.of(0.23,0.1,0.49,0.11));
        var ending=new java.util.HashMap<>(line("b",1,"alone.",0.1,0.115));
        ending.put("bbox",java.util.List.of(0.1,0.115,0.16,0.125));
        var id=installLines(java.util.List.of(beginning,ending));
        when(model.generate(anyString(),anyString())).thenReturn("预测仅取决于上下文。");
        var result=documents.translate(project,id,"zh");
        assertEquals(1,json.valueToTree(result.get("data")).path("segments").size());
        verify(model).generate(anyString(),eq("The prediction depends on the context alone."));
    }

    @Test void shortHeadingsAndProseContainingAnEquationAreNotClassifiedAsLayout() {
        var title=new java.util.HashMap<>(line("a",1,"Background",0.1,0.1));
        title.put("bbox",java.util.List.of(0.1,0.1,0.18,0.11));
        var id=installLines(java.util.List.of(title,line("b",1,"The output has dimension d = 256.",0.1,0.2)));
        when(model.generate(anyString(),anyString())).thenReturn("背景","输出维度为 d = 256。");
        var result=documents.translate(project,id,"zh");
        assertEquals("背景\n\n输出维度为 d = 256。",result.get("content").toString().strip());
    }

    @Test void exportedMarkdownPreservesMultilineCodeAndMathAcrossSourceBlocks() throws Exception {
        String code="```python\nprint('keep me')\n```";
        String math="$$\nX = Y + Z\n$$";
        String source="Result\n"+code+"\n"+math+"\nConclusion";
        var paper=documents.upload(project,"paper.md",new java.io.ByteArrayInputStream(
                source.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String id=paper.get("id").toString();
        var parsed=documents.parse(project,id);
        when(model.generate(anyString(),anyString())).thenAnswer(call->switch((String)call.getArgument(1)) {
            case "Result" -> "结果";
            case "Conclusion" -> "结论";
            default -> "改写了受保护的原文";
        });
        var result=documents.translate(project,id,"zh");
        String exported=java.nio.file.Files.readString(store.file(project,result.get("fileRef").toString()));
        assertEquals(result.get("content"),exported);
        assertTrue(exported.contains(code) && exported.contains(math),exported);
        assertTrue(exported.contains("结果") && exported.contains("结论"));
        var blocks=json.valueToTree(parsed.get("blocks"));
        var segments=json.valueToTree(result.get("data")).path("segments");
        assertEquals(8,segments.size());
        for(int i=0;i<segments.size();i++) {
            assertEquals(blocks.get(i).path("id"),segments.get(i).path("blockId"));
            assertEquals(blocks.get(i).path("text"),segments.get(i).path("source"));
            assertEquals(blocks.get(i).path("page"),segments.get(i).path("page"));
        }
        verify(model,times(2)).generate(anyString(),anyString());
    }

    @Test void missingPagesKeepAvailableSegmentsButDoNotReportAFullTranslation() throws Exception {
        String id=original.get("id").toString();
        original.put("status","PARTIAL");
        original.put("failedPages",1);
        original.put("pageCount",2);
        store.put(project,"paper",id,original);
        String translated="Are there any image experiments?";
        when(model.generate(anyString(),anyString())).thenReturn(translated);
        var result=documents.translate(project,id,"en");
        assertEquals("PARTIAL",result.get("status"));
        var data=json.valueToTree(result.get("data"));
        assertEquals(1,data.path("failedPages").asInt());
        assertEquals(translated,data.path("segments").get(0).path("translated").asText());
        String exported=java.nio.file.Files.readString(store.file(project,result.get("fileRef").toString()));
        assertTrue(exported.contains("部分译文") && exported.contains(translated),exported);
        assertEquals(exported,result.get("content"));
    }

    @Test void EnglishSentenceEchoIsNotAChineseTranslation() throws Exception {
        String source="The first training step took about 12 seconds.";
        when(model.generate(anyString(),anyString())).thenReturn(source.replace("training ","training\n"));
        send(owner,route(),null,query(1,source,"zh"),400);
    }

    @Test void invalidSelectionsAndStaleVersionsNeverReachGeneration() throws Exception {
        when(model.generate(anyString(),anyString())).thenReturn("unexpected");
        send(owner,route(),null,query(2,"已换页","zh"),409);
        send(owner,route(),null,query(1.5,"bad revision","zh"),422);
        send(owner,route(),null,query(1,"🌐".repeat(1001),"en"),422);
        send(owner,route(),null,query(1,"  ","zh"),422);
        send(owner,route(),null,query(1,Map.of("text","x"),"en"),422);
        send(owner,route(),null,query(1,"sample","es"),422);
        send(owner,"/papers/"+original.get("id")+"/translate",null,Map.of("targetLanguage","zh","parseRevision",2),409);
        verify(model, never()).generate(anyString(), anyString());
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void lateTranslationIsRejectedIfTheSourceIsReparsed() throws Exception {
        when(model.generate(anyString(),anyString())).thenAnswer(invocation -> {
            original.put("parseRevision",2);
            store.put(project,"paper",original.get("id").toString(),original);
            return "previous revision";
        });
        send(owner,route(),null,query(1,"training","zh"),409);
        verify(model).generate(anyString(),eq("training"));
    }
    @Test void selectedLiteralsAreProtectedAndMissingOnesAreRejected() throws Exception {
        String text = "变量 $x_i$，代码 `run()`，参见 [11]。";
        when(model.generate(anyString(),anyString())).thenAnswer(call -> {
            String masked = call.getArgument(1);
            assertFalse(masked.contains("run()") || masked.contains("[11]") || masked.contains("$x_i$"));
            return masked.replace("变量","variable");
        }).thenReturn("lost all placeholders");
        var result=send(owner,route(),null,query(1,text,"en"),200);
        assertEquals(text.replace("变量","variable"),result.path("translation").asText());
        send(owner,route(),null,query(1,text,"en"),400);
    }

    @Test void anOutdatedFullTranslationCannotBePublishedAsCurrent() {
        String id=original.get("id").toString();
        when(model.generate(anyString(),anyString())).thenAnswer(call -> {
            original.put("parseRevision",2);
            store.put(project,"paper",id,original);
            return "Translation of the previous revision.";
        });
        var rejected = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> documents.translate(project,id,"en"));
        assertEquals(409,rejected.getStatusCode().value());
        assertTrue(store.list(project,"artifact").isEmpty());
    }
}
