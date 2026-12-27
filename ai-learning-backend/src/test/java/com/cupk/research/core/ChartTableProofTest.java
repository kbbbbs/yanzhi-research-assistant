package com.cupk.research.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic cells with the same multi-level header and merged label as the PDF parser output. */
class ChartTableProofTest {
    private static final List<List<String>> POINTS=List.of(List.of("8","4.06"),List.of("16","3.47"),
            List.of("64","3.13"),List.of("256","2.99"));

    private static Map<String,Object> source() {
        return new HashMap<>(Map.of("page",6,"tableNumber","4","model","Image Transformer",
                "dataset","CIFAR-10","unit","bits/dim","split","test","xColumn","bsize",
                "yColumn","NLL_bits_per_dim","filters","8 layers, 1D local attention, categorical"));
    }

    private static Map<String,Object> cell(String id,String text,double x,double width,double y) {
        return new HashMap<>(Map.of("page",6,"id",id,"text",text,"bbox",List.of(x,y,x+width,y+.008),
                "type","caption".equals(id)?"table_caption":"paragraph"));
    }

    static List<Map<String,Object>> blocks() {
        var rows=new ArrayList<>(List.of(
                cell("caption","Table 4. Bits/dim on CIFAR-10 test and ImageNet validation sets.",.50,.39,.10),
                cell("model","Model Type",.51,.08,.16),cell("size","bsize",.68,.03,.16),
                cell("metric","NLL",.80,.03,.16),cell("cifar","CIFAR-10",.73,.07,.175),
                cell("imagenet","ImageNet",.82,.065,.175),cell("test","(Test)",.73,.04,.19),
                cell("validation","(Validation)",.82,.08,.19),
                cell("baseline","Pixel CNN",.51,.08,.205),cell("empty","-",.68,.01,.205),
                cell("other","3.14",.73,.03,.205),cell("blank","-",.82,.01,.205),
                cell("group","Ours 1D local (8l, cat)",.51,.15,.22)));
        for(int i=0;i<4;i++) {
            double y=.22+.015*i;
            rows.add(cell("x"+i,POINTS.get(i).get(0),.68,.025,y));
            rows.add(cell("y"+i,POINTS.get(i).get(1),.73,.03,y+.001));
            rows.add(cell("z"+i,"-",.82,.01,y));
        }
        rows.addAll(List.of(cell("next","Ours 1D local (cat)",.51,.13,.28),cell("next-x","256",.68,.025,.28),
                cell("next-y","2.90",.73,.03,.28),cell("next-z","3.77",.82,.03,.28)));
        return rows;
    }

    private static Map<String,Object> get(List<Map<String,Object>> blocks,String id) {
        return blocks.stream().filter(b->id.equals(b.get("id"))).findFirst().orElseThrow();
    }
    private static Map<String,Object> paper(List<Map<String,Object>> blocks) {
        return new HashMap<>(Map.of("title","Image Transformer","blocks",blocks));
    }
    private static void blocked(Map<String,Object> result) {
        assertEquals(false,result.get("verified"),result::toString);
        assertTrue(result.get("reason").toString().contains("人工复核"));
        assertFalse(result.containsKey("caption"));
    }

    @Test void citesOriginalCellsInCsvOrderAndExplainsTheSelection() {
        var points=new ArrayList<>(POINTS);
        Collections.swap(points,0,3);
        var proof=ChartTableProof.verify(paper(blocks()),source(),points);
        assertEquals(true,proof.get("verified"),proof::toString);
        var rows=(List<?>)proof.get("rows");
        assertEquals(4,rows.size());
        var last=(Map<?,?>)rows.getFirst();
        assertEquals("y3",last.get("blockId"));
        assertEquals("x3",last.get("xBlockId"));
        assertEquals("group",last.get("groupBlockId"));
        assertEquals("caption",last.get("tableBlockId"));
        assertEquals(6,last.get("page"));
        assertEquals(5,last.get("tableRow"));
        assertEquals("2.99",last.get("quote"));
        assertEquals(0,last.get("start"));
        assertEquals(4,last.get("end"));
        for(String term:List.of("原表重绘","第 6 页表 4","CIFAR-10","测试集","8 层","一维局部注意力","分类分布",
                "bsize","NLL","4.06","3.47","3.13","2.99","bits/dim","下降"))
            assertTrue(proof.get("caption").toString().contains(term),term);
    }

    @Test void matchesTheDocumentEvenWhenTheValuesAndTableNumberChange() {
        var cells=blocks();
        get(cells,"caption").put("text","Table 12. Bits/dim on CIFAR-10 test and ImageNet validation sets.");
        get(cells,"y3").put("text","3.51");
        var conditions=source();
        conditions.put("tableNumber","12");
        conditions.put("filters","8 层、一维局部注意力、分类分布");
        blocked(ChartTableProof.verify(paper(cells),conditions,POINTS));
        var points=new ArrayList<>(POINTS);
        points.set(3,List.of("256","3.510"));
        var proof=ChartTableProof.verify(paper(cells),conditions,points);
        assertEquals(true,proof.get("verified"),proof::toString);
        String caption=proof.get("caption").toString();
        assertTrue(caption.contains("表 12") && caption.contains("3.51"));
        assertFalse(caption.contains("逐点下降"));
    }

    @Test void rejectsWrongRowMissingRepeatedAndNonNumericPoints() {
        for(var pair:List.of(List.of("256","2.90"),List.of("256","3.77"),List.of("256",""),
                List.of("256","NaN"),List.of("","2.99"),List.of("256"),POINTS.getFirst())) {
            var points=new ArrayList<>(POINTS);
            points.set(3,pair);
            var result=ChartTableProof.verify(paper(blocks()),source(),points);
            blocked(result);
            if("2.90".equals(pair.getLast())) {
                String reason=result.get("reason").toString();
                assertTrue(reason.contains("配置") && reason.contains("256") && reason.contains("2.99"),reason);
            }
        }
        blocked(ChartTableProof.verify(paper(blocks()),source(),POINTS.subList(0,3)));
    }

    @Test void rejectsChangedConditionsAndColumnsEvenIfNumbersAgree() {
        Map.of("page","7","tableNumber","3","model","Pixel CNN","dataset","ImageNet","split","validation",
                "unit","%","xColumn","size","yColumn","NLL_imagenet","filters","8 layers, 2D local attention, categorical")
                .forEach((k,v)->{
                    var conditions=source();
                    conditions.put(k,v);
                    blocked(ChartTableProof.verify(paper(blocks()),conditions,POINTS));
                    conditions.remove(k);
                    blocked(ChartTableProof.verify(paper(blocks()),conditions,POINTS));
                });
        var wrong=paper(blocks());
        wrong.put("title","A different paper");
        blocked(ChartTableProof.verify(wrong,source(),POINTS));
    }

    @Test void offsetsLocateTheTrimmedValueInTheOriginalBlock() {
        var cells=blocks();
        String raw="  2.99 ";
        get(cells,"y3").put("text",raw);
        var result=ChartTableProof.verify(paper(cells),source(),POINTS);
        assertEquals(true,result.get("verified"),result::toString);
        var ref=(Map<?,?>)((List<?>)result.get("rows")).getLast();
        assertEquals(ref.get("quote"),raw.substring((int)ref.get("start"),(int)ref.get("end")));
    }

    @Test void refusesDuplicatedConfigurationAndForeignTitleOrPage() {
        var duplicate=blocks();
        duplicate.add(cell("anotherGroup","Ours 1D local (8l, cat)",.51,.15,.295));
        blocked(ChartTableProof.verify(paper(duplicate),source(),POINTS));
        var shifted=blocks();
        get(shifted,"caption").put("bbox",List.of(.04,.1,.46,.11));
        blocked(ChartTableProof.verify(paper(shifted),source(),POINTS));
        var failed=paper(blocks());
        failed.put("pages",List.of(Map.of("page",6,"method","PDF_TEXT","status","FAILED")));
        blocked(ChartTableProof.verify(failed,source(),POINTS));
    }
    @Test void rejectsAmbiguousGeometryMixedGroupsAndUnreviewedCells() {
        for(String defect:List.of("page","column","row","swapped","group","interrupted","invalid","gap","extra",
                "duplicate","header","test","caption","ocr","ocrPage","overlap","missing","next-table")) {
            var cells=blocks();
            var paper=paper(cells);
            var y=get(cells,"y3");
            switch(defect) {
                case "page" -> y.put("page",7);
                case "column" -> y.put("bbox",get(cells,"z3").get("bbox"));
                case "row" -> y.put("bbox",get(cells,"y2").get("bbox"));
                case "swapped" -> get(cells,"cifar").put("bbox",get(cells,"imagenet").get("bbox"));
                case "group" -> get(cells,"group").put("text","Ours 1D local (12l, cat)");
                case "interrupted" -> cells.add(cells.indexOf(get(cells,"x2")),cell("alien","Ours 1D local (dmol)",.51,.13,.25));
                case "invalid" -> y.put("text","-");
                case "gap" -> get(cells,"x2").remove("bbox");
                case "extra" -> cells.add(cells.indexOf(get(cells,"next")),cell("extra-x","512",.68,.03,.274));
                case "duplicate" -> cells.add(cells.indexOf(y),new HashMap<>(y));
                case "header" -> get(cells,"metric").put("text","NLL (%)");
                case "test" -> get(cells,"test").put("text","(Validation)");
                case "caption" -> get(cells,"caption").put("text","Table 4 shows that smaller is better.");
                case "ocr" -> y.put("needsReview",true);
                case "ocrPage" -> paper.put("pages",List.of(Map.of("page",6,"method","DEEPSEEK_OCR")));
                case "overlap" -> y.put("bbox",List.of(.73,.265,.83,.273));
                case "missing" -> cells.remove(y);
                case "next-table" -> cells.add(cells.indexOf(get(cells,"group")),cell("cut","Table 5. Other",.50,.39,.215));
            }
            blocked(ChartTableProof.verify(paper,source(),POINTS));
        }
    }
}
