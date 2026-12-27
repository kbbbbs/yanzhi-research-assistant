package com.cupk.research.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Controlled text. It is not an excerpt from a paper or a real PDF acceptance result. */
class CrossPageExperimentTest {
    @Test void rowGroupingUsesANewRuleVersionWithoutInvalidatingArchivedVerdicts(){
        assertEquals("V1.1-local-5",VerificationEngine.RULES);
        assertTrue(VerificationEngine.readableRules("V1.1-local-4"));
        assertTrue(VerificationEngine.readableRules("V1.1-local-3"));
        assertTrue(VerificationEngine.readableRules("V1.1-local-2"));
        assertTrue(VerificationEngine.readableRules("V1.1-local-1"));
        assertFalse(VerificationEngine.readableRules("unknown"));
    }
    private static final String METHOD="We implement both 1D and 2D local attention for the decoder.";
    private static final String CAPTION="Table 12. Bits/dim on the ImageNet test split.";
    private static final String METRIC="Method   Window   NLL";
    private static final String ROW="Ours 2D local (tiny)  32  3.62";
    private static Map<String,Object> cell(String id,String text,double left,double right,double y) {
        return new HashMap<>(Map.of("id",id,"text",text,"page",6,"bbox",List.of(left,y-.01,right,y)));
    }
    private static List<Map<String,Object>> fragmented() {
        var blocks=new ArrayList<Map<String,Object>>();
        blocks.add(Map.of("id","method","text","In 1D and 2D local attention, we mask unseen pixels.","page",5));
        blocks.add(cell("caption","Table 8. Bits/dim on CIFAR-10 test and ImageNet validation.",.50,.89,.11));
        blocks.add(cell("model","Model Type",.51,.59,.17));
        blocks.add(cell("window","bsize",.68,.71,.17));
        blocks.add(cell("score","NLL",.80,.83,.17));
        for(int i=0;i<6;i++) {
            double y=.185+.015*i;
            blocks.add(cell("base"+i,"Other "+i,.51,.61,y));
            blocks.add(cell("param"+i,"32",.68,.70,y));
            blocks.add(cell("val"+i,"2.01",.73,.76,y));
            blocks.add(cell("second"+i,"-",.82,.83,y));
        }
        blocks.add(cell("ours","Ours 1D local (tiny)",.51,.66,.29));
        blocks.add(cell("size","16",.68,.70,.29));
        blocks.add(cell("nll","3.51",.73,.76,.289));
        blocks.add(cell("missing","-",.82,.83,.29));
        return blocks;
    }
    private static List<Map<String,Object>> support(List<Map<String,Object>> blocks,String dataset) {
        var c=new HashMap<>(Map.of("object","图像","method","局部注意力","workType","实验"));
        if(!dataset.isBlank())c.put("dataset",dataset);
        return LocalEvidence.find(Map.of("claimType","EXISTS","conditions",c),
                Map.of("id","real-layout","parseRevision",3,"blocks",blocks)).stream()
                .filter(r->"FOR".equals(r.get("signal"))).toList();
    }
    @Test void retainsRealBlockOffsetsBeyondTwentyFourCellsAndNeverAssignsTheMissingDataset(){
        var source=fragmented();
        var hits=support(source,"");
        assertEquals(1,hits.size());
        var all=new ArrayList<>((List<?>)hits.getFirst().get("evidenceParts"));
        var ids=new HashSet<String>();
        for(Object entry:java.util.stream.Stream.concat(all.stream(),java.util.stream.Stream.of(hits.getFirst())).toList()){
            var part=(Map<?,?>)entry;
            var a=(Map<?,?>)part.get("anchor");
            var id=a.get("blockId").toString();
            ids.add(id);
            var original=source.stream().filter(b->id.equals(b.get("id"))).findFirst().orElseThrow();
            assertEquals(original.get("text"),part.get("quote"));
            assertEquals(original.get("page"),a.get("page"));
            assertEquals(0,a.get("start"));
            assertEquals(part.get("quote").toString().length(),a.get("end"));
        }
        assertTrue(ids.containsAll(Set.of("method","caption","model","window","score","ours","size","nll")),ids.toString());
        assertTrue(support(source,"ImageNet").isEmpty());
        assertFalse(hits.getFirst().get("observation").toString().contains("3.51"));
    }
    @Test void rejectsMissingOrMisalignedMeasurementsAndForeignHeaders(){
        for(String defect:List.of("row","column","page","ocr","missing","header","no-box","next-table","overlap",
                "misplaced-score","missing-row-box","misplaced-parameter","missing-title-box")){
            var rows=fragmented();
            var nll=rows.get(rows.size()-2);
            switch(defect){
                case "row" -> nll.put("bbox",List.of(.73,.295,.76,.305));
                case "column" -> nll.put("bbox",List.of(.18,.28,.21,.29));
                case "page" -> nll.put("page",7);
                case "ocr" -> nll.put("needsReview",true);
                case "missing" -> nll.put("text","-");
                case "header" -> rows.get(4).put("bbox",List.of(.80,.13,.83,.14));
                case "no-box" -> nll.remove("bbox");
                case "next-table" -> rows.add(rows.size()-4,cell("cut","Table 9. Other test",.50,.89,.275));
                case "overlap" -> nll.put("bbox",List.of(.69,.28,.76,.29));
                case "misplaced-score" -> {
                    rows.get(rows.size()-3).put("bbox",List.of(.662,.28,.67,.29));
                    nll.put("bbox",List.of(.68,.28,.71,.29));
                }
                case "missing-row-box" -> {
                    rows.subList(rows.size()-4,rows.size()).clear();
                    rows.add(Map.of("id","bad","page",6,"text",ROW));
                }
                case "misplaced-parameter" -> rows.get(rows.size()-3).put("bbox",List.of(.713,.28,.722,.29));
                case "missing-title-box" -> rows.get(1).remove("bbox");
            }
            assertTrue(support(rows,"").isEmpty(),defect);
        }
    }
    @Test void unpositionedMultiDatasetRowsDoNotProveEachNamedDataset(){
        var rows=List.of(Map.<String,Object>of("id","m","page",2,"text",METHOD),
                Map.<String,Object>of("id","c","page",3,"text","Table 3. Bits/dim on CIFAR-10 test and ImageNet validation."),
                Map.<String,Object>of("id","h","page",3,"text",METRIC),
                Map.<String,Object>of("id","r","page",3,"text",ROW+" -"));
        assertTrue(support(rows,"ImageNet").isEmpty());
        assertEquals(1,support(rows,"").size());
    }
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
