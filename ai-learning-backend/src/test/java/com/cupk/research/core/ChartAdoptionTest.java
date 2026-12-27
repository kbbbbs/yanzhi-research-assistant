package com.cupk.research.core;

import com.cupk.research.analysis.ResearchAnalysis;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChartAdoptionTest {
    @TempDir Path temp;
    private static Map<String,Object> source() {
        return new LinkedHashMap<>(Map.ofEntries(Map.entry("versionId","v"),Map.entry("parseRevision",1),
                Map.entry("page",6),Map.entry("tableNumber","4"),Map.entry("model","Image Transformer"),
                Map.entry("filters","8 layers, 1D local attention, categorical"),Map.entry("split","test"),
                Map.entry("dataset","CIFAR-10"),Map.entry("xColumn","bsize"),Map.entry("yColumn","NLL_bits_per_dim"),
                Map.entry("unit","bits/dim"),Map.entry("confirmed",true)));
    }
    private static final Map<String,Object> SPEC=Map.of("kind","line","x","bsize","y",List.of("NLL_bits_per_dim"),"yUnit","bits/dim");

    @Test void onlySourceFieldsAndConfirmedSelectionCanBeSent() {
        var source=source();
        var request=Map.<String,Object>of("csvFileRef","f","spec",SPEC,"source",source);
        assertDoesNotThrow(()->ResearchAnalysis.validateChartRequest(request));
        for (String k:List.of("caption","rows","adoptable","plotPoints","verified","verificationStatus")) {
            source.put(k,true);
            assertThrows(RuntimeException.class,()->ResearchAnalysis.validateChartRequest(request));
            source.remove(k);
        }
        for (String k:List.of("parseRevision","tableNumber","dataset","versionId","confirmed","filters","split","model","page","unit")) {
            var value=source.remove(k);
            assertThrows(RuntimeException.class,()->ResearchAnalysis.validateChartRequest(request));
            source.put(k,value);
        }
        source.put("confirmed",false);
        assertThrows(RuntimeException.class,()->ResearchAnalysis.validateChartRequest(request));
        source.put("confirmed",true);
        source.put("unit","milliseconds");
        assertThrows(RuntimeException.class,()->ResearchAnalysis.validateChartRequest(request));
    }

    @Test void singleMethodDiagramRejectsTruncationBeforeAnyProviderCall() {
        var model=mock(ResearchModel.class);
        var analysis=new ResearchAnalysis(mock(ResearchStore.class),model,"unused","unused");
        for(String invalid:List.of("  ","a".repeat(6001),"🌐".repeat(6001)))
            assertThrows(IllegalArgumentException.class,()->analysis.architecture("p",invalid));
        verifyNoInteractions(model);
    }

    @Test void methodDiagramDoesNotNeedACsvAndAllowsExactlySixThousandCodePoints() {
        var db=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        var store=new ResearchStore(new JdbcTemplate(db),new ObjectMapper(),temp.toString());store.initialize();
        String project=store.createProject(1,"Method").get("id").toString();
        String text="🌐".repeat(6000);
        var model=mock(ResearchModel.class);
        when(model.generate(anyString(),eq(text))).thenReturn("flowchart LR\nA[Data] --> B[Result]");
        var analysis=new ResearchAnalysis(store,model,"unused","unused");
        var artifact=analysis.architecture(project,text);
        assertEquals("architecture",artifact.get("type"));
        assertEquals(text,((Map<?,?>)artifact.get("data")).get("idea"));
        assertTrue(artifact.get("content").toString().contains("A[Data] --> B[Result]"));
    }

    @Test void originIsRebuiltAndOnlyTheConfirmedVersionIsWritten() throws Exception {
        var db=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","");
        var mapper=new ObjectMapper();
        var store=new ResearchStore(new JdbcTemplate(db),mapper,temp.toString());store.initialize();
        String project=store.createProject(1,"Figures").get("id").toString();
        var frozen=new FrozenSources(store,mapper);
        var drafts=new VerificationDrafts(store,new VerificationScopes(store,null,frozen),frozen);
        var paper=store.put(project,"paper",null,new LinkedHashMap<>(Map.of(
                "title","Image Transformer","parseRevision",1,"pageCount",6,
                "sha256","a".repeat(64),"status","READY","indexVersion","one","blocks",ChartTableProofTest.blocks())));
        var input=source();input.put("versionId",paper.get("id"));
        var analysis=new ResearchAnalysis(store,mock(ResearchModel.class),"python",
                Path.of("../research-worker/chart_worker.py").toAbsolutePath().toString());
        var draft=store.put(project,"verified_draft",null,Map.of("title","A","runId","q","scopeId","subset",
                "questionVersions",List.of(paper.get("id")),"lastInsertion",List.of(),
                "lines",List.of(Map.of("lineId","l1","lineRev",1,"text","Opening","status","UNVERIFIED","evidenceIds",List.of()),
                                Map.of("lineId","l2","lineRev",1,"text","End","status","UNVERIFIED","evidenceIds",List.of()))));
        String id=draft.get("id").toString();
        store.put(project,"draft_history",VerificationEngine.key("draft",id,"1"),Map.of("snapshot",draft));
        String csv="bsize,NLL_bits_per_dim\n8,4.06\n16,3.47\n64,3.13\n256,";
        var charts=new ArrayList<Map<String,Object>>();
        for(String end:List.of("2.99","2.90","")){
            var ref=store.saveFile(project,new java.io.ByteArrayInputStream((csv+end+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)),1024);
            charts.add(analysis.chart(project,ref,SPEC,input));
        }
        var chart=charts.getFirst();
        assertEquals("VERIFIED",chart.get("verificationStatus"));
        var request=new LinkedHashMap<String,Object>(Map.of("draftRev",1,"afterLineId","l1","confirmed",true,
                "chartId",chart.get("id"),"chartRev",1,"caption",chart.get("content")));
        for(var bad:charts.subList(1,3)){
            assertEquals("REVIEW_REQUIRED",bad.get("verificationStatus"));
            var copy=new LinkedHashMap<>(request);
            copy.put("chartId",bad.get("id"));copy.put("caption",bad.get("content"));
            assertThrows(VerificationProblem.class,()->drafts.insertChart(1,project,id,"wrong",copy));
        }
        for(var k:List.of("caption","confirmed","chartRev","afterLineId")){
            var copy=new LinkedHashMap<>(request);copy.put(k,switch(k){case "chartRev"->2;case "confirmed"->false;default->"bogus";});
            assertThrows(VerificationProblem.class,()->drafts.insertChart(1,project,id,"bad-"+k,copy));
        }
        var done=drafts.insertChart(1,project,id,"confirmed",request);
        assertEquals(2,done.get("draftRev"));
        assertEquals(done,drafts.insertChart(1,project,id,"confirmed",request));
        var current=drafts.read(1,project,id,null,true);
        var lines=VerificationProblem.rows(current,"lines");
        assertEquals(3,lines.size());assertEquals("CAPTION",lines.get(1).get("kind"));
        assertEquals("VERIFIED",lines.get(1).get("status"));
        assertEquals(chart.get("id"),ResearchOperations.map(lines.get(1),"figure").get("chartId"));
        assertEquals(4,((List<?>)lines.get(1).get("evidenceIds")).size());
        assertEquals(1,((List<?>)current.get("references")).size());
        var ticket=drafts.preflight(1,project,id,"ticket",Map.of("draftRev",2,"mode","WORK"));
        String md=drafts.download(1,project,id,ticket.get("ticket").toString()).text();
        assertTrue(md.contains("data:image/png;base64,") && md.contains("2.99") && !md.contains("2.90"));
        var verified=drafts.preflight(1,project,id,"ticketV",Map.of("draftRev",2,"mode","VERIFIED"));
        assertFalse((boolean)verified.get("downloadable"),"A caption alone cannot supply body text");
        assertThrows(RuntimeException.class,()->store.editArtifact(project,chart.get("id").toString(),1,"changed"));
        // A second version cannot be added to a draft outside the source's scope.
        var foreign=store.put(project,"verified_draft",null,Map.of("title","B","runId","other",
                "scopeId","elsewhere","questionVersions",List.of("other-paper"),"lastInsertion",List.of(),
                "lines",List.of(Map.of("lineId","l1","lineRev",1,"text","Intro","status","UNVERIFIED","evidenceIds",List.of()))));
        assertThrows(VerificationProblem.class,()->drafts.insertChart(1,project,foreign.get("id").toString(),"elsewhere",request));
        var copy=drafts.copy(1,project,id,"copy",Map.of("draftRev",2));
        var edited=new ArrayList<Map<String,Object>>();
        for(var item:VerificationProblem.rows(copy,"lines")){
            var next=new LinkedHashMap<>(item);
            next.keySet().retainAll(Set.of("lineId","lineRev","kind","text"));
            if("CAPTION".equals(next.get("kind")))next.put("text",next.get("text").toString().replace("2.99","2.90"));
            edited.add(next);
        }
        var changed=drafts.save(1,project,copy.get("draftId").toString(),Map.of("draftRev",1,"lines",edited));
        assertEquals("INVALIDATED",VerificationProblem.rows(changed,"lines").get(1).get("status"));
        assertEquals(List.of(),changed.get("referenceIds"));
        assertEquals("VERIFIED",VerificationProblem.rows(drafts.read(1,project,id,null,true),"lines").get(1).get("status"));
        var frozenVersion=frozen.inspect(project,paper.get("id").toString());
        var plan=store.put(project,"verification_plan",null,Map.of("scopeId","scope2","versions",List.of(frozenVersion.pin()),
                "fingerprints",Map.of(paper.get("id").toString(),frozenVersion.fingerprint())));
        var inScope=ChartBinding.line(store,frozen,project,Map.of("planId",plan.get("id"),"scopeId","scope2"),chart.get("id").toString(),1);
        assertEquals("VERIFIED",inScope.get("status"));
        assertThrows(VerificationProblem.class,()->ChartBinding.line(store,frozen,project,Map.of("planId",plan.get("id"),"scopeId","scope3"),chart.get("id").toString(),1));
        paper.put("parseRevision",2);
        store.put(project,"paper",paper.get("id").toString(),paper);
        assertEquals("INVALIDATED",VerificationProblem.rows(drafts.read(1,project,id,null,true),"lines").get(1).get("status"));
        assertThrows(VerificationProblem.class,()->drafts.download(1,project,id,ticket.get("ticket").toString()));
        assertEquals("VERIFIED",VerificationProblem.rows(drafts.read(1,project,id,2,true),"lines").get(1).get("status"));
        assertThrows(VerificationProblem.class,()->analysis.chart(project,"stale",SPEC,input));
    }
}
