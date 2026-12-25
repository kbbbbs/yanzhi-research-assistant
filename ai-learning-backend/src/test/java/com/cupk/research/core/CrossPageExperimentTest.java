package com.cupk.research.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Controlled text. It is not an excerpt from a paper or a real PDF acceptance result. */
class CrossPageExperimentTest {
    private static final String METHOD="We implement both 1D and 2D local attention for the decoder.";
    private static final String CAPTION="Table 12. Bits/dim on the ImageNet test split.";
    private static final String METRIC="Method   Window   NLL";
    private static final String ROW="Ours 2D local (tiny)  32  3.62";
    private List<Map<String,Object>> evaluate(String object,String method,String caption,String header,String row,boolean ocr){
        var conditions=Map.of("object",object,"method","局部注意力","workType","实验");
        var claim=Map.<String,Object>of("claimType","EXISTS","conditions",conditions);
        var blocks=List.of(
            Map.of("id","m","text",method,"page",3),
            Map.of("id","c","type","table_caption","text",caption,"page",4),
            Map.of("id","h","text",header,"type","table","page",4),
            Map.of("id","r","text",row,"type","table","page",4,"needsReview",ocr));
        return LocalEvidence.find(claim,Map.of("id","later","parseRevision",1,"blocks",blocks));
    }
    @Test void requireMethodAndMatchingOwnExperimentalRowInOneDocument(){
        var results=evaluate("图像",METHOD,CAPTION,METRIC,ROW,false);
        var found=results.stream().filter(r->"FOR".equals(r.get("signal"))).findFirst().orElseThrow();
        assertEquals(ROW,found.get("quote"));
        assertEquals("EXPERIMENT",found.get("role"));
        var parts=(List<?>)found.get("evidenceParts");
        assertEquals(3,parts.size());
        assertEquals(List.of(METHOD,CAPTION,METRIC),parts.stream().map(p->((Map<?,?>)p).get("quote")).toList());
        assertFalse(found.get("observation").toString().contains("3.62"));
    }

    @Test void bibliographyForeignRowsAndOtherModalitiesCannotCompleteTheChain(){
        for(var result:List.of(
                evaluate("图像",METHOD,CAPTION,METRIC,ROW,true),
                evaluate("图像",METHOD,CAPTION,METRIC,ROW.replace("Ours","Baseline"),false),
                evaluate("音频",METHOD,CAPTION,METRIC,ROW,false),
                evaluate("视频",METHOD,CAPTION,METRIC,ROW,false),
                evaluate("图像",METHOD.replace("We implement","[2] reported"),CAPTION,METRIC,ROW,false),
                evaluate("图像",METHOD,CAPTION,"Different setup",ROW,false),
                evaluate("图像",METHOD,CAPTION,METRIC,ROW.replace("3.62","-"),false),
                evaluate("图像",METHOD.replace("1D and 2D","1D"),CAPTION,METRIC,ROW,false),
                evaluate("图像",METHOD,CAPTION,METRIC,ROW.replace("2D local","2D global"),false),
                evaluate("图像",METHOD,CAPTION,"Table 13. A different test\n"+METRIC,ROW,false)))
            assertTrue(result.stream().noneMatch(r->"FOR".equals(r.get("signal"))),result.toString());
    }
}
