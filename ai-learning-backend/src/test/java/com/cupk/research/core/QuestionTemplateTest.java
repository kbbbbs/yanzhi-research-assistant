package com.cupk.research.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class QuestionTemplateTest {
    private Map<String,Object> task(int lastAttempt) {
        return Map.of("type","ask","status","SUCCEEDED","revision",3,"result",Map.of(
                "status","NO_EVIDENCE",
                "generationAttempts",List.of(Map.of("attempt",lastAttempt,"status","COMPLETED")),
                "claimChecks",List.of(Map.of("attempt",1,"code","QUOTE_NOT_FOUND","text","中文事实",
                        "submittedQuote","支持该陈述的完整原句"))));
    }

    @Test void previousFormatEchoCannotBeStoredAsAnEvidenceGap() {
        var error=assertThrows(VerificationProblem.class,()->QuestionProof.checkTask(task(1),3,true));
        assertEquals(422,error.status());
    }

    @Test void aNewerEmptyButValidRefusalCanBeStored() {
        assertDoesNotThrow(()->QuestionProof.checkTask(task(2),3,true));
    }
}
