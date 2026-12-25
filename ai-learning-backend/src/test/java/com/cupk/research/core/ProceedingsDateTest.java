package com.cupk.research.core;

import org.junit.jupiter.api.Test;
import java.util.*;

import static com.cupk.research.core.ResearchChronology.date;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic first-page notices. Neither a venue name nor a year alone dates a result. */
class ProceedingsDateTest {
    private static final String FIRST="Proceedings of the 42 nd International Conference on Machine";
    private static final String LAST="Learning, Example City, Example Country, PMLR 253, 2025. Copyright 2025";
    private static final String NOTICE=FIRST+" "+LAST;
    private static Map<String,Object> block(String id,int page,String role,String raw) {
        return Map.of("id",id,"page",page,"type",role,"text",raw);
    }
    private static Map<String,Object> paper(Object... blocks) {
        return Map.of("blocks",List.of(blocks));
    }

    @Test void readPublicationFooterAfterAnAbstractAndBeyondTheFirstSixteenBlocks() {
        var blocks=new ArrayList<Map<String,Object>>();
        blocks.add(block("a",1,"heading","Abstract"));
        for(int i=0;i<22;i++)blocks.add(block("p"+i,1,"paragraph","Body text."));
        blocks.add(block("foot1",1,"paragraph",FIRST));
        blocks.add(block("foot2",1,"paragraph",LAST));
        var d=date(Map.of("blocks",blocks));
        assertEquals("2025-01-01",d.get("start"));
        assertEquals("2025-12-31",d.get("end"));
        assertEquals("2025",d.get("reportedDate"));
        for(String location:List.of("第 1 页","foot1","foot2","42 nd","PMLR 253","Copyright 2025"))
            assertTrue(d.get("dateBasis").toString().contains(location),location);
    }

    @Test void acceptACompleteNoticeWithOtherYearsAndTypographyButPreserveTheOriginal() {
        String alternative="Proceedings of the 39th International Conference on Machine Learning,\n"
                +"Northport, Sample Country, PMLR 162, 2022. Copyright © 2022 by the author(s).";
        var d=date(paper(block("f",1,"footer",alternative)));
        assertEquals("2022",d.get("reportedDate"));
        assertTrue(d.get("dateBasis").toString().contains("Copyright © 2022"));
        var other=paper(block("f",1,"footnote",FIRST+"\n"+LAST.replace("2025","2024")));
        assertEquals("2024",date(other).get("reportedDate"));
    }

    @Test void noInferenceFromIncompletePublisherDataOrContradictoryNotices() {
        for(String row:List.of(LAST,"PMLR 253, 2025. Copyright 2025",NOTICE.replace("PMLR 253, ",""),
                NOTICE.replace("Copyright 2025","Copyright 2024"),NOTICE.replace("Copyright 2025",""),
                NOTICE.replace("Conference","Workshop"),NOTICE.replace("2025.","20250."),
                "Prior work appeared in "+NOTICE,"[1] "+NOTICE,NOTICE+" [3]"))
            assertTrue(date(paper(block("r",1,"paragraph",row))).isEmpty(),row);
        assertTrue(date(paper(block("a",1,"paragraph","Published: 2023"),
                block("b",1,"footer",NOTICE))).isEmpty());
        assertTrue(date(paper(block("a",1,"footer",NOTICE),
                block("b",1,"footer",NOTICE.replace("2025","2023")))).isEmpty());
        assertTrue(date(paper(block("a",1,"footer",NOTICE),
                block("b",1,"footer",NOTICE.replace("253","301")))).isEmpty());
        assertTrue(date(Map.of("blocks",List.of(block("f",1,"footer",NOTICE)),
                "metadata",Map.of("dateBasis","原件出版信息","year",2024))).isEmpty());
    }

    @Test void noPageGuessReferencesBackgroundOrBridgingOverUnrelatedText() {
        for(String role:List.of("reference","bibliography","citation","background","related_work","summary","translation"))
            assertTrue(date(paper(block("r",1,role,NOTICE))).isEmpty(),role);
        for(String heading:List.of("References","2. Related Work","Background","参考文献","研究背景"))
            assertTrue(date(paper(block("a",1,"heading",heading),block("r",1,"paragraph",NOTICE))).isEmpty(),heading);
        assertTrue(date(paper(block("r",2,"paragraph",NOTICE))).isEmpty());
        assertTrue(date(paper(Map.of("id","b","text",NOTICE))).isEmpty());
        assertTrue(date(paper(block("a",1,"paragraph",FIRST),block("r",2,"paragraph",LAST))).isEmpty());
        assertTrue(date(paper(block("a",1,"paragraph",FIRST),block("r",1,"reference",LAST))).isEmpty());
        assertTrue(date(paper(block("a",1,"paragraph",FIRST),block("q",1,"paragraph","Unrelated."),
                block("r",1,"paragraph",LAST))).isEmpty());
        assertTrue(date(paper(block("a",1,"paragraph","According to [3]:\n"+NOTICE))).isEmpty());
        assertTrue(date(Map.of("status","PARTIAL","pages",List.of(Map.of("page",1,"status","FAILED")),
                "blocks",List.of(block("a",1,"footer",NOTICE)))).isEmpty());
    }
}
