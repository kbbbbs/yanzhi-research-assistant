package com.cupk.research;

import com.cupk.research.core.VerificationProblem;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** P01.04 / P01.07. Two windows may have fetched the same project list. */
class ProjectAccessHttpTest extends VerificationHttpFixture {
    private static final String PROJECTS="/api/research/projects";

    private JsonNode create(String account,Map<String,Object> data,int status) throws Exception {
        var result=http.perform(post(PROJECTS).header("Authorization",account)
                .contentType("application/json").content(json.writeValueAsBytes(data))).andReturn().getResponse();
        assertEquals(status,result.getStatus());
        return json.readTree(result.getContentAsByteArray());
    }

    @Test void staleListsRequireAnExplicitConfirmationOnlyWithinTheCurrentAccount() throws Exception {
        String title="同名-"+UUID.randomUUID();
        int before=store.projects(2).size();
        var first=create(owner,Map.of("title","\uFEFF"+title+"\u0085"),200);
        assertEquals(title,first.get("title").asText());
        var conflict=create(owner,Map.of("title",title),409);
        assertEquals("DUPLICATE_PROJECT",conflict.path("code").asText());
        assertFalse(conflict.toString().contains(first.get("id").asText()));
        create(owner,Map.of("title",title,"confirmDuplicate",false),409);
        create(owner,Map.of("title",title,"confirmDuplicate","true"),400);
        assertEquals(before+1,store.projects(2).size());
        var separate=create(other,Map.of("title",title),200);
        assertNotEquals(first.get("ownerId"),separate.get("ownerId"));
        var confirmed=create(owner,Map.of("title","  "+title,"confirmDuplicate",true),200);
        assertNotEquals(first.get("id"),confirmed.get("id"));
        assertEquals(title,confirmed.get("title").asText());
        assertEquals(before+2,store.projects(2).size());
    }

    @Test void simultaneousUnconfirmedCopiesCannotBothCommit() throws Exception {
        String title="并发-"+UUID.randomUUID();
        var gate=new CountDownLatch(1);
        Callable<String> create=()->{
            assertTrue(gate.await(5,TimeUnit.SECONDS));
            try {
                store.createProject(2,title,false);
                return "CREATED";
            } catch(VerificationProblem failure) {
                assertEquals(409,failure.status());
                return failure.code();
            }
        };
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(create);
            var b=pool.submit(create);
            gate.countDown();
            var results=List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
            assertEquals(List.of("CREATED","DUPLICATE_PROJECT"),results.stream().sorted().toList());
        }
        assertEquals(1,store.projects(2).stream().filter(p->title.equals(p.get("title"))).count());
    }

    @Test void projectTitlesKeepCodePointLimitsAndRejectBlankOrNonTextInput() throws Exception {
        String name="🌐".repeat(199)+"甲";
        create(owner,Map.of("title","\u0085\u3000\uFEFF"),400);
        create(owner,Map.of("title",List.of("a")),400);
        create(owner,Map.of("title",name+"乙"),400);
        var result=create(owner,Map.of("title","\t"+name+"\n","confirmDuplicate",true),200);
        assertEquals(name,result.path("title").asText());
    }

    @Test void missingAndForeignProjectLinksAndChildRoutesHaveTheSameNotFoundEnvelope() throws Exception {
        for(String path:List.of(root,root+"/papers",root+"/runs/"+UUID.randomUUID(),PROJECTS+"/"+UUID.randomUUID())){
            var response=http.perform(get(path).header("Authorization",other)).andReturn().getResponse();
            assertEquals(404,response.getStatus());
            var error=json.readTree(response.getContentAsByteArray());
            assertEquals(Set.of("message","requestId","code"),keys(error));
            assertEquals("NOT_FOUND",error.path("code").asText());
            assertEquals("该内容不可用",error.path("message").asText());
            assertFalse(error.path("requestId").asText().isBlank());
            assertFalse(error.toString().contains(project));
        }
        assertEquals(401,http.perform(get(root)).andReturn().getResponse().getStatus());
        assertEquals(200,http.perform(get(root).header("Authorization",owner)).andReturn().getResponse().getStatus());
    }
}
