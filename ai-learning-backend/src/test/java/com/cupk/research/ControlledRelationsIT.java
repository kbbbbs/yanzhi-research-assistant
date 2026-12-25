package com.cupk.research;

import com.cupk.research.analysis.CitationGraph;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class ControlledRelationsIT extends VerificationHttpFixture {
    private static final String IMAGE = "未来将检验局部注意力能否用于图像建模";
    private static final String AUDIO = "后续将检验局部注意力能否用于音频建模";

    private Map<String,Object> existence(Map<String,Object> paper, String quote, String subject) throws Exception {
        return register(paper, quote, "EXISTS", "ANY",
                Map.of("object", subject, "method", "局部注意力", "workType", "实验"));
    }

    private void record(String file, Map<String,Object> receipt) throws Exception {
        var target = System.getProperty("research.acceptance.receipt");
        if (target != null) {
            Files.write(Path.of(target).resolveSibling(file), json.writeValueAsBytes(receipt));
        }
    }

    @Test void officialG02CitesWithoutAnExperimentAndD1ExperimentsWithoutCitingOrResponding() throws Exception {
        var g01 = fixture("G20/G01");
        var g02 = fixture("G20/G02");
        var d1 = fixture("D06/D1");
        var papers = List.of(g01, g02, d1);
        var claim = existence(g01, IMAGE, "图像建模");
        var responds = register(g01, IMAGE, "RELATION", "NAMED",
                Map.of("object", "局部注意力", "relationType", "RESPONDS",
                       "versionIds", List.of(d1.get("id"), g01.get("id"))));
        var cites = register(g01, IMAGE, "RELATION", "NAMED",
                Map.of("object", "局部注意力", "relationType", "CITES",
                       "versionIds", List.of(g02.get("id"), g01.get("id"))));
        var run = runUntilDone(enginePreview(List.of(claim, responds, cites), papers));
        var verdict = finals(run, "SUPPORTED", "INSUFFICIENT", "SUPPORTED").getFirst();
        assertEquals(3, verdict.path("checkedCount").asInt());
        var support = new HashSet<String>();
        for (var id : verdict.path("evidenceIds")) {
            var res = http.perform(get(root + "/evidence/" + id.asText())
                    .header("Authorization", owner)).andReturn().getResponse();
            assertEquals(200, res.getStatus());
            var evidence = json.readTree(res.getContentAsByteArray());
            if ("FOR".equals(evidence.path("direction").asText())) {
                support.add(evidence.at("/anchor/versionId").asText());
                assertTrue(evidence.at("/anchor/end").asInt() > evidence.at("/anchor/start").asInt());
            }
        }
        assertEquals(Set.of(d1.get("id").toString()), support);
        var edges = json.valueToTree(CitationGraph.build(papers)).path("edges");
        assertEquals(1, edges.size());
        assertEquals(g02.get("id"), edges.get(0).path("source").asText());
        assertEquals(g01.get("id"), edges.get(0).path("target").asText());
        assertEquals("CITES", edges.get(0).path("relation").asText());
        record("d03.json", Map.of("run", run.path("runId"), "scope", run.path("scopeId"),
                "files", List.of(g01.get("id"), g02.get("id"), d1.get("id")),
                "experimentSources", support, "citationSource", g02.get("id"), "citationTarget", g01.get("id"),
                "directResponse", "INSUFFICIENT", "checked", 3));
    }

    @Test void manuallyPairedOfficialShortVersionsKeepSeparateImageAndAudioOriginsAcrossScopes() throws Exception {
        var early = fixture("D04/Early");
        var late = fixture("D04/Late");
        var prior = fixture("D04/Audio21");
        var sameYear = fixture("D04/Audio22");
        send(owner, "/papers/" + late.get("id") + "/duplicate", null,
                Map.of("decision", "KEEP_BOTH", "candidateId", early.get("id"),
                       "preferredVersionId", late.get("id"), "expectedRevision", late.get("revision"),
                       "expectedCandidateRevision", early.get("revision")), 200);
        early = store.get(project, "paper", early.get("id").toString());
        late = store.get(project, "paper", late.get("id").toString());
        assertEquals(early.get("workId"), late.get("workId"));
        assertNotNull(early.get("workId"));
        assertEquals(true, late.get("preferred"));
        var claims = List.of(existence(late, IMAGE, "图像建模"), existence(late, AUDIO, "音频建模"));
        var runs = new ArrayList<String>();
        var scopes = new HashSet<String>();
        for (var candidate : List.of(prior, sameYear)) {
            boolean older = candidate == prior;
            var run = runUntilDone(enginePreview(claims, List.of(early, late, candidate)));
            var decisions = finals(run, "INSUFFICIENT", older ? "INSUFFICIENT" : "PENDING");
            assertFalse(decisions.get(1).path("adoptable").asBoolean(true));
            assertEquals(0, decisions.get(1).path("laterWorkCount").asInt(-1));
            assertEquals("2020-01-01", run.at("/originDates/0/start").asText());
            assertEquals("2022-01-01", run.at("/originDates/1/start").asText());
            assertEquals("YEAR", run.at("/originDates/1/precision").asText());
            assertEquals(late.get("id"), run.at("/originDates/1/locations/0/versionId").asText());
            boolean checkedRelation = false;
            for (JsonNode trace : run.path("traces")) {
                if (candidate.get("id").equals(trace.path("versionId").asText())
                        && claims.get(1).get("claimId").equals(trace.path("claimId").asText())) {
                    assertEquals(older ? "PRIOR" : "UNCERTAIN", trace.path("dateRelation").asText());
                    checkedRelation = true;
                }
            }
            assertTrue(checkedRelation);
            runs.add(run.path("runId").asText());
            assertTrue(scopes.add(run.path("scopeId").asText()));
        }
        record("d04.json", Map.of("runs", runs, "scopes", scopes, "early", early.get("id"),
                "late", late.get("id"), "imageYear", 2020, "audioYear", 2022,
                "audio21", "PRIOR", "audio22", "UNCERTAIN"));
    }
}
