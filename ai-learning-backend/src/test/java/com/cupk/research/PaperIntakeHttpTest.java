package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class PaperIntakeHttpTest extends VerificationHttpFixture {
    private MockMultipartFile file(String name,String content){
        return new MockMultipartFile("files",name,"application/octet-stream",content.getBytes(StandardCharsets.UTF_8));
    }
    private JsonNode intake(int expected,MockMultipartFile... files) throws Exception {
        var form=multipart(root+"/papers");
        for(var file:files)form.file(file);
        var res=http.perform(form.header("Authorization",owner)).andReturn().getResponse();
        assertEquals(expected,res.getStatus());
        return json.readTree(res.getContentAsByteArray());
    }
    @Test void sameNameFailureAndSuccessfulDuplicateHaveUnambiguousReceipts() throws Exception {
        var ok=file("重名.txt","可读文本，解析不重复。");
        var bad=file("重名.txt","");
        var mixed=intake(200,bad,ok);
        assertEquals(1,mixed.get("papers").size());
        assertEquals(0,mixed.at("/errors/0/inputIndex").asInt(-1));
        assertEquals("REJECTED",mixed.at("/receipts/0/status").asText());
        assertEquals("ACCEPTED",mixed.at("/receipts/1/status").asText());
        assertEquals(1,mixed.at("/receipts/1/inputIndex").asInt(-1));
        String id=mixed.at("/papers/0/id").asText();
        assertEquals(id,mixed.at("/receipts/1/paperId").asText());
        assertEquals(mixed.at("/tasks/0/id"),mixed.at("/receipts/1/taskId"));
        var again=intake(200,file("重命名.md","可读文本，解析不重复。"));
        assertEquals("DUPLICATE",again.at("/receipts/0/status").asText());
        assertTrue(again.path("tasks").isEmpty());
        for(int i=0;i<200;i++){
            tasks.dispatch();
            if("READY".equals(store.get(project,"paper",id).get("status")))break;
            Thread.sleep(40);
        }
        var cache=intake(200,ok);
        assertTrue(cache.at("/receipts/0/cached").asBoolean());
        assertTrue(cache.path("tasks").isEmpty());
        assertEquals(1,store.list(project,"task").size());
        var failed=intake(200,bad,bad);
        assertTrue(failed.get("papers").isEmpty());
        assertEquals(2,failed.get("errors").size());
        assertEquals(1,failed.at("/errors/1/inputIndex").asInt(-1));
    }
    @Test void damagedFilesNeverLeavePaperOrJobAndLimitsApplyBeforeStorage() throws Exception {
        var before=store.list(project,"paper").size();
        var bad=intake(200,file("paper.pdf","This is not PDF data"),
                new MockMultipartFile("files","bad.txt","text/plain",new byte[]{(byte)0xc1,(byte)0xc1}));
        assertEquals(2,bad.path("errors").size());
        assertEquals(before,store.list(project,"paper").size());
        var tooLarge=new MockMultipartFile("files","big.txt","text/plain",new byte[0]){
            @Override public long getSize(){return 20L*1024*1024+1;}
            @Override public InputStream getInputStream(){throw new AssertionError("opened oversized file");}
        };
        assertEquals("REJECTED",intake(200,tooLarge).at("/receipts/0/status").asText());
        var count=new MockMultipartFile[51];
        Arrays.fill(count,file("small.txt","a"));
        intake(400,count);
        assertEquals(before,store.list(project,"paper").size());
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void unknownRequestLengthStillChecksDecimalBatchLimitBeforeOpeningFiles() throws Exception {
        var before=store.list(project,"paper").size();
        var part=new MockMultipartFile("files","large.pdf","application/pdf",new byte[0]){
            @Override public long getSize(){return 166_666_667L;}
            @Override public InputStream getInputStream(){throw new AssertionError("opened before batch limit");}
        };
        intake(400,part,part,part);
        assertEquals(before,store.list(project,"paper").size());
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void rejectOverLimitRequestBeforeAnyStreamAndRejectThousandAndFirstPage() throws Exception {
        var large=new MockMultipartFile("files","big.pdf","application/pdf",new byte[0]){
            @Override public long getSize(){return 175L*1024*1024;}
            @Override public InputStream getInputStream(){throw new AssertionError("opened before batch limit");}
        };
        intake(400,large,large,large);
        try (var pdf=new org.apache.pdfbox.pdmodel.PDDocument(); var out=new ByteArrayOutputStream()) {
            for(int n=0;n<1001;n++) pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            pdf.save(out);
            var bad=intake(200,new MockMultipartFile("files","1001.pdf","application/pdf",out.toByteArray()));
            assertEquals("REJECTED",bad.at("/receipts/0/status").asText());
            assertTrue(bad.at("/receipts/0/message").asText().contains("1000"));
        }
        assertEquals(1,store.list(project,"paper").size());
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void scopedQuestionsAndComparisonsRespectBoundariesBeforeScheduling() throws Exception {
        var ids=IntStream.range(0,31).mapToObj(i->(i==0?original:paper(project,i)).get("id").toString()).toList();
        for (String question : List.of("  \n", "🌍".repeat(4001)))
            send(owner,"/ask",null,Map.of("paperIds",ids.subList(0,1),"question",question),422);
        for (var list : List.of(ids.subList(0,1),ids,List.of(ids.getFirst(),ids.getFirst())))
            send(owner,"/compare",null,Map.of("paperIds",list),422);
        send(owner,"/ask",null,Map.of("paperIds",List.of(ids.getFirst(),ids.getFirst()),"question","x"),422);
        assertTrue(store.list(project,"task").isEmpty());
        for (int count:List.of(1,30))
            send(owner,"/ask",null,Map.of("paperIds",ids.subList(0,count),"question",count==1?"x":"🌍".repeat(4000)),200);
        for (int count:List.of(2,30))
            send(owner,"/compare",null,Map.of("paperIds",ids.subList(0,count),"topic","比较训练条件"),200);
        assertEquals(4,store.list(project,"task").size());
    }

    @Test void countsAndVisibilityCheckedBeforeDispatch() throws Exception {
        var ids=IntStream.range(0,101).mapToObj(i->UUID.randomUUID().toString()).toList();
        for(var range:List.of(List.of(original.get("id")),ids.subList(0,31))){
            send(owner,"/runs",null,Map.of("steps",List.of("compare"),"confirmed",true,"paperIds",range),422);
        }
        send(owner,"/ask",null,Map.of("paperIds",ids.subList(0,31),"question","测试"),422);
        send(owner,"/ask",null,Map.of("paperIds",List.of(),"question","测试"),422);
        for(String op:List.of("graph","review")){
            send(owner,"/analysis/"+op,null,Map.of("paperIds",ids),422);
            send(owner,"/analysis/"+op,null,Map.of("paperIds",List.of()),422);
        }
        send(owner,"/ask",null,Map.of("paperIds",ids.subList(0,1),"question","测试"),404);
        assertTrue(store.list(project,"task").isEmpty());
    }
}
