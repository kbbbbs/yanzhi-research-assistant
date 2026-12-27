package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import com.cupk.research.core.ResearchStore;
import org.mockito.Mockito;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** T06 uses supplied, unmodified PDF bytes. Run explicitly with -Dresearch.acceptance.dir=... . */
@org.springframework.test.context.TestPropertySource(properties="research.ocr.policy=native-first")
class RealPaperAcceptanceIT extends VerificationHttpFixture {
    // Discovery eagerly initializes an HTTP client. No network is needed for this profile.
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.cupk.research.core.ResearchDiscovery offlineDiscovery;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.cupk.research.core.ResearchModel offlineModel;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.cupk.research.documents.GrobidAdapter offlineGrobid;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.cupk.research.documents.PdfTableExtractor offlineTable;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    ResearchStore observedStore;

    // The store is a Spring transactional bean. Record invocations on the actual
    // spy, without stubbing its reads or replacing the database with a mock.
    private ResearchStore observedTarget() {
        ResearchStore target=org.springframework.test.util.AopTestUtils.getUltimateTargetObject(observedStore);
        return Mockito.mockingDetails(target).isSpy()?target:observedStore;
    }

    private void beginReadAudit() {
        Mockito.clearInvocations(observedTarget(),offlineDiscovery,offlineModel);
    }

    private Map<String,Object> auditReads(JsonNode run) throws Exception {
        var expected=new TreeSet<String>();
        for(var entry:run.path("versions"))expected.add(entry.get("versionId").asText());
        var seen=new TreeSet<String>();
        int bulk=0, outside=0;
        for(var call:Mockito.mockingDetails(observedTarget()).getInvocations()){
            Object[] args=call.getArguments();
            String name=call.getMethod().getName();
            if("all".equals(name) && "paper".equals(args[0]))bulk++;
            if(args.length==0 || !project.equals(args[0]))continue;
            if("listPaperSummaries".equals(name) || "file".equals(name)
                    || ("list".equals(name) && "paper".equals(args[1])))bulk++;
            String id=null;
            if("lockPaper".equals(name))id=(String)args[1];
            if(("get".equals(name) || "find".equals(name)) && "paper".equals(args[1]))id=(String)args[2];
            if(id!=null){
                seen.add(id);
                if(!expected.contains(id))outside++;
            }
        }
        // Nonempty equality matters. A detached spy must not certify zero unselected reads.
        assertFalse(seen.isEmpty());
        assertEquals(expected,seen);
        assertEquals(0,outside);
        assertEquals(0,bulk);
        int external=Mockito.mockingDetails(offlineDiscovery).getInvocations().size()
                +Mockito.mockingDetails(offlineModel).getInvocations().size();
        assertEquals(0,external);
        var request=org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get(root+"/runs/"+run.get("runId").asText()).param("include","scope");
        var denied=http.perform(request.header("Authorization",other)).andReturn().getResponse();
        assertEquals(404,denied.getStatus());
        String error=denied.getContentAsString();
        assertFalse(error.contains(run.get("scopeId").asText()));
        assertTrue(expected.stream().noneMatch(error::contains));
        return Map.of("readVersionIds",seen,"unselectedReads",outside,"bulkReads",bulk,
                "externalInvocations",external,"foreignStatus",denied.getStatus());
    }

    private Map<String,Object> parsePdf(String file,String uploadedName) throws Exception {
        Path path=Path.of(Objects.requireNonNull(System.getProperty("research.acceptance.dir"))).resolve(file);
        try(var data=Files.newInputStream(path)){
            var accepted=documents.upload(project,uploadedName,data);
            var paper=documents.parse(project,accepted.get("id").toString());
            System.out.printf("T06 %s sha256=%s state=%s pages=%s version=%s candidates=%s%n",
                    file,paper.get("sha256"),paper.get("status"),paper.get("pageCount"),paper.get("sourceVersion"),
                    json.valueToTree(paper).path("duplicateCandidates").size());
            for(var page:json.valueToTree(paper).path("pages")){
                if(page.hasNonNull("error") || page.path("status").asText().equals("FAILED"))
                    System.out.printf("Page %d %s %s%n",page.path("page").asInt(),page.path("status").asText(),page.path("error").asText());
            }
            assertEquals("READY",paper.get("status"));
            return paper;
        }
    }

    private String proposal(Map<String,Object> paper){
        for(var block:json.valueToTree(paper).path("blocks")){
            if(block.path("page").asInt()!=10)continue;
            String raw=block.path("text").asText();
            int start=raw.indexOf("local, restricted attention");
            if(start<0)continue;
            int end=raw.indexOf('.',start);
            var phrase=raw.substring(start,end<0?raw.length():end);
            System.out.printf("T06 anchor v=%s block=%s page=10 length=%s ligature=%s%n",
                    paper.get("sourceVersion"),block.get("id"),phrase.length(),phrase.contains("ﬁ"));
            assertTrue(phrase.contains("efficiently") || phrase.contains("efﬁciently"),phrase);
            return phrase;
        }
        fail("Page 10 missing the restricted-attention proposal");
        return "";
    }

    /** T04 retrieval on the actual PDFs, independent of provider output quality. */
    @Test void questionsRetainEvidenceFromBothOriginalEditionsAndNeverInventAPrice() throws Exception {
        var f7=parsePdf("1706.03762v7.pdf","later.pdf");
        var f1=parsePdf("1706.03762v1.pdf","renamed.pdf");
        var ids=List.of(f1.get("id").toString(),f7.get("id").toString());
        send(owner,"/papers/"+ids.getFirst()+"/duplicate",null,Map.of("decision","KEEP_BOTH",
                "candidateId",ids.getLast(),"expectedRevision",f1.get("revision"),
                "expectedCandidateRevision",f7.get("revision"),"preferredVersionId",ids.getLast()),200);
        Mockito.when(offlineModel.generate(Mockito.anyString(),Mockito.anyString(),Mockito.any(java.time.Duration.class),
                Mockito.any(java.util.function.BooleanSupplier.class))).thenReturn("{\"claims\":[]}");
        record Query(String tag,String question,String phrase,int first,int last) {}
        var report=new ArrayList<Map<String,Object>>();
        for(var q:List.of(
                new Query("gpu","两版训练使用的 GPU 数量与型号是什么？","8 nvidia p100",7,7),
                new Query("warmup","请逐版查找 Transformer 原文中 warmup_steps 的超参数取值。分别给出数值和原始英文出处，找不到的版本指出证据不足。","4000",7,7),
                new Query("bibliography","逐版查阅论文的 References，文后书目是否收录 Bahdanau、Cho 和 Bengio 的 Neural machine translation by jointly learning to align and translate？仅引用所在版本的书目条目。","jointly learning to align",10,10),
                new Query("method","请比较两版原文对 Scaled Dot-Product Attention 的描述。分别引用给出 dot products 计算方式的原始方法句，说明两版方法有无差异。","dot products of the query",3,4))) {
            JsonNode result=json.valueToTree(documents.ask(project,ids,q.question()));
            for(int i=0;i<2;i++) {
                var pages=new ArrayList<Integer>();
                var hits=new ArrayList<String>();
                for(var c:result.path("citations")) {
                    if(!ids.get(i).equals(c.path("paperId").asText()))continue;
                    int page=c.path("page").asInt();
                    pages.add(page);
                    String text=c.path("text").asText().toLowerCase(Locale.ROOT).replaceAll("\\s+"," ");
                    if(page==(i==0?q.first():q.last()) && text.contains(q.phrase()) && !c.path("blockId").asText().isBlank())
                        hits.add(c.path("blockId").asText());
                }
                report.add(Map.of("tag",q.tag(),"version",i==0?"F1":"F7","pages",pages,"matchedBlocks",hits));
            }
        }
        JsonNode price=json.valueToTree(documents.ask(project,ids,"请逐版给出训练 GPU 的采购价格。"));
        assertTrue(price.path("supportedPaperIds").isArray() && price.path("supportedPaperIds").isEmpty());
        assertTrue(price.path("generationAttempts").isArray() && price.path("generationAttempts").isEmpty());
        var output=System.getProperty("research.acceptance.t04");
        if(output!=null)Files.writeString(Path.of(output),json.writeValueAsString(report));
        assertEquals(8,report.size());
        assertTrue(report.stream().allMatch(r->!((List<?>)r.get("matchedBlocks")).isEmpty()),report::toString);
    }

    @Test void twoOriginalEditionsKeepTheEarliestSupportedDateAndNoIndependentOutcome() throws Exception {
        verify(false);
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="research.acceptance.ft",matches=".+")
    void addAndRemoveTheActualFollowUpWhileKeepingOldEvidenceReadable() throws Exception {
        verify(true);
    }

    private JsonNode extend(JsonNode parent,List<Map<String,Object>> refs,List<Map<String,Object>> docs) throws Exception {
        var request=plan(refs.getFirst(),docs.stream().map(this::pin).toList());
        request.put("claims",refs);
        request.put("parentRunId",parent.get("runId").asText());
        var run=runUntilDone(send(owner,"/plans",UUID.randomUUID().toString(),request,201));
        assertEquals(parent.get("runId"),run.get("parentRunId"));
        return run;
    }

    private static Map<String,Object> receipt(JsonNode run){
        var versions=new TreeSet<String>();
        for(var entry:run.path("versions"))versions.add(entry.get("versionId").asText());
        var verdicts=new ArrayList<String>();
        for(var item:run.path("decisions"))if("FINAL".equals(item.path("stage").asText()))
            verdicts.add(item.get("verdict").asText());
        return Map.of("runId",run.get("runId").asText(),"scopeId",run.get("scopeId").asText(),
                "versionIds",versions,"verdicts",verdicts,"externalCalls",run.get("externalCalls").asInt());
    }

    private static void checkSelection(JsonNode run,String excluded,Set<Object> selected){
        var actual=new HashSet<String>();
        for(var version:run.path("versions"))assertTrue(actual.add(version.get("versionId").asText()));
        assertEquals(selected,actual);
        if(excluded!=null)assertFalse(run.toString().contains(excluded));
        for(var decision:run.path("decisions")){
            if(!"FINAL".equals(decision.path("stage").asText()))continue;
            var checked=new HashSet<String>();
            for(var item:decision.path("checks")){
                assertTrue(item.path("checked").asBoolean(false));
                assertTrue(checked.add(item.get("versionId").asText()));
            }
            assertEquals(selected,checked);
        }
    }

    private JsonNode draftSnapshot(String path) throws Exception {
        var request=org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(root+path);
        var response=http.perform(request.header("Authorization",owner)).andReturn().getResponse();
        assertEquals(200,response.getStatus());
        return json.readTree(response.getContentAsByteArray());
    }

    // D13 uses the very same sentence and the actual B and C runs, not a stale or invented ID.
    private Map<String,Object> verifyCrossScope(JsonNode b,JsonNode c,JsonNode decision) throws Exception {
        String source=b.get("scopeId").asText(), target=c.get("scopeId").asText();
        assertNotEquals(source,target);
        var selected=new LinkedHashMap<String,Object>();
        for(String field:List.of("claimId","claimRev","decisionRev","sentenceId","sentenceRev")) {
            assertTrue(decision.hasNonNull(field),field);
            selected.put(field,decision.get(field));
        }
        var body=Map.of("draftRev",1,"runId",b.get("runId").asText(),"scopeId",source,
                "artifactRev",b.get("artifactRev").asInt(),"selected",List.of(selected));
        var valid=send(owner,"/drafts",UUID.randomUUID().toString(),Map.of("scopeId",source,"title","D13 B"),201);
        var accepted=send(owner,"/drafts/"+valid.get("draftId").asText()+"/insert",UUID.randomUUID().toString(),body,200);
        assertEquals(2,accepted.path("draftRev").asInt());
        assertEquals(1,accepted.path("lines").size());
        assertEquals("VERIFIED",accepted.at("/lines/0/status").asText());
        assertEquals(decision.get("sentence"),accepted.at("/lines/0/text"));

        var fresh=send(owner,"/drafts",UUID.randomUUID().toString(),Map.of("scopeId",target,"title","D13 C"),201);
        String path="/drafts/"+fresh.get("draftId").asText();
        var before=draftSnapshot(path);
        assertEquals(target,before.path("scopeId").asText());
        assertEquals(1,before.path("draftRev").asInt());
        assertEquals(0,before.get("lines").size());
        assertEquals(0,before.get("referenceIds").size());
        var denied=send(owner,path+"/insert",UUID.randomUUID().toString(),body,422);
        assertEquals("NOT_ADOPTABLE",denied.path("code").asText());
        assertEquals("OUT_OF_SCOPE",denied.at("/invalidItems/0/reasonCodes/0").asText());
        assertEquals(decision.get("sentenceId"),denied.at("/invalidItems/0/id"));
        var after=draftSnapshot(path);
        assertEquals(before,after);
        // The caller might update the outer scope while accidentally retaining B's selection.
        var rebound=new LinkedHashMap<String,Object>(body);
        rebound.put("scopeId",target);
        rebound.put("runId",c.get("runId").asText());
        rebound.put("artifactRev",c.get("artifactRev").asInt());
        var invalid=send(owner,path+"/insert",UUID.randomUUID().toString(),rebound,422);
        assertEquals("NOT_ADOPTABLE",invalid.path("code").asText());
        assertEquals("NOT_VERIFIED",invalid.at("/invalidItems/0/reasonCodes/0").asText());
        assertEquals(decision.get("sentenceId"),invalid.at("/invalidItems/0/id"));
        var retained=draftSnapshot(path);
        assertEquals(before,retained);
        var result=new LinkedHashMap<String,Object>(Map.of("sourceScope",source,"targetScope",target,"acceptedRev",accepted.get("draftRev"),
                "targetRevBefore",before.get("draftRev"),"targetRevAfter",after.get("draftRev"),
                "status",422,"code",denied.get("code"),"reason",denied.at("/invalidItems/0/reasonCodes/0"),
                "unchanged",before.equals(after)));
        result.put("retaggedStatus",422);
        result.put("retaggedCode",invalid.get("code"));
        result.put("retaggedReason",invalid.at("/invalidItems/0/reasonCodes/0"));
        result.put("unchangedAfterRetag",before.equals(retained));
        return result;
    }

    private void verify(boolean includeFollowUp) throws Exception {
        var f7=parsePdf("1706.03762v7.pdf","later.pdf");
        var f1=parsePdf("1706.03762v1.pdf","renamed.pdf");
        String quote=proposal(f7);
        proposal(f1);
        var req=Map.of("decision","KEEP_BOTH","candidateId",f7.get("id"),
                "expectedRevision",f1.get("revision"),"expectedCandidateRevision",f7.get("revision"),
                "preferredVersionId",f7.get("id"));
        send(owner,"/papers/"+f1.get("id")+"/duplicate",null,req,200);
        var late=store.get(project,"paper",f7.get("id").toString());
        var early=store.get(project,"paper",f1.get("id").toString());
        assertEquals(true,late.get("preferred"));
        var ft=includeFollowUp ? parsePdf(System.getProperty("research.acceptance.ft"),"study.pdf") : null;
        String excluded=null;
        if(ft!=null){
            assertEquals(10,((Number)ft.get("pageCount")).intValue());
            assertEquals("2018",com.cupk.research.core.ResearchChronology.date(ft).get("reportedDate"));
            var refsPage=new StringBuilder();
            for(var part:json.valueToTree(ft).path("blocks"))
                if(part.path("page").asInt()==9)refsPage.append(part.path("text").asText()).append(' ');
            assertTrue(refsPage.toString().toLowerCase(Locale.ROOT).replaceAll("\\s+"," ").contains("attention is all you need"));
            // Synthetic distractors are not accepted as substitutes for any selected paper.
            var archived=fixture("D06/D1");
            archived.put("archived",true);
            excluded=archived.get("id").toString();
            store.put(project,"paper",excluded,archived);
        }
        var refs=new ArrayList<Map<String,Object>>();
        for(String target:List.of("图像","音频","视频")){
            refs.add(register(late,quote,"EXISTS","ANY",Map.of("method","局部注意力","object",target,"workType","实验")));
        }
        beginReadAudit();
        var run=runUntilDone(enginePreview(refs,List.of(late,early)));
        var auditA=auditReads(run);
        checkSelection(run,excluded,Set.of(late.get("id"),early.get("id")));
        if(ft!=null)assertFalse(run.toString().contains(ft.get("id").toString()));
        assertEquals(3,run.path("originDates").size());
        System.out.printf("T06 original-only run=%s scope=%s dates=%s%n",run.get("runId"),run.get("scopeId"),run.get("originDates"));
        for(var d:finals(run,"INSUFFICIENT","INSUFFICIENT","INSUFFICIENT")){
            assertEquals("FULL",d.get("coverage").asText());
            assertEquals(2,d.get("checkedCount").asInt());
            assertEquals(0,d.get("laterWorkCount").asInt());
            assertFalse(d.get("adoptable").asBoolean());
        }
        for(JsonNode origin:run.path("originDates")){
            assertEquals("2017-06-12",origin.path("start").asText());
            assertEquals(2,origin.path("versionIds").size());
            assertEquals(2,origin.path("locations").size());
            for(JsonNode a:origin.path("locations")){
                assertEquals(10,a.path("page").asInt());
                assertTrue(a.path("end").asInt()>a.path("start").asInt());
                assertTrue(a.path("quote").asText().contains("local, restricted attention"));
            }
        }
        assertEquals(1,json.valueToTree(f1).path("duplicateCandidates").size());
        if(!includeFollowUp)return;
        beginReadAudit();
        var b=extend(run,refs,List.of(late,early,ft));
        var auditB=auditReads(b);
        checkSelection(b,excluded,Set.of(late.get("id"),early.get("id"),ft.get("id")));
        var verdicts=finals(b,"SUPPORTED","INSUFFICIENT","INSUFFICIENT");
        assertTrue(verdicts.getFirst().path("adoptable").asBoolean());
        for(int i=0;i<3;i++){
            assertEquals("FULL",verdicts.get(i).path("coverage").asText());
            assertEquals(3,verdicts.get(i).path("checkedCount").asInt());
            assertEquals(i==0,verdicts.get(i).path("adoptable").asBoolean());
        }
        assertEquals(1,verdicts.getFirst().path("laterWorkCount").asInt());
        beginReadAudit();
        var c=extend(b,refs,List.of(late,early));
        var auditC=auditReads(c);
        checkSelection(c,excluded,Set.of(late.get("id"),early.get("id")));
        for(var item:finals(c,"INSUFFICIENT","INSUFFICIENT","INSUFFICIENT")){
            assertEquals("FULL",item.path("coverage").asText());
            assertEquals(2,item.path("checkedCount").asInt());
            assertEquals(0,item.path("laterWorkCount").asInt());
            assertFalse(item.path("adoptable").asBoolean());
        }
        var d13=verifyCrossScope(b,c,verdicts.getFirst());
        var previous=readRun(b.get("runId").asText());
        assertEquals(b.get("decisions"),previous.get("decisions"));
        assertEquals(b.get("versions"),previous.get("versions"));
        var pages=new TreeSet<Integer>();
        var anchors=new ArrayList<Map<String,Object>>();
        for(var id:verdicts.getFirst().path("evidenceIds")){
            var evidenceRequest=org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(root+"/evidence/"+id.asText());
            var res=http.perform(evidenceRequest.header("Authorization",owner)).andReturn().getResponse();
            assertEquals(200,res.getStatus());
            var item=json.readTree(res.getContentAsByteArray());
            if("FOR".equals(item.path("direction").asText()) && ft.get("id").equals(item.at("/anchor/versionId").asText())){
                pages.add(item.at("/anchor/page").asInt());
                var a=item.path("anchor");
                String raw="";
                for(var block:json.valueToTree(ft).path("blocks"))
                    if(block.path("id").equals(a.path("blockId")))raw=block.get("text").asText();
                int start=a.get("start").asInt(),end=a.get("end").asInt();
                assertTrue(end>start);
                assertEquals(raw.substring(raw.offsetByCodePoints(0,start),raw.offsetByCodePoints(0,end)),
                        item.get("quote").asText());
                anchors.add(Map.of("page",a.get("page").asInt(),"blockId",a.get("blockId").asText(),
                        "start",start,"end",end,"evidenceId",id.asText()));
            }
        }
        assertTrue(pages.containsAll(List.of(5,6)),pages.toString());
        var onlyLate=runUntilDone(enginePreview(List.of(refs.getFirst()),List.of(late,ft)));
        var unchanged=finals(onlyLate,"INSUFFICIENT").getFirst();
        assertEquals(0,unchanged.get("laterWorkCount").asInt());
        assertFalse(unchanged.get("adoptable").asBoolean());
        assertEquals("2023-08-02",onlyLate.at("/originDates/0/start").asText());
        var memory=register(late,quote,"EFFICIENCY","ANY",Map.of("object","图像建模","method","局部注意力",
                "baseline","全局注意力","efficiencyType","MEMORY","direction","LOWER","environment","同型号 GPU",
                "workload","同批量和序列长度","tableNumber","4","versionIds",List.of(ft.get("id")),"metric","峰值显存"));
        var d01=runUntilDone(enginePreview(List.of(memory),List.of(late,early,ft)));
        assertFalse(finals(d01,"INSUFFICIENT").getFirst().path("adoptable").asBoolean(true));
        var output=System.getProperty("research.acceptance.receipt");
        if(output!=null)Files.writeString(Path.of(output),json.writeValueAsString(Map.of(
                "A",receipt(run),"B",receipt(b),"C",receipt(c),"F7_FT",receipt(onlyLate),
                "D01",receipt(d01),"D13",d13,"anchors",anchors,
                "readAudit",Map.of("A",auditA,"B",auditB,"C",auditC))),StandardOpenOption.CREATE_NEW);
        System.out.printf("T06 A=%s B=%s C=%s pages=%s%n",run.get("runId"),b.get("runId"),c.get("runId"),pages);
    }
}
