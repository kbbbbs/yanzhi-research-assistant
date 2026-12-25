package com.cupk.research;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MeasurementConditionsHttpTest extends VerificationHttpFixture {
    @Test void comparisonNeedsAnExplicitBaselineAndTableNeedsItsVersion() throws Exception {
        var req=new LinkedHashMap<>(question(original));
        req.put("claimType","EFFICIENCY");
        var conditions=new LinkedHashMap<String,Object>(Map.of("object","图像建模","method","Block-S",
                "environment","GPU-A","workload","batch=32","efficiencyType","MEMORY","tableNumber","4"));
        req.put("conditions",conditions);
        var saved=send(owner,"/claims","partial",req,201);
        var missing=new HashSet<String>();
        saved.path("missingFields").forEach(v->missing.add(v.asText()));
        assertEquals(Set.of("baseline","direction","versionIds"),missing);
        conditions.putAll(Map.of("baseline","Base-X","direction","LOWER","versionIds",List.of(original.get("id"))));
        assertTrue(send(owner,"/claims","full",req,201).path("missingFields").isEmpty());
        for(String invalid:List.of("0","4/5","4.1","四","4.*","04")){
            conditions.put("tableNumber",invalid);
            send(owner,"/claims",UUID.randomUUID().toString(),req,422);
        }
    }
}
