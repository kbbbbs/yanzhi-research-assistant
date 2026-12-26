package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** T08, D10, D11, D13. Real project, frozen sources, worker, database and HTTP contracts. */
class VerificationDraftHttpTest extends VerificationHttpFixture {
    @Autowired JdbcTemplate db;
    Map<String,Object> d0,d1,d2;
    JsonNode run;
    List<JsonNode> decisions;
    String scope,path;
    String key(){return UUID.randomUUID().toString();}

    void verify() throws Exception {
        d0=fixture("D06/D0"); d1=fixture("D06/D1"); d2=fixture("D06/D2");
        run=runUntilDone(enginePreview(threeClaims(d0),List.of(d0,d1,d2)));
        decisions=finals(run,"SUPPORTED","CONFLICT","SUPPORTED");
        scope=run.get("scopeId").asText();
    }

    JsonNode create() throws Exception {
        verify();
        var draft=send(owner,"/drafts","create",Map.of("scopeId",scope,"title","实验记录"),201);
        path="/drafts/"+draft.get("draftId").asText();
        return draft;
    }

    Map<String,Object> select(int i) {
        var d=decisions.get(i);
        return Map.of("claimId",d.get("claimId").asText(),"claimRev",1,"decisionRev",2,
                "sentenceId",d.path("sentenceId").asText("forged"),"sentenceRev",1);
    }
    Map<String,Object> insert(int rev,Integer... indices){
        return new LinkedHashMap<>(Map.of("draftRev",rev,"runId",run.get("runId").asText(),"scopeId",scope,
                "artifactRev",1,"selected",Arrays.stream(indices).map(this::select).toList()));
    }
    JsonNode read(String url) throws Exception {
        var res=http.perform(get(root+url).header("Authorization",owner)).andReturn().getResponse();
        assertEquals(200,res.getStatus(),url);
        return json.readTree(res.getContentAsByteArray());
    }
    JsonNode edit(int rev,List<?> lines,int status) throws Exception {
        var res=http.perform(put(root+path).header("Authorization",owner).contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("draftRev",rev,"lines",lines)))).andReturn().getResponse();
        assertEquals(status,res.getStatus());
        return json.readTree(res.getContentAsByteArray());
    }
    Map<String,Object> line(JsonNode row,String text){
        return Map.of("lineId",row.get("lineId").asText(),"lineRev",row.get("lineRev").asInt(),"text",text);
    }
    JsonNode preview(int rev,String mode) throws Exception {
        return send(owner,path+"/preflight",key(),Map.of("draftRev",rev,"mode",mode),200);
    }
    String download(String who,JsonNode ticket,int status) throws Exception {
        var res=http.perform(get(root+path+"/exports/"+ticket.get("ticket").asText()).header("Authorization",who))
                .andReturn().getResponse();
        assertEquals(status,res.getStatus());
        if(status==200)assertTrue(res.getContentType().startsWith("text/markdown"));
        return res.getContentAsString(StandardCharsets.UTF_8);
    }

    @Test void onlyPublishedResultsExposeAnArtifactRevision() throws Exception {
        verify();
        assertEquals(1,run.path("artifactRev").asInt());
        assertEquals(1,read("/runs/"+run.get("runId").asText()).path("artifactRev").asInt());
    }

    @Test void mixedBatchIsAtomicReplayIsScopedAndTheServerChoosesTheSentence() throws Exception {
        var orig=create();
        assertEquals(Set.of("draftId","draftRev","scopeId","lines","insertedLineIds","invalidatedLineIds","referenceIds"),keys(orig));
        var err=send(owner,path+"/insert","mixed",insert(1,0,1),422);
        assertEquals("NOT_ADOPTABLE",err.path("code").asText());
        assertEquals("forged",err.at("/invalidItems/0/id").asText());
        assertEquals(orig,read(path));
        var bad=insert(1,0);bad.put("artifactRev",2);
        send(owner,path+"/insert","old",bad,422);
        var body=insert(1,2,0);
        var res=send(owner,path+"/insert","once",body,200);
        assertEquals(2,res.get("draftRev").asInt());
        assertEquals(decisions.get(2).get("sentence"),res.at("/lines/0/text"));
        assertEquals("VERIFIED",res.at("/lines/1/status").asText());
        assertEquals(2,res.get("insertedLineIds").size());
        assertEquals(List.of(d2.get("id"),d1.get("id")),json.convertValue(res.get("referenceIds"),List.class));
        assertEquals(res,send(owner,path+"/insert","once",body,200));
        send(other,path+"/insert","once",body,404);
        body.put("afterLineId","different");
        assertEquals("KEY_CONFLICT",send(owner,path+"/insert","once",body,409).get("code").asText());
        send(owner,path+"/insert","repeat",insert(2,2),422);
        assertEquals(2,read(path).get("draftRev").asInt());
    }

    @Test void editedNumberDropsOnlyItsOwnCitationAndOldDownloadsAreRejected() throws Exception {
        create();
        var doc=send(owner,path+"/insert","good",insert(1,0,2),200);
        var before=preview(2,"VERIFIED");
        assertTrue(before.get("downloadable").asBoolean());
        assertTrue(download(owner,before,200).contains("3.00"));
        var change=List.of(line(doc.at("/lines/0"),"错误改为 9.99"),line(doc.at("/lines/1"),doc.at("/lines/1/text").asText()),
                Map.of("text","仅供内部复核"));
        var saved=edit(2,change,200);
        assertEquals("INVALIDATED",saved.at("/lines/0/status").asText());
        assertEquals(2,saved.at("/lines/0/lineRev").asInt());
        assertEquals(1,saved.get("invalidatedLineIds").size());
        assertEquals(1,saved.at("/lines/1/lineRev").asInt());
        assertEquals("UNVERIFIED",saved.at("/lines/2/status").asText());
        assertEquals("REV_CONFLICT",edit(2,change,409).path("code").asText());
        assertEquals("REV_CONFLICT",json.readTree(download(owner,before,409)).get("code").asText());
        var verified=preview(3,"VERIFIED");
        assertEquals(1,verified.get("included").size());
        assertEquals(2,verified.get("excluded").size());
        assertEquals(List.of(d2.get("id")),json.convertValue(verified.get("referenceIds"),List.class));
        var md=download(owner,verified,200);
        assertTrue(md.contains(scope)&&md.contains("2.80")&&!md.contains("9.99")&&!md.contains("内部复核"),md);
        var work=download(owner,preview(3,"WORK"),200);
        assertTrue(work.contains("待核")&&work.contains("9.99")&&work.contains("内部复核"));
        assertEquals(doc,read(path+"?rev=2"));
        edit(3,List.of(Map.of("text","无有效正文")),200);
        var empty=preview(4,"VERIFIED");
        assertFalse(empty.get("downloadable").asBoolean());
        assertFalse(empty.has("ticket"));
        assertTrue(empty.get("referenceIds").isEmpty());
    }

    @Test void unknownScopePrivateDraftAndForeignTicketStayInvisible() throws Exception {
        create();
        send(owner,"/drafts",key(),Map.of("scopeId",key(),"title","不存在"),404);
        send(owner,path+"/insert",key(),insert(1,0),200);
        var ticket=preview(2,"VERIFIED");
        assertEquals("NOT_FOUND",json.readTree(download(other,ticket,404)).path("code").asText());
        var rsp=http.perform(get(root+path)).andReturn().getResponse();
        assertEquals(401,rsp.getStatus());
        assertEquals("AUTH_REQUIRED",json.readTree(rsp.getContentAsByteArray()).path("code").asText());
        String first=path;
        var doc=send(owner,"/drafts",key(),Map.of("scopeId",scope,"title","另稿"),201);
        path="/drafts/"+doc.get("draftId").asText();
        download(owner,ticket,404);
        assertEquals(2,read("/drafts?scopeId="+scope).size());
        assertEquals(2,read(first+"?include=details").get("revisions").size());
    }

    @Test void wrongConfigurationWithTheActualMeasurementKeepsOnlyTheIndependentAudioCitation() throws Exception {
        create();
        var adopted=send(owner,path+"/insert",key(),insert(1,0,2),200);
        var image=adopted.at("/lines/0");
        var audio=adopted.at("/lines/1");
        assertEquals("VERIFIED",image.get("status").asText());
        assertEquals("VERIFIED",audio.get("status").asText());
        String original=download(owner,preview(2,"VERIFIED"),200);
        String imageSource=json.valueToTree(d1).path("blocks").toString();
        assertTrue(imageSource.contains("均为八层") && imageSource.contains("3.00 bits/dim"));
        assertTrue(original.contains("3.00 bits/dim"));
        assertTrue(original.contains("TestAudio") && original.contains("2.80 bits/dim"));

        String mismatched=image.get("text").asText()+" 十六层配置下，Local-A 的测试集 NLL 为 3.00 bits/dim。";
        var saved=edit(2,List.of(line(image,mismatched),line(audio,audio.get("text").asText())),200);
        assertEquals("INVALIDATED",saved.at("/lines/0/status").asText());
        assertEquals("VERIFIED",saved.at("/lines/1/status").asText());
        assertEquals(audio.get("lineRev"),saved.at("/lines/1/lineRev"));
        var issues=read(path+"?include=details").get("reviewIssues");
        assertEquals(1,issues.size());
        assertEquals(image.get("lineId"),issues.get(0).get("lineId"));
        assertTrue(json.convertValue(issues.get(0).get("reasonCodes"),List.class).contains("CHECK_CONFIGURATION"));
        String reason=issues.get(0).get("message").asText();
        assertFalse(reason.isBlank());

        var workTicket=preview(3,"WORK");
        String work=download(owner,workTicket,200);
        assertTrue(work.contains("待核") && work.contains("十六层配置") && work.contains("3.00 bits/dim"));
        assertTrue(work.contains(reason),"Working manuscript must retain the server's configuration review reason");
        var vetted=preview(3,"VERIFIED");
        assertEquals(List.of(audio.get("lineId").asText()),json.convertValue(vetted.get("included"),List.class));
        assertEquals(image.get("lineId"),vetted.at("/excluded/0/lineId"));
        assertEquals(List.of(d2.get("id")),json.convertValue(vetted.get("referenceIds"),List.class));
        String verified=download(owner,vetted,200);
        assertTrue(verified.contains(audio.get("text").asText()) && verified.contains("TestAudio"));
        assertTrue(verified.contains("2.80 bits/dim") && verified.contains(d2.get("id").toString()));
        assertFalse(verified.contains("十六层配置") || verified.contains("3.00 bits/dim")
                || verified.contains(d1.get("id").toString()));
        assertEquals(adopted,read(path+"?rev=2"));
        String receipt=System.getProperty("research.acceptance.receipt");
        if(receipt!=null){
            var proof=Map.of("controlledSource","D06/D1","trueConfiguration","八层","editedConfiguration","十六层",
                    "actualMeasurement","3.00 bits/dim","reviewCodes",issues.get(0).get("reasonCodes"),
                    "workRetainsReason",work.contains(reason),"verifiedIncluded",vetted.get("included"),
                    "verifiedExcluded",vetted.get("excluded"),"referenceIds",vetted.get("referenceIds"),
                    "independentMeasurement","2.80 bits/dim");
            java.nio.file.Files.writeString(java.nio.file.Path.of(receipt).resolveSibling("wrong-config-draft.json"),
                    json.writeValueAsString(proof),java.nio.file.StandardOpenOption.CREATE_NEW);
        }
    }

    @Test void failingBibliographyRollsBackDraftHistoryAndReceipt() throws Exception {
        var empty=create();
        var req=insert(1,0);
        // Creation already persisted the empty revision's references. Reject only the next write.
        var initial=store.list(project,"draft_references");
        assertEquals(1,initial.size());
        var receipts=store.list(project,"verification_receipt").size();
        db.execute("ALTER TABLE research_record ADD CONSTRAINT reject_refs CHECK (kind <> 'draft_references' "+
                "OR project_id <> '"+project+"' OR id = '"+initial.getFirst().get("id")+"')");
        try { send(owner,path+"/insert","retry-me",req,500); }
        finally { db.execute("ALTER TABLE research_record DROP CONSTRAINT reject_refs"); }
        assertEquals(empty,read(path));
        assertEquals(initial,store.list(project,"draft_references"));
        assertEquals(receipts,store.list(project,"verification_receipt").size());
        assertEquals(1,store.list(project,"draft_history").size());
        assertEquals(1,read(path+"?include=details").get("revisions").size());
        assertEquals(2,send(owner,path+"/insert","retry-me",req,200).path("draftRev").asInt());
        assertEquals(2,read(path).get("draftRev").asInt());
    }

    @Test void undoReordersReferencesWithoutResurrectingAnEditedLine() throws Exception {
        create();
        var first=send(owner,path+"/insert",key(),insert(1,0),200);
        var second=send(owner,path+"/insert",key(),insert(2,2),200);
        var a=first.at("/lines/0"); var b=second.at("/lines/1");
        var keepA=line(a,a.get("text").asText());
        var keepB=line(b,b.get("text").asText());
        var swapped=edit(3,List.of(keepB,keepA),200);
        assertEquals(List.of(d2.get("id"),d1.get("id")),json.convertValue(swapped.get("referenceIds"),List.class));
        var undo=edit(4,List.of(keepA),200);
        assertEquals(first.get("referenceIds"),undo.get("referenceIds"));
        var changed=edit(5,List.of(line(a,"删除否定词并改数值")),200);
        var reverted=edit(6,List.of(line(changed.at("/lines/0"),a.get("text").asText())),200);
        assertNotEquals("VERIFIED",reverted.at("/lines/0/status").asText());
        assertTrue(reverted.get("referenceIds").isEmpty());
        assertFalse(preview(7,"VERIFIED").get("downloadable").asBoolean());
    }

    @Test void anotherScopeAndAChangeToOnlyOneSourceDoNotRewriteHistory() throws Exception {
        create();
        var another=runUntilDone(enginePreview(threeClaims(d0),List.of(d0,d1)));
        var target=send(owner,"/drafts",key(),Map.of("title","新范围","scopeId",another.get("scopeId").asText()),201);
        var error=send(owner,"/drafts/"+target.get("draftId").asText()+"/insert",key(),insert(1,0),422);
        assertEquals("OUT_OF_SCOPE",error.at("/invalidItems/0/reasonCodes/0").asText());
        var saved=send(owner,path+"/insert",key(),insert(1,0,2),200);
        var ticket=preview(2,"VERIFIED");
        d1.put("archived",true);
        store.put(project,"paper",d1.get("id").toString(),d1);
        download(owner,ticket,409);
        var current=read(path);
        assertEquals("INVALIDATED",current.at("/lines/0/status").asText());
        assertEquals("VERIFIED",current.at("/lines/1/status").asText());
        assertEquals(saved,read(path+"?rev=2"));
        var filtered=preview(2,"VERIFIED");
        assertEquals(1,filtered.path("included").size());
        assertFalse(download(owner,filtered,200).contains("3.00"));
        send(owner,path+"/insert",key(),insert(2,0),422);
    }

    @Test void concurrentLostResponsesLockTheWholeOperation() throws Exception {
        create();
        var req=insert(1,0);
        var gate=new java.util.concurrent.CyclicBarrier(2);
        try(var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()){
            java.util.concurrent.Callable<JsonNode> op=()->{
                gate.await(5,java.util.concurrent.TimeUnit.SECONDS);
                return send(owner,path+"/insert","parallel",req,200);
            };
            var a=pool.submit(op);var b=pool.submit(op);
            assertEquals(a.get(),b.get());
        }
        assertEquals(1,read(path).get("lines").size());
        assertEquals("REV_CONFLICT",send(owner,path+"/insert",key(),req,409).path("code").asText());
        assertEquals(2,read(path).get("draftRev").asInt());
    }

    @Test void boundedTextIsNeverAutomaticallyVerifiedAndClientCannotForgeStatus() throws Exception {
        verify();
        var input=new HashMap<String,Object>(Map.of("scopeId",scope,"title","输入校验",
                "idea","🌐".repeat(6000),"abstract","文".repeat(3000),"body","未核实正文"));
        var result=send(owner,"/drafts",key(),input,201);
        path="/drafts/"+result.get("draftId").asText();
        assertTrue(result.get("lines").size()>=3);
        result.get("lines").forEach(l->assertEquals("UNVERIFIED",l.get("status").asText()));
        input.put("idea","字".repeat(6001));
        send(owner,"/drafts",key(),input,422);
        input.put("idea","想法");input.put("abstract","字".repeat(3001));
        send(owner,"/drafts",key(),input,422);
        edit(1,List.of(Map.of("text","伪造","status","VERIFIED")),422);
        var row=result.at("/lines/0");
        edit(1,List.of(line(row,"一"),line(row,"二")),422);
        assertEquals(result,read(path));
        assertFalse(preview(1,"VERIFIED").get("downloadable").asBoolean());
        assertEquals(1,read("/drafts?scopeId="+scope).size());
    }

    private void openFor(JsonNode result,String title) throws Exception {
        run=result;
        scope=result.path("scopeId").asText();
        var created=send(owner,"/drafts",key(),Map.of("title",title,"scopeId",scope),201);
        path="/drafts/"+created.path("draftId").asText();
    }

    @Test void earlierVersionThatEstablishesChronologyIsPartOfTheDownloadProof() throws Exception {
        var early=fixture("D04/Early");var late=fixture("D04/Late");
        for(var version:List.of(early,late)){
            version.put("workId","group");
            store.put(project,"paper",version.get("id").toString(),version);
        }
        var question=register(late,"未来将检验局部注意力能否用于图像建模","EXISTS","ANY",
                Map.of("object","图像建模","method","局部注意力","workType","实验"));
        openFor(runUntilDone(enginePreview(List.of(question),List.of(early,late,fixture("D06/D1")))),"时间依据");
        decisions=finals(run,"SUPPORTED");
        assertEquals("2020-01-01",run.at("/originDates/0/start").asText());
        send(owner,path+"/insert",key(),insert(1,0),200);
        var before=preview(2,"VERIFIED");
        early.put("archived",true);
        store.put(project,"paper",early.get("id").toString(),early);
        download(owner,before,409);
        assertFalse(preview(2,"VERIFIED").get("downloadable").asBoolean());
        assertEquals("VERIFIED",read(path+"?rev=2").at("/lines/0/status").asText());
    }

    @Test void sharedDoiUsesOneReferenceButPreservesBothVersionAnchors() throws Exception {
        var source=fixture("D06/D0");
        var image=fixture("D06/D1");
        var audio=fixture("D06/D2");
        for(var paper:List.of(image,audio)){
            paper.put("doi","10.1234/accepted-versions");
            store.put(project,"paper",paper.get("id").toString(),paper);
        }
        var refs=threeClaims(source);
        openFor(runUntilDone(enginePreview(List.of(refs.getFirst(),refs.getLast()),List.of(source,image,audio))),"多版本");
        decisions=finals(run,"SUPPORTED","SUPPORTED");
        assertEquals(1,decisions.getFirst().path("laterWorkCount").asInt());
        var saved=send(owner,path+"/insert",key(),insert(1,0,1),200);
        assertEquals(1,saved.path("referenceIds").size());
        var report=preview(2,"VERIFIED");
        assertEquals(1,report.path("referenceIds").size());
        var md=download(owner,report,200);
        assertTrue(md.contains(image.get("id").toString()) && md.contains(audio.get("id").toString()));
    }

    @Test void changingASecondClaimPreventsNewAdoptionFromAnObsoletePlan() throws Exception {
        create();
        var q=decisions.getLast();
        var updated=new LinkedHashMap<>(question(original));
        updated.put("previous",Map.of("claimId",q.get("claimId").asText(),"claimRev",1));
        send(owner,"/claims",key(),updated,201);
        assertFalse(readRun(run.get("runId").asText()).get("scopeValid").asBoolean());
        send(owner,path+"/insert",key(),insert(1,0),422);
        assertTrue(read(path).get("lines").isEmpty());
    }
    private static final String TABLE4_SOURCE="Image Transformer，第 6 页表 4，CIFAR-10 测试集，八层、一维局部注意力、分类分布";

    /** Upload both unmodified official CSVs and retain their plotted data, caption and review status. */
    private JsonNode makeTable4Chart(String name,byte[] csv,String expectedHash) throws Exception {
        var part=new org.springframework.mock.web.MockMultipartFile("file",name,"text/csv",csv);
        var response=http.perform(multipart(root+"/datasets").file(part).header("Authorization",owner))
                .andReturn().getResponse();
        assertEquals(200,response.getStatus());
        String ref=json.readTree(response.getContentAsByteArray()).get("fileRef").asText();
        var spec=Map.of("kind","line","x","bsize","y",List.of("NLL_bits_per_dim"),"xUnit","tokens",
                "yUnit","bits/dim","title",TABLE4_SOURCE);
        var task=send(owner,"/charts",null,Map.of("csvFileRef",ref,"spec",spec),200);
        String taskPath="/tasks/"+task.get("id").asText();
        for(int i=0;i<600 && Set.of("RUNNING","QUEUED").contains(task.path("status").asText());i++){
            tasks.dispatch();
            Thread.sleep(100);
            task=read(taskPath);
        }
        assertEquals("SUCCEEDED",task.path("status").asText());
        var chart=task.get("result");
        assertEquals(expectedHash,chart.at("/data/sourceSha256").asText());
        assertEquals(ref,chart.at("/data/inputFileRef").asText());
        assertEquals(TABLE4_SOURCE,chart.get("title").asText());
        assertEquals("REVIEW_REQUIRED",chart.get("verificationStatus").asText());
        assertFalse(chart.get("adoptable").asBoolean(true));
        assertTrue(chart.get("verificationNote").asText().contains("人工核实原表、行配置"));
        assertFalse(chart.get("content").asText().isBlank());
        return chart;
    }

    @Test void officialTable4RowReplacementKeepsTheWarningInWorkAndOnlyAudioInVerifiedDraft() throws Exception {
        create();
        var inserted=send(owner,path+"/insert",key(),insert(1,2),200);
        var audio=inserted.at("/lines/0");
        assertEquals("VERIFIED",audio.get("status").asText());
        var samples=new LinkedHashMap<String,byte[]>();
        try(var stream=Objects.requireNonNull(getClass().getResourceAsStream("/verification/D02/series.zip"));
            var archive=new java.util.zip.ZipInputStream(stream)){
            for(var entry=archive.getNextEntry();entry!=null;entry=archive.getNextEntry())
                samples.put(entry.getName(),archive.readAllBytes());
        }
        String correctName="ImageTransformer_Table4_CIFAR10.csv", wrongName="WrongRow.csv";
        assertEquals(Set.of(correctName,wrongName),samples.keySet());
        var correct=makeTable4Chart(correctName,samples.get(correctName),
                "b603c7c547653ae683ca0560bea77b8a9f0df7af9c9ff3b4b5e31564b8496cf3");
        var wrong=makeTable4Chart(wrongName,samples.get(wrongName),
                "b510025b9fde6718e8d2c24cbffd4f7ccdec8a897d2e0b55f6511de91ec36842");
        assertNotEquals(correct.get("id"),wrong.get("id"));
        assertEquals(correct.at("/data/spec"),wrong.at("/data/spec"));
        var goodRows=new String(samples.get(correctName),StandardCharsets.UTF_8).lines().toList();
        var wrongRows=new String(samples.get(wrongName),StandardCharsets.UTF_8).lines().toList();
        assertEquals(goodRows.subList(0,4),wrongRows.subList(0,4));
        assertEquals("256,2.99",goodRows.getLast());
        assertEquals("256,2.90",wrongRows.getLast());

        // This is the public manual writing path. Neither CSV caption has a verified sentence ID.
        var unchanged=line(audio,audio.get("text").asText());
        var goodText=table4Caption(correct,correctName,goodRows.getLast());
        var first=edit(2,List.of(unchanged,Map.of("text",goodText)),200);
        var caption=first.at("/lines/1");
        assertEquals("UNVERIFIED",caption.get("status").asText());
        var wrongText=table4Caption(wrong,wrongName,wrongRows.getLast());
        var changed=edit(3,List.of(unchanged,line(caption,wrongText)),200);
        assertEquals("UNVERIFIED",changed.at("/lines/1/status").asText());
        assertEquals(2,changed.at("/lines/1/lineRev").asInt());
        assertEquals(audio.get("lineRev"),changed.at("/lines/0/lineRev"));
        assertEquals("VERIFIED",changed.at("/lines/0/status").asText());
        var workTicket=preview(4,"WORK");
        var verifiedTicket=preview(4,"VERIFIED");
        String work=download(owner,workTicket,200), verified=download(owner,verifiedTicket,200);
        String note=wrong.get("verificationNote").asText();
        assertTrue(work.contains("待核") && work.contains(note));
        assertTrue(work.contains(TABLE4_SOURCE) && work.contains(wrongName) && work.contains("256,2.90"));
        assertFalse(work.contains("256,2.99"));
        assertEquals(caption.get("lineId"),verifiedTicket.at("/excluded/0/lineId"));
        assertEquals("UNVERIFIED",verifiedTicket.at("/excluded/0/reason").asText());
        assertEquals(List.of(audio.get("lineId").asText()),json.convertValue(verifiedTicket.get("included"),List.class));
        assertEquals(List.of(d2.get("id")),json.convertValue(verifiedTicket.get("referenceIds"),List.class));
        assertTrue(verified.contains(audio.get("text").asText()) && verified.contains("TestAudio")
                && verified.contains("2.80 bits/dim") && verified.contains(d2.get("id").toString()));
        assertFalse(verified.contains("256,2.90") || verified.contains(wrongName) || verified.contains(TABLE4_SOURCE));
        assertEquals(goodText,read(path+"?rev=3").at("/lines/1/text").asText());
        var receiptPath=System.getProperty("research.acceptance.receipt");
        if(receiptPath!=null){
            var directory=java.nio.file.Path.of(receiptPath).getParent();
            var proof=new LinkedHashMap<String,Object>();
            proof.put("source",TABLE4_SOURCE);
            proof.put("chartIds",List.of(correct.get("id"),wrong.get("id")));
            proof.put("csvSha256",List.of(correct.at("/data/sourceSha256"),wrong.at("/data/sourceSha256")));
            proof.put("endpointRows",List.of(goodRows.getLast(),wrongRows.getLast()));
            proof.put("chartStatuses",List.of(correct.get("verificationStatus"),wrong.get("verificationStatus")));
            proof.put("reviewNote",note);
            proof.put("draftRevisions",List.of(3,4));
            proof.put("captionStatus",changed.at("/lines/1/status"));
            proof.put("independentStatus",changed.at("/lines/0/status"));
            proof.put("verifiedReferenceIds",verifiedTicket.get("referenceIds"));
            proof.put("excluded",verifiedTicket.get("excluded"));
            var create=java.nio.file.StandardOpenOption.CREATE_NEW;
            java.nio.file.Files.writeString(directory.resolve("d02-linked-draft.json"),json.writeValueAsString(proof),create);
            java.nio.file.Files.writeString(directory.resolve("d02-linked-work.md"),work,create);
            java.nio.file.Files.writeString(directory.resolve("d02-linked-verified.md"),verified,create);
        }
    }

    private String table4Caption(JsonNode chart,String filename,String endpoint){
        return chart.get("title").asText()+"。CSV 来源 "+filename+"，末行 "+endpoint+" bits/dim。"
                +chart.get("content").asText()+" "+chart.get("verificationNote").asText();
    }
}
