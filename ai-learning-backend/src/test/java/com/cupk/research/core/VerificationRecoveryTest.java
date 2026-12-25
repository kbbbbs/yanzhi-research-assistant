package com.cupk.research.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class VerificationRecoveryTest {
    @TempDir Path dir;

    @Test void transientFailureAfterOneSavedVersionDoesNotRedoOrDuplicateItsEvidence() throws Exception {
        var jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
        var mapper=new ObjectMapper();
        var writes=new AtomicInteger();
        var store=new ResearchStore(jdbc,mapper,dir.toString()){
            @Override public Map<String,Object> put(String p,String kind,String id,Map<String,Object> data) {
                if("verification_slice".equals(kind) && writes.incrementAndGet()==2)
                    throw new IllegalStateException("Injected interruption before second version commit");
                return super.put(p,kind,id,data);
            }
        };
        store.initialize();
        String project=store.createProject(1,"recovery").get("id").toString();
        var auth=mock(ResearchAuth.class);
        var tasks=new ResearchTasks(store,auth);
        var api=new VerificationScopes(store,tasks,new FrozenSources(store,mapper));
        api.register();
        var pins=new ArrayList<Map<String,Object>>();
        for(int i=0;i<2;i++){
            String text=i==0?"后续验证图像方法":"在 TestImage 上进行局部注意力实验，测试集 NLL 为 2.80 bits/dim。";
            var p=store.put(project,"paper",null,Map.of("title","source"+i,"parseRevision",1,"indexVersion","i"+i,
                    "sha256",String.format("%064x",i+1),"status","READY",
                    "blocks",List.of(Map.of("id","header","text","年份　"+(2020+i)),Map.of("id","b","text",text))));
            pins.add(Map.of("versionId",p.get("id"),"workId",p.get("id"),"workRev",1,"indexRev",p.get("indexVersion"),
                    "parseRev",1,"sha256",p.get("sha256")));
        }
        try{
            var c=api.submit(1,project,"claims","c",Map.of("text","图像实验是否存在？","claimType","EXISTS","quantifier","ANY",
                    "conditions",Map.of("object","图像建模","method","局部注意力","workType","实验"),
                    "origins",List.of(Map.of("versionId",pins.getFirst().get("versionId"),"parseRev",1,"blockId","b","start",0,"end",4))));
            var plan=api.submit(1,project,"plans","p",Map.of("goal","VERIFY","versions",pins,
                    "claims",List.of(Map.of("claimId",c.get("claimId"),"claimRev",1)),
                    "grants",Map.of("externalSearch",false,"embedding",List.of(),"generation",List.of(),"ocr",List.of())));
            String id=api.submit(1,project,"runs","r",Map.of("planId",plan.get("planId"),"planRev",1,"confirmed",true)).get("runId").toString();
            tasks.dispatch();
            waitFor(store,project,id,"FAILED");
            assertEquals(1,store.list(project,"verification_slice").size());
            assertEquals(List.of(),api.snapshot(project,id).get("decisions"));
            for(int i=0;i<100;i++){
                try { tasks.retry(project,id); break; }
                catch(IllegalArgumentException busy){Thread.sleep(10);}
            }
            tasks.dispatch();
            waitFor(store,project,id,"SUCCEEDED");
            var snap=mapper.valueToTree(api.snapshot(project,id));
            assertEquals(2,snap.get("attempt").asInt());
            assertEquals(1,snap.get("reusedVersions").asInt());
            assertEquals(3,writes.get());
            assertEquals(2,store.list(project,"verification_slice").size());
            assertEquals(2,store.list(project,"verification_review").size());
            assertEquals(2,store.list(project,"verification_evidence").size());
            assertEquals("SUPPORTED",snap.at("/decisions/1/verdict").asText());
            assertEquals(1,snap.at("/decisions/1/laterWorkCount").asInt());
            assertEquals(0,snap.path("externalCalls").asInt(-1));
            assertTrue(snap.path("timeline").findValuesAsText("status").contains("FAILED"));
        } finally {tasks.close();}
    }

    private static void waitFor(ResearchStore store,String project,String id,String target)throws Exception {
        for(int i=0;i<150;i++){
            var job=store.get(project,"task",id);
            if(target.equals(job.get("status")))return;
            Thread.sleep(40);
        }
        fail(store.get(project,"task",id).toString());
    }
}
