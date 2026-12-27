package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReferenceImportHttpTest extends VerificationHttpFixture {
    private final String route="/import-references";

    private Map<String,Object> previewInput() {
        var refs=IntStream.rangeClosed(1,21).mapToObj(i->Map.of("id","r"+i,"label",""+i,"title","Paper "+i,
                "doi","10.1000/"+i)).toList();
        original.put("references",refs);
        original=store.put(project,"paper",original.get("id").toString(),original);
        return new LinkedHashMap<>(Map.of("confirmed",true,"paperId",original.get("id"),"paperRevision",original.get("revision"),
                "parseRevision",1,"documentVersion",1,"maxPapers",5,"referenceIds",List.of("r1")));
    }

    @Test void previewBindsEachReferenceToCurrentPaperAndProject() throws Exception {
        var input=previewInput();
        var path=root+"/papers/"+original.get("id")+"/references";
        var known=paper(project,45);
        known.put("doi","10.1000/1");
        store.put(project,"paper",known.get("id").toString(),known);
        var archived=paper(project,46);
        archived.put("doi","10.1000/2");
        archived.put("archived",true);
        store.put(project,"paper",archived.get("id").toString(),archived);
        http.perform(get(path).header("Authorization",other)).andExpect(status().isNotFound());
        send(other,route,null,input,404);
        var res=http.perform(get(path).header("Authorization",owner)).andExpect(status().isOk()).andReturn().getResponse();
        JsonNode items=json.readTree(res.getContentAsByteArray());
        assertEquals(21,items.size());
        assertEquals("ALREADY_IN_LIBRARY",items.at("/0/libraryStatus").asText());
        assertEquals("ARCHIVED",items.at("/1/libraryStatus").asText());
        assertFalse(items.at("/1/selectable").asBoolean(true));
        send(owner,route,null,with(input,"referenceIds",List.of("r2")),422);
        for(var row:items){
            for(String field:List.of("paperId","documentVersion","parseRevision","paperRevision"))
                assertEquals(json.valueToTree(input.get(field)),row.get(field));
            assertEquals(!"r2".equals(row.get("id").asText()),row.path("selectable").asBoolean());
            assertTrue(row.path("reason").asText().contains("书目"));
        }
        var foreign=paper(store.createProject(2,"独立项目").get("id").toString(),2);
        input.put("paperId",foreign.get("id"));
        send(owner,route,null,input,404);
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void invalidOrStaleSelectionsNeverEnterTheQueue() throws Exception {
        var input=previewInput();
        for(String key:List.of("paperId","confirmed","documentVersion","parseRevision","paperRevision","referenceIds")){
            var body=new LinkedHashMap<>(input);
            body.remove(key);
            send(owner,route,null,body,422);
        }
        for(var values:List.of(List.of(),List.of("r1","r1"),List.of("r1","x"),List.of(1),List.of(" "),List.of(Map.of("id","r1"))))
            send(owner,route,null,with(input,"referenceIds",values),422);
        for(Object limit:List.of(0,21,2.5,"5"))
            send(owner,route,null,with(input,"maxPapers",limit),422);
        for(String key:List.of("includeBackground","paperIds","pdfUrl","grants"))
            send(owner,route,null,with(input,key,true),422);
        for(String key:List.of("paperRevision","parseRevision","documentVersion"))
            send(owner,route,null,with(input,key,9),409);
        original.put("parseRevision",2);
        store.put(project,"paper",original.get("id").toString(),original);
        send(owner,route,null,input,409);
        assertTrue(store.list(project,"task").isEmpty());
    }

    @Test void defaultFiveAndExplicitTwentyAreLimitsNotTruncation() throws Exception {
        var input=previewInput();
        var ids=IntStream.rangeClosed(1,21).mapToObj(i->"r"+i).toList();
        input.remove("maxPapers");
        send(owner,route,null,with(input,"referenceIds",ids.subList(0,6)),422);
        input.put("maxPapers",20);
        send(owner,route,null,with(input,"referenceIds",ids),422);
        assertTrue(store.list(project,"task").isEmpty());
        for(int i=1;i<=20;i++){
            var doc=paper(project,i);
            doc.put("doi","10.1000/"+i);
            store.put(project,"paper",doc.get("id").toString(),doc);
        }
        var result=send(owner,route,null,with(input,"referenceIds",ids.subList(0,20)),200);
        assertEquals(20,result.at("/input/referenceIds").size());
        assertEquals("reference_import",result.path("type").asText());
        assertTrue(store.list(project,"verification_plan").isEmpty());
    }

    @Test void ambiguousIdsCannotBeSelected() throws Exception {
        var input=previewInput();
        original.put("references",List.of(Map.of("id","r1","title","First"),Map.of("id","r1","title","Second")));
        var changed=store.put(project,"paper",original.get("id").toString(),original);
        input.put("paperRevision",changed.get("revision"));
        send(owner,route,null,input,422);
        assertTrue(store.list(project,"task").isEmpty());
    }

    private Map<String,Object> with(Map<String,Object> input,String key,Object value) {
        var row=new LinkedHashMap<>(input);row.put(key,value);return row;
    }
}
