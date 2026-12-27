package com.cupk.research.analysis;

import com.cupk.research.core.ResearchModel;
import com.cupk.research.core.ResearchStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ResearchChartIntegrationTest {
    @TempDir Path directory;

    @Test void clientCannotAwardVerifiedStatusToAChartOrItsCaption() {
        Map<String,Object> spec=Map.of("kind","line","x","bsize","y",List.of("NLL_bits_per_dim"));
        assertDoesNotThrow(() -> ResearchAnalysis.validateChartRequest(Map.of("csvFileRef","dataset","spec",spec)));
        for (String key:List.of("verificationStatus","verificationNote","sourceStatus","evidence","adoptable","caption")) {
            var forged=new java.util.LinkedHashMap<>(spec);
            forged.put(key,"VERIFIED");
            assertThrows(IllegalArgumentException.class, () -> ResearchAnalysis.validateChartRequest(
                    Map.of("csvFileRef","dataset","spec",spec,key,"VERIFIED")));
            assertThrows(IllegalArgumentException.class, () -> ResearchAnalysis.validateChartRequest(
                    Map.of("csvFileRef","dataset","spec",forged)));
            // Replayed tasks also have to pass the check before accessing any file or worker.
            var analysis=new ResearchAnalysis(mock(ResearchStore.class),mock(ResearchModel.class),
                    "unused",directory.resolve("missing.py").toString());
            assertThrows(IllegalArgumentException.class, () -> analysis.chart("project","dataset",forged));
        }
        assertThrows(IllegalArgumentException.class, () -> ResearchAnalysis.validateChartRequest(
                Map.of("csvFileRef","dataset","spec",Map.of("y",List.of(Map.of("adoptable",true))))));
    }

    @Test void bothCsvSeriesRemainUnverifiedInStoredEditedAndDownloadedResults() throws Exception {
        var database=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        var json=new ObjectMapper();
        var store=new ResearchStore(new JdbcTemplate(database),json,directory.resolve("review").toString());
        store.initialize();
        String project=store.createProject(1,"D02").get("id").toString();
        Path worker=Path.of("../research-worker/chart_worker.py").toAbsolutePath().normalize();
        var analysis=new ResearchAnalysis(store,mock(ResearchModel.class),"python",worker.toString());
        var hashes=new java.util.HashSet<>();
        for (String last:List.of("2.99","2.90")) {
            String csv="bsize,NLL_bits_per_dim\n8,4.06\n16,3.47\n64,3.13\n256,"+last+"\n";
            var ref=store.saveFile(project,new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)),1024);
            var chart=analysis.chart(project,ref,Map.of("kind","line","x","bsize","y",List.of("NLL_bits_per_dim"),
                    "xUnit","tokens","yUnit","bits/dim","title","Table 4"));
            String id=chart.get("id").toString();
            Map<?,?> data=(Map<?,?>)chart.get("data");
            String note=chart.get("verificationNote").toString();
            assertTrue(note.contains("CSV") && note.contains("原表") && note.contains("配置") && note.contains("人工核实"));
            assertEquals(ref,data.get("inputFileRef"));
            assertTrue(hashes.add(data.get("sourceSha256")));
            var summaryFile=((List<?>)chart.get("files")).stream().map(f -> (Map<?,?>)f)
                    .filter(f -> "summary.json".equals(f.get("name"))).findFirst().orElseThrow();
            var summary=json.readValue(store.file(project,summaryFile.get("fileRef").toString()).toFile(),Map.class);
            assertEquals(data.get("sourceSha256"),summary.get("sourceSha256"));
            assertFalse(summary.containsKey("inputFileRef"));
            var stored=store.get(project,"artifact",id);
            var edited=store.editArtifact(project,id,((Number)stored.get("revision")).intValue(),"已核验，末点为 "+last);
            for (Map<?,?> result:List.of(chart,data,summary,stored,edited)) {
                assertEquals("REVIEW_REQUIRED",result.get("verificationStatus"));
                assertEquals(note,result.get("verificationNote"));
                assertEquals(false,result.get("adoptable"));
            }
            assertEquals(List.of(),edited.get("evidence"));
            assertEquals("REQUIRES_HUMAN_FACT_REVIEW",edited.get("sourceStatus"));
        }
    }

    @Test void runsRealPythonAndPersistsDownloadablePrivateArtifacts() throws Exception {
        var database = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var store = new ResearchStore(new JdbcTemplate(database), new ObjectMapper(), directory.resolve("private").toString());
        store.initialize();
        String project = store.createProject(1, "Chart validation").get("id").toString();
        String fileRef = store.saveFile(project, new ByteArrayInputStream("epoch,loss\n1,0.8\n2,0.4\n3,0.2\n".getBytes(StandardCharsets.UTF_8)), 1024);
        Path worker = Path.of("../research-worker/chart_worker.py").toAbsolutePath().normalize();
        assertTrue(Files.exists(worker), "Run Maven from ai-learning-backend");
        var analysis = new ResearchAnalysis(store, mock(ResearchModel.class), "python", worker.toString());
        var result = analysis.chart(project, fileRef, Map.of("kind", "line", "x", "epoch", "y", List.of("loss"), "title", "Loss"));
        assertEquals("chart", result.get("type"));
        Path figure = store.file(project, result.get("imageFileRef").toString());
        assertTrue(Files.size(figure) > 1000);
        assertArrayEquals(new byte[]{(byte)137,80,78,71}, Files.readAllBytes(figure).length > 4 ? java.util.Arrays.copyOf(Files.readAllBytes(figure),4) : new byte[0]);
        var data = (Map<?,?>) result.get("data");
        assertEquals(3, data.get("rows"));
        assertTrue(data.containsKey("sourceSha256"));
        var files=(List<?>)result.get("files");
        assertEquals(9,files.size());
        for(String name:List.of("figure.tex","compile.txt")){
            var row=files.stream().map(o->(Map<?,?>)o).filter(m->name.equals(m.get("name"))).findFirst().orElseThrow();
            String content=Files.readString(store.file(project,row.get("fileRef").toString()));
            assertFalse(content.isBlank());
            if(name.endsWith(".tex"))assertTrue(content.contains("pgfplots"));
        }
        assertTrue(Files.size(store.file(project, result.get("scriptFileRef").toString())) > 1000);
        assertThrows(Exception.class, () -> store.file("wrong-project", result.get("imageFileRef").toString()));
    }
}
