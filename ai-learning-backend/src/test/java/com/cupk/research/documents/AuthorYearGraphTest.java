package com.cupk.research.documents;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AuthorYearGraphTest {
    private Map<String,Object> parse(String body, String refs) {
        return new ScholarlyStructureParser().fromPages("test",1,List.of(
                Map.of("page",1,"text","Original study\n"+body),
                Map.of("page",2,"text","References\n"+refs)));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String,Object>> rows(Map<String,Object> result,String key) {
        return (List<Map<String,Object>>)result.get(key);
    }

    @Test void fullNamesAndYearAtEndPreserveWrappedSourcesAndDistinctYears() {
        var result=parse("Evidence (Lee et al., 2015; Chen et al., 2017).\nFollowing Chen et al. (2018) we compare.",
                "Chen, Anna, Park, Ian, Singh, Ash, and\nBrown, Dana. Images in attention. 2017.\nURL https://arxiv.org/abs/1711.12345.\n"
                +"Chen, Alice, Ito, Ami, and Patel, Ravi. Other work. 2018.");
        var refs=rows(result,"references");
        assertEquals(2,refs.size());
        assertEquals("1711.12345",refs.getFirst().get("arxivId"));
        assertEquals("2017",refs.getFirst().get("year"));
        assertEquals(3,((List<?>)refs.getFirst().get("sourceBlockIds")).size());
        var markers=rows(result,"citationMarkers");
        assertEquals(2,markers.size());
        assertEquals("Chen et al., 2017",markers.getFirst().get("text"));
        assertEquals("Chen et al. (2018)",markers.getLast().get("text"));
        assertEquals(refs.getFirst().get("id"),markers.getFirst().get("targetReferenceId"));
        assertEquals(refs.getLast().get("id"),markers.getLast().get("targetReferenceId"));
    }

    @Test void ambiguousYearsAndQuotedExamplesDoNotInventLinks() {
        var result=parse("See (Chen et al., 2017).\n~~~\nLee et al. (2018)\n~~~",
                "Chen, Dan, Park, Ami, and Cole, Ian. First title. 2017.\n"
                +"Chen, Eve, Ito, Ren, and Owen, Una. Another title. 2017.\n"
                +"Lee, Sun, Roy, Raj, and Hu, Yu. Example. 2018.\nAppendix\nBrown, Sam. Not a reference. 2019.");
        assertEquals(3,rows(result,"references").size());
        assertTrue(rows(result,"citationMarkers").isEmpty());
    }

    @Test void entriesWithBrokenAuthorLinesDoNotBorrowTheNextDateOrId() {
        var result=parse("We used Cruz et al. (2020).",
                "Patel, Dara and Green, Tam. A proposal. 2017.\nURL https://dl.acm.org/citation.cfm?id=2969442.2969455.\n"
                +"Chen, Anna, Park, Ian, and Singh, Ash. No reported year.\n"
                +"Cruz,\nMia,\nFox,\nAlex,\nand\nSingh,\nAsh.\nA report on inference.\n2020.\nURL https://arxiv.org/abs/2004.12345.");
        var refs=rows(result,"references");
        assertEquals(2,refs.size());
        assertFalse(refs.getFirst().containsKey("arxivId"));
        assertFalse(refs.getFirst().get("raw").toString().contains("Chen"));
        assertEquals("Cruz 2020",refs.getLast().get("label"));
        assertEquals("2004.12345",refs.getLast().get("arxivId"));
        assertEquals(refs.getLast().get("id"), rows(result,"citationMarkers").getFirst().get("targetReferenceId"));
    }

    @Test void bodyAndIncompleteEntriesWithoutPublicationYearsRemainUnlinked() {
        var result=parse("Green, John. An ordinary sentence. 2021.\nGreen et al. (2021).",
                "Green, John, Brown, Eva, and Tan, Kit. Incomplete manuscript.");
        assertTrue(rows(result,"references").isEmpty());
        assertTrue(rows(result,"citationMarkers").isEmpty());
    }
}
