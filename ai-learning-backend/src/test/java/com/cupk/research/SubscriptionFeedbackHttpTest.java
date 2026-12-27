package com.cupk.research;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SubscriptionFeedbackHttpTest extends VerificationHttpFixture {
    @Test void arxivTopicCountsUnicodeCharactersAndRejectsInvalidInput() throws Exception {
        for (Object value : List.of("", "   ", 3, List.of("a"), "a".repeat(301))) {
            send(owner, "/subscriptions", null, Map.of("query", value),400);
        }
        var limit = "🧪".repeat(300);
        for (String value : List.of("a", limit)) {
            var result = send(owner,"/subscriptions",null,Map.of("query","  "+value+"  ","enabled",false),200);
            assertEquals(value,result.path("query").asText());
            assertEquals("arxiv",result.path("source").asText());
            assertFalse(result.has("lastSuccessAt"));
        }
        assertEquals(2,store.list(project,"subscription").size());
    }

    @Test void feedbackChangesOnlyTheSelectedProjectAndDoesNotCreateTasks() throws Exception {
        var second = store.createProject(2,"J2").get("id").toString();
        var source = Map.of("query","graph","enabled",false,"candidates",List.of(
                Map.of("arxivId","a","title","Graph"),Map.of("arxivId","b","title","Graph")));
        var topic = store.put(second,"subscription",null,source);
        store.put(project,"subscription",null,source);
        send(owner,"/subscriptions/"+topic.get("id")+"/refresh",null,Map.of(),404);
        var unchanged = recommendations(second);
        for (int value : List.of(1,-1)) {
            send(owner,"/feedback",null,Map.of("paperKey","b","value",value),200);
            var row = recommendations(project).path("papers").get(value == 1 ? 0 : 1);
            assertEquals("b",row.path("paperKey").asText());
            assertEquals(value,row.path("feedback").asInt());
            assertEquals(unchanged,recommendations(second));
        }
        assertEquals(1,store.list(project,"feedback").size());
        assertTrue(store.list(second,"feedback").isEmpty());
        assertTrue(store.list(project,"task").isEmpty());
        for (Object value : List.of(1.5,"1",2)) {
            send(owner,"/feedback",null,Map.of("paperKey","b","value",value),400);
        }
        http.perform(get(root+"/recommendations").header("Authorization",other)).andExpect(status().is4xxClientError());
    }

    private JsonNode recommendations(String id) throws Exception {
        var response = http.perform(get("/api/research/projects/"+id+"/recommendations").header("Authorization",owner))
                .andExpect(status().isOk()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray());
    }
}
