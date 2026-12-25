package com.cupk.research.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VerificationVerdictsTest {
    Map<String,Object> row(String id,String work,String signal){
        boolean checked=!signal.equals("UNVERIFIED");
        return Map.of("versionId",id,"workId",work,"checked",checked,"later",checked,
                "reason",checked ? "OK" : "DATE_UNKNOWN","signals",List.of(signal),
                "observations",List.of("所选文献中，方法甲在限定条件下的指标值为 1。"),"evidenceIds",List.of("E"+id));
    }

    @SafeVarargs final Map<String,Object> decide(String type,String quantifier,Map<String,Object>... rows){
        var claim=Map.<String,Object>of("claimType",type,"quantifier",quantifier,"id","q","revision",1,
                "conditions",Map.of("object","图像","method","甲","versionIds",List.of("a","b")));
        return VerificationVerdicts.decide("s",claim,List.of(rows),"FINAL");
    }

    @Test void allRequiresEveryTargetAndOneViolationIsSufficient() {
        var a=row("a","1","FOR");
        assertEquals("INSUFFICIENT",decide("EFFECT","ALL",a,row("b","2","CONTEXT")).get("verdict"));
        assertEquals("PENDING",decide("EFFECT","ALL",a,row("b","2","UNVERIFIED")).get("verdict"));
        assertEquals("REFUTED",decide("EFFECT","ALL",row("a","1","AGAINST"),row("b","2","UNVERIFIED")).get("verdict"));
        assertEquals("SUPPORTED",decide("EFFECT","ALL",a,row("b","2","FOR")).get("verdict"));
    }

    @Test void anyExperimentCanSurviveAnUnrelatedDateGapButAGroupCannot() {
        var a=row("a","1","FOR");var b=row("b","2","UNVERIFIED");
        var one=decide("EXISTS","ANY",a,b);
        assertEquals("SUPPORTED",one.get("verdict"));
        assertEquals("PARTIAL",one.get("coverage"));
        assertEquals("PENDING",decide("EFFECT","GROUP",a,b).get("verdict"));
    }

    @Test void neitherAnExtraVersionNorMoreVotesResolveDisagreement() {
        var a=row("a","1","FOR");var b=row("b","1","FOR");
        var c=row("c","2","AGAINST");
        var finalResult=decide("EFFECT","GROUP",a,b,c);
        assertEquals(2,finalResult.get("laterWorkCount"));
        assertEquals("CONFLICT",finalResult.get("verdict"));
        assertEquals(false,finalResult.get("adoptable"));
        assertEquals("PENDING",decide("EFFECT","GROUP",a,row("b","1","AGAINST")).get("verdict"));
        assertEquals("INCOMPARABLE",decide("EFFECT","GROUP",a,c,row("d","4","INCOMPARABLE")).get("verdict"));
    }

    @Test void aNamedDirectedCitationRequiresEvidenceFromTheCitingSideOnly() {
        var result=decide("RELATION","NAMED",row("a","w1","FOR"),row("b","w2","CONTEXT"));
        assertEquals("SUPPORTED",result.get("verdict"));
    }

    @Test void noHitIsNeverRefutationAndInvalidOutputCannotProduceASentence() {
        assertEquals("INSUFFICIENT",decide("EXISTS","ANY",row("a","1","CONTEXT")).get("verdict"));
        var bad=new HashMap<>(row("a","1","FOR"));
        bad.put("evidenceIds",List.of());
        var invalid=decide("EXISTS","ANY",bad);
        assertEquals("PENDING",invalid.get("verdict"));
        assertFalse(invalid.containsKey("sentence"));
    }
}
