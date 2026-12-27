package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.util.*;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class IdeaDiscoveryHttpTest extends VerificationHttpFixture {
    private static final String A="未来拟验证局部注意力是否降低图像推理显存。";
    private static final String B="后续将考察图像推理中局部注意力能否减少显存使用。";
    private Map<String,Object> doc(String title,int year,String body) throws Exception {
        var input="题名　"+title+"\n作者　测试组\n年份　"+year+"\n\n"+body;
        var uploaded=documents.upload(project,title+".txt",new ByteArrayInputStream(input.getBytes(UTF_8)));
        return documents.parse(project,uploaded.get("id").toString());
    }
    private JsonNode discover(List<?> ids) throws Exception {
        return send(owner,"/ideas",null,Map.of("paperIds",ids),201);
    }
    private JsonNode group(JsonNode data,String text) {
        return StreamSupport.stream(data.get("groups").spliterator(),false)
            .filter(g->StreamSupport.stream(g.get("members").spliterator(),false)
                .anyMatch(m->m.get("quote").asText().contains(text))).findFirst().orElseThrow();
    }
    private String route(JsonNode data) { return "/ideas/"+data.get("id").asText(); }
    @Test void preservesUncertainConditionsDecimalsAndIntentWithUnicodeOffsets() throws Exception {
        var doc=doc("多语种测试",2020,
            "🌐背景。未来拟验证局部注意力是否降低图像推理显存至 2.5 GB。未来拟验证局部注意力是否降低图像推理显存至 2.6 GB。\n\n"+
            "未来拟验证局部注意力是否不降低图像推理显存至 2.6 GB。其他作者提出未来应提高图像精度。本文的局限是内存不足。\n\n"+
            "We plan to evaluate inference memory at 3.2 GB. Our model has already been tested. Whether this extends to audio remains open.");
        var result=discover(List.of(doc.get("id")));
        assertEquals(5,result.path("groups").size());
        var decimal=group(result,"2.5 GB");
        assertEquals(1,decimal.get("sourceCount").asInt());
        assertEquals("未来拟验证局部注意力是否降低图像推理显存至 2.5 GB。",decimal.at("/members/0/quote").asText());
        assertEquals("We plan to evaluate inference memory at 3.2 GB.",group(result,"3.2 GB").at("/members/0/quote").asText());
        assertTrue(result.get("excluded").toString().contains("其他作者"));
        assertTrue(result.get("excluded").toString().contains("内存不足"));
        send(owner,"/ideas",null,Map.of("paperIds",List.of(doc.get("id"),doc.get("id"))),422);
        send(owner,"/ideas",null,Map.of("paperIds",List.of()),422);
    }
    private JsonNode edit(JsonNode data,JsonNode group,String action,Object... extra) throws Exception {
        var body=new LinkedHashMap<String,Object>();
        body.put("revision",data.get("revision").asInt());
        body.put("action",action);
        body.put("groupId",group.get("id").asText());
        for(int i=0;i<extra.length;i+=2)body.put(extra[i].toString(),extra[i+1]);
        return send(owner,route(data)+"/edit",null,body,200);
    }
    private JsonNode read(String who,String path,int status) throws Exception {
        var response=http.perform(get(root+path).header("Authorization",who)).andReturn().getResponse();
        assertEquals(status,response.getStatus());
        return json.readTree(response.getContentAsByteArray());
    }
    @Test void proposesOnlyEquivalentGoalsAndPreservesAllOriginsWhenSplit() throws Exception {
        var ids=new ArrayList<Object>();
        for(String quote:List.of(A,B,"未来拟验证局部注意力是否提升图像分类精度。",
                "未来拟验证局部注意力是否降低音频推理显存。","我们已完成图像分类实验。",A.replace("降低","增加"))) {
            ids.add(doc("独立研究"+ids.size(),2020+ids.size(),"背景材料。"+quote).get("id"));
        }
        var data=discover(ids);
        assertEquals(4,data.get("groups").size());
        assertTrue(data.get("excluded").toString().contains("已完成图像分类实验"));
        var pair=group(data,A);
        assertEquals("SUGGESTED",pair.get("state").asText());
        assertEquals(2,pair.get("versionCount").asInt());
        assertEquals(2,pair.get("origins").size());
        assertTrue(pair.get("earliestDate").asText().contains("2020"));
        var accepted=edit(data,pair,"CONFIRM");
        assertEquals("CONFIRMED",group(accepted,A).get("state").asText());
        assertEquals(accepted,read(owner,route(data),200));
        var claim=send(owner,"/claims","d05",Map.of("text",pair.get("question"),"claimType",pair.get("claimType"),
            "quantifier",pair.get("quantifier"),"conditions",pair.get("conditions"),"origins",pair.get("origins")),201);
        assertEquals(List.of(A,B),json.convertValue(claim.get("quotes"),List.class));
        var split=edit(accepted,pair,"SPLIT");
        assertEquals(5,split.get("groups").size());
        assertTrue(group(split,B).get("earliestDate").asText().contains("2021"));
        assertNotEquals(group(split,A).get("id"),group(split,B).get("id"));
        assertEquals(pair.at("/origins/1"),group(split,B).at("/origins/0"));
    }

    @Test void protectsActionsAndKeepsOriginalTextAfterCorrections() throws Exception {
        var paper=doc("可复核材料",2020,A);
        var ids=List.of(paper.get("id"));
        var data=discover(ids);
        var id=group(data,A).get("id");
        read(other,route(data),404);
        send(other,"/ideas",null,Map.of("paperIds",ids),404);
        send(other,route(data)+"/edit",null,Map.of("revision",1,"groupId",id,"action","EXCLUDE"),404);
        send(owner,route(data)+"/edit",null,Map.of("revision",1,"groupId",id,"action","CONFIRM","category","COVERED"),422);
        var corrected=edit(data,group(data,A),"CORRECT","question","推理显存是否更低？");
        assertEquals("推理显存是否更低？",group(corrected,A).get("question").asText());
        assertEquals(group(data,A).get("origins"),group(corrected,A).get("origins"));
        send(owner,route(data)+"/edit",null,Map.of("revision",1,"groupId",id,"action","EXCLUDE"),409);
        var excluded=edit(corrected,group(corrected,A),"EXCLUDE");
        assertEquals("EXCLUDED",group(excluded,A).get("state").asText());
        var restored=edit(excluded,group(excluded,A),"RESTORE");
        assertEquals("SUGGESTED",group(restored,A).get("state").asText());
        var changed=new LinkedHashMap<>(paper);
        changed.put("parseRevision",2);
        store.put(project,"paper",paper.get("id").toString(),changed);
        send(owner,route(data)+"/edit",null,Map.of("revision",restored.get("revision"),"groupId",id,"action","CONFIRM"),409);
        assertEquals(restored,read(owner,route(data),200));
    }

    @Test void keepsConstrainedAndAmbiguousClaimsOutOfAutomaticMerges() throws Exception {
        String cpu=A.replace("图像","CPU 上的图像"),gpu=A.replace("图像","GPU 上的图像");
        var data=discover(List.of(doc("条件检查",2020,A+B+cpu+gpu+
            "未来拟验证局部注意力是否降低图像训练显存。未来拟验证局部注意力是否降低图像推理显存并提高精度。").get("id")));
        assertEquals(5,data.path("groups").size());
        assertEquals(2,group(data,A).get("sourceCount").asInt());
        assertEquals(1,group(data,A).get("versionCount").asInt());
        assertNotEquals(group(data,cpu).get("id"),group(data,gpu).get("id"));
        var result=edit(data,group(data,A),"INDEPENDENT");
        assertEquals(6,result.path("groups").size());
        assertEquals("CONFIRMED",group(result,A).get("state").asText());
        assertEquals("CONFIRMED",group(result,B).get("state").asText());
        assertTrue(read(owner,"/ideas",200).toString().contains(data.get("id").asText()));
    }

    @Test void treatsCompletedOrAttributedWorkDifferentlyFromAuthorPlans() throws Exception {
        var d=doc("意图区分",2020,"本文已完成模型验证。未来工作是后续任务的名称。\n\n"+
            "我们的局限是无法完成数据采集。其他研究者提出未来应验证准确率。\n\n"+
            "图像任务的性能仍有待验证。本文将进一步探索可逆网络。\n\n"+
            "参考文献\n[1] Author. Future work should examine performance. 2021.");
        var set=discover(List.of(d.get("id")));
        assertEquals(2,set.path("groups").size());
        assertEquals("未解问题",group(set,"有待验证").at("/members/0/intent").asText());
        assertEquals("作者建议",group(set,"可逆网络").at("/members/0/intent").asText());
        assertTrue(set.get("excluded").toString().contains("其他研究者"));
    }

    @Test void onlyCorrespondingCompletedVerificationCanMoveAnIdeaToCovered() throws Exception {
        var proposal=fixture("G20/G01");
        var later=fixture("D06/D1");
        var data=discover(List.of(proposal.get("id")));
        var item=data.at("/groups/0");
        var confirmed=edit(data,item,"CONFIRM");
        var otherClaim=claim();
        var unrelated=runUntilDone(enginePreview(List.of(otherClaim),List.of(original,later)));
        send(owner,route(data)+"/edit",null,Map.of("revision",2,"action","LINK","groupId",item.get("id"),
            "runId",unrelated.get("runId")),422);
        var saved=send(owner,"/claims","match",Map.of("text",item.get("question"),"claimType",item.get("claimType"),
            "quantifier",item.get("quantifier"),"conditions",item.get("conditions"),"origins",item.get("origins")),201);
        assertTrue(saved.get("missingFields").isEmpty());
        var ref=Map.<String,Object>of("claimId",saved.get("claimId").asText(),"claimRev",1);
        var run=runUntilDone(enginePreview(List.of(ref),List.of(proposal,later)));
        var linked=edit(confirmed,item,"LINK","runId",run.get("runId"));
        assertEquals("COVERED",linked.at("/groups/0/category").asText());
        var changed=edit(linked,item,"CORRECT","question","还有哪些条件待核？");
        assertEquals("OPEN",changed.at("/groups/0/category").asText());
        assertEquals(run.get("runId"),changed.at("/groups/0/parentRunId"));
        assertEquals(run.get("decisions"),readRun(run.get("runId").asText()).get("decisions"));
    }

    @Test void splitAfterVerificationRequiresLinkedRunAndPreservesThePriorScope() throws Exception {
        var first=doc("设想来源一",2019,A);
        var second=doc("设想来源二",2020,B);
        var discovery=discover(List.of(first.get("id"),second.get("id")));
        var group=group(discovery,A);
        var data=edit(discovery,group,"CONFIRM");
        var conditions=new LinkedHashMap<String,Object>();
        group.get("conditions").fields().forEachRemaining(entry->conditions.put(entry.getKey(),entry.getValue().asText()));
        conditions.put("environment","环境甲");
        conditions.put("workload","图像推理");
        conditions.put("baseline","方法甲");
        var claim=send(owner,"/claims","both",Map.of("text",group.get("question"),"claimType",group.get("claimType"),
            "quantifier",group.get("quantifier"),"conditions",conditions,"origins",group.get("origins")),201);
        var ref=Map.<String,Object>of("claimId",claim.get("claimId").asText(),"claimRev",1);
        var run=runUntilDone(enginePreview(List.of(ref),List.of(first,second)));
        var linked=edit(data,group,"LINK","runId",run.get("runId"));
        assertEquals("OPEN",group(linked,A).get("category").asText());
        assertFalse(group(linked,A).path("gaps").isEmpty());
        var split=edit(linked,group,"SPLIT");
        for(var piece:split.get("groups")) {
            assertFalse(piece.has("runId"));
            assertEquals(run.get("runId"),piece.get("parentRunId"));
            assertEquals(1,piece.get("origins").size());
        }
        var item=group(split,A);
        var one=edit(split,item,"CONFIRM");
        var single=send(owner,"/claims","one",Map.of("text",item.get("question"),"claimType",item.get("claimType"),
            "quantifier",item.get("quantifier"),"conditions",conditions,"origins",item.get("origins")),201);
        var next=Map.<String,Object>of("claimId",single.get("claimId").asText(),"claimRev",1);
        var notLinked=runUntilDone(enginePreview(List.of(next),List.of(first)));
        send(owner,route(data)+"/edit",null,Map.of("revision",one.get("revision"),"action","LINK","groupId",item.get("id"),
            "runId",notLinked.get("runId")),422);
        var request=plan(next,List.of(pin(first)));
        request.put("parentRunId",run.get("runId"));
        var child=runUntilDone(send(owner,"/plans","child",request,201));
        var result=edit(one,item,"LINK","runId",child.get("runId"));
        assertEquals(child.get("runId"),group(result,A).get("runId"));
        assertEquals(run.get("runId"),group(result,A).get("parentRunId"));
        assertEquals(run.get("decisions"),readRun(run.get("runId").asText()).get("decisions"));
    }

    @Test void allQuestionsOnTheSameSourcesMustPassBeforeClosingTheIdea() throws Exception {
        var proposal=fixture("G20/G01");
        var later=fixture("D06/D1");
        var data=discover(List.of(proposal.get("id")));
        var item=data.at("/groups/0");
        var confirmed=edit(data,item,"CONFIRM");
        var primary=send(owner,"/claims","primary",Map.of("text",item.get("question"),"claimType",item.get("claimType"),
            "quantifier",item.get("quantifier"),"conditions",item.get("conditions"),"origins",item.get("origins")),201);
        var secondary=send(owner,"/claims","secondary",Map.of("text","高分辨率场景下是否存在图像实验？","claimType","EXISTS",
            "quantifier","ANY","conditions",Map.of("object","高分辨率图像","method","局部注意力","workType","实验"),
            "origins",item.get("origins")),201);
        var refs=List.of(Map.<String,Object>of("claimId",primary.get("claimId").asText(),"claimRev",1),
                Map.<String,Object>of("claimId",secondary.get("claimId").asText(),"claimRev",1));
        var run=runUntilDone(enginePreview(refs,List.of(proposal,later)));
        finals(run,"SUPPORTED","INSUFFICIENT");
        var linked=edit(confirmed,item,"LINK","runId",run.get("runId"));
        assertEquals("OPEN",linked.at("/groups/0/category").asText());
        assertEquals(2,linked.at("/groups/0/verdicts").size());
        assertFalse(linked.at("/groups/0/gaps").isEmpty());
    }

    @Test void d03IndependentExperimentClosesAndReopensWithSourceAndHistory() throws Exception {
        var proposal=fixture("G20/G01");
        var citation=fixture("G20/G02");
        var independent=fixture("D06/D1");
        var data=discover(List.of(proposal.get("id"),citation.get("id"),independent.get("id")));
        assertEquals(1,data.path("groups").size());
        var item=data.at("/groups/0");
        var confirmed=edit(data,item,"CONFIRM");
        var primary=send(owner,"/claims","primary",Map.of("text",item.get("question"),"claimType",item.get("claimType"),
            "quantifier",item.get("quantifier"),"conditions",item.get("conditions"),"origins",item.get("origins")),201);
        var ref=Map.<String,Object>of("claimId",primary.get("claimId").asText(),"claimRev",1);
        var citationOnly=runUntilDone(enginePreview(List.of(ref),List.of(proposal,citation)));
        finals(citationOnly,"INSUFFICIENT");
        var lacking=edit(confirmed,item,"LINK","runId",citationOnly.get("runId"));
        assertEquals("OPEN",lacking.at("/groups/0/category").asText());
        var request=plan(ref,List.of(pin(proposal),pin(citation),pin(independent)));
        request.put("parentRunId",citationOnly.get("runId"));
        var run=runUntilDone(send(owner,"/plans","new-evidence",request,201));
        finals(run,"SUPPORTED");
        var linked=edit(lacking,item,"LINK","runId",run.get("runId"));
        assertEquals("COVERED",linked.at("/groups/0/category").asText());
        assertEquals(linked,read(owner,route(data),200));
        var open=edit(linked,item,"RESTORE");
        assertEquals("OPEN",open.at("/groups/0/category").asText());
        assertEquals(item.get("origins"),open.at("/groups/0/origins"));
        assertEquals(run.get("runId"),open.at("/groups/0/parentRunId"));
        assertFalse(open.at("/groups/0").has("runId"));
        assertEquals(open,read(owner,route(data),200));
        assertEquals(run.get("decisions"),readRun(run.get("runId").asText()).get("decisions"));
    }

    @Test void d05MergedQuestionOnlyClosesWithComparableEvidenceThenReopensBothSources() throws Exception {
        var a=doc("起点甲",2020,A);
        var b=doc("起点乙",2020,B);
        var report=doc("后续实验",2022,"图像推理 GPU-A batch=32 的峰值显存测量，Base-X 为 560 MiB，局部注意力 为 430 MiB。");
        var data=discover(List.of(a.get("id"),b.get("id")));
        var item=group(data,A);
        var accepted=edit(data,item,"CONFIRM");
        var conditions=Map.of("object","图像推理","method","局部注意力","baseline","Base-X","unit","MiB",
            "workload","batch=32","environment","GPU-A","efficiencyType","MEMORY","direction","LOWER");
        var saved=send(owner,"/claims","merged",Map.of("text",item.get("question"),"claimType",item.get("claimType"),
            "quantifier",item.get("quantifier"),"conditions",conditions,"origins",item.get("origins")),201);
        var ref=Map.<String,Object>of("claimId",saved.get("claimId").asText(),"claimRev",1);
        var run=runUntilDone(enginePreview(List.of(ref),List.of(a,b,report)));
        finals(run,"SUPPORTED");
        var closed=edit(accepted,item,"LINK","runId",run.get("runId"));
        assertEquals("COVERED",closed.at("/groups/0/category").asText());
        var reloaded=read(owner,route(data),200);
        var open=edit(reloaded,item,"RESTORE");
        assertEquals("OPEN",open.at("/groups/0/category").asText());
        assertEquals(item.get("origins"),open.at("/groups/0/origins"));
        assertEquals(2,open.at("/groups/0/origins").size());
        assertEquals(run.get("runId"),open.at("/groups/0/parentRunId"));
        assertEquals(open,read(owner,route(data),200));
    }
}
