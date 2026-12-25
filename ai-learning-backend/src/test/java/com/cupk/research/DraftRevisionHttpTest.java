package com.cupk.research;

import com.cupk.research.core.VerificationDrafts;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** D09/D10/D11/T08. The worker and database are real; only the publications are synthetic. */
class DraftRevisionHttpTest extends VerificationHttpFixture {
    @Autowired VerificationDrafts drafts;
    private JsonNode run;
    private List<JsonNode> decisions;
    private String path,draftId;
    private String key() {return UUID.randomUUID().toString();}

    private void open(boolean partial) throws Exception {
        var d0=fixture("D06/D0");
        var d1=fixture("D06/D1");
        var d2=fixture("D06/D2");
        if(partial) {
            d2.put("status","PARTIAL");
            d2.put("failedPages",1);
            d2.put("pageCount",2);
            d2.put("pages",List.of(Map.of("page",1,"status","FAILED"),Map.of("page",2,"status","READY")));
            d2=store.put(project,"paper",d2.get("id").toString(),d2);
        }
        var refs=threeClaims(d0);
        var plan=enginePreview(List.of(refs.getFirst(),refs.getLast()),List.of(d0,d1,d2));
        var receipt=send(owner,"/runs",key(),confirmation(plan),202);
        for(int i=0;i<180;i++){
            tasks.dispatch();
            run=readRun(receipt.get("runId").asText());
            if(!Set.of("RUNNING","QUEUED").contains(run.path("status").asText()))break;
            Thread.sleep(75);
        }
        assertEquals(partial?"PARTIAL":"SUCCEEDED",run.path("status").asText());
        decisions=finals(run,"SUPPORTED",partial?"PENDING":"SUPPORTED");
        newDraft();
    }

    private void newDraft() throws Exception {
        draftId=send(owner,"/drafts",key(),Map.of("scopeId",run.get("scopeId"),"title","编辑复核"),201)
                .get("draftId").asText();
        path="/drafts/"+draftId;
    }
    private JsonNode details() throws Exception {
        var response=http.perform(get(root+path).param("include","details").header("Authorization",owner))
                .andReturn().getResponse();
        assertEquals(200,response.getStatus());
        return json.readTree(response.getContentAsByteArray());
    }
    private Map<String,Object> select(int n){
        var choice=new LinkedHashMap<String,Object>();
        for(var name:List.of("claimId","claimRev","sentenceId","sentenceRev","decisionRev"))
            choice.put(name,decisions.get(n).get(name));
        return choice;
    }
    private JsonNode insert(int rev,List<?> selected,int status) throws Exception {
        return send(owner,path+"/insert",key(),Map.of("draftRev",rev,"scopeId",run.get("scopeId"),
                "runId",run.get("runId"),"artifactRev",run.get("artifactRev"),"selected",selected),status);
    }
    private Map<String,Object> line(JsonNode row,String text){
        return Map.of("lineId",row.get("lineId"),"lineRev",row.get("lineRev"),"text",text);
    }
    private JsonNode edit(int rev,List<?> changes) throws Exception {
        var response=http.perform(put(root+path).header("Authorization",owner).contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("draftRev",rev,"lines",changes)))).andReturn().getResponse();
        assertEquals(200,response.getStatus());
        return json.readTree(response.getContentAsByteArray());
    }
    private JsonNode undo(int rev) throws Exception {
        return send(owner,path+"/undo",key(),Map.of("draftRev",rev,"confirmed",true),200);
    }

    @Test void partialRetryPreservesIndependentAdoptionsButCannotGrantNewOnes() throws Exception {
        open(true);
        var row=insert(1,List.of(select(0)),200).at("/lines/0");
        String id=run.get("runId").asText();
        var task=store.get(project,"task",id);
        // Freeze the retry window, without racing the scheduler.
        task.put("status","RUNNING");
        store.put(project,"task",id,task);
        try {
            var saved=edit(2,List.of(line(row,row.get("text").asText()),Map.of("text","手动旁注")));
            assertEquals("VERIFIED",saved.at("/lines/0/status").asText());
            newDraft();
            insert(1,List.of(select(0)),422);
        } finally {
            task=store.get(project,"task",id);
            task.put("status","PARTIAL");
            store.put(project,"task",id,task);
        }
    }

    @Test void expandedClaimNeedsTwoSeparateModalitiesAndExactReconfirmationBeforeReplacement() throws Exception {
        open(false);
        var first=insert(1,List.of(select(0)),200).at("/lines/0");
        var originalText=first.path("text").asText();
        var edited=edit(2,List.of(line(first,"三种模态均已解决。"))).at("/lines/0");
        var issue=details().at("/reviewIssues/0");
        assertEquals(originalText,issue.path("originalText").asText());
        assertTrue(issue.path("message").asText().contains("音频"));
        assertTrue(issue.path("message").asText().contains("视频"));
        var replace=select(0);
        replace.put("replaceLineId",first.get("lineId"));
        replace.put("replaceLineRev",2);
        insert(3,List.of(select(1),replace),422);
        assertEquals(1,details().path("lines").size());
        var reverted=edit(3,List.of(line(edited,originalText))).at("/lines/0");
        assertEquals("INVALIDATED",reverted.path("status").asText());
        insert(4,List.of(replace),409);
        replace.put("replaceLineRev",3);
        var result=insert(4,List.of(replace),200);
        assertEquals(1,result.get("lines").size());
        assertEquals(first.get("lineId"),result.at("/insertedLineIds/0"));
        assertEquals(4,result.at("/lines/0/lineRev").asInt());
        assertEquals("VERIFIED",result.at("/lines/0/status").asText());
        assertEquals("RESTORE",details().at("/undoPreview/items/0/action").asText());
        var restored=undo(5);
        assertEquals("INVALIDATED",restored.at("/lines/0/status").asText());
        assertEquals(5,restored.at("/lines/0/lineRev").asInt());
        assertTrue(restored.get("referenceIds").isEmpty());
    }

    @Test void undoKeepsManualChangesAndRebuildsOnlyTheRemainingBibliography() throws Exception {
        open(false);
        var saved=insert(1,List.of(select(0),select(1)),200);
        var a=saved.at("/lines/0");
        var b=saved.at("/lines/1");
        var text="换用十六层，末点 2.90 bits/dim。";
        edit(2,List.of(line(a,text),line(b,b.path("text").asText()),Map.of("text","保留旁注")));
        var view=details();
        var issue=view.at("/reviewIssues/0/message").asText();
        assertTrue(issue.contains("配置") && issue.contains("数值"),issue);
        assertTrue(view.at("/undoPreview/changedSinceInsert").asBoolean());
        assertEquals("KEEP_EDIT",view.at("/undoPreview/items/0/action").asText());
        assertEquals("REMOVE",view.at("/undoPreview/items/1/action").asText());
        send(owner,path+"/undo",key(),Map.of("draftRev",2,"confirmed",true),409);
        send(owner,path+"/undo",key(),Map.of("draftRev",3,"confirmed",false),422);
        var body=Map.of("draftRev",3,"confirmed",true);
        var result=send(owner,path+"/undo","same",body,200);
        assertEquals(result,send(owner,path+"/undo","same",body,200));
        assertEquals(text,result.at("/lines/0/text").asText());
        assertEquals("保留旁注",result.at("/lines/1/text").asText());
        assertTrue(result.get("referenceIds").isEmpty());
        assertFalse(details().at("/undoPreview/canUndo").asBoolean());
    }

    @Test void untouchedUndoIsOwnerBoundAndLeavesPreexistingVerifiedLines() throws Exception {
        open(false);
        var initial=insert(1,List.of(select(0)),200);
        insert(2,List.of(select(1)),200);
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->
                drafts.undo(-1,project,draftId,key(),Map.of("draftRev",3,"confirmed",true)));
        send(other,path+"/undo",key(),Map.of("draftRev",3,"confirmed",true),404);
        assertFalse(details().at("/undoPreview/changedSinceInsert").asBoolean());
        var result=undo(3);
        assertEquals(initial.get("referenceIds"),result.get("referenceIds"));
        assertEquals(initial.get("lines"),result.get("lines"));
    }
}
