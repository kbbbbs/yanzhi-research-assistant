package com.cupk.research.core;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ScopedMeasurementTest {
    private static final String NLL="表 4 图像建模 CIFAR-10 bsize=256 NLL 为 2.99 bits/dim。";
    private static final String MEMORY="图像建模 GPU-A batch=32 的峰值显存测量，Base-X 为 560 MiB，Block-S 为 430 MiB。";
    private Map<String,Object> value(){
        var c=new LinkedHashMap<String,Object>(Map.of("object","图像建模","dataset","CIFAR-10","metric","NLL",
                "configuration","bsize=256","target","2.99","unit","bits/dim","precision",2,"tableNumber","4","versionIds",List.of("p")));
        return Map.of("claimType","VALUE","conditions",c);
    }
    private Map<String,Object> memory(){
        return Map.of("text","Block-S 能否比 Base-X 节省峰值显存？","claimType","EFFICIENCY","conditions",
            Map.of("object","图像建模","method","Block-S","baseline","Base-X","environment","GPU-A",
                "workload","batch=32","efficiencyType","MEMORY","direction","LOWER","unit","MiB",
                "tableNumber","4","versionIds",List.of("p")));
    }
    private List<Map<String,Object>> inspect(Map<String,Object> claim,String text,String kind,boolean suspicious){
        var block=Map.of("id","b","page",6,"text",text,"type",kind,"needsReview",suspicious);
        return LocalEvidence.find(claim,Map.of("id","p","parseRevision",3,"blocks",List.of(block)));
    }
    private void noDirect(List<Map<String,Object>> rows){
        assertTrue(rows.stream().noneMatch(row->Set.of("FOR","AGAINST").contains(row.get("signal"))),rows.toString());
    }
    @Test void numberMustBeInTheSpecifiedTableAndConfiguration(){
        var ok=inspect(value(),NLL,"paragraph",false);
        assertEquals("FOR",ok.getFirst().get("signal"));
        assertEquals(NLL,ok.getFirst().get("quote"));
        assertEquals("4",((Map<?,?>)ok.getFirst().get("conditions")).get("tableNumber"));
        for(String unsafe:List.of(NLL.replace("表 4","表 40"),NLL.replace("表 4","表 5"),NLL.replace("表 4",""),
                NLL.replace("表 4","表 4、表 5"),NLL.replace("bits/dim","bits/pixel"),
                NLL.replace("256","2560"),NLL.replace("256","128"))) {
            noDirect(inspect(value(),unsafe,"paragraph",false));
        }
        var opposite=inspect(value(),NLL.replace("256","128")+"\n"+NLL.replace("2.99","2.90"),"paragraph",false);
        var rejected=opposite.stream().filter(r->"AGAINST".equals(r.get("signal"))).findFirst().orElseThrow();
        assertEquals(NLL.replace("2.99","2.90"),rejected.get("quote"));
        assertTrue(opposite.stream().noneMatch(r->"FOR".equals(r.get("signal"))));
    }
    @Test void exactHeaderAndConfigurationAreAuditableSeparatelyFromTheCell(){
        var claim=value();
        var constraints=new LinkedHashMap<String,Object>();
        ((Map<?,?>)claim.get("conditions")).forEach((k,v)->constraints.put(k.toString(),v));
        constraints.put("configuration","layers=8, attention=1D local, distribution=categorical, bsize=256");
        var checked=Map.<String,Object>of("conditions",constraints,"claimType","VALUE");
        String heading="Table 4. Image modeling on CIFAR-10";
        String header="layers | attention | distribution | bsize | NLL (bits/dim)";
        String data="8 | 1D local | categorical | 256 | 2.99";
        String alt="8 | 2D local | categorical | 256 | 2.90";
        String table=String.join("\n",heading,header,alt,data);
        var proof=inspect(checked,table,"table",false).getFirst();
        assertEquals("FOR",proof.get("signal"));
        assertEquals(data,proof.get("quote"));
        assertEquals(2,((List<?>)proof.get("evidenceParts")).size());
        var anchor=(Map<?,?>)proof.get("anchor");
        assertEquals(6,anchor.get("page"));
        assertEquals(table.indexOf(data),anchor.get("start"));
        constraints.put("target","2.90");
        assertEquals("AGAINST",inspect(checked,table,"table",false).getFirst().get("signal"));
        for(String unsafe:List.of(table.replace(header,""),table.replace("bits/dim","bits/pixel"),
                table.replace("1D local","2D local"),table.replace("256 | 2.99","256 | 2.99*"),
                table+"\n"+data,table.replace("Table 4","Table 14"),table.replace("CIFAR-10","CIFAR-100")))
            noDirect(inspect(checked,unsafe,"table",false));
        noDirect(inspect(checked,table,"table",true));
        noDirect(inspect(value(),table,"table",false));
    }

    @Test void bothMethodsMustUseTheSameDeviceAndLoad(){
        for(String row:List.of(
                "表 4 图像建模峰值显存测量，GPU-A batch=32 下 Base-X 为 560 MiB，GPU-B batch=16 下 Block-S 为 430 MiB。",
                "表 4 图像建模峰值显存测量，GPU-A batch=32 下 Base-X 为 560 MiB，GPU-B batch=32 下 Block-S 为 430 MiB。",
                "表 4 图像建模峰值显存测量，GPU-A batch=32 下 Base-X 为 560 MiB，GPU-A batch=16 下 Block-S 为 430 MiB。")){
            var finding=inspect(memory(),row,"paragraph",false);
            noDirect(finding);
            assertEquals("INCOMPARABLE",finding.getFirst().get("signal"));
        }
    }

    @Test void structuredTableMustProveSplitAndExperimentalSetting(){
        var claim=value();
        var fields=new LinkedHashMap<String,Object>();
        ((Map<?,?>)claim.get("conditions")).forEach((k,v)->fields.put(k.toString(),v));
        fields.putAll(Map.of("split","split-A","environment","GPU-A","workload","batch=32"));
        var checked=Map.<String,Object>of("conditions",fields,"claimType","VALUE");
        String table="Table 4. Image modeling on CIFAR-10 split-A GPU-A batch=32\nbsize | NLL (bits/dim)\n256 | 2.99";
        assertEquals("FOR",inspect(checked,table,"table",false).getFirst().get("signal"));
        for(String unsafe:List.of(table.replace("split-A","split-B"),table.replace("GPU-A","GPU-B"),
                table.replace("batch=32","batch=16"),table.replace("batch=32",""),table.replace("GPU-A","GPU-A GPU-B")))
            noDirect(inspect(checked,unsafe,"table",false));
    }

    @Test void tableReviewIsNotNumericalEvidence(){
        for(var rows:List.of(inspect(value(),NLL,"table",true),
                inspect(value(),"表 4\n256 | 2.99","table",false),
                inspect(value(),NLL,"paragraph",true))) {
            noDirect(rows);
            assertTrue(rows.stream().anyMatch(r->"TABLE_REVIEW_REQUIRED".equals(r.get("reason"))),rows.toString());
        }
    }
    @Test void restrictPeakComparisonToTheNamedTableAndMeasuredStatistic(){
        var ok=inspect(memory(),"表 4 "+MEMORY,"paragraph",false);
        assertEquals("FOR",ok.getFirst().get("signal"));
        noDirect(inspect(memory(),NLL+"\n表 5 "+MEMORY,"paragraph",false));
        noDirect(inspect(memory(),"表 4 "+MEMORY.replace("峰值显存","平均显存"),"paragraph",false));
        noDirect(inspect(memory(),"表 4 "+MEMORY.replace("峰值显存","峰值内存"),"paragraph",false));
        noDirect(inspect(memory(),"表 4 "+MEMORY.replace("MiB",""),"paragraph",false));
    }
}
