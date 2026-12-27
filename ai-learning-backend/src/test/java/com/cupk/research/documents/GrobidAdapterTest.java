package com.cupk.research.documents;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;

class GrobidAdapterTest {
    @Test void readsActualTeiMetadataReferencesAndCitationTargets() throws Exception {
        String xml="<TEI><teiHeader><titleStmt><title>Real title</title></titleStmt><author><persName>A. Author</persName><affiliation>University</affiliation></author><abstract>A source abstract</abstract></teiHeader><text><body><div><head n='1'>Introduction</head><p>Prior work <ref type='bibr' target='#b0' coords='1,10,20,30,8'>[1]</ref></p></div></body><back><listBibl><biblStruct xml:id='b0'><analytic><title>Referenced paper</title><author><persName>Other author</persName></author></analytic><idno type='DOI'>10.1000/test</idno></biblStruct></listBibl></back></text></TEI>";
        var result=new GrobidAdapter("").parseTei(xml);
        assertEquals("Real title",((Map<?,?>)result.get("metadata")).get("title"));
        assertEquals(1,((List<?>)((Map<?,?>)result.get("metadata")).get("authors")).size());
        var references=(List<Map<String,Object>>)result.get("references");assertEquals("10.1000/test",references.getFirst().get("doi"));
        var markers=(List<Map<String,Object>>)result.get("citationMarkers");assertEquals("b0",markers.getFirst().get("target"));
    }
    @Test void rejectsExternalEntityDocuments() {
        assertThrows(Exception.class,()->new GrobidAdapter("").parseTei("<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///private'>]><TEI>&e;</TEI>"));
    }
    @Test void institutionLikeAuthorAndUnanchoredAffiliationAreExplicitReviewCandidates() throws Exception {
        String xml="<TEI><teiHeader><titleStmt><title>Source paper</title></titleStmt><author><persName coords='1,100,100,70,10'><forename>Ashish</forename><surname>Vaswani</surname></persName><affiliation coords='1,300,250,100,10'><orgName>University of Toronto</orgName></affiliation></author><author><persName><forename>Google</forename><surname>Brain</surname></persName></author></teiHeader><text><body/></text></TEI>";
        var metadata=(Map<String,Object>)new GrobidAdapter("").parseTei(xml).get("metadata");
        var authors=(List<Map<String,Object>>)metadata.get("authors");
        assertEquals(1,authors.size());
        assertEquals("UNVERIFIED",authors.getFirst().get("affiliationStatus"));
        assertEquals("",authors.getFirst().get("affiliation"));
        assertEquals(1,((List<?>)metadata.get("institutionCandidates")).size());
    }
    @Test void emitsSourceOrderedBlocksMetadataAndUnnumberedHierarchy() throws Exception {
        String xml="<TEI><teiHeader><titleStmt><title coords='1,30,20,400,30'>Attention Is All You Need</title></titleStmt><sourceDesc><biblStruct><analytic><author><persName><forename>Ashish</forename><surname>Vaswani</surname></persName><affiliation><orgName>Google Brain</orgName></affiliation></author></analytic></biblStruct></sourceDesc><profileDesc><abstract><p>Only source facts.</p></abstract></profileDesc></teiHeader><text><body><div><head coords='1,20,90,100,12'>Methods</head><p coords='1,20,110,200,12'>Use attention <ref type='bibr' target='#b0' coords='1,120,110,12,12'>[1]</ref>.</p><div><head coords='1,20,140,100,10'>Encoder</head><p coords='1,20,160,200,10'>A source encoder.</p></div></div></body><back><listBibl><biblStruct xml:id='b0' coords='2,20,30,300,20'><analytic><title>Referenced paper</title></analytic><note type='raw_reference'>[1] A. Author. Referenced paper. 2017.</note></biblStruct></listBibl></back></text></TEI>";
        var parsed=new GrobidAdapter("").parseTei(xml);
        var metadata=(Map<String,Object>)parsed.get("metadata");
        assertEquals("Ashish Vaswani",((List<Map<String,Object>>)metadata.get("authors")).getFirst().get("name"));
        assertEquals(2,((List<Map<String,Object>>)parsed.get("headings")).get(1).get("level"));
        assertTrue(((List<Map<String,Object>>)parsed.get("elements")).stream().anyMatch(b->"Use attention [1].".equals(b.get("text"))));
        assertTrue(((List<Map<String,Object>>)parsed.get("references")).getFirst().get("raw").toString().startsWith("[1]"));
        var fallback=new ScholarlyStructureParser().fromPages("paper",1,List.of(Map.of("page",1,"text","Methods\nUse attention [1].\nEncoder\nA source encoder.")));
        var unified=GrobidStructureMerger.merge("paper",1,fallback,List.of(Map.of("page",1,"width",500,"height",700),Map.of("page",2,"width",500,"height",700)),parsed);
        var finalBlocks=(List<Map<String,Object>>)unified.get("blocks");
        var finalMarkers=(List<Map<String,Object>>)unified.get("citationMarkers");
        assertTrue(finalBlocks.stream().anyMatch(block->"reference".equals(block.get("type")) && Integer.valueOf(2).equals(block.get("page"))));
        assertNotNull(finalMarkers.getFirst().get("blockId"));
        assertEquals("b0",finalMarkers.getFirst().get("targetReferenceId"));
        assertEquals(2,((List<Map<String,Object>>)unified.get("sections")).get(1).get("level"));
    }
    @Test void citationInSecondParagraphRegionMapsToSourceBlock() throws Exception {
        String xml="<TEI><text><body><p coords='1,20,100,200,10;1,20,120,200,10'>A paragraph extends across lines <ref type='bibr' target='#b0' coords='1,120,120,12,10'>[1]</ref>.</p></body><back><listBibl><biblStruct xml:id='b0' coords='2,20,30,200,12'><title>A reference</title></biblStruct></listBibl></back></text></TEI>";
        var parsed=new GrobidAdapter("").parseTei(xml);
        var unified=GrobidStructureMerger.merge("p",1,Map.of("blocks",List.of(),"sections",List.of()),List.of(Map.of("page",1,"width",500,"height",700),Map.of("page",2,"width",500,"height",700)),parsed);
        var markers=(List<Map<String,Object>>)unified.get("citationMarkers");
        assertNotNull(markers.getFirst().get("blockId"));
        assertEquals(2,((List<?>)((List<Map<String,Object>>)unified.get("blocks")).getFirst().get("regions")).size());
    }
    @Test void citationExcludedFromParagraphGlyphRegionsStillUsesItsSourceParagraph() throws Exception {
        String xml="<TEI><text><body><p coords='1,20,100,90,10;1,140,100,80,10'>A source paragraph <ref type='bibr' target='#b0' coords='1,120,100,12,10'>[1]</ref> after citation.</p></body></text></TEI>";
        var parsed=new GrobidAdapter("").parseTei(xml);
        var unified=GrobidStructureMerger.merge("p",1,Map.of("blocks",List.of(),"sections",List.of()),List.of(Map.of("page",1,"width",500,"height",700)),parsed);
        assertNotNull(((List<Map<String,Object>>)unified.get("citationMarkers")).getFirst().get("blockId"));
    }
}
