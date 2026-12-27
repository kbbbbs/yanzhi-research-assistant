package com.cupk.research.documents;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ResearchReferenceEndTest {
    private static final String FINISHED="Z. Smith. Results in context. Journal, pages 21-33, 2019.";

    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> references(Map<String,Object> first, String next) {
        var parsed=new ScholarlyStructureParser().fromPages("test",1,List.of(first,Map.of("page",5,"text",next)));
        return (List<Map<String,Object>>)parsed.get("references");
    }

    private Map<String,Object> page(String raw) {
        return Map.of("page",4,"text","References\n[1] "+raw+"\n4");
    }

    @Test void nextPageFigureTitleAndAxisLabelsCannotLeakIntoLastCompletedEntry() {
        var refs=references(page(FINISHED),"Feature Maps\nA\nB\nC\nFigure 1: A diagram.");
        assertEquals(1,refs.size());
        assertEquals(FINISHED,refs.getFirst().get("raw"));
        assertEquals(1,((List<?>)refs.getFirst().get("sourceBlockIds")).size());
    }

    @Test void completeReviewedReferenceDoesNotInheritSubsequentUnlabelledText() {
        var first=Map.<String,Object>of("page",4,"reviewLines",List.of(
                Map.of("text","References"),
                Map.of("text","[1] "+FINISHED,"regionId","manual-1","sourceRole","reference"),
                Map.of("text","Discussion of limitations and next steps.")));
        var refs=references(first,"Figure 1: A diagram.");
        assertEquals(FINISHED,refs.getFirst().get("raw"));
        assertEquals("manual-1",refs.getFirst().get("regionId"));
    }

    @Test void aRealContinuationAfterThePageBreakRemainsInTheNumberedEntry() {
        var refs=references(page("Z. Smith. A long study of"),"New Methods\nJournal 7, pages 151-162, 2023.\n[2] "+FINISHED);
        assertEquals(2,refs.size());
        assertEquals("Z. Smith. A long study of New Methods Journal 7, pages 151-162, 2023.",refs.getFirst().get("raw"));
        assertEquals(3,((List<?>)refs.getFirst().get("sourceBlockIds")).size());
    }

    @Test void publicationYearAloneCannotEndACitationWhenTheNextPageContinuesIt() {
        var refs=references(page("Z. Smith. 2019."),"History of Methods\nVolume 3, pages 21-33.\n[2] "+FINISHED);
        assertEquals(2,refs.size());
        assertEquals("Z. Smith. 2019. History of Methods Volume 3, pages 21-33.",refs.getFirst().get("raw"));
    }
}
