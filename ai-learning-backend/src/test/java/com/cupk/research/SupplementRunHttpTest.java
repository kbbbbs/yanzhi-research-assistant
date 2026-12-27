package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@Import(ControlledSupplement.class)
class SupplementRunHttpTest extends VerificationHttpFixture {
    @Autowired ControlledSupplement.Provider provider;
    private Map<String,Object> setup(String query,int target) throws Exception {
        provider.requests.clear();
        var d0=fixture("D06/D0");var d1=fixture("D06/D1");
        var refs=threeClaims(d0);
        var input=plan(refs.getFirst(),List.of(pin(d0),pin(d1)));
        input.put("claims",refs);
        input.put("objective","按音频证据缺口补检，再核对图像结论");
        input.put("grants",Map.of("externalSearch",true,"sources",List.of("arxiv"),"queries",List.of(query),
                "generation",List.of(),"embedding",List.of(),"ocr",List.of()));
        input.put("supplementClaims",List.of(refs.get(target).get("claimId")));
        return input;
    }
    private void rejectedSteps(String name,List<Map<String,Object>> steps) throws Exception {
        var input=setup("audio local attention",2);
        var preview=send(owner,"/plans","review-"+name,input,201);
        var invalid=new LinkedHashMap<>(input);
        invalid.put("steps",steps);
        send(owner,"/plans","new-"+name,invalid,422);
        var confirm=new LinkedHashMap<>(confirmation(preview));
        confirm.put("steps",steps);
        send(owner,"/runs","apply-"+name,confirm,422);
        tasks.dispatch();
        assertTrue(store.list(project,"task").isEmpty());
        assertTrue(provider.requests.isEmpty());
    }

    @Test void repeatedStepIdRejectedAtPreviewAndConfirmationWithoutRunOrLookup() throws Exception {
        rejectedSteps("duplicate",List.of(Map.of("stepId","s1","tool","prepare","dependsOn",List.of()),
                Map.of("stepId","s1","tool","select","dependsOn",List.of())));
    }

    @Test void cyclicDependenciesRejectedAtPreviewAndConfirmationWithoutRunOrLookup() throws Exception {
        rejectedSteps("cycle",List.of(Map.of("stepId","s1","tool","prepare","dependsOn",List.of("s2")),
                Map.of("stepId","s2","tool","select","dependsOn",List.of("s1"))));
    }

    @Test void unknownToolRejectedAtPreviewAndConfirmationWithoutRunOrLookup() throws Exception {
        rejectedSteps("unknown",List.of(Map.of("stepId","s1","tool","unknown-tool","dependsOn",List.of())));
    }

    private JsonNode read(String path) throws Exception {
        var res=http.perform(get(root+path).header("Authorization",owner)).andReturn().getResponse();
        assertEquals(200,res.getStatus(),path);
        return json.readTree(res.getContentAsByteArray());
    }
    private Map<String,Object> insert(JsonNode run,int... indices) {
        var items=new ArrayList<Map<String,Object>>();
        for(int i:indices){
            var d=run.path("decisions").get(i);
            items.add(Map.of("claimId",d.get("claimId").asText(),"claimRev",1,"decisionRev",d.get("decisionRev").asInt(),
                    "sentenceId",d.path("sentenceId").asText("forged"),"sentenceRev",1));
        }
        return Map.of("runId",run.path("runId").asText(),"scopeId",run.path("scopeId").asText(),
                "draftRev",1,"artifactRev",1,"selected",items);
    }
    @Test void reviewAfterSupplementUsesThePublishedScopeAndRetainsTheConflict() throws Exception {
        var run=runUntilDone(send(owner,"/plans","plan",setup("audio local attention",2),201));
        var scope=run.path("scopeId").asText();
        var request=new LinkedHashMap<String,Object>(Map.of("mode","REVIEW_PLAN","scopeId",scope,"confirmed",true));
        var proposal=send(owner,"/draft-assist",null,request,200);
        assertEquals(scope,proposal.path("scopeId").asText());
        assertFalse(proposal.has("body"));
        var ids=new HashSet<JsonNode>();
        for(var component:proposal.path("components"))
            for(var paper:component.path("papers"))ids.add(paper.get("versionId"));
        assertEquals(3,ids.size());
        assertTrue(ids.contains(run.at("/versions/2/versionId")));
        request.put("mode","REVIEW");
        request.put("outlineId",proposal.path("outlineId").asText());
        var result=send(owner,"/draft-assist",null,request,200);
        assertEquals("UNVERIFIED",result.path("status").asText());
        assertTrue(result.path("body").asText().contains("冲突"));
        assertEquals(0,result.path("externalCalls").asInt(-1));
        assertEquals(2,provider.requests.size());
    }

    @Test void expandedOutlineUsesOnlyAdoptableFinalSentences() throws Exception {
        var run=runUntilDone(send(owner,"/plans","plan",setup("audio local attention",2),201));
        var input=Map.of("mode","OUTLINE","scopeId",run.path("scopeId").asText(),
                "confirmed",true,"idea","核对局部注意力在不同模态的实验。");
        var output=send(owner,"/draft-assist",null,input,200);
        assertEquals(2,output.path("references").size());
        for(int i:List.of(3,5))
            assertTrue(output.path("body").asText().contains(run.at("/decisions/"+i+"/sentence").asText()));
        assertEquals(2,provider.requests.size());
    }

    @Test void originalScopeCannotImplicitlyBorrowAnExpandedExecution() throws Exception {
        var run=runUntilDone(send(owner,"/plans","plan",setup("audio local attention",2),201));
        for(var mode:List.of("OUTLINE","REVIEW_PLAN")) {
            var input=Map.of("mode",mode,"scopeId",run.path("initialScopeId").asText(),
                    "confirmed",true,"idea","只能使用原范围。");
            send(owner,"/draft-assist",null,input,409);
        }
        assertEquals(2,provider.requests.size());
    }

    @Test void onlyBoundMissingClaimCanTriggerSearch() throws Exception {
        var input=setup("audio local attention",0);
        var result=runUntilDone(send(owner,"/plans","plan",input,201));
        finals(result,"SUPPORTED","SUPPORTED","INSUFFICIENT");
        assertTrue(provider.requests.isEmpty());
        input.put("supplementClaims",List.of("not-in-plan"));
        send(owner,"/plans","unknown",input,422);
        input.put("supplementClaims",List.of());
        send(owner,"/plans","missing",input,422);
    }
    @Test void differentSplitIsIncomparable() throws Exception {
        var run=runUntilDone(send(owner,"/plans","different",setup("audio split B",2),201));
        assertEquals("INCOMPARABLE",run.at("/decisions/4/verdict").asText());
        assertFalse(run.at("/decisions/4/adoptable").asBoolean(true));
        assertEquals(List.of("/searchaudio split B","/D2B"),provider.requests);
    }
    @Test void duplicateOnlyDoesNotExpandAndInitialWriteIsAtomic() throws Exception {
        var preview=send(owner,"/plans","plan",setup("audio duplicates",2),201);
        send(owner,"/drafts","early",Map.of("scopeId",preview.path("scopeId").asText(),"title","初核保护"),404);
        var inspected=new java.util.concurrent.atomic.AtomicBoolean();
        provider.beforeSearch=()->{
            String id=store.list(project,"task").getFirst().get("id").toString();
            var run=readRun(id);
            assertEquals("INITIAL",run.get("stage").asText());
            assertEquals(3,run.get("decisions").size());
            var originalDraft=send(owner,"/drafts","initial",Map.of("scopeId",run.get("scopeId").asText(),"title","初核保护"),201);
            var path="/drafts/"+originalDraft.get("draftId").asText();
            send(owner,path+"/insert","unpublished",insert(run,0),422);
            assertEquals(originalDraft,read(path));
            inspected.set(true);
            return null;
        };
        JsonNode run;
        try { run=runUntilDone(preview); }
        finally {provider.beforeSearch=null;}
        assertTrue(inspected.get());
        assertEquals(preview.get("scopeId"),run.get("scopeId"));
        assertEquals(0,run.at("/supplement/budget/adopted").asInt(-1));
        assertEquals(List.of("/searchaudio duplicates"),provider.requests);
        assertEquals("INSUFFICIENT",run.at("/decisions/5/verdict").asText());
    }
    @Test void oneRunRevisesImageClaimAndRejectsMixedWrite() throws Exception {
        var preview=send(owner,"/plans","plan",setup("audio local attention",2),201);
        assertEquals(12,preview.path("maxExternalCalls").asInt());
        assertTrue(provider.requests.isEmpty());
        int originalCount=store.list(project,"paper").size();
        var run=runUntilDone(preview);
        assertEquals(originalCount+1,store.list(project,"paper").size());
        assertEquals(List.of("/searchaudio local attention","/D2"),provider.requests);
        assertEquals(2,run.path("externalCalls").asInt());
        assertEquals(1,run.at("/supplement/budget/adopted").asInt());
        assertEquals(3,run.path("screenedClaimIds").size());
        assertEquals(3,run.path("recheckedClaimIds").size());
        assertEquals(preview.get("scopeId"),run.get("initialScopeId"));
        assertNotEquals(run.get("initialScopeId"),run.get("scopeId"));
        assertEquals(preview.get("versions"),run.get("initialVersions"));
        assertEquals(3,run.path("versions").size());
        assertEquals(2,run.path("batches").size());
        assertEquals(2,run.at("/batches/0/versionIds").size());
        assertEquals(run.at("/versions/2/versionId"),run.at("/batches/1/versionIds/0"));
        assertEquals(2,run.path("reusedVersions").asInt());
        var changes=run.at("/decisions/4/evidenceChanges");
        assertEquals(run.get("initialScopeId"),changes.get("fromScopeId"));
        assertEquals(run.get("scopeId"),changes.get("toScopeId"));
        assertEquals("INITIAL",changes.path("fromStage").asText());
        assertEquals(run.at("/decisions/1/evidenceIds").size(),changes.path("kept").asInt(-1));
        assertFalse(changes.path("items").isEmpty());
        for(var change:changes.path("items")) {
            assertEquals("ADDED",change.path("type").asText());
            assertEquals(run.at("/versions/2/versionId"),change.get("versionId"));
            assertEquals("VERSION_ADDED",change.path("reason").asText());
            var evidence=read("/evidence/"+change.path("evidenceId").asText());
            assertEquals(change.get("versionId"),evidence.at("/anchor/versionId"));
        }
        var execution=read("/runs/"+run.get("runId").asText()+"/execution");
        assertEquals(run.get("scopeId"),execution.get("scopeId"));
        assertEquals(run.get("versions"),execution.get("versions"));
        assertEquals(2,execution.at("/budget/requests").asInt());
        var verdicts=List.of("SUPPORTED","SUPPORTED","INSUFFICIENT","SUPPORTED","CONFLICT","SUPPORTED");
        Set<String> directions=new HashSet<>();
        boolean audioObservation=false;
        for(int i=0;i<6;i++){
            var decision=run.get("decisions").get(i);
            assertEquals(verdicts.get(i),decision.get("verdict").asText());
            assertEquals(i<3?2:3,decision.get("checkedCount").asInt());
            assertEquals(i==3||i==5,decision.get("adoptable").asBoolean());
            for(var ref:decision.get("evidenceIds")){
                var ev=read("/evidence/"+ref.asText());
                assertEquals(run.get(i<3?"initialScopeId":"scopeId"),ev.get("scopeId"));
                if(i==4)directions.add(ev.path("direction").asText());
                if(i==5 && "FOR".equals(ev.path("direction").asText())) {
                    String quote=ev.get("quote").asText();
                    audioObservation |= quote.contains("TestAudio") && quote.contains("2.80 bits/dim") && !quote.contains("TestImage");
                }
            }
        }
        assertTrue(directions.containsAll(List.of("FOR","AGAINST")));
        assertTrue(audioObservation);
        assertTrue(run.at("/decisions/5/sentence").asText().contains("音频"));
        var draft=send(owner,"/drafts","create",Map.of("scopeId",run.get("scopeId").asText(),"title","D06"),201);
        var path="/drafts/"+draft.get("draftId").asText();
        send(owner,path+"/insert","mixed",insert(run,3,4,5),422);
        assertEquals(draft,read(path));
        var good=send(owner,path+"/insert","ok",insert(run,3,5),200);
        assertEquals(2,good.path("referenceIds").size());
        assertEquals(2,good.path("lines").size());
        assertEquals(run.get("runId"),send(owner,"/runs","again",confirmation(preview),202).get("runId"));
        assertEquals(2,provider.requests.size());
    }

    @Test void explicitNarrowClaimRetainsItsDecisionWithUpdatedCoverage() throws Exception {
        provider.requests.clear();
        var d0=fixture("D06/D0");var d1=fixture("D06/D1");
        var refs=threeClaims(d0);
        var narrow=register(d0,quote,"EXISTS","NAMED",Map.of("object","图像建模","method","局部注意力",
                "workType","实验","versionIds",List.of(d1.get("id"))));
        var request=plan(narrow,List.of(pin(d0),pin(d1)));
        request.put("objective","核验研究甲和音频证据");
        request.put("claims",List.of(narrow,refs.getLast()));
        request.put("grants",Map.of("externalSearch",true,"sources",List.of("arxiv"),"queries",List.of("audio local attention"),
                "generation",List.of(),"embedding",List.of(),"ocr",List.of()));
        request.put("supplementClaims",List.of(refs.getLast().get("claimId")));
        var run=runUntilDone(send(owner,"/plans","narrow",request,201));
        assertEquals(narrow.get("claimId"),run.at("/retainedClaimIds/0").asText());
        assertEquals(1,run.path("recheckedClaimIds").size());
        assertEquals("SUPPORTED",run.at("/decisions/2/verdict").asText());
        assertEquals(3,run.at("/decisions/2/checkedCount").asInt());
        assertEquals("NOT_TARGET",run.at("/decisions/2/checks/2/reason").asText());
        assertTrue(run.at("/decisions/2/adoptable").asBoolean());
    }
}
