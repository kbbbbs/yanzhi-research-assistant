package com.cupk.research;

import com.cupk.research.core.ResearchModel;
import com.cupk.research.core.DraftAssist;
import com.cupk.aiacademy.model.RuntimeModelProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

/** 10.01: previews never create a draft or grant approval to generated text. */
class DraftAssistHttpTest extends VerificationHttpFixture {
    @Autowired DraftAssist assist;
    @TestBean(methodName="localModel") ResearchModel model;
    static ResearchModel localModel() { return new OfflineModel(); }
    private OfflineModel provider;
    @BeforeEach void resetProvider() {
        provider=(OfflineModel)model;
        provider.ready=false;
        provider.calls=0;
        provider.reply=null;
    }

    /** A closed test double: records the two string arguments and never delegates. */
    static final class OfflineModel extends ResearchModel {
        OfflineModel() { super(new RuntimeModelProperties(),new ObjectMapper()); }
        boolean ready;
        int calls;
        String instruction, source, reply;
        @Override public Map<String,Object> capabilities() {
            return Map.of("generation",Map.of("status",ready?"CONFIGURED_UNVERIFIED":"MODEL_NOT_CONFIGURED"));
        }
        @Override public String generate(String instruction,String source) {
            calls++;
            this.instruction=instruction;
            this.source=source;
            if(reply==null)throw new IllegalStateException("internal provider error");
            return reply;
        }
    }
    private static final String ROUTE="/draft-assist";

    private Map<String,Object> request(String scope) {
        return new LinkedHashMap<>(Map.of("scopeId",scope,"mode","OUTLINE",
                "confirmed",true,"allowRemote",false,"idea","局部注意力能否拓展到音频？"));
    }

    private String emptyEvidenceScope() throws Exception {
        return runUntilDone(enginePreview(List.of(claim()),List.of(original))).path("scopeId").asText();
    }

    private JsonNode preview(Map<String,Object> input) throws Exception {
        var result=send(owner,ROUTE,null,input,200);
        assertEquals(Set.of("mode","body","references","status","externalCalls"),keys(result));
        assertEquals(input.get("mode"),result.path("mode").asText());
        assertEquals("UNVERIFIED",result.path("status").asText());
        return result;
    }

    @Test void outlineIsLocalAndCitesOnlyFinalSupportedWorkWithCurrentEvidence() throws Exception {
        var origin=fixture("D06/D0");
        var image=fixture("D06/D1");
        var audio=fixture("D06/D2");
        var run=runUntilDone(enginePreview(threeClaims(origin),List.of(origin,image,audio)));
        var decisions=finals(run,"SUPPORTED","CONFLICT","SUPPORTED");
        var input=request(run.path("scopeId").asText());
        input.put("abstract","在相同预算下设计对照实验。");
        input.put("allowRemote",true);
        var result=preview(input);
        assertEquals(0,result.get("externalCalls").asInt());
        var body=result.path("body").asText();
        for(var expected:List.of("摘要","引言","相关工作","研究计划","参考文献",input.get("idea"),
                input.get("abstract"),decisions.getFirst().path("sentence").asText(),
                decisions.getLast().path("sentence").asText(),"[1]","[2]","2.80"))
            assertTrue(body.contains(expected.toString()),()->"missing "+expected+" in "+body);
        var refs=result.path("references");
        assertEquals(2,refs.size());
        assertEquals(image.get("id"),refs.at("/0/workId").asText());
        assertEquals(audio.get("id"),refs.at("/1/workId").asText());
        assertEquals(Set.of("workId","title"),keys(refs.get(0)));
        assertTrue(refs.at("/0/title").asText().contains("图像建模中的两种注意力实验"));
        assertTrue(refs.at("/1/title").asText().contains("跨模态注意力比较与音频实验"));
        assertTrue(store.list(project,"verified_draft").isEmpty());
        audio.put("archived",true);
        store.put(project,"paper",audio.get("id").toString(),audio);
        var after=preview(input);
        assertFalse(after.get("references").toString().contains(audio.get("id").toString()));
        assertFalse(after.get("body").asText().contains("2.80"));
        assertTrue(store.list(project,"verified_draft").isEmpty());
        assertEquals(0,provider.calls);
    }

    @Test void noSourceAddsNoReferencesAndLimitsUseUnicodeCodePointsWithoutTruncation() throws Exception {
        var input=request(emptyEvidenceScope());
        String idea="🌐".repeat(6000), summary="文".repeat(3000);
        input.put("idea",idea);
        input.put("abstract",summary);
        var result=preview(input);
        assertTrue(result.path("references").isEmpty());
        String body=result.path("body").asText();
        assertTrue(body.contains(idea)&&body.contains(summary));
        assertFalse(body.contains("[1]"));
        input.put("idea",idea+"a");
        send(owner,ROUTE,null,input,422);
        input.remove("idea");
        assertTrue(preview(input).path("body").asText().contains(summary));
        input.put("abstract",summary+"🌐");
        send(owner,ROUTE,null,input,422);
        input.remove("abstract");
        send(owner,ROUTE,null,input,422);
        assertEquals(0,provider.calls);
    }

    @Test void clientCannotInjectReferencesOrPreviewAHiddenProjectOrAnUnknownScope() throws Exception {
        var input=request(UUID.randomUUID().toString());
        send(null,ROUTE,null,input,401);
        send(other,ROUTE,null,input,404);
        send(owner,ROUTE,null,input,404);
        input.put("scopeId",emptyEvidenceScope());
        var denied=assertThrows(ResponseStatusException.class,()->assist.preview(-1,project,input));
        assertEquals(404,denied.getStatusCode().value());
        input.put("references",List.of(Map.of("workId","invented")));
        send(owner,ROUTE,null,input,422);
        input.remove("references");
        input.put("confirmed","true");
        send(owner,ROUTE,null,input,422);
        input.put("confirmed",true);
        input.put("mode","OTHER");
        send(owner,ROUTE,null,input,422);
        assertEquals(0,provider.calls);
    }

    @Test void englishNeedsExplicitConsentAndSendsOnlyTheSubmittedBody() throws Exception {
        var input=request(emptyEvidenceScope());
        input.put("mode","ENGLISH");
        String text="结果仍需复核，误差为 2.99。";
        input.put("body",text);
        send(owner,ROUTE,null,input,422);
        input.put("allowRemote","true");
        send(owner,ROUTE,null,input,422);
        input.put("allowRemote",true);
        input.put("confirmed",false);
        send(owner,ROUTE,null,input,422);
        input.put("confirmed",true);
        send(other,ROUTE,null,input,404);
        input.put("abstract","不应上传该摘要");
        input.put("body","  ");
        send(owner,ROUTE,null,input,422);
        input.put("body",text);
        var missing=send(owner,ROUTE,null,input,503);
        assertTrue(missing.path("message").asText().contains("配置"));
        assertEquals(0,provider.calls);
        provider.ready=true;
        provider.reply="The error of 2.99 requires verification.";
        var translated=preview(input);
        assertEquals(1,provider.calls);
        assertEquals(text,provider.source);
        assertFalse(provider.instruction.contains(quote)||provider.instruction.contains("不应上传")
                ||provider.instruction.contains("拓展"));
        assertEquals(1,translated.path("externalCalls").asInt());
        assertEquals("The error of 2.99 requires verification.",translated.path("body").asText());
        assertTrue(translated.get("references").isEmpty());
        assertTrue(store.list(project,"verified_draft").isEmpty());
    }

    @Test void translationFailureDoesNotLeakProviderErrorOrMakeAFallbackDraft() throws Exception {
        var input=request(emptyEvidenceScope());
        input.put("mode","ENGLISH");
        input.put("body","审稿意见");
        input.put("allowRemote",true);
        provider.ready=true;
        provider.reply=" ";
        send(owner,ROUTE,null,input,502);
        provider.reply=null;
        assertFalse(send(owner,ROUTE,null,input,502).toString().contains("internal provider error"));
        assertTrue(store.list(project,"verified_draft").isEmpty());
    }
}
