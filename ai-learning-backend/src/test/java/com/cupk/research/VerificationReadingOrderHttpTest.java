package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VerificationReadingOrderHttpTest extends VerificationHttpFixture {
    private Map<String,Object> citing(int n,boolean method,String year){
        var p=paper(project,n);
        p.put("year",year);
        p.put("dateBasis","期刊原版出版信息");
        p.put("title","Study "+n);
        p.put("blocks",List.of(
                Map.of("id","c","text",method?"我们采用 [1] 提出的方法。":"[1] 介绍背景。","page",1),
                Map.of("id","r","text","[1] Original work. doi:10.1234/source","page",2,"type","reference")));
        p.put("citationMarkers",List.of(Map.of("blockId","c","targetReferenceId","r1")));
        p.put("references",List.of(Map.of("id","r1","doi","10.1234/source","raw","Original work.")));
        return store.put(project,"paper",p.get("id").toString(),p);
    }
    @Test void rankingDoesNotChangePinnedOrderOrCreateExperimentalSupport() throws Exception {
        var d0=fixture("D06/D0");
        d0.put("doi","10.1234/source");
        d0=store.put(project,"paper",d0.get("id").toString(),d0);
        var d1=fixture("D06/D1");
        var book=citing(21,false,"2023");
        var method=citing(22,true,"2021");
        var earlier=citing(23,true,"2018");
        var unknown=citing(24,true,"");
        var selected=List.of(d0,d1,unknown,earlier,book,method);
        var question=threeClaims(d0).getFirst();
        var check=runUntilDone(enginePreview(List.of(question),selected));
        var decision=finals(check,"SUPPORTED").getFirst();
        assertEquals(1,decision.path("laterWorkCount").asInt());
        assertEquals(6,decision.path("checkedCount").asInt());
        var order=new TreeMap<Integer,String>();
        for(int i=0;i<selected.size();i++){
            JsonNode trace=check.path("traces").get(i);
            assertEquals(selected.get(i).get("id"),trace.path("versionId").asText());
            if(trace.has("readingOrder"))order.put(trace.get("readingOrder").asInt(),trace.get("priorityReason").asText());
            else assertEquals("EXCLUDED",trace.path("priorityReason").asText());
        }
        assertEquals(Map.of(1,"METHOD_CITATION",2,"CITATION",3,"TOPIC",4,"UNRESOLVED_DATE"),order);
        var ab=runUntilDone(enginePreview(List.of(question),List.of(d0,book,method)));
        assertFalse(finals(ab,"INSUFFICIENT").getFirst().path("adoptable").asBoolean(true));
    }
    @Test void changedCitationContextRequiresNewPreview() throws Exception {
        var d0=fixture("D06/D0");
        var citing=citing(28,true,"2021");
        var preview=enginePreview(List.of(threeClaims(d0).getFirst()),List.of(d0,citing));
        citing.put("citationMarkers",List.of());
        store.put(project,"paper",citing.get("id").toString(),citing);
        send(owner,"/runs","changedMarker",confirmation(preview),409);
        assertTrue(store.list(project,"task").isEmpty());
    }
}
