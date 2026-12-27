package com.cupk.research;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import java.util.Map;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = ResearchApplication.class, properties = {
        "spring.config.name=application-research", "spring.datasource.url=jdbc:h2:mem:researchhttp;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.sql.init.mode=never", "spring.ai.openai.api-key=NOT_CONFIGURED", "research.jwt-secret=research-http-test-secret-at-least-32-characters",
        "research.bootstrap-password=local-test-password", "research.storage=target/research-test/files", "research.grobid-url="})
@AutoConfigureMockMvc
class ResearchHttpTest {
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired org.springframework.context.ApplicationContext context;
    @Autowired com.cupk.research.core.ResearchStore store;

    @Test void independentApplicationDoesNotCreateTeachingOrDefaultProviderServices() {
        assertTrue(context.getBeansOfType(com.cupk.aiacademy.rag.NativeRagService.class).isEmpty());
        assertTrue(context.getBeansOfType(org.neo4j.driver.Driver.class).isEmpty());
        assertTrue(context.getBeansOfType(org.springframework.ai.openai.OpenAiChatModel.class).isEmpty());
    }

    String login(String username) throws Exception {
        var response = http.perform(post("/api/research/auth/login").contentType("application/json")
                        .content(json.writeValueAsString(Map.of("username", username, "password", "local-test-password"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).path("token").asText();
    }

    @Test void pageReviewReturnsOriginalOcrOnlyToTheProjectOwner() throws Exception {
        String teacher = login("teacher"), admin = login("admin");
        var created = http.perform(post("/api/research/projects").header("Authorization", "Bearer " + teacher)
                        .contentType("application/json").content("{\"title\":\"OCR review\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String project = json.readTree(created).path("id").asText();
        var paper = store.put(project, "paper", null, Map.of("pageCount", 1, "title", "Source"));
        String paperId = paper.get("id").toString();
        String pageId = java.util.UUID.nameUUIDFromBytes((paperId + ":1").getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        store.put(project, "page", pageId, Map.of("paperId", paperId, "page", 1,
                "text", "[1] Actual reference", "ocrRaw", "## References\n[1] Actual reference", "method", "DEEPSEEK_OCR"));
        String route = "/api/research/projects/" + project + "/papers/" + paperId + "/pages/1";
        http.perform(get(route)).andExpect(status().isUnauthorized());
        http.perform(get(route).header("Authorization", "Bearer " + admin)).andExpect(status().isNotFound());
        http.perform(get(route).header("Authorization", "Bearer " + teacher)).andExpect(status().isOk())
                .andExpect(jsonPath("$.ocrRaw").value("## References\n[1] Actual reference"));
        http.perform(get(route.replace("/pages/1", "/pages/0")).header("Authorization", "Bearer " + teacher))
                .andExpect(status().isBadRequest());
        http.perform(post(route + "/ocr-region").contentType("application/json").content("{\"bbox\":[0,0,999,999]}"))
                .andExpect(status().isUnauthorized());
        http.perform(post(route + "/ocr-region").header("Authorization", "Bearer " + admin)
                        .contentType("application/json").content("{\"bbox\":[0,0,999,999]}"))
                .andExpect(status().isNotFound());
        http.perform(post(route + "/ocr-region").header("Authorization", "Bearer " + teacher)
                        .contentType("application/json").content("{\"bbox\":[900,800,100,900]}"))
                .andExpect(status().isBadRequest());
    }

    @Test void independentLoginAndEveryProjectResourceAreOwnerScoped() throws Exception {
        http.perform(get("/api/research/projects")).andExpect(status().isUnauthorized());
        String teacher = login("teacher"), admin = login("admin");
        var response = http.perform(post("/api/research/projects").header("Authorization", "Bearer " + teacher)
                        .contentType("application/json").content("{\"title\":\"A real research project\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String project = json.readTree(response).path("id").asText();
        assertFalse(project.isBlank());
        for (String resource : new String[]{"", "/papers", "/artifacts", "/tasks", "/subscriptions", "/recommendations"}) {
            http.perform(get("/api/research/projects/" + project + resource).header("Authorization", "Bearer " + admin)).andExpect(status().isNotFound());
        }
        http.perform(get("/api/research/projects/" + project + "/papers").header("Authorization", "Bearer " + teacher)).andExpect(status().isOk()).andExpect(content().json("[]"));
    }
}
