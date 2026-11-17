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
