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
}
