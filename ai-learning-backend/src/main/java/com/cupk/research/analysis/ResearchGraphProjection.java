package com.cupk.research.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.neo4j.driver.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Optional Neo4j projection of the durable, project-private artifact snapshot. */
@Component
public class ResearchGraphProjection {
    private final Driver driver;
    private final String database;
    private final ObjectMapper json;

    public ResearchGraphProjection(@Value("${RESEARCH_NEO4J_URI:}") String uri,
                                   @Value("${RESEARCH_NEO4J_USER:neo4j}") String username,
                                   @Value("${RESEARCH_NEO4J_PASSWORD:}") String password,
                                   @Value("${RESEARCH_NEO4J_DATABASE:neo4j}") String database,
                                   ObjectMapper json) {
        this.database = database;
        this.json = json;
        driver = uri.isBlank() ? null : GraphDatabase.driver(uri, AuthTokens.basic(username, password), Config.builder()
                .withConnectionTimeout(5, TimeUnit.SECONDS)
                .withConnectionAcquisitionTimeout(5, TimeUnit.SECONDS)
                .withMaxTransactionRetryTime(5, TimeUnit.SECONDS).build());
    }

    public boolean configured() { return driver != null; }

    public void project(String projectId, String graphId, Map<String,Object> data) {
        if (driver == null) throw new IllegalStateException("Neo4j未配置");
        try (var session = driver.session(SessionConfig.forDatabase(database))) {
            session.executeWrite(tx -> {
                tx.run("CREATE CONSTRAINT research_paper_scope IF NOT EXISTS FOR (p:ResearchPaper) REQUIRE (p.projectId,p.graphId,p.paperId) IS UNIQUE").consume();
                return null;
            });
            session.executeWrite(tx -> {
                for (Map<String,Object> node : CitationGraph.maps(data.get("nodes"))) {
                    tx.run("MERGE (p:ResearchPaper {projectId:$project,graphId:$graph,paperId:$id}) "
                            + "SET p.title=$title,p.year=$year,p.pageRank=$rank,p.betweenness=$betweenness",
                            Map.of("project",projectId,"graph",graphId,"id",node.get("id"),"title",node.get("label"),
                                    "year",node.get("year"),"rank",node.get("rank"),"betweenness",node.get("betweenness"))).consume();
                }
                for (Map<String,Object> edge : CitationGraph.maps(data.get("edges"))) {
                    tx.run("MATCH (a:ResearchPaper {projectId:$project,graphId:$graph,paperId:$source}),"
                            + "(b:ResearchPaper {projectId:$project,graphId:$graph,paperId:$target}) "
                            + "MERGE (a)-[r:CITES]->(b) SET r.evidenceJson=$evidence,r.identityMatch=$match",
                            Map.of("project",projectId,"graph",graphId,"source",edge.get("source"),"target",edge.get("target"),
                                    "evidence",encode(edge.get("evidence")),"match",edge.get("match"))).consume();
                }
                return null;
            }, TransactionConfig.builder().withTimeout(Duration.ofSeconds(20)).build());
        }
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception failure) { throw new IllegalArgumentException("引用证据无法保存"); }
    }

    @PreDestroy public void close() {
        if (driver != null) driver.close();
    }
}
