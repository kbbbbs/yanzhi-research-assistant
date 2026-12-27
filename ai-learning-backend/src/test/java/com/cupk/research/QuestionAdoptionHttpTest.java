package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** A terminal task is a server record. The browser submits only references to decisions. */
class QuestionAdoptionHttpTest extends VerificationHttpFixture {
    private final String raw="A 🌍 model uses 8 P100 GPUs.";
    private String taskRoute, taskId;
    private final Map<String,Object> first=Map.of("attempt",1,"claimIndex",1);
    private final Map<String,Object> second=Map.of("attempt",1,"claimIndex",2);

    private Map<String,Object> fixtureTask(String status,String resultStatus) {
        var doc=new LinkedHashMap<>(original);
        doc.put("blocks", List.of(Map.of("id","b","text","🌐"+quote,"page",1),
                Map.of("id","source","text",raw,"page",2)));
        original=store.put(project,"paper",original.get("id").toString(),doc);
        Object pid=original.get("id");
        var source=Map.<String,Object>of("id","chunk-A","paperId",pid,"label",1,"blockId","source",
                "page",2,"text",raw,"indexVersion","idx-0","documentVersion",1,"parseRevision",1);
        var check=new LinkedHashMap<>(source);
        check.put("text","模型使用 8 张 P100 GPU。");
        check.put("code","ACCEPTED");check.put("accepted",true);check.put("adoptable",true);check.put("attempt",1);
        check.put("claimIndex",1);check.put("citation",1);
        check.put("quote",raw.substring(5));check.put("quoteStart",5);check.put("quoteEnd",raw.length());
        check.put("anchor",Map.of("versionId",pid,"parseRev",1,"blockId","source","page",2,
                "start",4,"end",raw.codePointCount(0,raw.length())));
        var next=new LinkedHashMap<>(check);
        next.put("claimIndex",2);next.put("text","此处报告 P100 GPU。");
        Map<String,Object> rejected=Map.of("attempt",1,"claimIndex",3,"accepted",false,
                "message","价格没有出处","code","NUMBER_UNSUPPORTED","text","错误事实");
        var checks=resultStatus.equals("NO_EVIDENCE")?List.of(rejected):List.of(check,next,rejected);
        var task=store.put(project,"task",null,Map.of("ownerId",2,"type","ask","status",status,"attempts",status.equals("QUEUED")?0:1,
                "input",Map.of("question","报告了什么 GPU？","paperIds", List.of(pid)),
                "result", Map.of("status",resultStatus,"citations",List.of(source),"claimChecks",checks)));
        taskId=task.get("id").toString();taskRoute="/questions/"+taskId;
        return task;
    }

    private Map<String,Object> choose(List<?> selected) {
        return new LinkedHashMap<>(Map.of("taskRev",1,"draftId","NEW","draftRev",0,
                "title","问答核验稿","selected",selected));
    }

    private JsonNode preview(Map<String,Object> input) throws Exception {
        return send(owner,taskRoute+"/preview",null,input,200);
    }

    private Map<String,Object> token(JsonNode preview) {
        return Map.of("previewId",preview.path("previewId").asText());
    }

    private JsonNode fetch(String who,String route,int expected) throws Exception {
        var res=http.perform(get(root+route).header("Authorization",who)).andReturn().getResponse();
        assertEquals(expected,res.getStatus());
        return json.readTree(res.getContentAsByteArray());
    }

    @Test void questionCopiesRelyOnTheOriginalTaskAndCannotInheritASecondTasksScope() throws Exception {
        fixtureTask("SUCCEEDED","ANSWERED");
        var source=send(owner,taskRoute+"/apply","one",token(preview(choose(List.of(first)))),200);
        String origin=taskId;
        String route="/drafts/"+source.path("draftId").asText()+"/copy";
        var restored=send(owner,route,"copy",Map.of("draftRev",2,"scopeId",source.get("scopeId")),201);
        assertEquals("VERIFIED",restored.at("/lines/0/status").asText());
        assertEquals(source.get("referenceIds"),restored.get("referenceIds"));
        assertEquals(origin,fetch(owner,"/drafts",200).at("/0/runId").asText());
        fixtureTask("SUCCEEDED","ANSWERED");
        var target=send(owner,taskRoute+"/apply","two",token(preview(choose(List.of(second)))),200);
        var cross=send(owner,route,"another",Map.of("draftRev",2,"scopeId",target.get("scopeId")),201);
        assertEquals(target.get("scopeId"),cross.get("scopeId"));
        assertEquals("INVALIDATED",cross.at("/lines/0/status").asText());
        assertTrue(cross.path("referenceIds").isEmpty());
        assertEquals("VERIFIED",fetch(owner,"/drafts/"+source.get("draftId").asText(),200).at("/lines/0/status").asText());
    }

    @Test void previewIsReadOnlyAndRetryCreatesOneVerifiedDraftWithExportableEvidence() throws Exception {
        fixtureTask("SUCCEEDED","ANSWERED");
        var preview=preview(choose(List.of(first)));
        assertFalse(preview.path("previewId").asText().isBlank());
        assertTrue(fetch(owner,"/drafts",200).isEmpty());
        var src=preview.at("/lines/0/sources/0");
        assertEquals(raw.substring(5),src.path("quote").asText());
        assertEquals(4,src.at("/anchor/start").asInt());
        assertEquals(2,src.path("page").asInt());
        var saved=send(owner,taskRoute+"/apply","apply",token(preview),200);
        assertEquals(saved,send(owner,taskRoute+"/apply","apply",token(preview),200));
        send(owner,taskRoute+"/apply","different",token(preview),409);
        assertEquals(1,fetch(owner,"/drafts",200).size());
        assertEquals("VERIFIED",saved.at("/lines/0/status").asText());
        assertEquals("模型使用 8 张 P100 GPU。",saved.at("/lines/0/text").asText());
        assertEquals(1,saved.path("referenceIds").size());
        String route="/drafts/"+saved.path("draftId").asText();
        var request=Map.of("draftRev",saved.path("draftRev").asInt(),"mode","VERIFIED");
        var ticket=send(owner,route+"/preflight","export",request,200);
        assertTrue(ticket.path("downloadable").asBoolean());
        var export=http.perform(get(root+route+"/exports/"+ticket.path("ticket").asText()).header("Authorization",owner))
                .andReturn().getResponse();
        assertEquals(200,export.getStatus());
        assertTrue(export.getContentAsString(java.nio.charset.StandardCharsets.UTF_8).contains("P100"));
        var changed=new LinkedHashMap<>(original);changed.put("indexVersion","new");
        store.put(project,"paper",original.get("id").toString(),changed);
        assertEquals("INVALIDATED",fetch(owner,route,200).at("/lines/0/status").asText());
        assertFalse(send(owner,route+"/preflight","new",request,200).path("downloadable").asBoolean());
    }

    @Test void noClientWordingNoRejectedOrDuplicateSentenceNoUnfinishedOrCancelledOutput() throws Exception {
        for(String status:List.of("RUNNING","CANCELLED","FAILED","QUEUED")){
            // The shared dispatcher also runs other real verification tests. Never release a
            // synthetic pending answer for execution or leave it in the shared queue.
            synchronized(tasks) {
                fixtureTask(status,"ANSWERED");
                try { send(owner,taskRoute+"/preview",null,choose(List.of(first)),422); }
                finally { if(status.equals("QUEUED") || status.equals("RUNNING"))tasks.cancel(project,taskId); }
            }
        }
        fixtureTask("SUCCEEDED","ANSWERED");
        var forged=choose(List.of(first));forged.put("text","来自浏览器的伪造句子。");
        send(owner,taskRoute+"/preview",null,forged,422);
        send(owner,taskRoute+"/preview",null,choose(List.of(first,first)),422);
        send(owner,taskRoute+"/preview",null,choose(List.of(first,Map.of("attempt",1,"claimIndex",3))),422);
        send(other,taskRoute+"/preview",null,choose(List.of(first)),404);
        send(owner,taskRoute+"/apply","fake",Map.of("previewId","missing"),404);
        assertTrue(fetch(owner,"/drafts",200).isEmpty());
    }

    @Test void partialAnswerKeepsIndependentFactAndChecksExistingDraftRevisionAndPosition() throws Exception {
        fixtureTask("PARTIAL","PARTIAL");
        var created=send(owner,taskRoute+"/apply","first",token(preview(choose(List.of(first)))),200);
        String draft=created.path("draftId").asText();
        var target=choose(List.of(second));target.remove("title");
        target.put("draftId",draft);target.put("draftRev",created.path("draftRev").asInt());
        target.put("afterLineId",created.at("/lines/0/lineId").asText());
        var insert=preview(target);var pending=preview(target);
        var saved=send(owner,taskRoute+"/apply","second",token(insert),200);
        assertEquals(2,saved.path("lines").size());
        assertEquals("此处报告 P100 GPU。",saved.at("/lines/1/text").asText());
        assertEquals(1,saved.path("referenceIds").size());
        send(owner,taskRoute+"/apply","another",token(pending),409);
        target.put("draftRev",saved.path("draftRev").asInt());
        send(owner,taskRoute+"/preview",null,target,422);
        var undone=send(owner,"/drafts/"+draft+"/undo","undo",Map.of("draftRev",saved.path("draftRev").asInt(),"confirmed",true),200);
        assertEquals(1,undone.path("lines").size());
    }

    @Test void staleTaskAndStaleSourceFailClosedAtConfirmationWithoutCreatingDraft() throws Exception {
        var task=fixtureTask("SUCCEEDED","ANSWERED");
        var preview=preview(choose(List.of(first)));
        var cancelled=new LinkedHashMap<>(task);
        cancelled.put("status","CANCELLED");store.put(project,"task",taskId,cancelled);
        send(owner,taskRoute+"/apply","cancelled",token(preview),409);
        fixtureTask("SUCCEEDED","ANSWERED");
        preview=preview(choose(List.of(first)));
        var revised=new LinkedHashMap<>(original);revised.put("blocks",List.of(Map.of("id","source","text","改写原句","page",2)));
        store.put(project,"paper",original.get("id").toString(),revised);
        send(owner,taskRoute+"/apply","stale",token(preview),409);
        assertTrue(fetch(owner,"/drafts",200).isEmpty());
    }

    @Test void oldTimeoutReceiptCannotBeSavedAsAMissingFact() throws Exception {
        var task=fixtureTask("SUCCEEDED","NO_EVIDENCE");
        task.put("result",Map.of("status","NO_EVIDENCE",
                "generationAttempts",List.of(Map.of("attempt",1,"status","TIMED_OUT")),
                "claimChecks",List.of(Map.of("attempt",1,"code","GENERATION_TIMEOUT","message","生成超时"),
                        Map.of("attempt",2,"code","BUDGET_EXHAUSTED","message","无剩余预算"))));
        var revised=store.put(project,"task",taskId,task);
        send(owner,taskRoute+"/save","save-timeout",Map.of("taskRev",revised.get("revision")),422);
        assertTrue(fetch(owner,"/questions",200).isEmpty());
    }

    @Test void validNoEvidenceAfterARecoveredTimeoutMayStillSaveItsReason() throws Exception {
        var task=fixtureTask("SUCCEEDED","NO_EVIDENCE");
        task.put("result",Map.of("status","NO_EVIDENCE",
                "generationAttempts",List.of(Map.of("attempt",1,"status","TIMED_OUT"),Map.of("attempt",2,"status","COMPLETED")),
                "claimChecks",List.of(Map.of("attempt",1,"code","GENERATION_TIMEOUT","message","生成超时"),
                        Map.of("attempt",2,"code","NO_CLAIMS","message","未报告价格"))));
        var revised=store.put(project,"task",taskId,task);
        var note=send(owner,taskRoute+"/save","save-recovered",Map.of("taskRev",revised.get("revision")),200);
        assertTrue(note.path("reasons").toString().contains("未报告价格"));
    }

    @Test void saveOnlyProblemAndReasonsForUnsupportedAnswer() throws Exception {
        fixtureTask("SUCCEEDED","NO_EVIDENCE");
        send(owner,taskRoute+"/preview",null,choose(List.of(first)),422);
        var saved=send(owner,taskRoute+"/save","save",Map.of("taskRev",1),200);
        assertEquals("报告了什么 GPU？",saved.path("question").asText());
        assertTrue(saved.path("reasons").toString().contains("价格没有出处"));
        assertFalse(saved.toString().contains("错误事实"));
        assertEquals(saved,send(owner,taskRoute+"/save","save",Map.of("taskRev",1),200));
        assertEquals(1,fetch(owner,"/questions",200).size());
        fetch(other,"/questions",404);
        assertTrue(fetch(owner,"/drafts",200).isEmpty());
    }

    @Test void onlySelectedFactsInsideTheExistingVerificationScopeReachTheManuscript() throws Exception {
        fixtureTask("SUCCEEDED","ANSWERED");
        var run=runUntilDone(enginePreview(List.of(claim()),List.of(original)));
        var draft=send(owner,"/drafts","new",Map.of("scopeId",run.path("scopeId").asText(),
                "title","已有核验草稿","body","已有内容"),201);
        String draftId=draft.path("draftId").asText();
        var target=choose(List.of(first));target.remove("title");target.put("draftId",draftId);
        target.put("draftRev",draft.path("draftRev").asInt());
        var written=send(owner,taskRoute+"/apply","verified",token(preview(target)),200);
        assertEquals(2,written.path("lines").size());
        assertEquals("已有内容",written.at("/lines/0/text").asText());
        assertEquals("VERIFIED",fetch(owner,"/drafts/"+draftId,200).at("/lines/1/status").asText());
        original=paper(project,3);fixtureTask("SUCCEEDED","ANSWERED");
        target.put("draftRev",written.path("draftRev").asInt());
        send(owner,taskRoute+"/preview",null,target,422);
        assertEquals(2,fetch(owner,"/drafts/"+draftId,200).path("lines").size());
    }

    @Test void editingAnAdoptedQuestionSentenceInvalidatesItsEvidenceAndReference() throws Exception {
        fixtureTask("SUCCEEDED","ANSWERED");
        var draft=send(owner,taskRoute+"/apply","ok",token(preview(choose(List.of(first)))),200);
        String path="/drafts/"+draft.path("draftId").asText();
        var line=draft.at("/lines/0");
        var input=Map.of("draftRev",draft.path("draftRev").asInt(),"lines",List.of(Map.of("lineId",line.get("lineId").asText(),
                "lineRev",line.get("lineRev").asInt(),"text","已修改为 16 张 GPU。")));
        var response=http.perform(put(root+path).header("Authorization",owner).contentType("application/json")
                .content(json.writeValueAsBytes(input))).andReturn().getResponse();
        assertEquals(200,response.getStatus());
        var edited=json.readTree(response.getContentAsByteArray());
        assertEquals("INVALIDATED",edited.at("/lines/0/status").asText());
        assertTrue(edited.at("/lines/0/evidenceIds").isEmpty());
        assertTrue(edited.path("referenceIds").isEmpty());
    }

    @Test void realRetrievalAndValidationCanAdoptTheSecondBlockOfAChunk() throws Exception {
        var data=new LinkedHashMap<>(original);
        data.put("blocks",List.of(Map.of("id","a","text","Hardware notes.","page",1),
                Map.of("id","b","text",raw,"page",1)));
        String pid=original.get("id").toString();
        store.put(project,"paper",pid,data);
        store.put(project,"chunk",null,Map.of("paperId",pid,"indexVersion","idx-0","blockId","a",
                "sourceBlockIds",List.of("a","b"),"page",1,"text","Hardware notes.\n"+raw));
        var model=org.mockito.Mockito.mock(com.cupk.research.core.ResearchModel.class);
        org.mockito.Mockito.when(model.generate(org.mockito.Mockito.anyString(),org.mockito.Mockito.anyString(),
                org.mockito.Mockito.any(),org.mockito.Mockito.any())).thenReturn(json.writeValueAsString(
                        Map.of("claims",List.of(Map.of("text","The model uses 8 P100 GPUs.","citation",1,"quote",raw.substring(5))))));
        var reader=new com.cupk.research.documents.ResearchDocuments(store,model,
                new com.cupk.aiacademy.model.RuntimeModelProperties(),json,null);
        String ask="P100 GPUs";
        var result=reader.ask(project,List.of(pid),ask);
        var checked=json.valueToTree(result).at("/claimChecks/0");
        assertTrue(checked.path("adoptable").asBoolean());
        assertEquals("b",checked.at("/anchor/blockId").asText());
        var task=store.put(project,"task",null,Map.of("ownerId",2,"type","ask","status","SUCCEEDED","attempts",1,
                "input",Map.of("question",ask,"paperIds",List.of(pid)),"result",result));
        taskRoute="/questions/"+task.get("id");
        var plan=preview(choose(List.of(first)));
        assertEquals("b",plan.at("/lines/0/sources/0/anchor/blockId").asText());
        assertEquals(4,plan.at("/lines/0/sources/0/anchor/start").asInt());
        var saved=send(owner,taskRoute+"/apply","second-source",token(plan),200);
        assertEquals("VERIFIED",fetch(owner,"/drafts/"+saved.get("draftId").asText(),200).at("/lines/0/status").asText());
    }

    @Test void oldResultsWithoutExplicitSourceApprovalCannotBeAdopted() throws Exception {
        var task=fixtureTask("SUCCEEDED","ANSWERED");
        var result=com.cupk.research.core.ResearchOperations.map(task,"result");
        var checks=(List<?>)result.get("claimChecks");
        ((Map<?,?>)checks.getFirst()).remove("adoptable");
        var older=store.put(project,"task",taskId,task);
        var input=choose(List.of(first));input.put("taskRev",older.get("revision"));
        send(owner,taskRoute+"/preview",null,input,422);
        assertTrue(fetch(owner,"/drafts",200).isEmpty());
    }
}
