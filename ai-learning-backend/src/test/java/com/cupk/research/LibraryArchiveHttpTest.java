package com.cupk.research;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LibraryArchiveHttpTest extends VerificationHttpFixture {
    @Test void previewCountsDocumentsOnceAndArchiveKeepsAuthorisedEvidence() throws Exception {
        String id=original.get("id").toString(), route=root+"/papers/"+id;
        var second=paper(project,1);
        original.put("arxivId","1706.03762v7");
        store.put(project,"paper",id,original);
        store.put(project,"artifact",null,Map.of("paperId",id,"evidence",List.of(Map.of("paperId",id))));
        store.put(project,"artifact",null,Map.of("paperId",second.get("id"),"title",id));
        var snapshot=Map.of("id","draft-a","lines",List.of(Map.of("sources",List.of(Map.of("anchor",Map.of("versionId",id))))));
        store.put(project,"draft_history",null,Map.of("snapshot",snapshot));
        store.put(project,"draft_history",null,Map.of("snapshot",snapshot));
        store.put(project,"task",null,Map.of("status","SUCCEEDED","input",Map.of("versions",List.of(pin(original)))));
        store.put(project,"subscription",null,Map.of("candidates",List.of(
                Map.of("arxivId","1706.03762v7"),Map.of("arxivId","1706.03762v8"))));
        http.perform(get(route+"/archive-impact").header("Authorization",other)).andExpect(status().is4xxClientError());
        var preview=http.perform(get(route+"/archive-impact").header("Authorization",owner))
                .andExpect(status().isOk()).andReturn().getResponse();
        var info=json.readTree(preview.getContentAsByteArray());
        assertEquals(id,info.at("/versions/0/id").asText());
        assertEquals(3,info.path("historyCount").asInt());
        assertEquals(1,info.path("drafts").asInt());
        assertFalse(info.path("canRestore").asBoolean(true));
        http.perform(delete(route).param("revision","0").header("Authorization",owner)).andExpect(status().isConflict());
        assertFalse(Boolean.TRUE.equals(store.get(project,"paper",id).get("archived")));
        http.perform(delete(route).header("Authorization",owner)).andExpect(status().isOk());
        http.perform(get(route).header("Authorization",other)).andExpect(status().is4xxClientError());
        http.perform(get(route).header("Authorization",owner)).andExpect(status().isOk());
        assertEquals(2,store.list(project,"artifact").size());
        var data=http.perform(get(root+"/subscriptions").header("Authorization",owner))
                .andExpect(status().isOk()).andReturn().getResponse();
        var candidates=json.readTree(data.getContentAsByteArray()).at("/0/candidates");
        assertEquals(1,candidates.size());
        assertEquals("1706.03762v8",candidates.get(0).get("arxivId").asText());
        send(owner,"/papers/"+id+"/parse",null,Map.of(),422);
        send(owner,"/import-references",null,Map.of("confirmed",true,"paperId",id),422);
        send(owner,"/import",null,Map.of("title","X","paperIds",List.of(id),"grants",Map.of("externalSearch",true)),422);
        assertEquals(1,store.list(project,"task").size());
    }
}
