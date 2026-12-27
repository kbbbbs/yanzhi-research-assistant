package com.cupk.research.analysis;

import com.cupk.research.documents.ScholarlyStructureParser;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.cupk.research.analysis.CitationGraph.maps;
import static org.junit.jupiter.api.Assertions.*;

class WorkCitationGraphTest {
    private Map<String,Object> paper(String id,String text) {
        var result=new ScholarlyStructureParser().fromPages(id,2,List.of(Map.of("page",1,"text",text)));
        result.put("id",id);
        result.put("parseRevision",2);
        return result;
    }
    private String fixture(String key) throws Exception {
        try (var in=Objects.requireNonNull(getClass().getResourceAsStream("/verification/"+key+".txt"))) {
            return new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
    }
    private Map<String,Object> node(Map<String,Object> data,String id) {
        return maps(data.get("nodes")).stream().filter(n->id.equals(n.get("id"))).findFirst().orElseThrow();
    }
    @Test void graphCountsWorksRetainsVersionsAndDoesNotConnectAnIndependentExperiment() throws Exception {
        var primary=paper("p",fixture("G20/G01"));
        var citing=paper("c",fixture("G20/G02"));
        var revision=paper("c2",fixture("G20/G02")+"\n");
        revision.put("workId","c");
        var experiment=paper("i",fixture("D06/D1"));
        var result=CitationGraph.build(List.of(primary,citing,revision,experiment));
        assertEquals(4,result.get("fileCount"));
        assertEquals(3,result.get("workCount"));
        assertEquals(1,result.get("edgeCount"));
        assertEquals("FOUNDATION",node(result,"p").get("role"));
        assertEquals("2019",String.valueOf(node(result,"p").get("year")));
        assertEquals("ISOLATED",node(result,"i").get("role"));
        assertEquals(2,maps(node(result,"c").get("versions")).size());
        var edge=maps(result.get("edges")).getFirst();
        assertEquals("c",edge.get("source"));
        assertEquals("p",edge.get("target"));
        var citations=maps(edge.get("citations"));
        assertEquals(2,citations.size());
        for(var hit:citations) {
            assertTrue(hit.get("quote").toString().startsWith("[1]"));
            assertEquals(List.of("p"),hit.get("targetVersionIds"));
            var context=maps(hit.get("contexts")).getFirst();
            assertEquals(hit.get("versionId"),context.get("versionId"));
            assertEquals(2,context.get("parseRev"));
            assertEquals("BACKGROUND",context.get("category"));
            assertTrue(context.get("quote").toString().contains("[1]"));
            assertEquals(1,context.get("page"));
            assertNotEquals(hit.get("blockId"),context.get("blockId"));
        }
        assertTrue(maps(result.get("related")).stream().anyMatch(e->
                Set.of(e.get("source"),e.get("target")).equals(Set.of("p","i"))));
    }
    @Test void ranksEachComponentAndKeepsIsolatesSeparate() throws Exception {
        var papers=new ArrayList<Map<String,Object>>();
        papers.add(paper("1",fixture("G20/G01")));
        papers.add(paper("2",fixture("G20/G02")));
        for(int n=3;n<=19;n++) {
            var reference=n<12?"G01. 2019.":"G02. 2020.";
            papers.add(paper(""+n,"题名　合成测试后续研究 "+n+"\n本文沿用规则 [1]。\n参考文献\n[1] 课题组. 合成图谱研究 "+reference));
        }
        papers.add(paper("20","题名　单列的其他研究\n仅作说明。"));
        var data=CitationGraph.build(papers);
        assertEquals(18,maps(data.get("edges")).size());
        assertEquals(10,node(data,"1").get("inDegree"));
        assertEquals(8,node(data,"2").get("inDegree"));
        assertEquals("FOUNDATION",node(data,"1").get("role"));
        assertEquals("BRIDGE",node(data,"2").get("role"));
        for(int n=3;n<=19;n++)assertEquals("DERIVED",node(data,""+n).get("role"));
        assertEquals("ISOLATED",node(data,"20").get("role"));
        assertEquals(2,maps(data.get("components")).size());
        var connected=node(data,"1").get("component");
        assertEquals(1,maps(data.get("nodes")).stream().filter(n->connected.equals(n.get("component")))
                .mapToDouble(n->(double)n.get("rank")).sum(),1e-8);
        assertEquals(1,node(data,"1").get("position"));
        assertEquals(true,node(data,"1").get("converged"));
    }
    @Test void preservesUnresolvedWithoutTurningSubstringsIntoCitations() {
        var one=paper("one","题名　Examining directed graphs in modern research");
        var two=paper("two","题名　Examining directed graphs in modern research");
        var follow=paper("source","题名　Another paper\n参考文献\n[1] Smith. Examining directed graphs in modern research. 2021.\n[2] Doe. Examining directed graphs in modern research revisited. 2022.");
        var data=CitationGraph.build(List.of(one,two,follow));
        var unresolved=maps(data.get("unresolvedReferences"));
        assertEquals(2,unresolved.size());
        assertEquals("AMBIGUOUS_IDENTITY",unresolved.getFirst().get("reason"));
        assertEquals("NOT_IN_SELECTED_CORPUS",unresolved.getLast().get("reason"));
        assertEquals("source",unresolved.getFirst().get("versionId"));
        assertEquals("2",unresolved.getLast().get("label"));
        assertEquals(1,maps(CitationGraph.build(List.of(one,follow)).get("edges")).size());
    }
    @Test void resolvesSpecificArxivVersionAndKeepsAllCitingMentions() {
        var older=paper("a1","题名　A study of attention layers");
        var newer=paper("a2","题名　A study of attention layers");
        older.put("arxivId","1706.03762v1");newer.put("arxivId","1706.03762v2");
        var source=paper("c","题名　A follow-up study\n我们采用文献 [1] 的方法。我们与 [2] 比较。\n参考文献\n[1] arXiv:1706.03762v1.\n[2] arXiv:1706.03762v2.");
        var result=CitationGraph.build(List.of(newer,source,older));
        assertEquals(2,result.get("workCount"));
        assertEquals(1,result.get("edgeCount"));
        var edge=maps(result.get("edges")).getFirst();
        var hits=maps(edge.get("citations"));
        assertEquals(2,hits.size());
        assertEquals(List.of("a1"),hits.getFirst().get("targetVersionIds"));
        assertEquals(List.of("a2"),hits.getLast().get("targetVersionIds"));
        assertEquals("METHOD_DEPENDENCY",hits.getFirst().get("category"));
        assertEquals("EXPERIMENTAL_COMPARISON",hits.getLast().get("category"));
        assertFalse(maps(hits.getFirst().get("contexts")).getFirst().get("quote").toString().contains("[2]"));
    }
    @Test void tiesUseStableWorkIdAndNeverCreateSelfCitations() {
        var a=Map.<String,Object>of("id","a","title","First paper","doi","10.1000/a","references",List.of(Map.of("doi","10.1000/b"),Map.of("doi","10.1000/a")));
        var b=Map.<String,Object>of("id","b","title","Second paper","doi","10.1000/b","references",List.of(Map.of("doi","10.1000/a")));
        var data=CitationGraph.build(List.of(b,a));
        assertEquals(2,maps(data.get("edges")).size());
        assertEquals("FOUNDATION",node(data,"a").get("role"));
        assertEquals("BRIDGE",node(data,"b").get("role"));
        assertEquals("BIBLIOGRAPHY",maps(maps(data.get("edges")).getFirst().get("citations")).getFirst().get("category"));
    }

    @Test void graphSummaryAndEvidenceKeepEverySourceRevision() throws Exception {
        var store=org.mockito.Mockito.mock(com.cupk.research.core.ResearchStore.class);
        var primary=paper("p",fixture("G20/G01"));
        var first=paper("a",fixture("G20/G02"));
        var second=paper("b",fixture("G20/G02"));
        second.put("workId","a");
        for(var doc:List.of(primary,first,second)){
            doc.put("status","READY");
            org.mockito.Mockito.when(store.get("project","paper",(String)doc.get("id"))).thenReturn(doc);
        }
        org.mockito.Mockito.when(store.put(org.mockito.ArgumentMatchers.eq("project"),org.mockito.ArgumentMatchers.eq("artifact"),
                org.mockito.ArgumentMatchers.isNull(),org.mockito.ArgumentMatchers.anyMap())).thenAnswer(i->i.getArgument(3));
        var saved=new ResearchAnalysis(store,null,"python","chart.py").graph("project",List.of("p","a","b"));
        assertEquals(2,maps(saved.get("evidence")).size());
        assertTrue(saved.get("content").toString().contains("2 项研究"));
        assertTrue(saved.get("content").toString().contains("3 份文件"));
        assertTrue(saved.get("content").toString().contains("基石"));
    }
    @Test void rankFallbackRemainsExplicitAndPerComponent() {
        var nodes=new ArrayList<Map<String,Object>>();
        for(var id:List.of("x","y","z","v"))nodes.add(new LinkedHashMap<>(Map.of("id",id)));
        var info=CitationRanking.assign(nodes,List.of(Set.of(1),Set.of(2),Set.of(),Set.of(2)),1);
        assertEquals(false,info.getFirst().get("converged"));
        assertEquals("IN_DEGREE",info.getFirst().get("sort"));
        assertEquals(1,info.getFirst().get("iterations"));
        assertEquals("FOUNDATION",nodes.get(2).get("role"));
    }
    @Test void ambiguousIdentifiersAndUnconfirmedReferencesStayUnresolved() {
        var one=Map.<String,Object>of("id","a","title","Strong identity","doi","10.1000/abc","arxivId","2201.00001");
        var two=Map.<String,Object>of("id","b","title","Strong identity","doi","10.1000/abc","arxivId","2201.00002");
        var follow=Map.<String,Object>of("id","c","title","Later study","references",List.of(Map.of("doi","10.1000/abc","raw","Strong identity")));
        var data=CitationGraph.build(List.of(one,two,follow));
        assertEquals(3,data.get("workCount"));
        assertEquals(0,data.get("edgeCount"));
        assertEquals("AMBIGUOUS_IDENTITY",maps(data.get("unresolvedReferences")).getFirst().get("reason"));
    }
    @Test void topicLinksUseContentAndDoNotReinforceInDegree() {
        var a=paper("a","题名　早期语言模型研究\n作者　第一团队\n我们关注局部注意力与图像像素。");
        var b=paper("b","题名　第三类模型分析\n作者　第二团队\n本研究采用局部注意力架构。");
        var data=CitationGraph.build(List.of(a,b));
        assertEquals(1,maps(data.get("related")).size());
        assertEquals(0,data.get("edgeCount"));
        assertEquals(0,node(data,"a").get("inDegree"));
        assertEquals("ISOLATED",node(data,"a").get("role"));
        assertEquals("ISOLATED",node(data,"b").get("role"));
    }
    @Test void provenanceSpansAreSliceableAndBibliographyOnlyIsNotContext() {
        var work=paper("a","题名　正式发布的独立研究");
        var source=paper("b","题名　论文的另一项研究\n𠀀。我们采用 [1] 的方法。\n参考文献\n[1] 团队. 正式发布的独立研究. 2020.\n[2] 小组. 正式发布的独立研究. 2020.");
        var data=CitationGraph.build(List.of(work,source));
        var hit=maps(maps(data.get("edges")).getFirst().get("citations"));
        assertEquals(2,hit.size());
        var context=maps(hit.getFirst().get("contexts")).getFirst();
        assertEquals(3,context.get("start"));
        assertEquals(2,context.get("codePointStart"));
        assertEquals("我们采用 [1] 的方法。",context.get("quote"));
        assertEquals("BIBLIOGRAPHY",hit.getLast().get("category"));
    }

    @Test void neverTurnsAFormulaChangeOrConflictingIdentifierIntoAnExactTitleHit() {
        var p=paper("p","题名　Analysis of A+B in numerical control");
        p.put("doi","10.1000/main");
        var altered=paper("q","题名　Another study of control\n参考文献\n[1] Smith. Analysis of A−B in numerical control. 2019.");
        var conflicting=Map.<String,Object>of("id","t","title","Independent research","doi","10.1000/no",
                "arxivId","2001.11111");
        var third=Map.<String,Object>of("id","c","references",List.of(Map.of(
                "arxivId","2001.11111","doi","10.1000/main","raw","Analysis of A+B in numerical control")));
        assertEquals(0,CitationGraph.build(List.of(p,altered)).get("edgeCount"));
        var data=CitationGraph.build(List.of(p,altered,conflicting,third));
        assertEquals(0,data.get("edgeCount"));
        assertEquals(2,maps(data.get("unresolvedReferences")).size());
        assertTrue(maps(data.get("unresolvedReferences")).stream().anyMatch(v->"AMBIGUOUS_IDENTITY".equals(v.get("reason"))));
    }

    @Test void preservesSourceSpellingsForMissingReferencesAndTrustedDates() {
        var source=paper("s","题名　A paper on evidence\n年份　2021\n参考文献\n[1] Lee. A previously unknown method. 2020.\n[2] arXiv:2001.12345v3.");
        var graph=CitationGraph.build(List.of(source));
        var missing=maps(graph.get("unresolvedReferences"));
        assertEquals("A previously unknown method",missing.getFirst().get("title"));
        assertEquals("Lee. A previously unknown method. 2020.",missing.getFirst().get("raw"));
        assertEquals("2001.12345v3",missing.getLast().get("arxivId"));
        assertEquals("2021",node(graph,"s").get("published"));
    }

    @Test void unselectedArxivRevisionIsNotSilentlyReplaced() {
        var target=paper("v1","题名　A paper with earlier revisions");
        target.put("sourceVersion","2104.12345v1");
        var source=paper("s","题名　A paper on evidence\n参考文献\n[1] arXiv:2104.12345v2.");
        var graph=CitationGraph.build(List.of(source,target));
        assertEquals(0,graph.get("edgeCount"));
        assertEquals(1,maps(graph.get("unresolvedReferences")).size());
    }

    @Test void topicExplanationsDoNotSliceWordsOrUseFutureWorkBoilerplate() {
        var a=paper("a","题名　图像模型开销\n未来拟验证局部注意力是否降低图像推理显存。");
        var b=paper("b","题名　图像模型效果\n未来拟验证局部注意力是否提升图像分类精度。");
        var c=paper("c","题名　另一种研究\n未来拟验证大型电机是否提升工作效率。");
        var graph=CitationGraph.build(List.of(a,b,c));
        var related=maps(graph.get("related"));
        assertEquals(1,related.size());
        assertEquals(List.of("局部注意力"),related.getFirst().get("phrases"));
    }

    @Test void genericCitationLeadInsAreNotTopicRelationships() {
        var docs=List.of(paper("a","题名　图像标签研究\n根据文献 [1] 设计图像分类实验。"),
                paper("b","题名　基因编码研究\n根据文献 [2] 构建序列编码。"),
                paper("c","题名　栖息环境研究\n依照文献 [2] 分析迁徙规律。"),
                paper("d","题名　输运规律研究\n依照文献 [3] 进行流体测量。"));
        assertTrue(maps(CitationGraph.build(docs).get("related")).isEmpty());
    }
}
